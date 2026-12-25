package httpapi

import (
	"context"
	"database/sql"
	"net/http"
)

func (s *Server) adminDeviceAction(w http.ResponseWriter, r *http.Request, id string) {
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	action := adminStr(args, "action")
	switch action {
	case "admin", "reviewer", "user", "ban", "unban":
	default:
		adminAPIErr(w, 400, "invalid_action", "action must be admin/reviewer/user/ban/unban")
		return
	}
	if !adminValidCatID(id) {
		adminAPIErr(w, 400, "invalid_device", "invalid device code")
		return
	}
	if err := s.admin.ChangeDevice(r.Context(), id, action); err != nil {
		code := "action_failed"
		if err.Error() == "device" {
			code = "not_found"
		} else if err.Error() == "last admin" {
			code = "last_admin"
		}
		adminAPIErr(w, 404, code, "device action failed: "+err.Error())
		return
	}
	s.adminAudit(r, "devices."+action, map[string]any{"device_code": id})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "device_code": id, "action": action})
}

func (s *Server) adminResolveFeedback(w http.ResponseWriter, r *http.Request, id string) {
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	action := adminStr(args, "action")
	var status string
	switch action {
	case "handled":
		status = "handled"
	case "dismiss":
		status = "dismissed"
	case "cancel":
		status = "cancelled"
	case "restore":
		status = "pending"
	default:
		adminAPIErr(w, 400, "invalid_action", "action must be handled/dismiss/cancel/restore")
		return
	}
	changed := int64(0)
	err := s.db.Write(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		var res sql.Result
		var err error
		if status == "cancelled" {
			// Admin-side cancellation follows the author-withdraw convention:
			// clear the content so it is never presented as a resolved item.
			res, err = tx.ExecContext(ctx, "UPDATE suggestions SET status=?, message='', image='' WHERE id=?", status, id)
		} else {
			res, err = tx.ExecContext(ctx, "UPDATE suggestions SET status=? WHERE id=?", status, id)
		}
		if err != nil {
			return err
		}
		changed, _ = res.RowsAffected()
		return nil
	})
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "update failed")
		return
	}
	if changed == 0 {
		adminAPIErr(w, 404, "not_found", "feedback not found")
		return
	}
	s.adminAudit(r, "feedback."+action, map[string]any{"id": id})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "id": id, "status": status})
}

func (s *Server) adminPublishStub(w http.ResponseWriter, r *http.Request) {
	adminAPIErr(w, 403, "feature_disabled", "high-risk operation is disabled by server policy")
}
