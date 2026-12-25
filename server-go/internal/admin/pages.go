package admin

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"unicode/utf8"

	"nynu-campus/server-go/internal/apputil"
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

func (h *Handler) renderFeedback(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	category := r.URL.Query().Get("category")
	if _, ok := feedback.SuggestionCategories[category]; !ok {
		category = ""
	}
	var total int
	type row struct{ received, category, message, image, status string }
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
		q := "SELECT received,category,message,image,status " + base + " ORDER BY received DESC, rowid DESC LIMIT 500"
		res, err := tx.QueryContext(ctx, q, args...)
		if err != nil {
			return err
		}
		defer res.Close()
		for res.Next() {
			var it row
			if err := res.Scan(&it.received, &it.category, &it.message, &it.image, &it.status); err != nil {
				return err
			}
			rows = append(rows, it)
		}
		return res.Err()
	})
	if err != nil {
		return err
	}
	var list strings.Builder
	list.WriteString(`<ul class="feedback-list" aria-label="应用功能反馈">`)
	for _, it := range rows {
		label := feedback.SuggestionCategories[it.category]
		list.WriteString(`<li class="feedback-entry"><time>` + esc(shortTime(it.received)) + `</time><span class="feedback-kind">` + esc(label) + `</span>` + feedbackStatusBadge(it.status) + `<p class="feedback-message">` + esc(it.message) + `</p>`)
		for _, img := range feedback.SuggestionImages(it.image) {
			list.WriteString(`<img class="feedback-image" src="` + esc(img) + `" alt="反馈图片" loading="lazy">`)
		}
		list.WriteString(`</li>`)
	}
	list.WriteString(`</ul>`)
	if len(rows) == 0 {
		list.Reset()
		list.WriteString(`<p class="empty">暂无反馈</p>`)
	}
	chips := []chip{{Label: "全部", Href: "?", Active: category == ""}}
	for _, key := range []string{"feature", "improvement", "issue"} {
		chips = append(chips, chip{Label: feedback.SuggestionCategories[key], Href: "?category=" + key, Active: category == key})
	}
	body := `<section class="card wide suggestions">` + renderChips(chips) +
		`<p class="sub">共 ` + fmt.Sprint(total) + ` 条 · 最多显示最近 500 条 · 北京时间</p>` + list.String() + `</section>`
	h.render(w, "/feedback", "按分类查看用户提交的功能建议和问题", body)
	return nil
}

// ---------------------------------------------------------------------------
// /admin/courses
// ---------------------------------------------------------------------------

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

// ---------------------------------------------------------------------------
// /admin/devices
// ---------------------------------------------------------------------------

var (
	reDeviceQuery = regexp.MustCompile(`^[A-Za-z0-9]{1,6}$`)
	reDeviceCode  = regexp.MustCompile(`^[A-Z2-9]{3}-[A-Z2-9]{3}$`)
)

var deviceRoles = map[string]string{"admin": "管理员", "reviewer": "审核员", "user": "普通用户"}

// NormalizeDeviceSearch mirrors normalize_device_search: returns (token, valid).
// valid is false when the query is non-empty but malformed.
func NormalizeDeviceSearch(query string) (string, bool) {
	if strings.TrimSpace(query) == "" {
		return "", true
	}
	value := strings.ToUpper(strings.ReplaceAll(strings.ReplaceAll(strings.TrimSpace(query), "-", ""), " ", ""))
	if !reDeviceQuery.MatchString(value) {
		return "", false
	}
	return value, true
}

type deviceRow struct {
	code, role, status, firstSeen, lastSeen, pkg, channel string
}

func (h *Handler) renderDevices(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	q := r.URL.Query().Get("q")
	message := r.URL.Query().Get("message")
	if len(q) > 24 {
		q = q[:24]
	}
	q = strings.TrimSpace(q)
	token, valid := NormalizeDeviceSearch(q)
	var rows []deviceRow
	var admins, total int
	var caption, listing string
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM devices WHERE role='admin' AND status='active'").Scan(&admins); err != nil {
			return err
		}
		cols := "SELECT device_code,role,status,first_seen,last_seen,client_package,client_channel FROM devices"
		scan := func(rr *sql.Rows) ([]deviceRow, error) {
			var out []deviceRow
			for rr.Next() {
				var d deviceRow
				if err := rr.Scan(&d.code, &d.role, &d.status, &d.firstSeen, &d.lastSeen, &d.pkg, &d.channel); err != nil {
					return nil, err
				}
				out = append(out, d)
			}
			return out, rr.Err()
		}
		switch {
		case !valid:
			caption = "请输入 1 至 6 位字母或数字，可以带连字符。"
			listing = `<p class="empty">设备码格式不正确</p>`
		case token != "":
			where := " WHERE replace(device_code, '-', '') LIKE ?"
			param := "%" + token + "%"
			if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM devices"+where, param).Scan(&total); err != nil {
				return err
			}
			rr, err := tx.QueryContext(ctx, cols+where+" ORDER BY last_seen DESC,device_code LIMIT 500", param)
			if err != nil {
				return err
			}
			rows, err = scan(rr)
			rr.Close()
			if err != nil {
				return err
			}
			caption = fmt.Sprintf("找到 %d 台设备", total)
			if total > 500 {
				caption += " · 仅显示最近 500 台"
			}
			if len(rows) == 0 {
				listing = `<p class="empty">没有匹配的设备</p>`
			}
		default:
			rr, err := tx.QueryContext(ctx, cols+" ORDER BY last_seen DESC,device_code LIMIT 500")
			if err != nil {
				return err
			}
			rows, err = scan(rr)
			rr.Close()
			if err != nil {
				return err
			}
			caption = fmt.Sprintf("显示最近 %d 台设备 · 当前启用 %d 台管理员设备 · 最多显示 500 台", len(rows), admins)
		}
		return nil
	})
	if err != nil {
		return err
	}
	if listing == "" {
		if len(rows) == 0 {
			listing = `<p class="empty">暂无设备</p>`
		} else {
			var b strings.Builder
			b.WriteString(`<ul class="device-list">`)
			for _, d := range rows {
				roleLabel := deviceRoles[d.role]
				if roleLabel == "" {
					roleLabel = d.role
				}
				statusLabel := d.status
				if d.status == "active" {
					statusLabel = "正常"
				} else if d.status == "blocked" {
					statusLabel = "已封禁"
				}
				var clientParts []string
				if d.pkg != "" {
					clientParts = append(clientParts, d.pkg)
				}
				if d.channel != "" {
					clientParts = append(clientParts, d.channel)
				}
				clientLabel := strings.Join(clientParts, " · ")
				if clientLabel == "" {
					clientLabel = "未上报（旧客户端）"
				}
				b.WriteString(`<li class="device-row"><div class="device-ident"><strong class="device-code">` + esc(d.code) +
					`</strong><p class="device-meta">` + esc(roleLabel) + ` · ` + esc(statusLabel) + `</p></div>`)
				b.WriteString(`<p class="device-meta"><strong>客户端</strong> ` + esc(clientLabel) + `</p>`)
				b.WriteString(`<p class="device-meta"><strong>首次出现</strong> <time>` + esc(shortTime(d.firstSeen)) + `</time></p>`)
				b.WriteString(`<p class="device-meta"><strong>最近出现</strong> <time>` + esc(shortTime(d.lastSeen)) + `</time></p>`)
				b.WriteString(`<details class="device-actions"><summary>设备操作</summary><form method="post" action="../admin/device" data-confirm="确认执行该设备操作？">` +
					`<input type="hidden" name="csrf" value="` + esc(h.csrf) + `">` +
					`<input type="hidden" name="code" value="` + esc(d.code) + `">` +
					`<input type="hidden" name="q" value="` + esc(token) + `">` +
					`<label>选择操作<select name="action" required><option value="" selected disabled>请选择</option>` +
					`<option value="admin">设为管理员</option><option value="reviewer">设为审核员</option><option value="user">设为普通用户</option><option value="ban">封禁设备</option><option value="unban">解封设备</option></select></label>` +
					`<button type="submit">确认执行</button></form></details></li>`)
			}
			b.WriteString(`</ul>`)
			listing = b.String()
		}
	}
	notice := ""
	if message != "" {
		notice = `<p class="sub">` + esc(message) + `</p>`
	}
	searchForm := `<form class="device-search" method="get" action="devices" role="search" aria-label="搜索设备">` +
		`<label>搜索设备码<input type="search" name="q" value="` + esc(q) + `" placeholder="例如 ABC-234 或 ABC" maxlength="24" autocomplete="off" spellcheck="false"></label>` +
		`<button type="submit">搜索</button><a class="button" href="devices">清除</a></form>`
	body := `<section class="card wide devices-panel">` + searchForm + `<p class="sub">` + esc(caption) + `</p>` + notice + listing +
		`<p class="sub footnote">请先核对设备码，再选择权限或封禁操作。</p></section>`
	h.render(w, "/devices", "查看设备状态及权限", body)
	return nil
}

// ChangeDevice mirrors change_device. It returns a non-nil error for invalid input.
func (h *Handler) ChangeDevice(ctx context.Context, code, action string) error {
	if !reDeviceCode.MatchString(code) {
		return errors.New("device")
	}
	switch action {
	case "admin", "reviewer", "user", "ban", "unban":
	default:
		return errors.New("action")
	}
	return h.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var role, status string
		err := tx.QueryRowContext(ctx, "SELECT role,status FROM devices WHERE device_code=?", code).Scan(&role, &status)
		if errors.Is(err, sql.ErrNoRows) {
			return errors.New("device")
		}
		if err != nil {
			return err
		}
		var activeAdmins int
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM devices WHERE role='admin' AND status='active'").Scan(&activeAdmins); err != nil {
			return err
		}
		var q string
		switch action {
		case "admin":
			q = "UPDATE devices SET role='admin',status='active' WHERE device_code=?"
		case "reviewer":
			q = "UPDATE devices SET role='reviewer',status='active' WHERE device_code=?"
		case "user":
			if role == "admin" && activeAdmins <= 1 {
				return errors.New("last admin")
			}
			q = "UPDATE devices SET role='user',status='active' WHERE device_code=?"
		case "ban":
			if role == "admin" && activeAdmins <= 1 {
				return errors.New("last admin")
			}
			q = "UPDATE devices SET status='blocked' WHERE device_code=?"
		case "unban":
			q = "UPDATE devices SET status='active' WHERE device_code=?"
		}
		_, err = tx.ExecContext(ctx, q, code)
		return err
	})
}

// ---------------------------------------------------------------------------
// /admin/errors
// ---------------------------------------------------------------------------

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
// /admin/reviews
// ---------------------------------------------------------------------------

func (h *Handler) renderReviews(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	pendingOnly := r.URL.Query().Get("status") == "pending"
	where := " WHERE (t.target_type!='tag' OR t.status!='pending' OR EXISTS (SELECT 1 FROM cat_photo_tags rt WHERE rt.tag_id=t.target_id AND rt.status='pending'))"
	if pendingOnly {
		where += " AND t.status='pending'"
	}
	headers := []string{"类型 / 猫", "对象", "结果", "票数", "门槛", "决定时间", "创建时间"}
	var rows [][]string
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		res, err := tx.QueryContext(ctx,
			"SELECT t.task_id,t.target_type,t.target_id,t.claimed_cat_id,t.status,"+
				"t.votes_for,t.votes_against,t.votes_skip,t.quorum,t.created_at,t.decided_at,"+
				"COALESCE(c.name,'') FROM review_tasks t LEFT JOIN cats c ON c.cat_id=t.claimed_cat_id "+
				where+" ORDER BY t.created_at DESC LIMIT 300")
		if err != nil {
			return err
		}
		defer res.Close()
		names := map[string]string{"photo": "照片归属", "note": "介绍修改", "appeal": "信息纠错"}
		states := map[string]string{"pending": "待审", "approved": "通过", "rejected": "拒绝", "superseded": "已取代"}
		for res.Next() {
			var taskID, targetType, targetID, catID, state, created, catName string
			var decided sql.NullString
			var yes, no, skip, quorum int
			if err := res.Scan(&taskID, &targetType, &targetID, &catID, &state, &yes, &no, &skip, &quorum, &created, &decided, &catName); err != nil {
				return err
			}
			typeLabel := names[targetType]
			if typeLabel == "" {
				typeLabel = targetType
			}
			catLabel := catName
			if catLabel == "" {
				catLabel = catID
			}
			stateLabel := states[state]
			if stateLabel == "" {
				stateLabel = state
			}
			obj := targetID
			if len(obj) > 10 {
				obj = obj[:10]
			}
			rows = append(rows, []string{
				typeLabel + "\n" + catLabel, obj + "…", stateLabel,
				fmt.Sprintf("%d / %d / %d", yes, no, skip), fmt.Sprint(quorum),
				shortTime(decided.String), shortTime(created),
			})
		}
		return res.Err()
	})
	if err != nil {
		return err
	}
	// Render the type/cat cell with a line break.
	for i := range rows {
		parts := strings.SplitN(rows[i][0], "\n", 2)
		rows[i][0] = "<strong>" + esc(parts[0]) + "</strong><br><small>" + esc(parts[1]) + "</small>"
	}
	filters := `<nav class="chips" aria-label="按处理状态筛选">` +
		chipHref("?", "全部", !pendingOnly) + chipHref("?status=pending", "仅待公审", pendingOnly) + `</nav>`
	body := `<section class="card wide">` + filters +
		`<p class="sub">最多 300 条公审任务 · 票数顺序为 确认 / 否定 / 不确定 · 最多 5 票</p>` +
		tableRaw(headers, rows, "公审记录明细", "暂无公审记录") + `</section>`
	h.render(w, "/reviews", "查看照片归属、介绍修改和信息纠错的投票结果", body)
	return nil
}

func chipHref(href, label string, active bool) string {
	cls := "chip"
	if active {
		cls += " active"
	}
	return `<a class="` + cls + `" href="` + esc(href) + `">` + esc(label) + `</a>`
}

// ---------------------------------------------------------------------------
// /admin/appeals
// ---------------------------------------------------------------------------

func (h *Handler) renderAppeals(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	pendingOnly := r.URL.Query().Get("status") == "pending"
	where := ""
	if pendingOnly {
		where = " WHERE a.status='pending'"
	}
	headers := []string{"猫", "问题", "说明 / 建议", "状态", "提交时间", "处理时间", "操作"}
	reasons := map[string]string{"name": "名字有误", "photo": "照片不是这只猫", "status": "状态有误",
		"duplicate": "重复档案", "copyright": "侵权或不想展示", "other": "其他"}
	states := map[string]string{"pending": "待公审", "approved": "已通过", "rejected": "未通过", "cancelled": "已撤销"}
	var rows [][]string
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		res, err := tx.QueryContext(ctx,
			"SELECT a.appeal_id,a.target_type,a.target_id,a.reason_type,a.detail,"+
				"a.suggest_name,a.suggest_status,a.status,a.created_at,a.resolved_at,"+
				"COALESCE((SELECT c.name FROM cats c JOIN cat_photos p ON p.cat_id=c.cat_id WHERE p.photo_id=a.target_id),"+
				"(SELECT c.name FROM cats c JOIN cat_note_revisions r ON r.cat_id=c.cat_id WHERE r.revision_id=a.target_id),"+
				"(SELECT c.name FROM cats c WHERE c.cat_id=a.target_id),a.target_id) "+
				"FROM appeals a"+where+" ORDER BY a.created_at DESC LIMIT 500")
		if err != nil {
			return err
		}
		defer res.Close()
		for res.Next() {
			var appealID, targetType, targetID, reason, detail, suggestName, suggestStatus, state, created, name string
			var resolved sql.NullString
			if err := res.Scan(&appealID, &targetType, &targetID, &reason, &detail, &suggestName, &suggestStatus, &state, &created, &resolved, &name); err != nil {
				return err
			}
			reasonLabel := reasons[reason]
			if reasonLabel == "" {
				reasonLabel = reason
			}
			stateLabel := states[state]
			if stateLabel == "" {
				stateLabel = state
			}
			desc := detail
			if desc == "" {
				desc = "—"
			}
			if suggestName != "" {
				desc += "\n名字 → " + suggestName
			}
			if suggestStatus != "" {
				desc += "\n状态 → " + suggestStatus
			}
			action := "—"
			if state == "pending" {
				action = `<div class="actions">` +
					`<form method="post" action="../admin/appeals/reject" class="inline-form" data-confirm="确认驳回该纠错申请？驳回后保留记录与投票历史。"><input type="hidden" name="csrf" value="` + esc(h.csrf) +
					`"><input type="hidden" name="id" value="` + esc(appealID) + `"><button class="quiet" name="decision" value="reject">驳回纠错</button></form>` +
					`<form method="post" action="../admin/appeals/cancel" class="inline-form" data-confirm="确认撤销该纠错记录？"><input type="hidden" name="csrf" value="` + esc(h.csrf) +
					`"><input type="hidden" name="id" value="` + esc(appealID) + `"><button name="decision" value="cancel">撤销纠错</button></form></div>`
			}
			rows = append(rows, []string{
				"<strong>" + esc(name) + "</strong><br><small>" + esc(appealID) + "</small>",
				esc(reasonLabel), strings.ReplaceAll(esc(desc), "\n", "<br>"), esc(stateLabel),
				esc(shortTime(created)), esc(shortTime(resolved.String)), action,
			})
		}
		return res.Err()
	})
	if err != nil {
		return err
	}
	filters := `<nav class="chips" aria-label="按处理状态筛选">` +
		chipHref("?", "全部", !pendingOnly) + chipHref("?status=pending", "仅待公审", pendingOnly) + `</nav>`
	body := `<section class="card wide">` + filters +
		`<p class="sub">最多 500 条纠错 · 待公审的记录可以由管理员驳回或撤销 · 驳回保留投票历史，撤销关闭关联任务并保留记录</p>` +
		`<p class="actions"><a class="button" href="changes">查看变更记录</a></p>` +
		tableRaw(headers, rows, "纠错记录明细", "暂无纠错记录") + `</section>`
	h.render(w, "/appeals", "查看纠错公审状态和自动修改建议；待公审的纠错可在这里驳回或撤销", body)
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
