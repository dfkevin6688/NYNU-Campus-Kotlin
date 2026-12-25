package httpapi

import (
	"fmt"
	"net/http"
	"strings"
)

// adminGetReviews serves GET /admin/api/reviews.
// status=history returns decided review tasks (NativeReviewHistoryList);
// otherwise it returns review tasks (pending by default, or the requested
// status; status=all returns every task).
func (s *Server) adminGetReviews(w http.ResponseWriter, r *http.Request) {
	if strings.EqualFold(strings.TrimSpace(r.URL.Query().Get("status")), "history") {
		s.adminGetReviewHistory(w, r)
		return
	}
	ctx := r.Context()
	page, size := adminPage(r)
	status := strings.TrimSpace(r.URL.Query().Get("status"))
	where := []string{`(t.target_type!='tag' OR t.status!='pending' OR EXISTS (
		SELECT 1 FROM cat_photo_tags rt WHERE rt.tag_id=t.target_id AND rt.status='pending'
	))`}
	args := []any{}
	if status != "" && status != "all" {
		where = append(where, "t.status=?")
		args = append(args, status)
	}
	wx := strings.Join(where, " AND ")
	total, _ := adminScalar(ctx, s, "SELECT COUNT(*) FROM review_tasks t WHERE "+wx, args...)
	args = append(args, size, (page-1)*size)
	rows, err := adminRows(ctx, s, `
		SELECT t.task_id, t.target_type, t.target_id, t.claimed_cat_id AS cat_id,
		       COALESCE(p.photo_id, tg.photo_id, t.target_id) AS photo_id,
		       COALESCE(c.name,'') AS cat_name, COALESCE(p.caption,'') AS caption,
		       t.status, t.votes_for, t.votes_against, t.votes_skip, t.quorum,
		       t.created_at, t.decided_at,
		       COALESCE(p.thumb_revision,'') AS thumb_revision,
		       COALESCE(p.group_photo,0) AS group_photo,
		       COALESCE(p.unknown_cats,0) AS unknown_cats,
		       (SELECT GROUP_CONCAT(tag.cat_id) FROM cat_photo_tags tag
		         WHERE tag.photo_id=COALESCE(p.photo_id, tg.photo_id) AND tag.status='approved') AS tag_cat_ids,
		       (SELECT GROUP_CONCAT(c2.name, char(31)) FROM cat_photo_tags tag
		          JOIN cats c2 ON c2.cat_id=tag.cat_id
		         WHERE tag.photo_id=COALESCE(p.photo_id, tg.photo_id) AND tag.status='approved') AS tag_cat_names
		FROM review_tasks t
		LEFT JOIN cat_photos p ON t.target_type='photo' AND p.photo_id=t.target_id
		LEFT JOIN cat_photo_tags tg ON t.target_type='tag' AND tg.tag_id=t.target_id
		LEFT JOIN cats c ON c.cat_id=t.claimed_cat_id
		WHERE `+wx+` ORDER BY t.created_at DESC, t.task_id DESC LIMIT ? OFFSET ?`, args...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	items := make([]map[string]any, 0, len(rows))
	for _, row := range rows {
		pid := fmt.Sprint(row["photo_id"])
		rev := fmt.Sprint(row["thumb_revision"])
		row["group_photo"] = anyToBool(row["group_photo"])
		row["unknown_cats"] = anyToBool(row["unknown_cats"])
		row["tag_cat_ids"] = splitCSVAny(row["tag_cat_ids"])
		row["tag_cat_names"] = splitListAny(row["tag_cat_names"], "\x1f")
		if rev != "" && rev != "<nil>" {
			row["thumb_url"] = "admin/media/thumb/" + pid + "?v=" + rev
		}
		items = append(items, row)
	}
	adminAPIJSON(w, 200, map[string]any{"total": total, "page": page, "page_size": size, "items": items})
}

func (s *Server) adminGetReviewHistory(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	page, size := adminPage(r)
	total, _ := adminScalar(ctx, s, "SELECT COUNT(*) FROM review_tasks WHERE status IN ('approved','rejected')")
	rows, err := adminRows(ctx, s, `
		SELECT t.task_id, t.target_type, t.target_id, t.status, t.decided_at, t.created_at,
		       COALESCE(p.photo_id, tg.photo_id, t.target_id) AS photo_id,
		       COALESCE(c.name,'') AS cat_name, COALESCE(p.caption,'') AS caption
		FROM review_tasks t
		LEFT JOIN cat_photos p ON t.target_type='photo' AND p.photo_id=t.target_id
		LEFT JOIN cat_photo_tags tg ON t.target_type='tag' AND tg.tag_id=t.target_id
		LEFT JOIN cats c ON c.cat_id=t.claimed_cat_id
		WHERE t.status IN ('approved','rejected')
		ORDER BY COALESCE(t.decided_at,'') DESC, t.task_id DESC LIMIT ? OFFSET ?`, size, (page-1)*size)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	items := make([]map[string]any, 0, len(rows))
	for _, row := range rows {
		status := adminStr(row, "status")
		action := "approved"
		if status == "rejected" {
			action = "rejected"
		}
		items = append(items, map[string]any{
			"task_id":    row["task_id"],
			"photo_id":   row["photo_id"],
			"cat_name":   row["cat_name"],
			"action":     action,
			"actor":      "系统",
			"decided_at": row["decided_at"],
			"caption":    row["caption"],
			"status":     status,
		})
	}
	adminAPIJSON(w, 200, map[string]any{"total": total, "page": page, "page_size": size, "items": items})
}

func splitCSVAny(v any) []string {
	if v == nil {
		return []string{}
	}
	return splitCSVValue(fmt.Sprint(v))
}

func splitListAny(v any, sep string) []string {
	if v == nil {
		return []string{}
	}
	raw := fmt.Sprint(v)
	if raw == "" || raw == "<nil>" {
		return []string{}
	}
	parts := strings.Split(raw, sep)
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

func splitCSVValue(v string) []string {
	if v == "" || v == "<nil>" {
		return []string{}
	}
	parts := strings.Split(v, ",")
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}
