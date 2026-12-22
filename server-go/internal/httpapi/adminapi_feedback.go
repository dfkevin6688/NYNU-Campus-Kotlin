package httpapi

import (
	"encoding/json"
	"net/http"
	"strings"
)

func adminSuggestionImages(raw string) []string {
	if raw == "" {
		return []string{}
	}
	if strings.HasPrefix(raw, "[") {
		var list []string
		if json.Unmarshal([]byte(raw), &list) == nil {
			return list
		}
	}
	return []string{raw}
}

func (s *Server) adminGetFeedbackList(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	page, size := adminPage(r)
	status := strings.TrimSpace(r.URL.Query().Get("status"))
	where := "1=1"
	args := []any{}
	if status != "" {
		where = "status=?"
		args = append(args, status)
	}
	total, _ := adminScalar(ctx, s, "SELECT COUNT(*) FROM suggestions WHERE "+where, args...)
	args = append(args, size, (page-1)*size)
	rows, err := adminRows(ctx, s, `
		SELECT id, received, category, message, device_hash, status, image
		FROM suggestions WHERE `+where+` ORDER BY received DESC, rowid DESC LIMIT ? OFFSET ?`, args...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	items := make([]map[string]any, 0, len(rows))
	for _, row := range rows {
		raw, _ := row["image"].(string)
		msg, _ := row["message"].(string)
		dev, _ := row["device_hash"].(string)
		images := adminSuggestionImages(raw)
		items = append(items, map[string]any{
			"id": row["id"], "created_at": row["received"], "category": row["category"],
			"message_excerpt": adminExcerpt(msg, 280), "images_count": len(images),
			"device_label": "device-" + adminHashPrefix(dev), "handled": row["status"] == "cancelled",
			"status": row["status"],
		})
	}
	adminAPIJSON(w, 200, map[string]any{"total": total, "page": page, "page_size": size, "items": items})
}

func adminHashPrefix(h string) string {
	if len(h) > 8 {
		return h[:8]
	}
	return h
}

func (s *Server) adminGetFeedback(w http.ResponseWriter, r *http.Request, id string) {
	rows, err := adminRows(r.Context(), s, `
		SELECT id, received, category, message, device_hash, status, image
		FROM suggestions WHERE id=?`, id)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	if len(rows) == 0 {
		adminAPIErr(w, 404, "not_found", "feedback not found")
		return
	}
	row := rows[0]
	raw, _ := row["image"].(string)
	dev, _ := row["device_hash"].(string)
	delete(row, "device_hash")
	delete(row, "image")
	row["device_label"] = "device-" + adminHashPrefix(dev)
	row["images"] = adminSuggestionImages(raw)
	row["handled"] = fmtAny(row["status"]) == "cancelled"
	adminAPIJSON(w, 200, map[string]any{"feedback": row})
}

func fmtAny(v any) string {
	if s, ok := v.(string); ok {
		return s
	}
	return ""
}
