package admin

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"

	"nynu-campus/server-go/internal/feedback"
)

func feedbackStatusBadge(status string) string {
	label, class := "待处理", "pending"
	switch status {
	case "handled":
		label, class = "已处理", "approved"
	case "dismissed":
		label, class = "已忽略", "approved"
	case "cancelled":
		label, class = "已撤销", "pending"
	}
	return `<span class="badge ` + class + `">` + label + `</span>`
}

// ---------------------------------------------------------------------------
// /admin/feedback
// ---------------------------------------------------------------------------

const feedbackImageCountSQL = `CASE WHEN image IS NULL OR image='' THEN 0
	WHEN json_valid(image) AND json_type(image)='array' THEN json_array_length(image) ELSE 1 END`

const feedbackPageSize = 50

func (h *Handler) renderFeedback(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	if id := r.URL.Query().Get("id"); id != "" {
		return h.renderFeedbackDetail(ctx, w, r, id)
	}
	category := r.URL.Query().Get("category")
	if _, ok := feedback.SuggestionCategories[category]; !ok {
		category = ""
	}
	page := 1
	if raw := r.URL.Query().Get("page"); raw != "" {
		if parsed, err := strconv.Atoi(raw); err == nil && parsed > 0 {
			page = parsed
		}
	}
	var total int
	type row struct {
		id, received, category, message, status string
		images                                  int
	}
	var rows []row
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		base := "FROM suggestions WHERE status!='cancelled'"
		args := []any{}
		if category != "" {
			base += " AND category=?"
			args = append(args, category)
		}
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) "+base, args...).Scan(&total); err != nil {
			return err
		}
		q := "SELECT id,received,category,message,status," + feedbackImageCountSQL + " " + base +
			" ORDER BY received DESC, rowid DESC LIMIT ? OFFSET ?"
		res, err := tx.QueryContext(ctx, q, append(append([]any{}, args...), feedbackPageSize, (page-1)*feedbackPageSize)...)
		if err != nil {
			return err
		}
		defer res.Close()
		for res.Next() {
			var it row
			if err := res.Scan(&it.id, &it.received, &it.category, &it.message, &it.status, &it.images); err != nil {
				return err
			}
			rows = append(rows, it)
		}
		return res.Err()
	})
	if err != nil {
		return err
	}
	totalPages := (total + feedbackPageSize - 1) / feedbackPageSize
	if totalPages < 1 {
		totalPages = 1
	}
	if page > totalPages {
		page = totalPages
	}
	list := &strings.Builder{}
	list.WriteString(`<ul class="feedback-list" aria-label="应用功能反馈">`)
	for _, it := range rows {
		label := feedback.SuggestionCategories[it.category]
		list.WriteString(`<li class="feedback-entry"><time>` + esc(shortTime(it.received)) + `</time><span class="feedback-kind">` + esc(label) + `</span>` + feedbackStatusBadge(it.status) + `<p class="feedback-message">` + esc(it.message) + `</p>`)
		if it.images > 0 {
			list.WriteString(`<a class="feedback-images-link" href="?id=` + url.QueryEscape(it.id) + `">附图 ` + fmt.Sprint(it.images) + ` 张 · 查看详情</a>`)
		}
		list.WriteString(`</li>`)
	}
	list.WriteString(`</ul>`)
	if len(rows) == 0 {
		list.Reset()
		list.WriteString(`<p class="empty">暂无反馈</p>`)
	}
	pageLink := func(p int) string {
		q := url.Values{}
		if category != "" {
			q.Set("category", category)
		}
		if p > 1 {
			q.Set("page", strconv.Itoa(p))
		}
		if encoded := q.Encode(); encoded != "" {
			return "?" + encoded
		}
		return "?"
	}
	pager := &strings.Builder{}
	if totalPages > 1 {
		pager.WriteString(`<nav class="pager" aria-label="反馈分页">`)
		if page > 1 {
			pager.WriteString(`<a class="button" href="` + esc(pageLink(page-1)) + `">上一页</a>`)
		}
		pager.WriteString(`<span class="sub">第 ` + fmt.Sprint(page) + ` / ` + fmt.Sprint(totalPages) + ` 页</span>`)
		if page < totalPages {
			pager.WriteString(`<a class="button" href="` + esc(pageLink(page+1)) + `">下一页</a>`)
		}
		pager.WriteString(`</nav>`)
	}
	chips := []chip{{Label: "全部", Href: "?", Active: category == ""}}
	for _, key := range []string{"feature", "improvement", "issue"} {
		chips = append(chips, chip{Label: feedback.SuggestionCategories[key], Href: "?category=" + key, Active: category == key})
	}
	body := `<section class="card wide suggestions">` + renderChips(chips) +
		`<p class="sub">共 ` + fmt.Sprint(total) + ` 条 · 每页 ` + fmt.Sprint(feedbackPageSize) + ` 条 · 列表仅显示摘要，附图在详情中按需加载 · 北京时间</p>` +
		list.String() + pager.String() + `</section>`
	h.render(w, "/feedback", "按分类查看用户提交的功能建议和问题", body)
	return nil
}

func (h *Handler) renderFeedbackDetail(ctx context.Context, w http.ResponseWriter, r *http.Request, id string) error {
	var received, category, message, status, image string
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx,
			"SELECT received,category,message,status,image FROM suggestions WHERE id=?", id).
			Scan(&received, &category, &message, &status, &image)
	})
	if errors.Is(err, sql.ErrNoRows) {
		http.NotFound(w, r)
		return nil
	}
	if err != nil {
		return err
	}
	images := feedback.SuggestionImages(image)
	body := &strings.Builder{}
	body.WriteString(`<section class="card wide suggestions"><p><a class="button" href="?">返回反馈列表</a></p>`)
	body.WriteString(`<h2>` + esc(feedback.SuggestionCategories[category]) + ` ` + feedbackStatusBadge(status) + `</h2>`)
	body.WriteString(`<p class="sub">` + esc(shortTime(received)) + ` · 附图 ` + fmt.Sprint(len(images)) + ` 张（仅本详情页加载）</p>`)
	body.WriteString(`<p class="feedback-message">` + esc(message) + `</p>`)
	for _, img := range images {
		body.WriteString(`<img class="feedback-image" src="` + esc(img) + `" alt="反馈图片" loading="lazy">`)
	}
	body.WriteString(`</section>`)
	h.render(w, "/feedback", "单条反馈详情", body.String())
	return nil
}
