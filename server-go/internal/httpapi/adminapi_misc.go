package httpapi

import (
	"fmt"
	"net/http"
	"strings"
)

func (s *Server) adminGetDevices(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	page, size := adminPage(r)
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	status := strings.TrimSpace(r.URL.Query().Get("status"))
	where := []string{"1=1"}
	args := []any{}
	if status != "" {
		where = append(where, "status=?")
		args = append(args, status)
	}
	if q != "" {
		where = append(where, "(device_code LIKE ? OR client_package LIKE ?)")
		like := "%" + q + "%"
		args = append(args, like, like)
	}
	wx := strings.Join(where, " AND ")
	total, _ := adminScalar(ctx, s, "SELECT COUNT(*) FROM devices WHERE "+wx, args...)
	args = append(args, size, (page-1)*size)
	rows, err := adminRows(ctx, s, `
		SELECT device_code, role, status, first_seen, last_seen, client_package
		FROM devices WHERE `+wx+` ORDER BY last_seen DESC LIMIT ? OFFSET ?`, args...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	items := make([]map[string]any, 0, len(rows))
	for _, row := range rows {
		code := fmt.Sprint(row["device_code"])
		items = append(items, map[string]any{
			"device_id": code, "device_code": code, "role": row["role"], "status": row["status"],
			"client_family": "android", "client_version": "", "client_package": row["client_package"],
			"first_seen": row["first_seen"], "last_seen": row["last_seen"],
		})
	}
	adminAPIJSON(w, 200, map[string]any{"total": total, "page": page, "page_size": size, "items": items})
}

func (s *Server) adminGetErrors(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	page, size := adminPage(r)
	where := "1=1"
	args := []any{}
	if v := strings.TrimSpace(r.URL.Query().Get("client_version")); v != "" {
		where = "version=?"
		args = append(args, v)
	}
	total, _ := adminScalar(ctx, s, "SELECT COUNT(*) FROM error_reports WHERE "+where, args...)
	args = append(args, size, (page-1)*size)
	rows, err := adminRows(ctx, s, `
		SELECT id, received, version, version_code, device, kind, phase, code, message, detail
		FROM error_reports WHERE `+where+` ORDER BY id DESC LIMIT ? OFFSET ?`, args...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	items := make([]map[string]any, 0, len(rows))
	for _, row := range rows {
		dev := fmt.Sprint(row["device"])
		items = append(items, map[string]any{
			"id": row["id"], "created_at": row["received"],
			"client_version": fmt.Sprintf("%v (%v)", row["version"], row["version_code"]),
			"kind":           row["kind"], "route": fmt.Sprintf("%v/%v", row["phase"], row["code"]),
			"status": "new", "detail_excerpt": adminExcerpt(fmt.Sprint(row["detail"]), 280),
			"device_code": "device-" + adminHashPrefix(dev),
		})
	}
	adminAPIJSON(w, 200, map[string]any{"total": total, "page": page, "page_size": size, "items": items})
}

func (s *Server) adminGetList(w http.ResponseWriter, r *http.Request, kind string) {
	ctx := r.Context()
	page, size := adminPage(r)
	status := strings.TrimSpace(r.URL.Query().Get("status"))
	query, countQuery := "", ""
	args := []any{}
	switch kind {
	case "reviews":
		query = `SELECT task_id, target_type, target_id, claimed_cat_id AS cat_id, status,
			votes_for, votes_against, votes_skip, quorum, created_at, decided_at
			FROM review_tasks`
		countQuery = "SELECT COUNT(*) FROM review_tasks"
	case "appeals":
		query = `SELECT appeal_id, target_type, target_id, reason_type, SUBSTR(detail,1,280) AS detail,
			suggest_name, suggest_status, status, created_at, resolved_at FROM appeals`
		countQuery = "SELECT COUNT(*) FROM appeals"
	case "changes":
		query = `SELECT id, cat_id, field, old_value, new_value, source, actor, created_at FROM cat_change_log`
		countQuery = "SELECT COUNT(*) FROM cat_change_log"
	default:
		adminAPIErr(w, 404, "not_found", "route not found")
		return
	}
	where := ""
	if status != "" && kind != "changes" {
		where = " WHERE status=?"
		args = append(args, status)
	}
	if kind == "changes" {
		if catID := strings.TrimSpace(r.URL.Query().Get("cat_id")); catID != "" {
			where = " WHERE cat_id=?"
			args = append(args, catID)
		}
	}
	total, _ := adminScalar(ctx, s, countQuery+where, args...)
	args = append(args, size, (page-1)*size)
	rows, err := adminRows(ctx, s, query+where+" ORDER BY rowid DESC LIMIT ? OFFSET ?", args...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	if rows == nil {
		rows = []map[string]any{}
	}
	adminAPIJSON(w, 200, map[string]any{"total": total, "page": page, "page_size": size, "items": rows})
}
