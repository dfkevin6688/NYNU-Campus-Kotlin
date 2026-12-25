package httpapi

import (
	"context"
	"database/sql"
	"net/http"
	"os"
)

// adminSetCatCover handles POST /admin/api/cats/{cat_id}/cover with {photo_id}.
// It generates a versioned WebP cover asset from the approved photo's original
// file, updates cats.cover_path/cover_revision (the DB trigger bumps the
// catalog revision so Android clients refresh), and records cat_change_log.
func (s *Server) adminSetCatCover(w http.ResponseWriter, r *http.Request, catID string) {
	if !adminValidCatID(catID) {
		adminAPIErr(w, 400, "invalid_cat_id", "invalid cat_id")
		return
	}
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	photoID := adminStr(args, "photo_id")
	if len(photoID) != 32 {
		adminAPIErr(w, 400, "invalid_photo_id", "invalid photo_id")
		return
	}
	ctx := r.Context()
	rows, err := adminRows(ctx, s, `
		SELECT p.photo_id, p.cat_id, p.original_path, p.status, p.group_photo,
		       EXISTS(SELECT 1 FROM cat_photo_tags t WHERE t.photo_id=p.photo_id AND t.cat_id=? AND t.status='approved') AS tagged
		FROM cat_photos p WHERE p.photo_id=?`, catID, photoID)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	if len(rows) == 0 {
		adminAPIErr(w, 404, "not_found", "photo not found")
		return
	}
	row := rows[0]
	owner := adminStr(row, "cat_id")
	tagged := anyToBool(row["tagged"])
	groupPhoto := anyToBool(row["group_photo"])
	if !((owner == catID && !groupPhoto) || tagged) {
		adminAPIErr(w, 409, "photo_not_in_cat", "photo does not belong to this cat")
		return
	}
	if adminStr(row, "status") != "approved" {
		adminAPIErr(w, 409, "photo_not_approved", "only approved photos can be used as cover")
		return
	}
	var catExists int
	if err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cats WHERE cat_id=?", catID).Scan(&catExists)
	}); err != nil || catExists == 0 {
		adminAPIErr(w, 404, "not_found", "cat not found")
		return
	}
	original := adminStr(row, "original_path")
	absOrig, under := s.media.AbsUnder(original)
	if !under {
		adminAPIErr(w, 409, "media_unavailable", "photo original path is outside media store")
		return
	}
	if info, err := os.Stat(absOrig); err != nil || !info.Mode().IsRegular() {
		adminAPIErr(w, 409, "media_unavailable", "photo original file is missing")
		return
	}
	rev, err := s.media.VersionedAsset(ctx, absOrig, "covers", catID, false)
	if err != nil {
		adminAPIErr(w, 503, "cover_generation_failed", "无法生成封面图，请确认原图有效或稍后重试")
		return
	}
	var oldCover string
	err = s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		// Recheck after asset generation, serialized with deferred media cleanup.
		var one int
		if err := tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photos p WHERE p.photo_id=? AND p.original_path=? AND p.status='approved' "+
			"AND ((p.group_photo=0 AND p.cat_id=?) OR EXISTS(SELECT 1 FROM cat_photo_tags t WHERE t.photo_id=p.photo_id AND t.cat_id=? AND t.status='approved'))", photoID, original, catID, catID).Scan(&one); err != nil {
			return err
		}
		if err := tx.QueryRowContext(ctx, "SELECT COALESCE(cover_path,'') FROM cats WHERE cat_id=?", catID).Scan(&oldCover); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE cats SET cover_path=?,cover_revision=? WHERE cat_id=?",
			original, rev, catID); err != nil {
			return err
		}
		_, err := tx.ExecContext(ctx,
			"INSERT INTO cat_change_log(cat_id,field,old_value,new_value,source,actor,created_at) VALUES (?,?,?,?,?,?,?)",
			catID, "cover", oldCover, original, "windows-desktop", "admin-api", adminNow())
		return err
	})
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "cover update failed")
		return
	}
	s.adminAudit(r, "cats.cover", map[string]any{"cat_id": catID, "photo_id": photoID})
	adminAPIJSON(w, 200, map[string]any{
		"ok": true, "cat_id": catID, "photo_id": photoID, "cover_revision": rev,
		"cover_url": s.media.AssetURL("covers", catID, rev),
	})
}
