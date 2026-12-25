package cats

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"strings"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
)

type catalogItem struct {
	catID         string
	name          string
	status        string
	photoCount    int64
	updatedAt     string // "" when no photo
	description   string
	galleryRev    int64
	coverRevision string
	revision      string
	coverExists   bool
	mediaKind     string
	mediaID       string
	mediaRevision string
}

// KnownEntry is one entry of the v2 `known` catalog map.
type KnownEntry struct {
	Revision string
	Count    int64
}

// Catalog implements GET-like catalog reading shared by v1 /v1/cats/catalog and
// v2 /v2/mimi/catalog (and detail/updates via parameters).
func (s *Service) Catalog(ctx context.Context, token string, known map[string]KnownEntry, hasKnown bool, coverIDs map[string]bool, knownVersion *string) (map[string]any, error) {
	dev, err := s.AuthReadDevice(ctx, token, "", "")
	if err != nil {
		return nil, err
	}
	if dev.Status != "active" {
		return nil, apierr.Forbidden("device blocked")
	}
	var version string
	var items []catalogItem
	var ids map[string]struct{}
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var rev int64
		if err := tx.QueryRowContext(ctx, "SELECT revision FROM catalog_state WHERE id=1").Scan(&rev); err != nil {
			return err
		}
		version = apputil.PyInt(rev)
		if hasKnown && knownVersion != nil && version == *knownVersion {
			return nil
		}
		var err error
		items, ids, err = s.catalogSnapshot(ctx, tx, version, rev)
		return err
	})
	if err != nil {
		return nil, err
	}
	if hasKnown && knownVersion != nil && version == *knownVersion {
		return map[string]any{"version": version, "cats": []any{}, "removed": []any{}}, nil
	}

	catsOut := make([]any, 0)
	for _, item := range items {
		if coverIDs != nil {
			if _, ok := coverIDs[item.catID]; !ok {
				continue
			}
		}
		cover := ""
		if item.coverExists {
			cover = s.Media.AssetURL(item.mediaKind, item.mediaID, item.mediaRevision)
		}
		entry := map[string]any{
			"cat_id":         item.catID,
			"name":           item.name,
			"status":         item.status,
			"photo_count":    item.photoCount,
			"updated_at":     item.updatedAt,
			"description":    item.description,
			"photo_revision": apputil.PyInt(item.galleryRev),
			"revision":       item.revision,
			"cover_revision": item.coverRevision,
			"cover":          cover,
		}
		if hasKnown {
			prev, ok := known[item.catID]
			prevRev := ""
			var oldCount int64
			if ok {
				prevRev = prev.Revision
				oldCount = prev.Count
			}
			if item.revision != prevRev {
				entry["photo_delta"] = item.photoCount - oldCount
			} else {
				continue
			}
		}
		catsOut = append(catsOut, entry)
	}
	removed := make([]any, 0)
	if hasKnown {
		for catID := range known {
			if _, ok := ids[catID]; !ok {
				removed = append(removed, catID)
			}
		}
		sortStringsAsc(removed)
	}
	return map[string]any{"version": version, "cats": catsOut, "removed": removed}, nil
}

func sortStringsAsc(list []any) {
	for i := 1; i < len(list); i++ {
		for j := i; j > 0 && list[j].(string) < list[j-1].(string); j-- {
			list[j], list[j-1] = list[j-1], list[j]
		}
	}
}

// catalogSnapshot mirrors _catalog_snapshot: builds (and caches by catalog
// version) the per-cat summary used by catalog, updates and detail.
func (s *Service) catalogSnapshot(ctx context.Context, tx *sql.Tx, version string, revision int64) ([]catalogItem, map[string]struct{}, error) {
	s.catMu.Lock()
	if s.catVersion == version && s.catItems != nil {
		items, ids := s.catItems, s.catIDs
		s.catMu.Unlock()
		return items, ids, nil
	}
	s.catMu.Unlock()

	rows, err := tx.QueryContext(ctx, `
		SELECT c.cat_id, c.name, c.status, COUNT(p.photo_id), MAX(p.reviewed_at),
		       COALESCE((SELECT text FROM cat_notes n WHERE n.cat_id = c.cat_id), ''),
		       c.gallery_revision, c.cover_revision, latest.photo_id, latest.thumb_revision,
		       COALESCE(c.cover_path, '')
		FROM cats c
		LEFT JOIN cat_gallery_members m ON m.cat_id = c.cat_id
		LEFT JOIN cat_photos p ON p.photo_id = m.photo_id
		LEFT JOIN cat_photos latest ON latest.photo_id = (
		    SELECT cover.photo_id FROM cat_gallery_members member
		    JOIN cat_photos cover ON cover.photo_id = member.photo_id
		    WHERE member.cat_id = c.cat_id
		    ORDER BY cover.reviewed_at DESC, cover.photo_id DESC LIMIT 1)
		WHERE c.cat_id NOT LIKE 'cat-multi%'
		GROUP BY c.cat_id ORDER BY c.name`)
	if err != nil {
		return nil, nil, err
	}
	defer rows.Close()

	var items []catalogItem
	for rows.Next() {
		var it catalogItem
		var updatedAt sql.NullString
		var coverPath string
		var latestPhotoID, latestThumb sql.NullString
		if err := rows.Scan(&it.catID, &it.name, &it.status, &it.photoCount, &updatedAt,
			&it.description, &it.galleryRev, &it.coverRevision, &latestPhotoID, &latestThumb, &coverPath); err != nil {
			return nil, nil, err
		}
		it.updatedAt = updatedAt.String
		coverRev := latestThumb.String
		if it.coverRevision != "" {
			coverRev = it.coverRevision
		}
		it.coverRevision = coverRev
		photoIDJSON := "null"
		if latestPhotoID.Valid && latestPhotoID.String != "" {
			photoIDJSON = apputil.PyJSONString(latestPhotoID.String, true)
		}
		parts := []string{
			apputil.PyJSONString(it.name, true),
			apputil.PyJSONString(it.status, true),
			apputil.PyJSONString(it.description, true),
			apputil.PyInt(it.galleryRev),
			apputil.PyJSONString(coverRev, true),
			photoIDJSON,
		}
		sum := sha256.Sum256([]byte(apputil.PyCompactList(parts, true)))
		it.revision = hex.EncodeToString(sum[:])[:24]

		it.coverExists = true
		if coverPath != "" {
			it.mediaKind, it.mediaID, it.mediaRevision = "covers", it.catID, it.coverRevision
		} else if latestPhotoID.Valid && latestPhotoID.String != "" {
			it.mediaKind, it.mediaID, it.mediaRevision = "view", latestPhotoID.String, latestThumb.String
		} else {
			it.coverExists = false
		}
		items = append(items, it)
	}
	if err := rows.Err(); err != nil {
		return nil, nil, err
	}
	ids := make(map[string]struct{}, len(items))
	for _, it := range items {
		ids[it.catID] = struct{}{}
	}
	// An older read snapshot can finish after a newer one; never evict newer data.
	s.catMu.Lock()
	if s.catVersion == "" || revision >= s.catRev {
		s.catVersion = version
		s.catRev = revision
		s.catItems = items
		s.catIDs = ids
	}
	s.catMu.Unlock()
	return items, ids, nil
}

// Detail implements v2 /v2/mimi/detail.
func (s *Service) Detail(ctx context.Context, token, catID string) (map[string]any, error) {
	res, err := s.Catalog(ctx, token, nil, false, map[string]bool{catID: true}, nil)
	if err != nil {
		return nil, err
	}
	cats := res["cats"].([]any)
	if len(cats) == 0 {
		return nil, apierr.ResourceNotFound("cat")
	}
	snapshot, err := s.PublicSightingSnapshot(ctx, catID)
	if err != nil {
		return nil, err
	}
	latestPhotoArea := any(nil)
	if snapshot.LatestPhotoArea != nil {
		latestPhotoArea = *snapshot.LatestPhotoArea
	}
	latestSighting := any(nil)
	if snapshot.LatestSighting != nil {
		latestSighting = map[string]any{
			"date": snapshot.LatestSighting.Date,
			"area": snapshot.LatestSighting.Area,
		}
	}
	return map[string]any{
		"version":           res["version"],
		"cat":               cats[0],
		"sightings_version": snapshot.Version,
		"latest_photo_area": latestPhotoArea,
		"latest_sighting":   latestSighting,
	}, nil
}

// Ranking implements cat_ranking.
func (s *Service) Ranking(ctx context.Context, token string) (map[string]any, error) {
	dev, err := s.AuthReadDevice(ctx, token, "", "")
	if err != nil {
		return nil, err
	}
	if dev.Status != "active" {
		return nil, apierr.Forbidden("device blocked")
	}
	day := apputil.Today()
	var used int64
	catsOut := make([]any, 0)
	voted := make([]any, 0)
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := tx.QueryRowContext(ctx,
			"SELECT COALESCE(SUM(votes),0) FROM cat_votes WHERE day=? AND device_hash=?", day, dev.Hash).
			Scan(&used); err != nil {
			return err
		}
		rows, err := tx.QueryContext(ctx, `
			SELECT c.cat_id, c.name, COALESCE(SUM(v.votes),0) FROM cats c
			LEFT JOIN cat_votes v ON v.cat_id = c.cat_id
			WHERE c.cat_id NOT LIKE 'cat-multi%' AND c.status = 'campus'
			GROUP BY c.cat_id, c.name ORDER BY 3 DESC, c.name LIMIT 50`)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var id, name string
			var votes int64
			if err := rows.Scan(&id, &name, &votes); err != nil {
				return err
			}
			catsOut = append(catsOut, map[string]any{"id": id, "name": name, "votes": votes})
		}
		if err := rows.Err(); err != nil {
			return err
		}
		vrows, err := tx.QueryContext(ctx,
			"SELECT cat_id FROM cat_votes WHERE day=? AND device_hash=? ORDER BY cat_id", day, dev.Hash)
		if err != nil {
			return err
		}
		defer vrows.Close()
		for vrows.Next() {
			var id string
			if err := vrows.Scan(&id); err != nil {
				return err
			}
			voted = append(voted, id)
		}
		return vrows.Err()
	})
	if err != nil {
		return nil, err
	}
	remaining := int64(5) - used
	if remaining < 0 {
		remaining = 0
	}
	return map[string]any{
		"day": day, "scope": "all", "remaining": remaining, "voted": voted, "cats": catsOut,
	}, nil
}

// Vote implements cat_vote. cancel toggles removal of today's vote for the cat.
func (s *Service) Vote(ctx context.Context, token, catID, catName string, cancel bool) (map[string]any, error) {
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" {
			return apierr.Forbidden("device blocked")
		}
		if !auth.CatID.MatchString(catID) {
			return apierr.InvalidRequest("cat")
		}
		_ = apputil.TruncRunes(strings.TrimSpace(catName), 60)
		day := apputil.Today()
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		var used int64
		if err := tx.QueryRowContext(ctx,
			"SELECT COALESCE(SUM(votes),0) FROM cat_votes WHERE day=? AND device_hash=?", day, dev.Hash).
			Scan(&used); err != nil {
			return err
		}
		var one int
		votedErr := tx.QueryRowContext(ctx,
			"SELECT 1 FROM cat_votes WHERE day=? AND device_hash=? AND cat_id=?", day, dev.Hash, catID).Scan(&one)
		voted := votedErr == nil
		if votedErr != nil && !errors.Is(votedErr, sql.ErrNoRows) {
			return votedErr
		}
		if cancel {
			if voted {
				if _, err := tx.ExecContext(ctx,
					"DELETE FROM cat_votes WHERE day=? AND device_hash=? AND cat_id=?", day, dev.Hash, catID); err != nil {
					return err
				}
			}
			rem := int64(5) - used
			if voted {
				rem++
			}
			if rem < 0 {
				rem = 0
			}
			out = map[string]any{"accepted": true, "cancelled": true, "remaining": rem}
			return nil
		}
		if voted {
			rem := int64(5) - used
			if rem < 0 {
				rem = 0
			}
			out = map[string]any{"accepted": true, "remaining": rem}
			return nil
		}
		if used+1 > 5 {
			return apierr.StateConflict("votes used")
		}
		var exists int
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=? AND status='campus'", catID).Scan(&exists)
		if errors.Is(err, sql.ErrNoRows) {
			return apierr.InvalidRequest("cat")
		}
		if err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx,
			"INSERT INTO cat_votes(day,device_hash,cat_id,votes,updated_at) VALUES (?,?,?,?,?)",
			day, dev.Hash, catID, 1, apputil.IsoNow()); err != nil {
			return err
		}
		rem := int64(5) - used - 1
		if rem < 0 {
			rem = 0
		}
		out = map[string]any{"accepted": true, "remaining": rem}
		return nil
	})
	return out, err
}
