package cats

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"strings"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
)

const galleryCacheLimit = 128

type galleryPhotoRow struct {
	photoID string
	caption string
	thumb   string
	browse  string
	stamp   string
	area    string
	areaSrc string
	capture string
}

type gallerySnapshot struct {
	page       []galleryPhotoRow
	note       string
	total      int64
	nextCursor *string
	identities map[string][]map[string]any
	unknown    map[string]bool
}

// Gallery implements cat_gallery. revision is the raw v1 `revision` value
// (any JSON type). The returned map's "append" reflects the effective cursor.
func (s *Service) Gallery(ctx context.Context, token, catID string, before *string, limit int, revision any, requireCat bool) (map[string]any, error) {
	dev, err := s.AuthReadDevice(ctx, token, "", "")
	if err != nil {
		return nil, err
	}
	if dev.Status != "active" {
		return nil, apierr.Forbidden("device blocked")
	}
	if !auth.CatID.MatchString(catID) {
		return nil, apierr.InvalidRequest("cat")
	}
	if limit < 1 || limit > 24 {
		return nil, apierr.InvalidRequest("limit")
	}
	var out map[string]any
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var globalRev int64
		var galleryRev sql.NullInt64
		if err := tx.QueryRowContext(ctx,
			"SELECT revision,(SELECT gallery_revision FROM cats WHERE cat_id=?) FROM catalog_state WHERE id=1",
			catID).Scan(&globalRev, &galleryRev); err != nil {
			return err
		}
		if requireCat && !galleryRev.Valid {
			return apierr.ResourceNotFound("not found")
		}
		photoRevision := ""
		if galleryRev.Valid {
			photoRevision = apputil.PyInt(galleryRev.Int64)
		}
		// A cursor from an older photo_revision is ignored (first page).
		if revStr, ok := revision.(string); !ok || revStr != photoRevision {
			before = nil
		}
		if before != nil && !cursorRe.MatchString(*before) {
			return apierr.InvalidRequest("cursor")
		}
		snap, err := s.gallerySnapshot(ctx, tx, globalRev, catID, before, limit)
		if err != nil {
			return err
		}
		likesByID := map[string][2]any{}
		if len(snap.page) > 0 {
			ids := make([]string, len(snap.page))
			placeholders := make([]string, len(snap.page))
			args := make([]any, 0, len(snap.page)+1)
			args = append(args, dev.Hash)
			for i, row := range snap.page {
				ids[i] = row.photoID
				placeholders[i] = "?"
				args = append(args, row.photoID)
			}
			q := "SELECT photo_id,COUNT(*),COALESCE(MAX(device_hash=?),0) FROM cat_photo_likes WHERE photo_id IN (" +
				strings.Join(placeholders, ",") + ") GROUP BY photo_id"
			rows, err := tx.QueryContext(ctx, q, args...)
			if err != nil {
				return err
			}
			for rows.Next() {
				var pid string
				var cnt int64
				var liked int64
				if err := rows.Scan(&pid, &cnt, &liked); err != nil {
					rows.Close()
					return err
				}
				likesByID[pid] = [2]any{cnt, liked != 0}
			}
			if err := rows.Err(); err != nil {
				rows.Close()
				return err
			}
			rows.Close()
			_ = ids
		}
		photos := make([]any, 0, len(snap.page))
		today := s.now().In(apputil.Beijing).Format("2006-01-02")
		for _, row := range snap.page {
			likes := int64(0)
			liked := false
			if v, ok := likesByID[row.photoID]; ok {
				likes = v[0].(int64)
				liked = v[1].(bool)
			}
			identities := snap.identities[row.photoID]
			if identities == nil {
				identities = []map[string]any{}
			}
			photos = append(photos, map[string]any{
				"photo_id":     row.photoID,
				"thumb":        s.Media.AssetURL("view", row.photoID, row.thumb),
				"browse":       s.Media.AssetURL("browse", row.photoID, row.browse),
				"caption":      publicGalleryCaption(row, today),
				"likes":        likes,
				"liked":        liked,
				"identities":   identities,
				"unknown_cats": snap.unknown[row.photoID],
			})
		}
		var next any
		if snap.nextCursor != nil {
			next = *snap.nextCursor
		}
		out = map[string]any{
			"photos":         photos,
			"note":           snap.note,
			"total":          snap.total,
			"append":         before != nil,
			"next_cursor":    next,
			"photo_revision": photoRevision,
		}
		return nil
	})
	return out, err
}

func legacyCaptionArea(caption string) (string, bool) {
	switch caption {
	case "拍摄区域：东区":
		return "east", true
	case "拍摄区域：中区":
		return "central", true
	case "拍摄区域：西区":
		return "west", true
	}
	return "", false
}

// publicGalleryCaption applies the delayed-public rule to legacy exact-format
// area captions while keeping ordinary captions unchanged.
func publicGalleryCaption(row galleryPhotoRow, today string) string {
	want, legacy := legacyCaptionArea(row.caption)
	if !legacy {
		return row.caption
	}
	if row.area == "" || row.area != want || row.areaSrc == "legacy_caption" {
		return ""
	}
	date, ok := beijingCaptureDate(row.capture)
	if !ok || date >= today {
		return ""
	}
	return row.caption
}

func cursorKey(globalRev int64, catID string, before *string, limit int) string {
	b := "\x00"
	if before != nil {
		b = *before
	}
	return fmt.Sprintf("%d\x00%s\x00%s\x00%d", globalRev, catID, b, limit)
}

func (s *Service) gallerySnapshot(ctx context.Context, tx *sql.Tx, globalRev int64, catID string, before *string, limit int) (*gallerySnapshot, error) {
	key := cursorKey(globalRev, catID, before, limit)
	s.galMu.Lock()
	if cached, ok := s.galCache[key]; ok {
		s.touchGalleryKeyLocked(key)
		s.galMu.Unlock()
		return cached, nil
	}
	s.galMu.Unlock()

	var total int64
	if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cat_gallery_members WHERE cat_id=?", catID).Scan(&total); err != nil {
		return nil, err
	}
	cursor := ""
	args := []any{catID}
	if before != nil {
		parts := strings.SplitN(*before, "|", 2)
		args = append(args, parts[0], parts[1])
		cursor = " AND (COALESCE(p.reviewed_at,''),p.photo_id)<(?,?)"
	}
	args = append(args, limit+1)
	rows, err := tx.QueryContext(ctx,
		"SELECT p.photo_id,p.caption,p.thumb_revision,p.browse_revision,COALESCE(p.reviewed_at,''),"+
			"COALESCE(s.area,''),COALESCE(s.area_source,''),COALESCE(s.captured_at,'') "+
			"FROM cat_gallery_members m JOIN cat_photos p ON p.photo_id=m.photo_id "+
			"LEFT JOIN cat_photo_sightings s ON s.photo_id=p.photo_id WHERE m.cat_id=?"+cursor+
			" ORDER BY COALESCE(p.reviewed_at,'') DESC,p.photo_id DESC LIMIT ?", args...)
	if err != nil {
		return nil, err
	}
	var all []galleryPhotoRow
	for rows.Next() {
		var r galleryPhotoRow
		if err := rows.Scan(&r.photoID, &r.caption, &r.thumb, &r.browse, &r.stamp,
			&r.area, &r.areaSrc, &r.capture); err != nil {
			rows.Close()
			return nil, err
		}
		all = append(all, r)
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return nil, err
	}
	rows.Close()

	page := all
	var nextCursor *string
	if len(all) > limit {
		page = all[:limit]
		last := page[len(page)-1]
		c := last.stamp + "|" + last.photoID
		nextCursor = &c
	}
	var note string
	err = tx.QueryRowContext(ctx, "SELECT text FROM cat_notes WHERE cat_id=?", catID).Scan(&note)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return nil, err
	}
	identities := map[string][]map[string]any{}
	unknown := map[string]bool{}
	if len(page) > 0 {
		ids := make([]string, len(page))
		placeholders := make([]string, len(page))
		args := make([]any, len(page))
		for i, row := range page {
			ids[i] = row.photoID
			placeholders[i] = "?"
			args[i] = row.photoID
		}
		q := "SELECT m.photo_id,m.cat_id,c.name,t.x,t.y,p.unknown_cats FROM cat_gallery_members m " +
			"JOIN cats c ON c.cat_id=m.cat_id JOIN cat_photos p ON p.photo_id=m.photo_id " +
			"LEFT JOIN cat_photo_tags t ON t.photo_id=m.photo_id AND t.cat_id=m.cat_id " +
			"WHERE m.photo_id IN (" + strings.Join(placeholders, ",") + ") ORDER BY c.name"
		irows, err := tx.QueryContext(ctx, q, args...)
		if err != nil {
			return nil, err
		}
		for irows.Next() {
			var photoID, markedCat, name string
			var x, y sql.NullFloat64
			var unk int64
			if err := irows.Scan(&photoID, &markedCat, &name, &x, &y, &unk); err != nil {
				irows.Close()
				return nil, err
			}
			var xv, yv any
			if x.Valid {
				xv = x.Float64
			}
			if y.Valid {
				yv = y.Float64
			}
			identities[photoID] = append(identities[photoID], map[string]any{
				"cat_id": markedCat, "name": name, "x": xv, "y": yv,
			})
			unknown[photoID] = unk != 0
		}
		if err := irows.Err(); err != nil {
			irows.Close()
			return nil, err
		}
		irows.Close()
	}
	snap := &gallerySnapshot{page: page, note: note, total: total, nextCursor: nextCursor, identities: identities, unknown: unknown}
	s.galMu.Lock()
	if _, exists := s.galCache[key]; !exists {
		s.galCache[key] = snap
		s.galOrder = append(s.galOrder, key)
		if len(s.galOrder) > galleryCacheLimit {
			oldest := s.galOrder[0]
			s.galOrder = s.galOrder[1:]
			delete(s.galCache, oldest)
		}
	}
	s.galMu.Unlock()
	return snap, nil
}

func (s *Service) touchGalleryKeyLocked(key string) {
	for i, k := range s.galOrder {
		if k == key {
			s.galOrder = append(append(s.galOrder[:i], s.galOrder[i+1:]...), key)
			return
		}
	}
}

// SetLike implements _write_cat_like (wanted == nil means toggle, v1 semantics).
func (s *Service) SetLike(ctx context.Context, token, photoID string, wanted *bool) (map[string]any, error) {
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" {
			return apierr.Forbidden("device blocked")
		}
		if !idRe.MatchString(photoID) {
			return apierr.InvalidRequest("photo")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		var one int
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photos WHERE photo_id=? AND status='approved'", photoID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return apierr.InvalidRequest("photo")
		}
		if err != nil {
			return err
		}
		liked := false
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photo_likes WHERE photo_id=? AND device_hash=?", photoID, dev.Hash).Scan(&one)
		if err == nil {
			liked = true
		} else if !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		target := !liked
		if wanted != nil {
			target = *wanted
		}
		if liked && !target {
			if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_likes WHERE photo_id=? AND device_hash=?", photoID, dev.Hash); err != nil {
				return err
			}
		} else if target && !liked {
			if _, err := tx.ExecContext(ctx, "INSERT INTO cat_photo_likes(photo_id,device_hash,created_at) VALUES (?,?,?)",
				photoID, dev.Hash, apputil.IsoNowMicro()); err != nil {
				return err
			}
		}
		var count int64
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cat_photo_likes WHERE photo_id=?", photoID).Scan(&count); err != nil {
			return err
		}
		out = map[string]any{"photo_id": photoID, "liked": target, "likes": count}
		return nil
	})
	return out, err
}
