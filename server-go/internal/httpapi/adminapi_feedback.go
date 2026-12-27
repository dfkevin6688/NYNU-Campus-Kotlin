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

// adminSuggestionHandled reports whether a suggestion is resolved. "handled"
// and "dismissed" are the explicit statuses written by adminResolveFeedback;
// cancelled + non-empty message is the legacy convention from before 0005.
func adminSuggestionHandled(status, message string) bool {
	switch status {
	case "handled", "dismissed":
		return true
	case "cancelled":
		return message != ""
	}
	return false
}

// adminSuggestionClientLabel builds the readable device label shown in the
// admin console. Rows submitted before 0005 carry no client metadata.
func adminSuggestionClientLabel(model, version, osVersion string) string {
	parts := make([]string, 0, 3)
	for _, part := range []string{model, version, osVersion} {
		if p := strings.TrimSpace(part); p != "" {
			parts = append(parts, p)
		}
	}
	if len(parts) == 0 {
		return "旧版本未上报"
	}
	return strings.Join(parts, " · ")
}

func adminSuggestionClientFields(row map[string]any) map[string]any {
	model, _ := row["client_model"].(string)
	version, _ := row["client_version"].(string)
	osVersion, _ := row["os_version"].(string)
	label := adminSuggestionClientLabel(model, version, osVersion)
	return map[string]any{
		"client_model":   model,
		"client_version": version,
		"os_version":     osVersion,
		"device_label":   label,
	}
}

func (s *Server) adminGetFeedbackList(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	page, size := adminPage(r)
	status := strings.TrimSpace(r.URL.Query().Get("status"))
	where := "1=1"
	args := []any{}
	switch status {
	case "":
	case "handled":
		where = "status IN ('handled','dismissed')"
	default:
		where = "status=?"
		args = append(args, status)
	}
	total, rows, err := adminCountAndRows(ctx, s,
		"SELECT COUNT(*) FROM suggestions WHERE "+where, args,
		`SELECT id, received, category, message, device_hash, status, `+adminImageCountSQL+` AS images_count,
		       client_model, client_version, os_version
		FROM suggestions WHERE `+where+` ORDER BY received DESC, rowid DESC LIMIT ? OFFSET ?`,
		append(append([]any{}, args...), size, (page-1)*size)...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	items := make([]map[string]any, 0, len(rows))
	for _, row := range rows {
		msg, _ := row["message"].(string)
		dev, _ := row["device_hash"].(string)
		st, _ := row["status"].(string)
		imagesCount, _ := row["images_count"].(int64)
		item := map[string]any{
			"id": row["id"], "created_at": row["received"], "category": row["category"],
			"message_excerpt": adminExcerpt(msg, 280), "images_count": int(imagesCount),
			"handled":     adminSuggestionHandled(st, msg),
			"status":      st,
			"device_code": "device-" + adminHashPrefix(dev),
		}
		for k, v := range adminSuggestionClientFields(row) {
			item[k] = v
		}
		items = append(items, item)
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
		SELECT id, received, category, message, device_hash, status, image,
		       client_model, client_version, os_version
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
	msg, _ := row["message"].(string)
	st, _ := row["status"].(string)
	delete(row, "device_hash")
	delete(row, "image")
	row["device_code"] = "device-" + adminHashPrefix(dev)
	for k, v := range adminSuggestionClientFields(row) {
		row[k] = v
	}
	row["images"] = adminSuggestionImages(raw)
	row["handled"] = adminSuggestionHandled(st, msg)
	adminAPIJSON(w, 200, map[string]any{"feedback": row})
}

func fmtAny(v any) string {
	if s, ok := v.(string); ok {
		return s
	}
	return ""
}
