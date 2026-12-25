package httpapi

import (
	"net/http"
	"strings"
)

const catProfileSelect = `SELECT c.cat_id, c.name, c.aliases, c.status, COALESCE(n.text,'') AS note
 FROM cats c LEFT JOIN cat_notes n ON n.cat_id=c.cat_id`

func (s *Server) adminCatProfiles(w http.ResponseWriter, r *http.Request, path string) {
	if r.Method == http.MethodGet && path == "cats" {
		page, size := adminPage(r)
		if page > 1000000 {
			adminAPIErr(w, 400, "invalid_page", "页码超出范围")
			return
		}
		rows, err := adminRows(r.Context(), s, catProfileSelect+" ORDER BY c.name, c.cat_id LIMIT ? OFFSET ?", size+1, (page-1)*size)
		if err != nil {
			adminAPIErr(w, 500, "internal_error", "读取猫咪资料失败")
			return
		}
		more := len(rows) > size
		if more {
			rows = rows[:size]
		}
		adminAPIJSON(w, 200, map[string]any{"items": rows, "has_more": more})
		return
	}
	id := strings.TrimPrefix(path, "cats/")
	if id != path && adminValidCatID(id) {
		switch r.Method {
		case http.MethodGet:
			rows, err := adminRows(r.Context(), s, catProfileSelect+" WHERE c.cat_id=?", id)
			if err != nil {
				adminAPIErr(w, 500, "internal_error", "读取猫咪资料失败")
				return
			}
			if len(rows) == 0 {
				adminAPIErr(w, 404, "not_found", "猫咪不存在")
				return
			}
			adminAPIJSON(w, 200, rows[0])
			return
		case http.MethodPatch:
			s.adminUpdateCat(w, r, id)
			return
		}
	}
	adminAPIErr(w, 403, "permission_denied", "当前账号仅可查看与编辑已有猫咪资料")
}

func allowedCatProfileFields(args map[string]any) bool {
	if len(args) == 0 {
		return false
	}
	for name, value := range args {
		text, ok := value.(string)
		if !ok {
			return false
		}
		switch name {
		case "name", "status":
		case "aliases":
			if len([]rune(text)) > 500 {
				return false
			}
		case "note":
			if len([]rune(text)) > 4000 {
				return false
			}
		default:
			return false
		}
	}
	return true
}
