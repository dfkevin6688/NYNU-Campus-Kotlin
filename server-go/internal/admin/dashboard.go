package admin

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"math"
	"net/http"
	"sort"
	"strings"
	"time"

	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/feedback"
	"nynu-campus/server-go/internal/statistics"
)

var moduleLabels = map[string]string{
	"home": "今天", "grid": "课表", "tasks": "待办", "profile": "我的", "grades": "成绩", "exams": "考试",
	"power": "宿舍电量", "library": "图书馆", "water": "喝水", "ujing": "洗衣", "trajectory": "行为轨迹",
	"curriculum": "培养规划", "classroom": "空教室", "ac": "空调遥控", "cats": "咪咪档案",
}

var moduleTree = []struct {
	Key      string
	Children []string
}{
	{"home", []string{"power", "water", "ujing", "library", "grades", "trajectory", "curriculum", "classroom", "ac"}},
	{"grid", []string{"exams"}},
	{"tasks", nil}, {"cats", nil}, {"profile", nil},
}

var endpointLabels = map[string]string{
	"account": "教务账号", "grades": "成绩", "chaoxing": "学习通",
	"school-cookie": "教务会话", "learning-cookie": "学习通会话",
}

// SavedAdminRange parses the remembered date range cookie.
func SavedAdminRange(cookieHeader string) (string, string, bool) {
	if cookieHeader == "" {
		return "", "", false
	}
	req := &http.Request{Header: http.Header{"Cookie": {cookieHeader}}}
	c, err := req.Cookie("nynu_admin_range")
	if err != nil {
		return "", "", false
	}
	parts := strings.Split(c.Value, "_")
	if len(parts) != 2 {
		return "", "", false
	}
	start, end := parts[0], parts[1]
	st, ok1 := apputil.ParseDay(start)
	et, ok2 := apputil.ParseDay(end)
	if !ok1 || !ok2 || !reDayBoth.MatchString(start) || !reDayBoth.MatchString(end) {
		return "", "", false
	}
	today, _ := apputil.ParseDay(apputil.Today())
	if st.After(et) || et.After(today) || et.Sub(st) > 365*24*time.Hour {
		return "", "", false
	}
	return start, end, true
}

var reDayBoth = regexpMust(`^(\d{4}-\d{2}-\d{2})_(\d{4}-\d{2}-\d{2})$`)

type usagePair struct{ installs, opens int64 }

func usageTotals(ctx context.Context, tx *sql.Tx, start, end string) (usagePair, error) {
	var p usagePair
	err := tx.QueryRowContext(ctx,
		`SELECT COUNT(DISTINCT install), COALESCE(SUM(CASE WHEN event='open' THEN n ELSE 0 END), 0)
		 FROM activity WHERE day BETWEEN ? AND ?`, start, end).Scan(&p.installs, &p.opens)
	return p, err
}

func usageDelta(current, previous int64) (string, string) {
	if previous == 0 {
		if current != 0 {
			return "up", "新增记录"
		}
		return "flat", "两段均无记录"
	}
	if current == previous {
		return "flat", "持平 0%"
	}
	delta := current - previous
	arrow := "↑"
	tone := "up"
	if delta < 0 {
		arrow = "↓"
		tone = "down"
	}
	pct := 100 * math.Abs(float64(delta)) / float64(previous)
	return tone, fmt.Sprintf("%s %.1f%%", arrow, pct)
}

func usageComparisonHTML(ctx context.Context, tx *sql.Tx, start, end string) (string, error) {
	day := apputil.Today()
	completeEnd := end
	if apputil.DaysBetween(end, day) > 0 {
		completeEnd = apputil.AddDays(day, -1)
	}
	if completeEnd > end {
		completeEnd = end
	}
	head := `<section class="compare-panel" aria-label="用量增减"><h3>对比上一段等长日期</h3>`
	if apputil.DaysBetween(start, completeEnd) < 0 {
		return head + `<p class="empty">今天尚未结束，暂不比较增减。</p></section>`, nil
	}
	length := apputil.DaysBetween(start, completeEnd) + 1
	prevStart := apputil.AddDays(start, -length)
	prevEnd := apputil.AddDays(start, -1)
	cur, err := usageTotals(ctx, tx, start, completeEnd)
	if err != nil {
		return "", err
	}
	prev, err := usageTotals(ctx, tx, prevStart, prevEnd)
	if err != nil {
		return "", err
	}
	type metric struct {
		label    string
		now, old int64
	}
	metrics := []metric{{"活跃安装（去重）", cur.installs, prev.installs}, {"启动次数", cur.opens, prev.opens}}
	var b strings.Builder
	b.WriteString(head)
	partial := ""
	if completeEnd < end {
		partial = "；今天未结束，不计入对比"
	}
	b.WriteString(`<p class="compare-period">` + esc(start[5:]) + `～` + esc(completeEnd[5:]) + ` 对比 ` +
		esc(prevStart[5:]) + `～` + esc(prevEnd[5:]) + ` · 各 ` + fmt.Sprint(length) + ` 天` + partial + `</p>`)
	b.WriteString(`<dl class="compare-grid">`)
	for _, m := range metrics {
		tone, desc := usageDelta(m.now, m.old)
		b.WriteString(`<div class="compare-card"><dt>` + esc(m.label) + `</dt><dd><strong class="compare-number">` +
			fmt.Sprint(m.now) + `</strong><span class="compare-tag compare-` + tone + `">` + esc(desc) + `</span><br>` +
			`<span class="compare-old">上段 ` + fmt.Sprint(m.old) + `</span></dd></div>`)
	}
	b.WriteString(`</dl></section>`)
	return b.String(), nil
}

func trendHTML(rep *statistics.Report, start, end string) string {
	if len(rep.Trend) == 0 {
		return `<p class="empty">所选日期内暂无使用记录</p>`
	}
	values := map[string]int64{}
	for _, t := range rep.Trend {
		values[t.Day] = t.Installs
	}
	graphStart := start
	if gs := apputil.AddDays(end, -59); gs > graphStart {
		graphStart = gs
	}
	var days []string
	for d := graphStart; d <= end; d = apputil.AddDays(d, 1) {
		days = append(days, d)
		if len(days) > 400 {
			break
		}
	}
	peak := int64(0)
	for _, d := range days {
		if v := values[d]; v > peak {
			peak = v
		}
	}
	if peak == 0 {
		peak = 1
	}
	var b strings.Builder
	b.WriteString(`<div class="chart-scroll" tabindex="0" role="region" aria-label="每日活跃安装趋势，可横向查看"><div class="chart-grid" aria-hidden="true">`)
	for _, d := range days {
		v := values[d]
		b.WriteString(fmt.Sprintf(`<div class="chart-bar" style="--bar:%.2f%%" title="%s · %d 台"></div>`, float64(v)*100/float64(peak), esc(d), v))
	}
	b.WriteString(`</div></div><div class="chart-axis"><span>` + esc(graphStart) + `</span><span>` + esc(end) + `</span></div>`)
	rows := make([][]string, 0, len(rep.Trend))
	for _, t := range rep.Trend {
		rows = append(rows, []string{t.Day, fmt.Sprint(t.Installs), fmt.Sprint(t.Opens)})
	}
	b.WriteString(`<details><summary>查看所选日期的每日活跃和启动次数</summary>` +
		tableEsc([]string{"北京时间", "活跃安装", "启动次数"}, rows, "每日使用明细", "暂无数据") + `</details>`)
	return b.String()
}

func moduleTreeHTML(counts map[string]int64) string {
	shown := map[string]bool{}
	var renderNode func(key string, children []string) string
	renderNode = func(key string, children []string) string {
		shown[key] = true
		name := moduleLabels[key]
		if name == "" {
			name = key
		}
		label := `<span class="module-node"><span>` + esc(name) + `</span><strong>` + fmt.Sprint(counts[key]) + `</strong></span>`
		if len(children) == 0 {
			return `<li>` + label + `</li>`
		}
		var sub strings.Builder
		for _, ch := range children {
			sub.WriteString(renderNode(ch, nil))
		}
		return `<li><details><summary>` + label + `</summary><ul class="module-children">` + sub.String() + `</ul></details></li>`
	}
	var rows strings.Builder
	for _, node := range moduleTree {
		rows.WriteString(renderNode(node.Key, node.Children))
	}
	var extras []string
	for key := range counts {
		if !shown[key] {
			extras = append(extras, key)
		}
	}
	sort.Strings(extras)
	for _, key := range extras {
		rows.WriteString(renderNode(key, nil))
	}
	return `<ul class="module-tree" aria-label="模块层级与打开次数">` + rows.String() + `</ul>`
}

func ratesHTML(rates []statistics.RateRow) string {
	var b strings.Builder
	b.WriteString(`<ul class="rate-list" aria-label="各接口登录和同步统计">`)
	pair := func(label string, ok, failed int64) string {
		if ok == 0 && failed == 0 {
			return `<p>` + esc(label) + `：无记录</p>`
		}
		return `<p>` + esc(label) + `：` + fmt.Sprint(ok) + ` 成功 / ` + fmt.Sprint(failed) + ` 失败</p>`
	}
	for _, r := range rates {
		name := endpointLabels[r.Endpoint]
		if name == "" {
			name = r.Endpoint
		}
		badge := "同步成功率 " + r.Rate
		b.WriteString(`<li class="rate-row"><strong>` + esc(name) + `</strong>` +
			pair("登录", r.LoginOK, r.LoginFail) + pair("同步", r.SyncOK, r.SyncFail) +
			`<span class="rate-percent">` + esc(badge) + `</span></li>`)
	}
	b.WriteString(`</ul>`)
	return b.String()
}

func (h *Handler) renderDashboard(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	q := r.URL.Query()
	var start, end string
	if q.Has("from") || q.Has("to") {
		endRaw := q.Get("to")
		if endRaw == "" {
			endRaw = apputil.Today()
		}
		endT, ok := apputil.ParseDay(endRaw)
		if !ok {
			return errors.New("date")
		}
		fromRaw := q.Get("from")
		if fromRaw == "" {
			fromRaw = apputil.AddDays(endRaw, -29)
		}
		if _, ok := apputil.ParseDay(fromRaw); !ok {
			return errors.New("date")
		}
		start, end = fromRaw, endRaw
		_ = endT
	} else if s0, e0, ok := SavedAdminRange(r.Header.Get("Cookie")); ok {
		start, end = s0, e0
	} else {
		end = apputil.Today()
		start = apputil.AddDays(end, -29)
	}
	today := apputil.Today()
	if start > end || end > today || apputil.DaysBetween(start, end) > 365 {
		return errors.New("range")
	}

	var (
		rep                                      *statistics.Report
		queueCourses, queueReviews, queueAppeals int
		suggTotal                                int
		suggRows                                 [][5]string
		pending, rules                           []courseRow
		compareHTML, trend                       string
	)
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var e error
		rep, e = statistics.BuildReport(ctx, tx, start, end)
		if e != nil {
			return e
		}
		compareHTML, e = usageComparisonHTML(ctx, tx, start, end)
		if e != nil {
			return e
		}
		trend = trendHTML(rep, start, end)
		q1 := func(query string, dst *int) error { return tx.QueryRowContext(ctx, query).Scan(dst) }
		if e = q1("SELECT COUNT(*) FROM feedback", &queueCourses); e != nil {
			return e
		}
		if e = q1("SELECT COUNT(*) FROM review_tasks t WHERE t.status='pending' AND (t.target_type!='tag' OR EXISTS (SELECT 1 FROM cat_photo_tags rt WHERE rt.tag_id=t.target_id AND rt.status='pending'))", &queueReviews); e != nil {
			return e
		}
		if e = q1("SELECT COUNT(*) FROM appeals WHERE status='pending'", &queueAppeals); e != nil {
			return e
		}
		if e = q1("SELECT COUNT(*) FROM suggestions WHERE status!='cancelled'", &suggTotal); e != nil {
			return e
		}
		rows, e := tx.QueryContext(ctx,
			"SELECT received,category,message,image,status FROM suggestions WHERE status!='cancelled' ORDER BY received DESC, rowid DESC LIMIT 6")
		if e != nil {
			return e
		}
		for rows.Next() {
			var rec, cat, msg, img, st string
			if e := rows.Scan(&rec, &cat, &msg, &img, &st); e != nil {
				rows.Close()
				return e
			}
			suggRows = append(suggRows, [5]string{rec, cat, msg, img, st})
		}
		rows.Close()
		if e := rows.Err(); e != nil {
			return e
		}
		pending, rules, e = h.fetchCourses(ctx, tx)
		return e
	})
	if err != nil {
		return err
	}

	cookiePath := h.cfg.AdminCookiePath()
	cookie := fmt.Sprintf("nynu_admin_range=%s_%s; Path=%s; Max-Age=31536000; HttpOnly; SameSite=Lax", start, end, cookiePath)
	if h.cfg.PublicOrigin.Scheme == "https" {
		cookie += "; Secure"
	}
	w.Header().Add("Set-Cookie", cookie)

	// --- body ---
	var b strings.Builder
	b.WriteString(h.monitorPanelHTML("", true))
	b.WriteString(`<section class="card queue" aria-labelledby="queue-title"><h2 id="queue-title">待处理事项</h2>` +
		`<p class="sub">不受统计日期影响；纠错任务可能同时计入待公审。</p><div class="queue-grid">`)
	queueItem := func(name, route string, count int) string {
		cls := ""
		if count > 0 {
			cls = "has-work"
		}
		return `<a class="queue-link" href="admin/` + route + `">` + esc(name) + ` <b class="` + cls + `">` + fmt.Sprint(count) + `</b></a>`
	}
	b.WriteString(queueItem("课程反馈", "courses", queueCourses))
	b.WriteString(queueItem("待公审", "reviews?status=pending", queueReviews))
	b.WriteString(queueItem("待处理纠错", "appeals?status=pending", queueAppeals))
	b.WriteString(`</div></section>`)

	b.WriteString(`<div class="stats-head"><h2>使用统计</h2></div>`)
	b.WriteString(`<form method="get" class="filters card" aria-label="筛选统计日期">` +
		`<label>开始日期<input name="from" type="date" value="` + esc(start) + `" required></label>` +
		`<label>结束日期<input name="to" type="date" value="` + esc(end) + `" required></label>` +
		`<button type="submit">应用筛选</button></form>`)
	b.WriteString(`<dl class="metrics">`)
	for _, m := range []struct {
		name string
		val  int64
	}{{"累计参与安装", rep.Installs}, {"日活安装", rep.Daily}, {"周活安装", rep.Weekly}, {"月活安装", rep.Monthly}} {
		b.WriteString(`<div class="metric"><dt>` + esc(m.name) + `</dt><dd>` + fmt.Sprint(m.val) + `</dd></div>`)
	}
	b.WriteString(`</dl><p class="sub footnote">北京时间 · 日、周、月活跃以所选结束日为准</p>`)

	b.WriteString(`<div class="panels">`)
	// trend
	b.WriteString(`<section class="card wide"><h2>每日活跃安装</h2><p class="sub">柱高表示当天的活跃安装量，图表最多显示所选范围内最近 60 天。</p>` +
		compareHTML + trend + `</section>`)

	// feedback preview
	b.WriteString(`<section class="card wide suggestions"><div class="section-head"><div><h2>进度反馈</h2><p class="sub">共 ` +
		fmt.Sprint(suggTotal) + ` 条 · 最近 6 条预览</p></div><a class="button" href="admin/feedback">查看全部</a></div><ul class="feedback-list is-preview" aria-label="应用功能反馈">`)
	for _, it := range suggRows {
		list := feedback.SuggestionImages(it[3])
		label := feedback.SuggestionCategories[it[1]]
		b.WriteString(`<li class="feedback-entry"><time>` + esc(shortTime(it[0])) + `</time><span class="feedback-kind">` + esc(label) +
			`</span>` + feedbackStatusBadge(it[4]) + `<p class="feedback-message">` + esc(it[2]) + `</p>`)
		for _, img := range list {
			b.WriteString(`<img class="feedback-image" src="` + esc(img) + `" alt="反馈图片" loading="lazy">`)
		}
		b.WriteString(`</li>`)
	}
	if len(suggRows) == 0 {
		b.WriteString(`<li class="feedback-entry">暂无反馈</li>`)
	}
	b.WriteString(`</ul></section>`)

	// modules
	moduleCounts := map[string]int64{}
	for _, c := range rep.Counts {
		if c.Event == "module" && c.Target != "sportsGrades" {
			moduleCounts[c.Target] = c.N
		}
	}
	b.WriteString(`<section class="card module-panel"><h2>模块打开次数</h2><p class="sub">按主入口分组，可展开子模块。各项只显示自身上报次数，父级不累加子级。</p>` +
		moduleTreeHTML(moduleCounts) + `</section>`)

	// versions
	var vrows [][]string
	for _, v := range rep.Versions {
		fam := "Java"
		if v.Family == "kotlin" {
			fam = "Kotlin"
		}
		vrows = append(vrows, []string{v.Version, fam, fmt.Sprint(v.Installs)})
	}
	b.WriteString(`<section class="card"><h2>版本分布</h2>` +
		tableEsc([]string{"版本", "客户端", "参与安装"}, vrows, "版本分布", "暂无版本数据") + `</section>`)

	// rates
	b.WriteString(`<section class="card wide rate-panel"><h2>登录与同步</h2>` + ratesHTML(rep.Rates) + `</section>`)

	// recent courses
	b.WriteString(`<section class="card wide"><div class="section-head"><div><h2>课程反馈与规则</h2><p class="sub">各显示最近 3 条待审核和已通过记录</p></div><a class="button" href="admin/courses">查看全部</a></div>`)
	recentPending := pending
	if len(recentPending) > 3 {
		recentPending = recentPending[:3]
	}
	recentRules := rules
	if len(recentRules) > 3 {
		recentRules = recentRules[:3]
	}
	b.WriteString(courseListHTML(recentPending, recentRules, h.csrf))
	b.WriteString(`</section></div>`)

	h.render(w, "", "统计仅覆盖开启上报的安装，不等于学生人数", b.String())
	return nil
}
