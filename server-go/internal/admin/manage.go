package admin

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strings"
)

var catStatuses = []struct{ Value, Label string }{
	{"campus", "在校"}, {"adopted", "已领养"}, {"missing", "失踪"}, {"pending", "待确认"}, {"deceased", "已离世"},
}

func statusOptions(selected string) string {
	var b strings.Builder
	for _, s := range catStatuses {
		sel := ""
		if s.Value == selected {
			sel = " selected"
		}
		b.WriteString(`<option value="` + s.Value + `"` + sel + `>` + esc(s.Label) + `</option>`)
	}
	return b.String()
}

func statusLabel(v string) string {
	for _, s := range catStatuses {
		if s.Value == v {
			return s.Label
		}
	}
	return v
}

// ---------------------------------------------------------------------------
// /admin/cats — 猫咪档案管理
// ---------------------------------------------------------------------------

func (h *Handler) renderCats(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if len(q) > 64 {
		q = q[:64]
	}
	type catRow struct {
		id, name, status, note, aliases, createdAt string
		count                                      int64
	}
	var rows []catRow
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		query := `SELECT c.cat_id, c.name, c.status, COALESCE(n.text,''), COALESCE(c.aliases,''), c.created_at,
		                 (SELECT COUNT(*) FROM cat_gallery_members m WHERE m.cat_id=c.cat_id)
		          FROM cats c LEFT JOIN cat_notes n ON n.cat_id=c.cat_id`
		args := []any{}
		if q != "" {
			query += " WHERE c.cat_id LIKE ? OR c.name LIKE ?"
			like := "%" + q + "%"
			args = append(args, like, like)
		}
		query += " ORDER BY c.name LIMIT 200"
		res, err := tx.QueryContext(ctx, query, args...)
		if err != nil {
			return err
		}
		defer res.Close()
		for res.Next() {
			var c catRow
			if err := res.Scan(&c.id, &c.name, &c.status, &c.note, &c.aliases, &c.createdAt, &c.count); err != nil {
				return err
			}
			rows = append(rows, c)
		}
		return res.Err()
	})
	if err != nil {
		return err
	}
	root := "../admin"
	var b strings.Builder
	// create form
	b.WriteString(`<section class="card wide"><h2>新增猫咪档案</h2><p class="sub">网页后台直接建档；照片投稿仍需通过公审或管理员审核。</p>` +
		`<form method="post" action="` + root + `/cat" class="form-grid">` +
		`<input type="hidden" name="csrf" value="` + esc(h.csrf) + `"><input type="hidden" name="action" value="create">` +
		`<label>名称<input type="text" name="name" maxlength="60" required></label>` +
		`<label>状态<select name="status">` + statusOptions("campus") + `</select></label>` +
		`<label>别名（可选，≤200 字）<input type="text" name="aliases" maxlength="200"></label>` +
		`<label>介绍（可选，≤1200 字）<input type="text" name="note" maxlength="1200"></label>` +
		`<button type="submit">创建档案</button></form></section>`)
	// search
	b.WriteString(`<section class="card wide"><form method="get" action="cats" class="device-search"><label>搜索猫名或编号<input type="search" name="q" value="` +
		esc(q) + `" maxlength="64"></label><button type="submit">搜索</button><a class="button" href="cats">清除</a></form>`)
	if len(rows) == 0 {
		b.WriteString(`<p class="empty">没有匹配的猫咪档案</p>`)
	} else {
		b.WriteString(`<div class="table-scroll"><table><thead><tr><th>档案</th><th>状态与名称</th><th>别名</th><th>介绍</th><th>照片</th><th>操作</th></tr></thead><tbody>`)
		for _, c := range rows {
			formID := "cat-form-" + c.id
			b.WriteString(`<tr><td><strong>` + esc(c.name) + `</strong><br><small><code>` + esc(c.id) + `</code><br>建立于 ` + esc(shortTime(c.createdAt)) + `</small></td>`)
			b.WriteString(`<td><form id="` + esc(formID) + `" method="post" action="` + root + `/cat">` +
				`<input type="hidden" name="csrf" value="` + esc(h.csrf) + `"><input type="hidden" name="action" value="update">` +
				`<input type="hidden" name="cat_id" value="` + esc(c.id) + `">` +
				`<select name="status">` + statusOptions(c.status) + `</select> ` +
				`<input type="text" name="name" maxlength="60" value="` + esc(c.name) + `" required></label></form></td>`)
			b.WriteString(`<td><input form="` + esc(formID) + `" type="text" name="aliases" maxlength="200" value="` + esc(c.aliases) + `" style="width:100%;min-width:140px"></td>`)
			b.WriteString(`<td><textarea form="` + esc(formID) + `" name="note" rows="2" maxlength="1200" style="width:100%;min-width:220px">` + esc(c.note) + `</textarea></td>`)
			b.WriteString(`<td>` + fmt.Sprint(c.count) + ` 张<br><a href="photos?cat_id=` + url.QueryEscape(c.id) + `">查看投稿</a><br><a href="photos?cat_id=` + url.QueryEscape(c.id) + `#cat-sightings">查看目击记录</a></td>`)
			b.WriteString(`<td><button type="submit" form="` + esc(formID) + `">保存修改</button></td></tr>`)
		}
		b.WriteString(`</tbody></table></div>`)
	}
	b.WriteString(`</section>`)
	h.render(w, "/cats", "新增、改名、调整状态、别名与介绍；所有修改记入变更记录", b.String())
	return nil
}

// HandleCatPost processes POST /admin/cat (create/update) and returns the redirect location.
func (h *Handler) HandleCatPost(ctx context.Context, form map[string][]string) string {
	if !h.csrfOK(form) {
		return "../admin/cats"
	}
	action := first(form, "action")
	name := strings.TrimSpace(first(form, "name"))
	name = apputilTrunc(name, 60)
	status := first(form, "status")
	note := strings.TrimSpace(first(form, "note"))
	note = apputilTrunc(note, 1200)
	aliases := strings.TrimSpace(first(form, "aliases"))
	aliases = apputilTrunc(aliases, 200)
	switch action {
	case "create":
		if name == "" {
			return "../admin/cats"
		}
		if !validCatStatus(status) {
			status = "campus"
		}
		catID := "cat-web-" + randHex(8)
		stamp := apputilNow()
		_ = h.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			if _, err := tx.ExecContext(ctx, "INSERT INTO cats(cat_id,name,status,created_at,aliases) VALUES (?,?,?,?,?)",
				catID, name, status, stamp, aliases); err != nil {
				return err
			}
			if note != "" {
				if _, err := tx.ExecContext(ctx,
					"INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES (?,?,?,?)",
					catID, note, stamp, "web-admin"); err != nil {
					return err
				}
			}
			if err := logChange(ctx, tx, catID, "name", "", name, "web-admin", "web-admin"); err != nil {
				return err
			}
			if aliases != "" {
				return logChange(ctx, tx, catID, "aliases", "", aliases, "web-admin", "web-admin")
			}
			return nil
		})
		return "../admin/cats?q=" + url.QueryEscape(catID)
	case "update":
		catID := first(form, "cat_id")
		if catID == "" {
			return "../admin/cats"
		}
		_ = h.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			var oldName, oldStatus, oldAliases string
			if err := tx.QueryRowContext(ctx, "SELECT name,status,COALESCE(aliases,'') FROM cats WHERE cat_id=?", catID).Scan(&oldName, &oldStatus, &oldAliases); err != nil {
				return err
			}
			if name != "" && name != oldName {
				if _, err := tx.ExecContext(ctx, "UPDATE cats SET name=? WHERE cat_id=?", name, catID); err != nil {
					return err
				}
				if err := logChange(ctx, tx, catID, "name", oldName, name, "web-admin", "web-admin"); err != nil {
					return err
				}
			}
			if status != "" && validCatStatus(status) && status != oldStatus {
				if _, err := tx.ExecContext(ctx, "UPDATE cats SET status=? WHERE cat_id=?", status, catID); err != nil {
					return err
				}
				if err := logChange(ctx, tx, catID, "status", oldStatus, status, "web-admin", "web-admin"); err != nil {
					return err
				}
			}
			if aliases != oldAliases {
				if _, err := tx.ExecContext(ctx, "UPDATE cats SET aliases=? WHERE cat_id=?", aliases, catID); err != nil {
					return err
				}
				if err := logChange(ctx, tx, catID, "aliases", oldAliases, aliases, "web-admin", "web-admin"); err != nil {
					return err
				}
			}
			var oldNote sql.NullString
			err := tx.QueryRowContext(ctx, "SELECT text FROM cat_notes WHERE cat_id=?", catID).Scan(&oldNote)
			if err != nil && !errors.Is(err, sql.ErrNoRows) {
				return err
			}
			if note != oldNote.String {
				stamp := apputilNow()
				if _, err := tx.ExecContext(ctx,
					"INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES (?,?,?,?) "+
						"ON CONFLICT(cat_id) DO UPDATE SET text=excluded.text,updated_at=excluded.updated_at,updated_by=excluded.updated_by",
					catID, note, stamp, "web-admin"); err != nil {
					return err
				}
				if err := logChange(ctx, tx, catID, "note", oldNote.String, note, "web-admin", "web-admin"); err != nil {
					return err
				}
			}
			return nil
		})
		return "../admin/cats"
	}
	return "../admin/cats"
}

func validCatStatus(s string) bool {
	switch s {
	case "campus", "adopted", "missing", "pending", "deceased":
		return true
	}
	return false
}

func logChange(ctx context.Context, tx *sql.Tx, catID, field, oldV, newV, source, actor string) error {
	_, err := tx.ExecContext(ctx,
		"INSERT INTO cat_change_log(cat_id,field,old_value,new_value,source,actor,created_at) VALUES (?,?,?,?,?,?,?)",
		catID, field, oldV, newV, source, actor, apputilNow())
	return err
}
