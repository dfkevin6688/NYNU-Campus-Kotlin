package httpapi

import (
	"context"
	"database/sql"
	"errors"
	"net/http"
	"strings"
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
	notFound := errors.New("feedback_not_found")
	conflict := errors.New("feedback_state_conflict")
	err := s.db.Write(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		var current, message string
		if err := tx.QueryRowContext(ctx,
			"SELECT status, message FROM suggestions WHERE id=?", id).Scan(&current, &message); err != nil {
			if errors.Is(err, sql.ErrNoRows) {
				return notFound
			}
			return err
		}
		// Withdrawal is terminal: cancelled rows already have their content cleared and
		// must never be resurrected as an empty pending item. Restore only from a
		// resolved state that still carries text.
		if action == "restore" && (current == "cancelled" || strings.TrimSpace(message) == "" ||
			(current != "handled" && current != "dismissed")) {
			return conflict
		}
		if action == "cancel" && current == "cancelled" {
			return nil
		}
		if current == "cancelled" {
			return conflict
		}
		var res sql.Result
		var err error
		if status == "cancelled" {
			res, err = tx.ExecContext(ctx,
				"UPDATE suggestions SET status=?, message='', image='' WHERE id=? AND status IN ('pending','handled','dismissed')",
				status, id)
		} else {
			res, err = tx.ExecContext(ctx,
				"UPDATE suggestions SET status=? WHERE id=? AND status IN ('pending','handled','dismissed')", status, id)
		}
		if err != nil {
			return err
		}
		changed, err := res.RowsAffected()
		if err != nil {
			return err
		}
		if changed == 0 {
			return conflict
		}
		return nil
	})
	if errors.Is(err, notFound) {
		adminAPIErr(w, 404, "not_found", "feedback not found")
		return
	}
	if errors.Is(err, conflict) {
		adminAPIErr(w, 409, "state_conflict", "feedback state does not allow this action")
		return
	}
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "update failed")
		return
	}
	s.adminAudit(r, "feedback."+action, map[string]any{"id": id})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "id": id, "status": status})
}

func (s *Server) adminPublishStub(w http.ResponseWriter, r *http.Request) {
	adminAPIErr(w, 403, "feature_disabled", "high-risk operation is disabled by server policy")
}
