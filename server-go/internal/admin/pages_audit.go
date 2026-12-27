package admin

import (
	"context"
	"database/sql"
	"fmt"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"unicode/utf8"

	"nynu-campus/server-go/internal/apputil"
)

var reErrorKind = regexp.MustCompile(`^[0-9A-Za-z_\-]{1,24}$`)

func (h *Handler) renderErrors(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	kind := r.URL.Query().Get("kind")
	if !reErrorKind.MatchString(kind) {
		kind = ""
	}
	var total int
	type erow struct {
		received, version, kind, phase, code, message, detail string
		versionCode                                           int64
	}
	var rows []erow
	var kinds []string
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		where, args := "", []any{}
		if kind != "" {
			where, args = " WHERE kind=?", []any{kind}
		}
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM error_reports"+where, args...).Scan(&total); err != nil {
			return err
		}
		res, err := tx.QueryContext(ctx,
			"SELECT received,version,version_code,kind,phase,code,message,detail FROM error_reports"+where+
				" ORDER BY received DESC, id DESC LIMIT 300", args...)
		if err != nil {
			return err
		}
		for res.Next() {
			var e erow
			if err := res.Scan(&e.received, &e.version, &e.versionCode, &e.kind, &e.phase, &e.code, &e.message, &e.detail); err != nil {
				res.Close()
				return err
			}
			rows = append(rows, e)
		}
		res.Close()
		kres, err := tx.QueryContext(ctx, "SELECT kind FROM error_reports GROUP BY kind ORDER BY COUNT(*) DESC LIMIT 12")
		if err != nil {
			return err
		}
		defer kres.Close()
		for kres.Next() {
			var k string
			if err := kres.Scan(&k); err != nil {
				return err
			}
			kinds = append(kinds, k)
		}
		return kres.Err()
	})
	if err != nil {
		return err
	}
	chips := []chip{{Label: "全部", Href: "?", Active: kind == ""}}
	for _, k := range kinds {
		chips = append(chips, chip{Label: k, Href: "?kind=" + url.QueryEscape(k), Active: k == kind})
	}
	var items strings.Builder
	for _, e := range rows {
		items.WriteString(`<li class="feedback-entry"><time>` + esc(shortTime(e.received)) + `</time><span class="feedback-kind">` +
			esc(e.kind) + ` · ` + esc(e.phase) + ` · ` + esc(e.code) + `</span><p class="feedback-message">` + esc(e.message) +
			"\n" + `<small>` + esc(e.version) + ` (` + fmt.Sprint(e.versionCode) + `) · ` + esc(apputil.TruncRunes(e.detail, 280)) + `</small></p></li>`)
	}
	if len(rows) == 0 {
		items.WriteString(`<li class="feedback-entry">暂无记录</li>`)
	}
	body := `<section class="card wide suggestions">` + renderChips(chips) +
		`<p class="sub">共 ` + fmt.Sprint(total) + ` 条 · 最多显示最近 300 条 · 北京时间</p>` +
		`<ul class="feedback-list">` + items.String() + `</ul></section>`
	h.render(w, "/errors", "用户同意后上报的同步失败信息", body)
	return nil
}

// ---------------------------------------------------------------------------
// /admin/changes
// ---------------------------------------------------------------------------

func (h *Handler) renderChanges(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	headers := []string{"猫", "变更", "原值", "新值", "来源", "操作者", "时间"}
	labels := map[string]string{"name": "猫名", "status": "状态", "photo_removed": "移除照片", "cover": "封面", "note": "介绍"}
	actors := map[string]string{"admin": "管理员", "public-review": "公审", "web-admin": "网页管理员"}
	var rows [][]string
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		res, err := tx.QueryContext(ctx,
			"SELECT l.id,COALESCE(c.name,l.cat_id),l.field,l.old_value,l.new_value,l.source,l.actor,l.created_at "+
				"FROM cat_change_log l LEFT JOIN cats c ON c.cat_id=l.cat_id ORDER BY l.id DESC LIMIT 500")
		if err != nil {
			return err
		}
		defer res.Close()
		for res.Next() {
			var id int64
			var name, field, oldV, newV, source, actor, created string
			if err := res.Scan(&id, &name, &field, &oldV, &newV, &source, &actor, &created); err != nil {
				return err
			}
			fieldLabel := labels[field]
			if fieldLabel == "" {
				fieldLabel = field
			}
			actorLabel := actors[actor]
			if actorLabel == "" {
				actorLabel = actor
			}
			trunc := func(s string) string {
				if utf8.RuneCountInString(s) > 80 {
					s = apputil.TruncRunes(s, 80)
				}
				if s == "" {
					s = "—"
				}
				return s
			}
			rows = append(rows, []string{
				"<strong>" + esc(name) + "</strong>", esc(fieldLabel),
				"<code>" + esc(trunc(oldV)) + "</code>", "<code>" + esc(trunc(newV)) + "</code>",
				esc(orDash(source)), esc(orDash(actorLabel)), esc(shortTime(created)),
			})
		}
		return res.Err()
	})
	if err != nil {
		return err
	}
	body := `<section class="card wide"><p class="sub">纠错公审和管理员修改记录 · 最近 500 条</p>` +
		tableRaw(headers, rows, "变更记录明细", "暂无变更记录") + `</section>`
	h.render(w, "/changes", "查看纠错公审和管理员修改留下的改名、改状态、改介绍、移除照片和换封面记录", body)
	return nil
}

func orDash(s string) string {
	if s == "" {
		return "—"
	}
	return s
}
