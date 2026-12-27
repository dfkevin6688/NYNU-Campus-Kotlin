package admin

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"strings"

	"nynu-campus/server-go/internal/coursereview"
)

type courseRow struct {
	id           int64
	term, course string
	method, name string
}

func courseItem(c courseRow, pending bool) string {
	label := strings.TrimSpace(c.name)
	if label == "" {
		label = c.course
	}
	extra := ""
	if label != c.course {
		extra = " · 代码 " + esc(c.course)
	}
	if pending {
		return `<div class="course-item pending"><div class="course-meta"><span class="badge pending">待审核</span><strong>` +
			esc(label) + `</strong><small>` + esc(c.term) + ` · ` + esc(c.method) + extra + `</small></div>` +
			`<form method="post" action="../admin/review" class="actions"><input type="hidden" name="csrf" value="` + esc("") + `"><input type="hidden" name="id" value="` + fmt.Sprint(c.id) + `"><input type="hidden" name="next" value="courses"><button name="decision" value="approve">通过</button><button class="quiet" name="decision" value="reject">驳回</button></form></div>`
	}
	return `<div class="course-item"><div class="course-meta"><span class="badge approved">已通过</span><strong>` +
		esc(label) + `</strong><small>` + esc(c.term) + ` · ` + esc(c.method) + extra + `</small></div></div>`
}

func (h *Handler) fetchCourses(ctx context.Context, tx *sql.Tx) (pending []courseRow, rules []courseRow, err error) {
	rows, err := tx.QueryContext(ctx, "SELECT id,term,course,method,name FROM feedback ORDER BY id DESC LIMIT 500")
	if err != nil {
		return nil, nil, err
	}
	for rows.Next() {
		var c courseRow
		if err := rows.Scan(&c.id, &c.term, &c.course, &c.method, &c.name); err != nil {
			rows.Close()
			return nil, nil, err
		}
		pending = append(pending, c)
	}
	rows.Close()
	r2, err := tx.QueryContext(ctx, "SELECT term,course,method,name FROM rules ORDER BY term DESC,course LIMIT 500")
	if err != nil {
		return nil, nil, err
	}
	defer r2.Close()
	for r2.Next() {
		var c courseRow
		if err := r2.Scan(&c.term, &c.course, &c.method, &c.name); err != nil {
			return nil, nil, err
		}
		rules = append(rules, c)
	}
	return pending, rules, r2.Err()
}

func courseListHTML(pending, rules []courseRow, csrf string) string {
	var b strings.Builder
	if len(pending) == 0 && len(rules) == 0 {
		return `<p class="empty">暂无课程反馈或规则</p>`
	}
	b.WriteString(`<div class="course-list">`)
	for _, c := range pending {
		item := courseItem(c, true)
		item = strings.Replace(item, `name="csrf" value=""`, `name="csrf" value="`+esc(csrf)+`"`, 1)
		b.WriteString(item)
	}
	for _, c := range rules {
		b.WriteString(courseItem(c, false))
	}
	b.WriteString(`</div>`)
	return b.String()
}

func (h *Handler) renderCourses(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	var pending, rules []courseRow
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var e error
		pending, rules, e = h.fetchCourses(ctx, tx)
		return e
	})
	if err != nil {
		return err
	}
	body := `<section class="card wide"><p class="sub">待审核 ` + fmt.Sprint(len(pending)) + ` 条 · 已通过 ` + fmt.Sprint(len(rules)) +
		` 条 · 合并为单列，按待审核优先显示</p>` + courseListHTML(pending, rules, h.csrf) + `</section>`
	h.render(w, "/courses", "审核待处理反馈，并查看已通过的课程考核方式", body)
	return nil
}

// HandleReview processes POST /admin/review (approve/reject course feedback).
func (h *Handler) HandleReview(ctx context.Context, form map[string][]string) (string, error) {
	if !h.csrfOK(form) {
		return "", errors.New("csrf")
	}
	idRaw := first(form, "id")
	id, err := strconv.ParseInt(idRaw, 10, 64)
	if err != nil {
		return "", errors.New("id")
	}
	decision := first(form, "decision")
	if decision != "approve" && decision != "reject" {
		return "", errors.New("decision")
	}
	if _, err = coursereview.Review(ctx, h.db, id, decision); err != nil {
		return "", err
	}
	if first(form, "next") == "courses" {
		return "courses", nil
	}
	return "../admin", nil
}
