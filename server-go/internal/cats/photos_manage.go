package cats

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/media"
	"os"
	"path/filepath"
	"strings"
	"time"
)

func (s *Service) MySubmissions(ctx context.Context, token string) (map[string]any, error) {
	dev, err := s.AuthReadDevice(ctx, token, "", "")
	if err != nil {
		return nil, err
	}
	if dev.Status != "active" {
		return nil, apierr.Forbidden("device blocked")
	}
	photos := make([]any, 0)
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, `
			SELECT p.photo_id,p.cat_id,COALESCE(c.name,p.cat_id),p.caption,p.status,
			       p.created_at,p.reviewed_at,p.thumb_path
			FROM cat_photos p LEFT JOIN cats c ON c.cat_id=p.cat_id
			WHERE p.device_hash=? AND p.status IN ('pending','approved','rejected','cancelled')
			ORDER BY p.created_at DESC,p.photo_id DESC LIMIT 30`, dev.Hash)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var photoID, catID, catName, caption, status, createdAt string
			var reviewedAt, thumbPath sql.NullString
			if err := rows.Scan(&photoID, &catID, &catName, &caption, &status, &createdAt, &reviewedAt, &thumbPath); err != nil {
				return err
			}
			thumb := ""
			if thumbPath.Valid && thumbPath.String != "" {
				thumb = media.JPEGDataURL(s.Media.Abs(thumbPath.String))
			}
			photos = append(photos, map[string]any{
				"photo_id": photoID, "cat_id": catID, "cat_name": catName, "caption": caption,
				"status": status, "created_at": createdAt, "reviewed_at": reviewedAt.String, "thumb": thumb,
			})
		}
		return rows.Err()
	})
	if err != nil {
		return nil, err
	}
	return map[string]any{"photos": photos}, nil
}

func deletePhotoReviewTasks(ctx context.Context, tx *sql.Tx, photoID string) error {
	const target = "((target_type='photo' AND target_id=?) OR (target_type='tag' AND target_id IN (SELECT tag_id FROM cat_photo_tags WHERE photo_id=?)))"
	if _, err := tx.ExecContext(ctx,
		"DELETE FROM review_votes WHERE task_id IN (SELECT task_id FROM review_tasks WHERE "+target+")",
		photoID, photoID); err != nil {
		return err
	}
	_, err := tx.ExecContext(ctx, "DELETE FROM review_tasks WHERE "+target, photoID, photoID)
	return err
}

// CancelSubmission mirrors cancel_submission.
func (s *Service) CancelSubmission(ctx context.Context, token, photoID string) (map[string]any, error) {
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
			return invalid("photo")
		}
		var owner, status string
		err = tx.QueryRowContext(ctx, "SELECT device_hash,status FROM cat_photos WHERE photo_id=?", photoID).Scan(&owner, &status)
		if errors.Is(err, sql.ErrNoRows) || (err == nil && owner != dev.Hash) {
			return apierr.ResourceNotFound("not owner")
		}
		if err != nil {
			return err
		}
		if status != "pending" {
			return apierr.StateConflict("not pending")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		var one int
		err = tx.QueryRowContext(ctx,
			"SELECT 1 FROM cat_photos WHERE photo_id=? AND device_hash=? AND status='pending'", photoID, dev.Hash).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return apierr.StateConflict("not pending")
		}
		if err != nil {
			return err
		}
		if err := deletePhotoReviewTasks(ctx, tx, photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_tags WHERE photo_id=?", photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET status='cancelled',reviewed_at=? WHERE photo_id=?",
			apputil.IsoNow(), photoID); err != nil {
			return err
		}
		out = map[string]any{"accepted": true, "cancelled": true}
		return nil
	})
	return out, err
}

// ---------------------------------------------------------------------------
// Photo identity management / deletion
// ---------------------------------------------------------------------------

func photoIdentityRevision(catIDs []string, unknownCats bool) string {
	sorted := append([]string(nil), catIDs...)
	for i := 1; i < len(sorted); i++ {
		for j := i; j > 0 && sorted[j] < sorted[j-1]; j-- {
			sorted[j], sorted[j-1] = sorted[j-1], sorted[j]
		}
	}
	items := make([]string, len(sorted))
	for i, id := range sorted {
		items[i] = apputil.PyJSONString(id, true)
	}
	content := apputil.PyCompactList([]string{apputil.PyCompactList(items, true), apputil.PyBool(unknownCats)}, true)
	sum := sha256.Sum256([]byte(content))
	return hex.EncodeToString(sum[:])[:24]
}

// ManagePhotoIdentities mirrors manage_photo_identities. When catIDs is nil it
// reads the current identities; otherwise it writes with optimistic concurrency.
func (s *Service) ManagePhotoIdentities(ctx context.Context, token, photoID string, catIDs []string, unknownCats bool, version *string) (map[string]any, error) {
	readCurrent := func(ctx context.Context, tx *sql.Tx) ([]string, bool, string, error) {
		var unk int64
		err := tx.QueryRowContext(ctx,
			"SELECT unknown_cats FROM cat_photos WHERE photo_id=? AND status='approved'", photoID).Scan(&unk)
		if errors.Is(err, sql.ErrNoRows) {
			return nil, false, "", invalid("photo")
		}
		if err != nil {
			return nil, false, "", err
		}
		rows, err := tx.QueryContext(ctx,
			"SELECT cat_id FROM cat_gallery_members WHERE photo_id=? ORDER BY cat_id", photoID)
		if err != nil {
			return nil, false, "", err
		}
		defer rows.Close()
		var ids []string
		for rows.Next() {
			var id string
			if err := rows.Scan(&id); err != nil {
				return nil, false, "", err
			}
			ids = append(ids, id)
		}
		if err := rows.Err(); err != nil {
			return nil, false, "", err
		}
		cur := unk != 0
		return ids, cur, photoIdentityRevision(ids, cur), nil
	}
	toAny := func(ids []string) []any {
		out := make([]any, len(ids))
		for i, v := range ids {
			out[i] = v
		}
		return out
	}

	if catIDs == nil {
		// read-only path: no write transaction needed
		dev, err := s.AuthReadDevice(ctx, token, "", "")
		if err != nil {
			return nil, err
		}
		if dev.Status != "active" || dev.Role != "admin" {
			return nil, apierr.Forbidden("admin")
		}
		if !idRe.MatchString(photoID) {
			return nil, invalid("photo")
		}
		var out map[string]any
		err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
			ids, cur, rev, err := readCurrent(ctx, tx)
			if err != nil {
				return err
			}
			out = map[string]any{"cat_ids": toAny(ids), "unknown_cats": cur, "version": rev}
			return nil
		})
		return out, err
	}

	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" || dev.Role != "admin" {
			return apierr.Forbidden("admin")
		}
		if !idRe.MatchString(photoID) {
			return invalid("photo")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		originalIDs, currentUnknown, currentVersion, err := readCurrent(ctx, tx)
		if err != nil {
			return err
		}
		if version == nil || *version != currentVersion {
			out = map[string]any{"conflict": true}
			return nil
		}
		if len(catIDs) < 1 || len(catIDs) > 8 {
			return invalid("photo cats")
		}
		seen := map[string]struct{}{}
		for _, id := range catIDs {
			if strings.HasPrefix(id, "cat-multi") {
				return invalid("photo cats")
			}
			if _, dup := seen[id]; dup {
				return invalid("photo cats")
			}
			seen[id] = struct{}{}
			var one int
			err := tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", id).Scan(&one)
			if errors.Is(err, sql.ErrNoRows) {
				return invalid("cat")
			}
			if err != nil {
				return err
			}
		}
		a := map[string]struct{}{}
		b := map[string]struct{}{}
		for _, id := range catIDs {
			a[id] = struct{}{}
		}
		for _, id := range originalIDs {
			b[id] = struct{}{}
		}
		var currentPrimary string
		if err := tx.QueryRowContext(ctx, "SELECT cat_id FROM cat_photos WHERE photo_id=?", photoID).Scan(&currentPrimary); err != nil {
			return err
		}
		if _, keep := a[currentPrimary]; !keep {
			if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET cat_id=? WHERE photo_id=?", catIDs[0], photoID); err != nil {
				return err
			}
		}
		sameSet := len(a) == len(b)
		if sameSet {
			for id := range a {
				if _, ok := b[id]; !ok {
					sameSet = false
					break
				}
			}
		}
		if !sameSet || currentUnknown != unknownCats {
			for _, id := range catIDs {
				var tagID, status string
				err := tx.QueryRowContext(ctx,
					"SELECT tag_id,status FROM cat_photo_tags WHERE photo_id=? AND cat_id=?", photoID, id).
					Scan(&tagID, &status)
				if errors.Is(err, sql.ErrNoRows) {
					if _, err := addPhotoTag(ctx, tx, photoID, id, dev.Hash, nil, nil, true); err != nil {
						return err
					}
				} else if err != nil {
					return err
				} else if status != "approved" {
					if _, err := tx.ExecContext(ctx, "UPDATE cat_photo_tags SET status='approved' WHERE tag_id=?", tagID); err != nil {
						return err
					}
					if _, err := tx.ExecContext(ctx,
						"UPDATE review_tasks SET status='approved',decided_at=? WHERE target_type='tag' AND target_id=? AND status='pending'",
						apputil.IsoNow(), tagID); err != nil {
						return err
					}
				}
			}
			for _, id := range originalIDs {
				if _, keep := a[id]; keep {
					continue
				}
				if _, err := tx.ExecContext(ctx,
					"UPDATE cat_photo_tags SET status='removed' WHERE photo_id=? AND cat_id=? AND status='approved'",
					photoID, id); err != nil {
					return err
				}
			}
			if _, err := tx.ExecContext(ctx,
				"UPDATE cat_photos SET group_photo=1,unknown_cats=? WHERE photo_id=?",
				boolToInt(unknownCats), photoID); err != nil {
				return err
			}
		}
		out = map[string]any{
			"cat_ids": toAny(catIDs), "unknown_cats": unknownCats,
			"version": photoIdentityRevision(catIDs, unknownCats),
		}
		return nil
	})
	return out, err
}

func removeGalleryPhoto(ctx context.Context, tx *sql.Tx, photoID, catID string) (bool, error) {
	var one int
	err := tx.QueryRowContext(ctx,
		"SELECT 1 FROM cat_gallery_members WHERE photo_id=? AND cat_id=?", photoID, catID).Scan(&one)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	var primaryCat string
	var groupPhoto int
	if err := tx.QueryRowContext(ctx, "SELECT cat_id,group_photo FROM cat_photos WHERE photo_id=?", photoID).
		Scan(&primaryCat, &groupPhoto); err != nil {
		return false, err
	}
	removePrimary := primaryCat == catID && groupPhoto == 0
	// review_votes are deleted by the task foreign key. Decided tasks keep their history.
	if _, err := tx.ExecContext(ctx, `DELETE FROM review_tasks
		WHERE target_type='tag' AND status='pending' AND target_id IN (
			SELECT tag_id FROM cat_photo_tags WHERE photo_id=? AND cat_id=?
		)`, photoID, catID); err != nil {
		return false, err
	}
	if _, err := tx.ExecContext(ctx,
		"UPDATE cat_photo_tags SET status='removed' WHERE photo_id=? AND cat_id=? AND status IN ('approved','pending')", photoID, catID); err != nil {
		return false, err
	}
	if removePrimary {
		if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET group_photo=1 WHERE photo_id=?", photoID); err != nil {
			return false, err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE cats SET gallery_revision=gallery_revision+1 WHERE cat_id=?", catID); err != nil {
			return false, err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE catalog_state SET revision=revision+1 WHERE id=1"); err != nil {
			return false, err
		}
	} else if primaryCat == catID {
		// The removed cat was the stored primary of a multi-cat photo. Point
		// cat_photos.cat_id at a remaining approved member so admin lists and
		// detail responses never advertise a removed association.
		var next string
		qerr := tx.QueryRowContext(ctx,
			"SELECT cat_id FROM cat_photo_tags WHERE photo_id=? AND status='approved' ORDER BY cat_id LIMIT 1", photoID).Scan(&next)
		if qerr == nil {
			if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET cat_id=? WHERE photo_id=?", next, photoID); err != nil {
				return false, err
			}
		} else if !errors.Is(qerr, sql.ErrNoRows) {
			return false, qerr
		}
	}
	if err := closeMissingPhotoAppeals(ctx, tx, photoID); err != nil {
		return false, err
	}
	return true, nil
}

// DeletePhoto mirrors delete_cat_photo (v1 & v2 admin delete / remove from album).
func (s *Service) DeletePhoto(ctx context.Context, token, photoID string, hasCatID bool, catID any, privileged bool) (map[string]any, error) {
	if hasCatID && catID == nil {
		hasCatID = false
	}
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		digest := ""
		if !privileged {
			if !auth.ValidToken(token) {
				return invalid("device")
			}
			dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
			if err != nil {
				return err
			}
			if dev.Status != "active" || dev.Role != "admin" {
				return apierr.Forbidden("admin")
			}
			digest = dev.Hash
		}
		if !idRe.MatchString(photoID) {
			return invalid("photo")
		}
		if !privileged {
			if err := lockWrite(ctx, tx, digest); err != nil {
				return err
			}
		}
		if hasCatID {
			cid, ok := catID.(string)
			if !ok {
				return invalid("photo association")
			}
			removed, err := removeGalleryPhoto(ctx, tx, photoID, cid)
			if err != nil {
				return err
			}
			if !removed {
				return invalid("photo association")
			}
			out = map[string]any{"removed": true, "photo_id": photoID}
			return nil
		}
		var orig, thumb string
		err := tx.QueryRowContext(ctx, "SELECT original_path,thumb_path FROM cat_photos WHERE photo_id=?", photoID).
			Scan(&orig, &thumb)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		if err != nil {
			return err
		}
		if err := deletePhotoReviewTasks(ctx, tx, photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_tags WHERE photo_id=?", photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photos WHERE photo_id=?", photoID); err != nil {
			return err
		}
		if err := closeMissingPhotoAppeals(ctx, tx, photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_likes WHERE photo_id=?", photoID); err != nil {
			return err
		}
		if err := s.enqueueMediaTx(ctx, tx, photoID, []string{orig, thumb}); err != nil {
			return err
		}
		out = map[string]any{"deleted": true, "photo_id": photoID}
		return nil
	})
	if err == nil {
		s.ScheduleMediaCleanup(time.Minute)
	}
	return out, err
}

// ---------------------------------------------------------------------------
// Cover
// ---------------------------------------------------------------------------

// SaveCover mirrors save_cat_cover.
func (s *Service) SaveCover(ctx context.Context, token, catID string, image any) (map[string]any, error) {
	if !auth.CatID.MatchString(catID) {
		return nil, invalid("cat")
	}
	// transaction 1: register + admin check + cat existence
	var digest string
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" || dev.Role != "admin" {
			return apierr.Forbidden("admin")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		digest = dev.Hash
		var one int
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", catID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("cat")
		}
		return err
	})
	if err != nil {
		return nil, err
	}
	imageValue, ok := image.(string)
	if !ok || !strings.HasPrefix(imageValue, "data:image/jpeg") {
		return nil, invalid("image")
	}
	raw, ok := decodeDataURL(imageValue)
	if !ok {
		return nil, invalid("image")
	}
	if err := s.Media.Acquire(ctx); err != nil {
		return nil, err
	}
	original, perr := s.Media.ProcessCoverSource(raw)
	s.Media.Release()
	if perr != nil {
		return nil, invalid("image")
	}
	sum := sha256.Sum256(original)
	relPath := "cover-sources/" + catID + "." + hex.EncodeToString(sum[:]) + ".jpg"
	absPath := s.Media.Abs(relPath)
	if err := os.MkdirAll(filepath.Dir(absPath), 0o755); err != nil {
		return nil, err
	}
	if err := media.AtomicWriteFile(absPath, original, 0o644); err != nil {
		return nil, err
	}
	coverRev, perr := s.Media.VersionedAsset(ctx, absPath, "covers", catID, false)
	if perr != nil {
		return nil, perr
	}
	var out map[string]any
	err = s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := lockWrite(ctx, tx, digest); err != nil {
			return err
		}
		var role, status string
		err := tx.QueryRowContext(ctx, "SELECT role,status FROM devices WHERE device_hash=?", digest).Scan(&role, &status)
		if err != nil {
			return err
		}
		if status != "active" || role != "admin" {
			return apierr.Forbidden("admin")
		}
		var oldCover sql.NullString
		if err := tx.QueryRowContext(ctx, "SELECT cover_path FROM cats WHERE cat_id=?", catID).Scan(&oldCover); err != nil {
			if errors.Is(err, sql.ErrNoRows) {
				return invalid("cat")
			}
			return err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE cats SET cover_path=?,cover_revision=? WHERE cat_id=?",
			relPath, coverRev, catID); err != nil {
			return err
		}
		if err := logCatChange(ctx, tx, catID, "cover", oldCover.String, relPath, "admin", digest); err != nil {
			return err
		}
		out = map[string]any{"cat_id": catID, "cover": media.JPEGDataURL(absPath)}
		return nil
	})
	return out, err
}
