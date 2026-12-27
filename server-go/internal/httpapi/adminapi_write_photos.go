package httpapi

import (
	"context"
	"database/sql"
	"errors"
	"net/http"

	"nynu-campus/server-go/internal/apierr"
)

func (s *Server) adminPhotoAction(w http.ResponseWriter, r *http.Request, id string) {
	if len(id) != 32 {
		adminAPIErr(w, 400, "invalid_photo_id", "invalid photo_id")
		return
	}
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	action := adminStr(args, "action")
	exists, err := adminScalar(r.Context(), s, "SELECT COUNT(*) FROM cat_photos WHERE photo_id=?", id)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	if exists == 0 {
		adminAPIErr(w, 404, "not_found", "photo not found")
		return
	}
	status := ""
	switch action {
	case "approve":
		err = s.cats.AdminApprovePhoto(r.Context(), id)
		status = "approved"
	case "reject":
		err = s.cats.AdminRejectPhoto(r.Context(), id)
		status = "rejected"
	case "restore":
		err = s.cats.AdminRestoreRejectedToPending(r.Context(), id)
		status = "pending"
	case "delete":
		if adminStr(args, "confirm") != "PERMANENT_DELETE" {
			adminAPIErr(w, 400, "confirm_required", "confirm must be PERMANENT_DELETE")
			return
		}
		_, err = s.cats.DeletePhoto(r.Context(), "", id, false, nil, true)
		status = "deleted"
	default:
		adminAPIErr(w, 400, "invalid_action", "action must be approve/reject/restore/delete")
		return
	}
	if err != nil {
		var ae *apierr.Error
		if errors.As(err, &ae) {
			// Only recognised domain errors (e.g. state conflicts) map to 409;
			// database or media failures stay a fixed internal error.
			adminAPIErr(w, 409, "action_failed", ae.Error())
		} else {
			adminAPIErr(w, 500, "internal_error", "action failed")
		}
		return
	}
	s.adminAudit(r, "photos."+action, map[string]any{"photo_id": id})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "photo_id": id, "status": status})
}

func (s *Server) adminPhotoTags(w http.ResponseWriter, r *http.Request, id string) {
	if len(id) != 32 {
		adminAPIErr(w, 400, "invalid_photo_id", "invalid photo_id")
		return
	}
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	raw, ok := args["cat_ids"].([]any)
	if !ok || len(raw) < 1 || len(raw) > 8 {
		adminAPIErr(w, 400, "invalid_cat_ids", "cat_ids must contain 1..8 ids")
		return
	}
	ids := make([]string, 0, len(raw))
	seen := map[string]bool{}
	for _, v := range raw {
		sid, ok := v.(string)
		if !ok || !adminValidCatID(sid) || seen[sid] {
			adminAPIErr(w, 400, "invalid_cat_ids", "invalid cat_ids")
			return
		}
		seen[sid] = true
		ids = append(ids, sid)
	}
	primaryID := adminStr(args, "primary_cat_id")
	if _, supplied := args["primary_cat_id"]; supplied && primaryID == "" {
		adminAPIErr(w, 400, "invalid_primary_cat", "primary_cat_id must be a cat id")
		return
	}
	if primaryID != "" && !seen[primaryID] {
		adminAPIErr(w, 400, "invalid_primary_cat", "primary_cat_id must be included in cat_ids")
		return
	}
	group := false
	if b, ok := args["group_photo"].(bool); ok {
		group = b
	}
	ctx := r.Context()
	var existing int
	if err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cat_photos WHERE photo_id=?", id).Scan(&existing)
	}); err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	if existing == 0 {
		adminAPIErr(w, 404, "not_found", "photo not found")
		return
	}
	err := s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for _, cid := range ids {
			var one int
			if err := tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", cid).Scan(&one); err != nil {
				return errors.New("unknown_cat")
			}
		}
		oldIDs, err := adminRows(ctx, s, "SELECT cat_id FROM cat_gallery_members WHERE photo_id=?", id)
		if err != nil {
			return err
		}
		var oldPrimary string
		if err := tx.QueryRowContext(ctx, "SELECT cat_id FROM cat_photos WHERE photo_id=?", id).Scan(&oldPrimary); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_tags WHERE photo_id=?", id); err != nil {
			return err
		}
		if primaryID != "" {
			if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET cat_id=? WHERE photo_id=?", primaryID, id); err != nil {
				return err
			}
		} else if !seen[oldPrimary] {
			if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET cat_id=? WHERE photo_id=?", ids[0], id); err != nil {
				return err
			}
		}
		flag := 0
		if group || len(ids) > 1 {
			flag = 1
		}
		if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET group_photo=? WHERE photo_id=?", flag, id); err != nil {
			return err
		}
		for _, cid := range ids {
			tagID := adminRandomHex(16)
			if _, err := tx.ExecContext(ctx,
				"INSERT INTO cat_photo_tags(tag_id,photo_id,cat_id,device_hash,status) VALUES (?,?,?,?,?)",
				tagID, id, cid, "windows-admin", "approved"); err != nil {
				return err
			}
		}
		touched := make(map[string]bool, len(ids)+len(oldIDs))
		for _, row := range oldIDs {
			touched[adminStr(row, "cat_id")] = true
		}
		for _, cid := range ids {
			touched[cid] = true
		}
		for cid := range touched {
			if _, err := tx.ExecContext(ctx, "UPDATE cats SET gallery_revision=gallery_revision+1 WHERE cat_id=?", cid); err != nil {
				return err
			}
		}
		_, err = tx.ExecContext(ctx, "UPDATE catalog_state SET revision=revision+1 WHERE id=1")
		return err
	})
	if err != nil {
		if err.Error() == "unknown_cat" {
			adminAPIErr(w, 400, "unknown_cat", "cat not found")
		} else {
			adminAPIErr(w, 500, "internal_error", "tag update failed")
		}
		return
	}
	s.adminAudit(r, "photos.tags", map[string]any{"photo_id": id, "cat_ids": ids})
	response := map[string]any{"ok": true, "photo_id": id, "cat_ids": ids, "group_photo": group || len(ids) > 1}
	if primaryID := adminStr(args, "primary_cat_id"); primaryID != "" {
		response["primary_cat_id"] = primaryID
	}
	adminAPIJSON(w, 200, response)
}
