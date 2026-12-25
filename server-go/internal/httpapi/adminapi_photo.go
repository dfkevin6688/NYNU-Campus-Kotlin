package httpapi

import (
	"fmt"
	"net/http"
)

func adminExcerpt(s string, max int) string {
	r := []rune(s)
	if len(r) <= max {
		return s
	}
	return string(r[:max])
}

func (s *Server) adminGetPhoto(w http.ResponseWriter, r *http.Request, id string) {
	if len(id) != 32 {
		adminAPIErr(w, 400, "invalid_photo_id", "invalid photo_id")
		return
	}
	ctx := r.Context()
	rows, err := adminRows(ctx, s, `
		SELECT p.photo_id, p.cat_id, COALESCE(c.name,'') AS cat_name, p.caption, p.status,
		       p.created_at, p.reviewed_at, p.thumb_revision, p.group_photo, p.unknown_cats,
		       p.original_sha256,
		       (SELECT GROUP_CONCAT(cat_id) FROM cat_photo_tags t WHERE t.photo_id=p.photo_id AND t.status='approved') AS tag_cat_ids,
		       (SELECT GROUP_CONCAT(c2.name, char(31)) FROM cat_photo_tags t JOIN cats c2 ON c2.cat_id=t.cat_id
		         WHERE t.photo_id=p.photo_id AND t.status='approved') AS tag_cat_names
		FROM cat_photos p LEFT JOIN cats c ON c.cat_id=p.cat_id WHERE p.photo_id=?`, id)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	if len(rows) == 0 {
		adminAPIErr(w, 404, "not_found", "photo not found")
		return
	}
	photo := rows[0]
	photo["thumb_url"] = "admin/media/thumb/" + id + "?v=" + fmt.Sprint(photo["thumb_revision"])
	photo["group_photo"] = anyToBool(photo["group_photo"])
	photo["unknown_cats"] = anyToBool(photo["unknown_cats"])
	photo["tag_cat_ids"] = splitCSVAny(photo["tag_cat_ids"])
	photo["tag_cat_names"] = splitListAny(photo["tag_cat_names"], "\x1f")
	sighting, _ := s.adminLoadSighting(ctx, id)
	if sighting != nil {
		photo["sighting"] = sighting
	} else {
		photo["sighting"] = nil
	}
	tags, _ := adminRows(ctx, s, `SELECT cat_id, status, x, y FROM cat_photo_tags WHERE photo_id=? ORDER BY cat_id`, id)
	adminAPIJSON(w, 200, map[string]any{"photo": photo, "tags": tags})
}
