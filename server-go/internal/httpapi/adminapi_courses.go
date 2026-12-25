package httpapi

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"strings"
)

type adminCourseItem struct {
	ID     string `json:"id,omitempty"`
	Term   string `json:"term"`
	Course string `json:"course"`
	Method string `json:"method"`
	Name   string `json:"name"`
}

var errAdminCourseNotFound = errors.New("course feedback not found")

// adminGetCourses returns pending course feedback (table feedback) and approved
// rules (table rules), mirroring /admin/courses without HTML scraping.
func (s *Server) adminGetCourses(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	pending := make([]adminCourseItem, 0)
	rules := make([]adminCourseItem, 0)
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, "SELECT id,term,course,method,name FROM feedback ORDER BY id DESC LIMIT 500")
		if err != nil {
			return err
		}
		for rows.Next() {
			var id int64
			var term, course, method, name string
			if err := rows.Scan(&id, &term, &course, &method, &name); err != nil {
				rows.Close()
				return err
			}
			pending = append(pending, adminCourseItem{ID: strconv.FormatInt(id, 10), Term: term, Course: course, Method: method, Name: name})
		}
		if err := rows.Close(); err != nil {
			return err
		}
		if err := rows.Err(); err != nil {
			return err
		}
		r2, err := tx.QueryContext(ctx, "SELECT term,course,method,name FROM rules ORDER BY term DESC,course LIMIT 500")
		if err != nil {
			return err
		}
		defer r2.Close()
		for r2.Next() {
			var term, course, method, name string
			if err := r2.Scan(&term, &course, &method, &name); err != nil {
				return err
			}
			rules = append(rules, adminCourseItem{Term: term, Course: course, Method: method, Name: name})
		}
		return r2.Err()
	})
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	adminAPIJSON(w, 200, map[string]any{
		"pending": pending, "rules": rules,
		"total_pending": len(pending), "total_rules": len(rules),
	})
}

// adminReviewCourse processes POST /admin/api/courses/{id}/review with
// {"decision":"approve"|"reject"} and mirrors admin HandleReview semantics.
func (s *Server) adminReviewCourse(w http.ResponseWriter, r *http.Request, idStr string) {
	id, err := strconv.ParseInt(strings.TrimSpace(idStr), 10, 64)
	if err != nil || id <= 0 {
		adminAPIErr(w, 400, "invalid_id", "invalid course feedback id")
		return
	}
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	decision := adminStr(args, "decision")
	if decision != "approve" && decision != "reject" {
		adminAPIErr(w, 400, "invalid_action", "decision must be approve or reject")
		return
	}
	moved := false
	err = s.db.Write(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		var term, course, method, name string
		err := tx.QueryRowContext(ctx, "SELECT term,course,method,name FROM feedback WHERE id=?", id).
			Scan(&term, &course, &method, &name)
		if errors.Is(err, sql.ErrNoRows) {
			return errAdminCourseNotFound
		}
		if err != nil {
			return err
		}
		if decision == "approve" {
			if _, err := tx.ExecContext(ctx,
				"INSERT OR REPLACE INTO rules(term,course,method,name) VALUES (?,?,?,?)", term, course, method, name); err != nil {
				return err
			}
			moved = true
		}
		_, err = tx.ExecContext(ctx, "DELETE FROM feedback WHERE id=?", id)
		return err
	})
	if errors.Is(err, errAdminCourseNotFound) {
		adminAPIErr(w, 404, "not_found", "course feedback not found")
		return
	}
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "update failed")
		return
	}
	s.adminAudit(r, "courses."+decision, map[string]any{"id": idStr})
	status := "rejected"
	if decision == "approve" {
		status = "approved"
	}
	adminAPIJSON(w, 200, map[string]any{
		"ok": true, "id": idStr, "decision": decision, "status": status,
		"moved_to_rules": moved,
	})
}

// adminCancelAppeal processes POST /admin/api/appeals/{id}/cancel, mirroring
// POST /admin/appeals/cancel (cancel a pending appeal, keeping history).
func (s *Server) adminCancelAppeal(w http.ResponseWriter, r *http.Request, id string) {
	id = strings.TrimSpace(id)
	if id == "" || len(id) > 128 || strings.ContainsAny(id, "/\\") {
		adminAPIErr(w, 400, "invalid_id", "invalid appeal id")
		return
	}
	if s.cats == nil {
		adminAPIErr(w, 503, "service_unavailable", "cats service unavailable")
		return
	}
	if err := s.cats.AdminCancelAppeal(r.Context(), id); err != nil {
		msg := err.Error()
		switch {
		case strings.Contains(msg, "not found"):
			adminAPIErr(w, 404, "not_found", "appeal not found")
		case strings.Contains(msg, "processed"):
			adminAPIErr(w, 409, "state_conflict", "appeal already processed")
		default:
			adminAPIErr(w, 500, "internal_error", "cancel failed")
		}
		return
	}
	s.adminAudit(r, "appeals.cancel", map[string]any{"appeal_id": id})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "appeal_id": id, "status": "cancelled"})
}

// adminRejectAppeal processes POST /admin/api/appeals/{id}/reject, mirroring
// POST /admin/appeals/reject (reject a pending appeal, keeping history/votes).
func (s *Server) adminRejectAppeal(w http.ResponseWriter, r *http.Request, id string) {
	id = strings.TrimSpace(id)
	if id == "" || len(id) > 128 || strings.ContainsAny(id, "/\\") {
		adminAPIErr(w, 400, "invalid_id", "invalid appeal id")
		return
	}
	if s.cats == nil {
		adminAPIErr(w, 503, "service_unavailable", "cats service unavailable")
		return
	}
	if err := s.cats.AdminRejectAppeal(r.Context(), id); err != nil {
		msg := err.Error()
		switch {
		case strings.Contains(msg, "not found"):
			adminAPIErr(w, 404, "not_found", "appeal not found")
		case strings.Contains(msg, "processed"):
			adminAPIErr(w, 409, "state_conflict", "appeal already processed")
		default:
			adminAPIErr(w, 500, "internal_error", "reject failed")
		}
		return
	}
	s.adminAudit(r, "appeals.reject", map[string]any{"appeal_id": id})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "appeal_id": id, "status": "rejected"})
}

var _ = fmt.Sprint
