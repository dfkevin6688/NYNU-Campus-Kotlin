package httpapi

import (
	"fmt"
	"net/http"
	"strconv"
	"strings"
)

func (s *Server) adminGetCats(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	page, size := adminPage(r)
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	status := strings.TrimSpace(r.URL.Query().Get("status"))
	where := []string{"1=1"}
	args := []any{}
	if status != "" {
		where = append(where, "c.status=?")
		args = append(args, status)
	}
	if q != "" {
		where = append(where, "(c.cat_id LIKE ? OR c.name LIKE ? OR c.aliases LIKE ?)")
		like := "%" + q + "%"
		args = append(args, like, like, like)
	}
	wx := strings.Join(where, " AND ")
	total, _ := adminScalar(ctx, s, "SELECT COUNT(*) FROM cats c WHERE "+wx, args...)
	args = append(args, size, (page-1)*size)
	rows, err := adminRows(ctx, s, `
		SELECT c.cat_id, c.name, c.status, c.aliases, COALESCE(n.text,'') AS note,
		       c.created_at,
		       (SELECT COUNT(*) FROM cat_gallery_members m WHERE m.cat_id=c.cat_id) AS photo_count,
		       COALESCE(c.cover_path,'') AS cover_path, c.cover_revision
		FROM cats c LEFT JOIN cat_notes n ON n.cat_id=c.cat_id
		WHERE `+wx+` ORDER BY c.name LIMIT ? OFFSET ?`, args...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	items := make([]map[string]any, 0, len(rows))
	for _, row := range rows {
		id, _ := row["cat_id"].(string)
		cover := ""
		if cp, _ := row["cover_path"].(string); cp != "" {
			rev, _ := row["cover_revision"].(string)
			cover = s.media.AssetURL("covers", id, rev)
		}
		items = append(items, map[string]any{
			"cat_id": id, "name": row["name"], "status": row["status"],
			"status_label": adminCatStatusLabel(fmt.Sprint(row["status"])),
			"aliases":      row["aliases"], "note": row["note"], "created_at": row["created_at"],
			"photo_count": row["photo_count"], "cover_url": cover,
		})
	}
	adminAPIJSON(w, 200, map[string]any{"total": total, "page": page, "page_size": size, "items": items})
}

func adminCatStatusLabel(s string) string {
	switch s {
	case "campus":
		return "在校"
	case "adopted":
		return "已领养"
	case "missing":
		return "失踪"
	case "pending":
		return "待确认"
	case "deceased":
		return "已离世"
	}
	return s
}

func adminValidCatID(id string) bool {
	if id == "" || len(id) > 64 {
		return false
	}
	for _, c := range id {
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '-') {
			return false
		}
	}
	return true
}

func (s *Server) adminGetCat(w http.ResponseWriter, r *http.Request, id string) {
	if !adminValidCatID(id) {
		adminAPIErr(w, 400, "invalid_cat_id", "invalid cat_id")
		return
	}
	ctx := r.Context()
	cats, err := adminRows(ctx, s, `
		SELECT c.cat_id, c.name, c.status, c.aliases, COALESCE(n.text,'') AS note,
		       c.created_at, c.cover_revision, COALESCE(c.cover_path,'') AS cover_path
		FROM cats c LEFT JOIN cat_notes n ON n.cat_id=c.cat_id WHERE c.cat_id=?`, id)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	if len(cats) == 0 {
		adminAPIErr(w, 404, "not_found", "cat not found")
		return
	}
	cat := cats[0]
	cover := ""
	if cp, _ := cat["cover_path"].(string); cp != "" {
		cover = s.media.AssetURL("covers", id, fmt.Sprint(cat["cover_revision"]))
	}
	delete(cat, "cover_path")
	cat["status_label"] = adminCatStatusLabel(fmt.Sprint(cat["status"]))
	cat["cover_url"] = cover
	photos, _ := adminRows(ctx, s, `
		SELECT p.photo_id, p.cat_id, COALESCE(c.name,'') AS cat_name, p.caption, p.status, p.created_at, p.reviewed_at,
		       p.group_photo, p.unknown_cats, p.thumb_revision,
		       (SELECT GROUP_CONCAT(cat_id) FROM cat_photo_tags t WHERE t.photo_id=p.photo_id AND t.status='approved') AS tag_cat_ids,
		       (SELECT GROUP_CONCAT(c2.name, char(31)) FROM cat_photo_tags t JOIN cats c2 ON c2.cat_id=t.cat_id
		         WHERE t.photo_id=p.photo_id AND t.status='approved') AS tag_cat_names
		FROM cat_photos p LEFT JOIN cats c ON c.cat_id=p.cat_id WHERE (p.group_photo=0 AND p.cat_id=?) OR p.photo_id IN
		  (SELECT photo_id FROM cat_photo_tags WHERE cat_id=? AND status<>'removed')
		ORDER BY p.created_at DESC LIMIT 500`, id, id)
	outPhotos := make([]map[string]any, 0, len(photos))
	for _, p := range photos {
		pid := fmt.Sprint(p["photo_id"])
		rev := fmt.Sprint(p["thumb_revision"])
		p["thumb_url"] = "admin/media/thumb/" + pid + "?v=" + rev
		p["tag_cat_ids"] = splitCSVAny(p["tag_cat_ids"])
		p["tag_cat_names"] = splitListAny(p["tag_cat_names"], "\x1f")
		p["group_photo"] = anyToBool(p["group_photo"])
		p["unknown_cats"] = anyToBool(p["unknown_cats"])
		outPhotos = append(outPhotos, p)
	}
	changes, _ := adminRows(ctx, s, `
		SELECT id, cat_id, field, old_value, new_value, source, actor, created_at
		FROM cat_change_log WHERE cat_id=? ORDER BY id DESC LIMIT 100`, id)
	adminAPIJSON(w, 200, map[string]any{"cat": cat, "photos": outPhotos, "changes": changes})
}

func splitCSV(v string) []string {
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

func anyToBool(v any) bool {
	switch t := v.(type) {
	case int64:
		return t != 0
	case bool:
		return t
	case float64:
		return t != 0
	}
	return false
}

func (s *Server) adminGetPhotos(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	if vals, poll := r.URL.Query()["review_since"]; poll {
		raw := ""
		if len(vals) > 0 {
			raw = strings.TrimSpace(vals[0])
		}
		since, err := strconv.ParseInt(raw, 10, 64)
		if err != nil || since < 0 {
			adminAPIErr(w, 400, "invalid_review_cursor", "invalid review_since cursor")
			return
		}
		maxID, err := adminScalar(ctx, s, "SELECT COALESCE(MAX(rowid),0) FROM cat_photos")
		if err != nil {
			adminAPIErr(w, 500, "internal_error", "query failed")
			return
		}
		newPending, err := adminScalar(ctx, s, "SELECT COUNT(*) FROM cat_photos WHERE status='pending' AND rowid>?", since)
		if err != nil {
			adminAPIErr(w, 500, "internal_error", "query failed")
			return
		}
		adminAPIJSON(w, 200, map[string]any{
			"review_cursor": strconv.FormatInt(maxID, 10),
			"new_pending":   newPending,
		})
		return
	}
	page, size := adminPage(r)
	status := strings.TrimSpace(r.URL.Query().Get("status"))
	catID := strings.TrimSpace(r.URL.Query().Get("cat_id"))
	where := []string{"1=1"}
	args := []any{}
	if status != "" {
		where = append(where, "p.status=?")
		args = append(args, status)
	}
	if catID != "" {
		where = append(where, "((p.group_photo=0 AND p.cat_id=?) OR p.photo_id IN (SELECT photo_id FROM cat_photo_tags WHERE cat_id=? AND status<>'removed'))")
		args = append(args, catID, catID)
	}
	wx := strings.Join(where, " AND ")
	total, _ := adminScalar(ctx, s, "SELECT COUNT(*) FROM cat_photos p WHERE "+wx, args...)
	args = append(args, size, (page-1)*size)
	rows, err := adminRows(ctx, s, `
		SELECT p.photo_id, p.cat_id, COALESCE(c.name,'') AS cat_name, p.caption, p.status,
		       p.created_at, p.reviewed_at, p.thumb_revision, p.group_photo, p.unknown_cats,
		       SUBSTR(p.original_sha256,1,16) AS original_sha256,
		       (SELECT GROUP_CONCAT(cat_id) FROM cat_photo_tags t WHERE t.photo_id=p.photo_id AND t.status='approved') AS tag_cat_ids,
		       (SELECT GROUP_CONCAT(c2.name, char(31)) FROM cat_photo_tags t JOIN cats c2 ON c2.cat_id=t.cat_id
		         WHERE t.photo_id=p.photo_id AND t.status='approved') AS tag_cat_names
		FROM cat_photos p LEFT JOIN cats c ON c.cat_id=p.cat_id
		WHERE `+wx+` ORDER BY p.created_at DESC, p.photo_id DESC LIMIT ? OFFSET ?`, args...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	items := make([]map[string]any, 0, len(rows))
	for _, row := range rows {
		pid := fmt.Sprint(row["photo_id"])
		row["thumb_url"] = "admin/media/thumb/" + pid + "?v=" + fmt.Sprint(row["thumb_revision"])
		row["group_photo"] = anyToBool(row["group_photo"])
		row["unknown_cats"] = anyToBool(row["unknown_cats"])
		row["tag_cat_ids"] = splitCSVAny(row["tag_cat_ids"])
		row["tag_cat_names"] = splitListAny(row["tag_cat_names"], "\x1f")
		items = append(items, row)
	}
	maxID, _ := adminScalar(ctx, s, "SELECT COALESCE(MAX(rowid),0) FROM cat_photos")
	adminAPIJSON(w, 200, map[string]any{
		"total": total, "page": page, "page_size": size, "items": items,
		"review_cursor": strconv.FormatInt(maxID, 10),
	})
}
