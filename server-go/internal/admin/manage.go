package admin

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"time"

	"nynu-campus/server-go/internal/campusmap"
	"nynu-campus/server-go/internal/update"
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
		id, name, status, note, createdAt string
		count                             int64
	}
	var rows []catRow
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		query := `SELECT c.cat_id, c.name, c.status, COALESCE(n.text,''), c.created_at,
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
			if err := res.Scan(&c.id, &c.name, &c.status, &c.note, &c.createdAt, &c.count); err != nil {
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
		`<label>介绍（可选，≤1200 字）<input type="text" name="note" maxlength="1200"></label>` +
		`<button type="submit">创建档案</button></form></section>`)
	// search
	b.WriteString(`<section class="card wide"><form method="get" action="cats" class="device-search"><label>搜索猫名或编号<input type="search" name="q" value="` +
		esc(q) + `" maxlength="64"></label><button type="submit">搜索</button><a class="button" href="cats">清除</a></form>`)
	if len(rows) == 0 {
		b.WriteString(`<p class="empty">没有匹配的猫咪档案</p>`)
	} else {
		b.WriteString(`<div class="table-scroll"><table><thead><tr><th>档案</th><th>状态与名称</th><th>介绍</th><th>照片</th><th>操作</th></tr></thead><tbody>`)
		for _, c := range rows {
			formID := "cat-form-" + c.id
			b.WriteString(`<tr><td><strong>` + esc(c.name) + `</strong><br><small><code>` + esc(c.id) + `</code><br>建立于 ` + esc(shortTime(c.createdAt)) + `</small></td>`)
			b.WriteString(`<td><form id="` + esc(formID) + `" method="post" action="` + root + `/cat">` +
				`<input type="hidden" name="csrf" value="` + esc(h.csrf) + `"><input type="hidden" name="action" value="update">` +
				`<input type="hidden" name="cat_id" value="` + esc(c.id) + `">` +
				`<select name="status">` + statusOptions(c.status) + `</select> ` +
				`<input type="text" name="name" maxlength="60" value="` + esc(c.name) + `" required></label></form></td>`)
			b.WriteString(`<td><textarea form="` + esc(formID) + `" name="note" rows="2" maxlength="1200" style="width:100%;min-width:220px">` + esc(c.note) + `</textarea></td>`)
			b.WriteString(`<td>` + fmt.Sprint(c.count) + ` 张<br><a href="photos?cat_id=` + url.QueryEscape(c.id) + `">查看投稿</a></td>`)
			b.WriteString(`<td><button type="submit" form="` + esc(formID) + `">保存修改</button></td></tr>`)
		}
		b.WriteString(`</tbody></table></div>`)
	}
	b.WriteString(`</section>`)
	h.render(w, "/cats", "新增、改名、调整状态与介绍；所有修改记入变更记录", b.String())
	return nil
}

// ---------------------------------------------------------------------------
// /admin/photos — 投稿与相册管理
// ---------------------------------------------------------------------------

func (h *Handler) renderPhotos(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	catFilter := strings.TrimSpace(r.URL.Query().Get("cat_id"))
	type prow struct {
		photoID, catID, catName, caption, status, createdAt, thumbRev string
	}
	fetch := func(tx *sql.Tx, where string, args ...any) ([]prow, error) {
		query := `SELECT p.photo_id, p.cat_id, COALESCE(c.name, p.cat_id), p.caption, p.status, p.created_at, p.thumb_revision
		          FROM cat_photos p LEFT JOIN cats c ON c.cat_id=p.cat_id ` + where
		res, err := tx.QueryContext(ctx, query, args...)
		if err != nil {
			return nil, err
		}
		defer res.Close()
		var out []prow
		for res.Next() {
			var p prow
			if err := res.Scan(&p.photoID, &p.catID, &p.catName, &p.caption, &p.status, &p.createdAt, &p.thumbRev); err != nil {
				return nil, err
			}
			out = append(out, p)
		}
		return out, res.Err()
	}
	var pending, approved, flagged, rejected []prow
	counts := map[string]int{}
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var e error
		if catFilter != "" {
			pending, e = fetch(tx, "WHERE p.status='pending' AND p.cat_id=? ORDER BY p.created_at DESC, p.photo_id DESC LIMIT 50", catFilter)
			if e != nil {
				return e
			}
			approved, e = fetch(tx, "WHERE p.status='approved' AND p.cat_id=? ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30", catFilter)
			if e != nil {
				return e
			}
			flagged, e = fetch(tx, "WHERE p.status='pending' AND (p.group_photo=1 OR p.unknown_cats=1) AND p.cat_id=? ORDER BY p.created_at DESC LIMIT 30", catFilter)
			if e != nil {
				return e
			}
			if rejected, e = fetch(tx, "WHERE p.status='rejected' AND p.cat_id=? ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30", catFilter); e != nil {
				return e
			}
		} else {
			if pending, e = fetch(tx, "WHERE p.status='pending' ORDER BY p.created_at DESC, p.photo_id DESC LIMIT 50"); e != nil {
				return e
			}
			if approved, e = fetch(tx, "WHERE p.status='approved' ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30"); e != nil {
				return e
			}
			if flagged, e = fetch(tx, "WHERE p.status='pending' AND (p.group_photo=1 OR p.unknown_cats=1) ORDER BY p.created_at DESC LIMIT 30"); e != nil {
				return e
			}
			if rejected, e = fetch(tx, "WHERE p.status='rejected' ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30"); e != nil {
				return e
			}
		}
		rows, e := tx.QueryContext(ctx, "SELECT status, COUNT(*) FROM cat_photos GROUP BY status")
		if e != nil {
			return e
		}
		defer rows.Close()
		for rows.Next() {
			var st string
			var n int
			if e := rows.Scan(&st, &n); e != nil {
				return e
			}
			counts[st] = n
		}
		return rows.Err()
	})
	if err != nil {
		return err
	}

	root := "../admin"
	photoForm := func(p prow, action, label, class, confirm string) string {
		attr := ""
		if confirm != "" {
			attr = ` data-confirm="` + esc(confirm) + `"`
		}
		return `<form method="post" action="` + root + `/photo" class="inline-form"` + attr + `>` +
			`<input type="hidden" name="csrf" value="` + esc(h.csrf) + `">` +
			`<input type="hidden" name="photo_id" value="` + esc(p.photoID) + `">` +
			`<input type="hidden" name="action" value="` + esc(action) + `">` +
			`<button type="submit" class="` + class + `">` + esc(label) + `</button></form>`
	}
	renderList := func(items []prow, empty string, actions func(p prow) string) string {
		if len(items) == 0 {
			return `<p class="empty">` + esc(empty) + `</p>`
		}
		var b strings.Builder
		b.WriteString(`<ul class="feedback-list">`)
		for _, p := range items {
			b.WriteString(`<li class="feedback-entry" style="display:flex;gap:12px;align-items:flex-start">` +
				`<img class="thumb" src="` + root + `/media/thumb/` + esc(p.photoID) + `?v=` + esc(p.thumbRev) + `" alt="照片缩略图" loading="lazy">` +
				`<div style="flex:1;min-width:0"><div><strong>` + esc(p.catName) + `</strong> <small><code>` + esc(p.catID) + `</code></small></div>` +
				`<div class="sub" style="margin:2px 0">` + esc(shortTime(p.createdAt)) + ` · 照片 <code>` + esc(p.photoID) + `</code></div>` +
				`<div>` + esc(p.caption) + `</div><div class="actions">` + actions(p) + `</div></div></li>`)
		}
		b.WriteString(`</ul>`)
		return b.String()
	}
	var b strings.Builder
	b.WriteString(`<section class="card wide"><p class="sub">共 ` + fmt.Sprint(counts["pending"]) + ` 张待审 · ` + fmt.Sprint(counts["approved"]) + ` 张已公开 · ` +
		fmt.Sprint(counts["rejected"]) + ` 张驳回 · ` + fmt.Sprint(counts["cancelled"]) + ` 张已撤销` +
		` · 以下仅列最近 50 张待审、最近 30 张已公开与最近 30 张已驳回（可恢复）</p>` +
		`<form method="get" action="photos" class="device-search"><label>按猫咪筛选（cat_id）<input type="search" name="cat_id" value="` +
		esc(catFilter) + `" maxlength="64"></label><button type="submit">筛选</button><a class="button" href="photos">清除</a></form></section>`)
	b.WriteString(`<section class="card wide"><h2>待审核投稿</h2><p class="sub">通过后公开并发布派生图；驳回后不再展示，但可在下方“最近驳回”中恢复公开。多人合照与未知身份照片请先在客户端管理员端核对身份后再处理。</p>` +
		renderList(pending, "没有待审核的投稿", func(p prow) string {
			return photoForm(p, "approve", "通过并公开", "", "") +
				photoForm(p, "reject", "驳回", "quiet", "确认驳回这张投稿？驳回后照片将不再展示，但可在“最近驳回”中恢复公开。")
		}) + `</section>`)
	b.WriteString(`<section class="card wide"><h2>待核对的合照 / 未知身份</h2>` +
		renderList(flagged, "没有需要核对的合照投稿", func(p prow) string {
			return photoForm(p, "approve", "通过并公开", "", "") +
				photoForm(p, "reject", "驳回", "quiet", "确认驳回这张投稿？驳回后照片将不再展示，但可在“最近驳回”中恢复公开。")
		}) + `</section>`)
	b.WriteString(`<section class="card wide"><h2>最近公开照片</h2><p class="sub">“整张删除”会永久移除照片记录，并在后台清理原图、缩略图与派生图，<strong>无法恢复</strong>；仅需下架时请改用驳回或客户端管理员撤回。</p>` +
		renderList(approved, "暂无已公开照片", func(p prow) string {
			return photoForm(p, "delete", "整张删除（不可恢复）", "danger",
				"确认整张删除这张照片？原图、缩略图与派生图都会被永久清理，无法恢复。")
		}) + `</section>`)
	b.WriteString(`<section class="card wide"><h2>最近驳回（可恢复）</h2><p class="sub">被驳回的投稿不会出现在公开相册；点击“恢复公开”可重新发布（派生图从待审目录发布为公开文件）。</p>` +
		renderList(rejected, "没有已驳回的投稿", func(p prow) string {
			return photoForm(p, "restore", "恢复公开", "", "确认恢复公开这张照片？")
		}) + `</section>`)
	h.render(w, "/photos", "审核用户照片投稿、预览缩略图、删除违规照片", b.String())
	return nil
}

// ---------------------------------------------------------------------------
// /admin/update — 版本更新管理
// ---------------------------------------------------------------------------

func (h *Handler) renderUpdate(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	var b strings.Builder
	for _, line := range []struct {
		title  string
		path   string
		kotlin bool
	}{{"Kotlin 线（/v1/kotlin/update，现行）", h.upd.KotlinPath, true}, {"旧 Java 线（/v1/update，冻结）", h.upd.LegacyPath, false}} {
		m, err := h.upd.Manifest(line.kotlin)
		state := `<span class="ok">正常发布中</span>`
		if errors.Is(err, update.ErrNotPublished) {
			state = `<span class="bad">未发布（接口返回 404）</span>`
		} else if err != nil {
			state = `<span class="bad">清单无效（接口返回 400）</span>`
		}
		b.WriteString(`<section class="card wide"><h2>` + esc(line.title) + `</h2><p class="sub">文件：<code>` + esc(line.path) + `</code> · 状态：` + state + `</p>`)
		if err == nil {
			pretty, _ := json.MarshalIndent(m, "", "  ")
			b.WriteString(`<dl class="kv">`)
			for _, k := range []string{"versionCode", "minVersionCode", "versionName", "apk", "sha256"} {
				val := fmt.Sprint(m[k])
				if m[k] == nil {
					val = "—"
				}
				b.WriteString(`<dt>` + esc(k) + `</dt><dd><code>` + esc(val) + `</code></dd>`)
			}
			b.WriteString(`</dl><details><summary>完整清单 JSON</summary><pre style="white-space:pre-wrap;word-break:break-all"><code>` + esc(string(pretty)) + `</code></pre></details>`)
		}
		b.WriteString(`</section>`)
	}
	b.WriteString(`<section class="card wide"><p class="sub">APK 由 Nginx 的 <code>/nynu/releases/</code> 静态目录直接提供，不经过 Go 服务。修改清单请直接替换服务器上的 JSON 文件；服务每次请求都会重新读取并校验，无需重启。最低版本门槛 minVersionCode 按客户端家族分别读取：Kotlin 包（cn.nynu.campus*）读 Kotlin 清单，其余读旧清单。</p></section>`)
	h.render(w, "/update", "查看两条 OTA 线的发布清单与校验状态", b.String())
	return nil
}

// ---------------------------------------------------------------------------
// /admin/map — 地图资源管理
// ---------------------------------------------------------------------------

func (h *Handler) renderMap(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	var b strings.Builder
	root := h.cfg.HDDir
	if root == "" {
		b.WriteString(`<section class="card wide"><p class="bad">未配置 NYNU_HD_DIR：高清实景分发处于不可用状态（接口返回 503 hd_store_unconfigured）。</p></section>`)
	} else {
		b.WriteString(`<section class="card wide"><dl class="kv"><dt>私有目录</dt><dd><code>` + esc(root) + `</code></dd>` +
			`<dt>Nginx 内部重定向前缀</dt><dd><code>` + esc(orDash(h.cfg.HDAccelPrefix)) + `</code></dd>` +
			`<dt>发布状态</dt><dd>`)
		raw, m, etag, ok := campusmap.Latest(root)
		if !ok {
			b.WriteString(`<span class="bad">未发布或 latest.json 无效</span></dd></dl></section>`)
		} else {
			b.WriteString(`<span class="ok">已发布</span> · ` + fmt.Sprint(len(raw)) + ` 字节 · ETag <code>` + esc(etag) + `</code></dd></dl>`)
			b.WriteString(`<h3 style="margin-top:14px">当前版本</h3><dl class="kv">`)
			fields := [][2]string{
				{"version", m.Version}, {"baseVersion", m.BaseVersion}, {"minAppVersionCode", fmt.Sprint(m.MinAppVersionCode)},
				{"file", m.File}, {"bytes", fmt.Sprint(m.Bytes)}, {"sha256", m.SHA256},
				{"zoom", fmt.Sprintf("%d–%d", m.MinZoom, m.MaxZoom)}, {"tileCount", fmt.Sprint(m.TileCount)},
				{"builtAt", m.BuiltAt}, {"publishedAt", m.PublishedAt}, {"distribution", m.Distribution}, {"downloadUrl", m.DownloadURL},
			}
			for _, kv := range fields {
				b.WriteString(`<dt>` + esc(kv[0]) + `</dt><dd><code>` + esc(kv[1]) + `</code></dd>`)
			}
			// verify file hash
			if p, valid := resolveForDisplay(root, m.Version, m.File); valid {
				if sum, err := fileSHA256(p); err == nil {
					if strings.EqualFold(sum, m.SHA256) {
						b.WriteString(`<dt>文件校验</dt><dd><span class="ok">SHA-256 与清单一致</span></dd>`)
					} else {
						b.WriteString(`<dt>文件校验</dt><dd><span class="bad">SHA-256 与清单不一致</span></dd>`)
					}
				}
			}
			b.WriteString(`</dl></section>`)
		}
		// versions listing
		entries, err := os.ReadDir(filepath.Join(root, "versions"))
		if err == nil && len(entries) > 0 {
			var rows [][]string
			for _, e := range entries {
				if !e.IsDir() {
					continue
				}
				ver := e.Name()
				meta, ok := campusmap.ManifestForVersion(root, ver)
				if !ok {
					rows = append(rows, []string{esc(ver), "—", "—", `<span class="bad">无有效清单</span>`})
					continue
				}
				rows = append(rows, []string{esc(ver), esc(meta.BaseVersion), fmt.Sprint(meta.Bytes), esc(meta.SHA256[:16]) + "…"})
			}
			b.WriteString(`<section class="card wide"><h2>已存储版本</h2>` +
				tableRaw([]string{"版本", "基础底图版本", "字节", "SHA-256"}, rows, "高清资源版本", "暂无版本") + `</section>`)
		}
	}
	providerName := "默认拒绝（deny）"
	if h.cfg.HDIdentityProvider == "test-tokens" && !h.cfg.IsProduction() && h.cfg.HDTestMode {
		providerName = "测试令牌（test-tokens，仅非生产联调）"
	}
	b.WriteString(`<section class="card wide"><h2>访问控制</h2><dl class="kv">` +
		`<dt>校内身份提供方</dt><dd>` + esc(providerName) + `</dd>` +
		`<dt>当前行为</dt><dd>仅已登录且校内身份有效的用户可下载；未配置正式身份来源时默认 503 拒绝全部下载。</dd>` +
		`<dt>下载端点</dt><dd><code>/v1/campus-map/oblique-hd/latest.json</code> 与 <code>/v1/campus-map/oblique-hd/{version}/{file}</code>（GET/HEAD，支持 Range/If-Range/304）</dd></dl></section>`)
	h.render(w, "/map", "查看受限高清地图包的发布清单、文件校验与访问控制状态", b.String())
	return nil
}

func resolveForDisplay(root, version, name string) (string, bool) {
	_, p, _, ok := campusmap.ResolveFile(root, version, name)
	return p, ok
}

func fileSHA256(p string) (string, error) {
	f, err := os.Open(p)
	if err != nil {
		return "", err
	}
	defer f.Close()
	hsh := sha256.New()
	if _, err := io.Copy(hsh, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(hsh.Sum(nil)), nil
}

// ---------------------------------------------------------------------------
// /admin/health — 服务健康状态
// ---------------------------------------------------------------------------

func (h *Handler) renderHealth(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	var schemaVersion, pageCount, pageSize, catalogRev int64
	var journal string
	var cats, photos, devices, pendingTasks, pendingAppeals, cleanupJobs, suggestions int64
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		one := func(q string, dst any) error { return tx.QueryRowContext(ctx, q).Scan(dst) }
		steps := []struct {
			q   string
			dst any
		}{
			{"SELECT COALESCE(MAX(version),0) FROM schema_migrations", &schemaVersion},
			{"PRAGMA journal_mode", &journal},
			{"PRAGMA page_count", &pageCount},
			{"PRAGMA page_size", &pageSize},
			{"SELECT revision FROM catalog_state WHERE id=1", &catalogRev},
			{"SELECT COUNT(*) FROM cats", &cats},
			{"SELECT COUNT(*) FROM cat_photos", &photos},
			{"SELECT COUNT(*) FROM devices", &devices},
			{"SELECT COUNT(*) FROM review_tasks WHERE status='pending'", &pendingTasks},
			{"SELECT COUNT(*) FROM appeals WHERE status='pending'", &pendingAppeals},
			{"SELECT COUNT(*) FROM media_cleanup", &cleanupJobs},
			{"SELECT COUNT(*) FROM suggestions", &suggestions},
		}
		for _, st := range steps {
			if err := one(st.q, st.dst); err != nil {
				return err
			}
		}
		return nil
	})
	if err != nil {
		return err
	}
	// media directory stats
	type dirStat struct {
		name  string
		files int
		bytes int64
	}
	var dirStats []dirStat
	for _, d := range []string{"original", "thumb", "view", "browse", "covers", "cover-sources", "pending/view", "pending/browse"} {
		st := dirStat{name: d}
		entries, derr := os.ReadDir(filepath.Join(h.media.Dir, filepath.FromSlash(d)))
		if derr == nil {
			for _, e := range entries {
				if e.IsDir() {
					continue
				}
				if info, ierr := e.Info(); ierr == nil {
					st.files++
					st.bytes += info.Size()
				}
			}
		}
		dirStats = append(dirStats, st)
	}
	sort.SliceStable(dirStats, func(i, j int) bool { return dirStats[i].name < dirStats[j].name })

	mediaWritable := true
	testFile := filepath.Join(h.media.Dir, ".health-write-test")
	if f, ferr := os.OpenFile(testFile, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600); ferr != nil {
		mediaWritable = false
	} else {
		f.Close()
		_ = os.Remove(testFile)
	}
	dbSize := pageCount * pageSize

	var b strings.Builder
	b.WriteString(h.monitorPanelHTML("/health", false))
	b.WriteString(`<section class="card wide"><h2>数据库</h2><dl class="kv">` +
		`<dt>状态</dt><dd><span class="ok">正常（可读）</span></dd>` +
		`<dt>文件</dt><dd><code>` + esc(h.db.Path()) + `</code></dd>` +
		`<dt>Schema 版本</dt><dd>` + fmt.Sprint(schemaVersion) + `</dd>` +
		`<dt>日志模式</dt><dd>` + esc(strings.ToUpper(journal)) + `</dd>` +
		`<dt>数据库大小</dt><dd>` + fmt.Sprintf("%.2f MiB", float64(dbSize)/(1024*1024)) + `</dd>` +
		`<dt>目录修订号</dt><dd>` + fmt.Sprint(catalogRev) + `</dd>` +
		`<dt>猫咪档案 / 照片</dt><dd>` + fmt.Sprint(cats) + ` 只 / ` + fmt.Sprint(photos) + ` 张</dd>` +
		`<dt>设备数</dt><dd>` + fmt.Sprint(devices) + `</dd>` +
		`<dt>待处理</dt><dd>公审 ` + fmt.Sprint(pendingTasks) + ` · 纠错 ` + fmt.Sprint(pendingAppeals) + ` · 建议 ` + fmt.Sprint(suggestions) + `</dd>` +
		`<dt>待清理媒体任务</dt><dd>` + fmt.Sprint(cleanupJobs) + `</dd></dl></section>`)

	b.WriteString(`<section class="card wide"><h2>媒体目录</h2><p class="sub">目录：<code>` + esc(h.media.Dir) + `</code> · 可写：`)
	if mediaWritable {
		b.WriteString(`<span class="ok">是</span></p>`)
	} else {
		b.WriteString(`<span class="bad">否（检查目录权限）</span></p>`)
	}
	var rows [][]string
	for _, st := range dirStats {
		rows = append(rows, []string{esc(st.name), fmt.Sprint(st.files), fmt.Sprintf("%.2f MiB", float64(st.bytes)/(1024*1024))})
	}
	b.WriteString(tableRaw([]string{"子目录", "文件数", "占用"}, rows, "媒体目录统计", "暂无文件") + `</section>`)

	b.WriteString(`<section class="card wide"><h2>服务进程</h2><dl class="kv">` +
		`<dt>运行时长</dt><dd>` + esc(time.Since(h.started).Round(time.Second).String()) + `</dd>` +
		`<dt>Go 版本</dt><dd>` + esc(runtime.Version()) + `</dd>` +
		`<dt>Goroutine 数</dt><dd>` + fmt.Sprint(runtime.NumGoroutine()) + `</dd>` +
		`<dt>运行环境</dt><dd>` + esc(h.cfg.Env) + `</dd>` +
		`<dt>监听地址</dt><dd><code>` + esc(h.cfg.ListenAddr) + `</code></dd>` +
		`<dt>限流</dt><dd>` + map[bool]string{true: "已禁用（NYNU_RATE_LIMIT_DISABLED=1）", false: "启用（按 IP+路径/分钟）"}[h.cfg.RateLimitDisabled] + `</dd>` +
		`<dt>请求超时</dt><dd>` + esc(h.cfg.RequestTimeout.String()) + `</dd>` +
		`<dt>媒体处理并发上限</dt><dd>` + fmt.Sprint(h.cfg.MediaWorkers) + `</dd>` +
		`<dt>健康检查</dt><dd><code>/healthz</code>（存活） · <code>/readyz</code>（数据库就绪）</dd></dl></section>`)
	h.render(w, "/health", "数据库、媒体目录与进程状态的只读视图", b.String())
	return nil
}

// ---------------------------------------------------------------------------
// Form actions (called by httpapi after Basic auth + Origin check)
// ---------------------------------------------------------------------------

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
	err = h.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var term, course, method, name string
		err := tx.QueryRowContext(ctx, "SELECT term,course,method,name FROM feedback WHERE id=?", id).
			Scan(&term, &course, &method, &name)
		if errors.Is(err, sql.ErrNoRows) {
			return nil
		}
		if err != nil {
			return err
		}
		if decision == "approve" {
			if _, err := tx.ExecContext(ctx,
				"INSERT OR REPLACE INTO rules(term,course,method,name) VALUES (?,?,?,?)", term, course, method, name); err != nil {
				return err
			}
		}
		_, err = tx.ExecContext(ctx, "DELETE FROM feedback WHERE id=?", id)
		return err
	})
	if err != nil {
		return "", err
	}
	if first(form, "next") == "courses" {
		return "courses", nil
	}
	return "../admin", nil
}

// HandleDevice processes POST /admin/device and returns the redirect location.
func (h *Handler) HandleDevice(ctx context.Context, form map[string][]string) string {
	q := first(form, "q")
	if len(q) > 24 {
		q = q[:24]
	}
	token, _ := NormalizeDeviceSearch(q)
	dest := "../admin/devices"
	if token != "" {
		dest += "?q=" + token
	}
	if !h.csrfOK(form) {
		return dest
	}
	_ = h.ChangeDevice(ctx, first(form, "code"), first(form, "action"))
	return dest
}

// HandleAppealCancel processes POST /admin/appeals/cancel.
func (h *Handler) HandleAppealCancel(ctx context.Context, form map[string][]string) {
	if !h.csrfOK(form) {
		return
	}
	_ = h.cats.AdminCancelAppeal(ctx, first(form, "id"))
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
			if _, err := tx.ExecContext(ctx, "INSERT INTO cats(cat_id,name,status,created_at) VALUES (?,?,?,?)",
				catID, name, status, stamp); err != nil {
				return err
			}
			if note != "" {
				if _, err := tx.ExecContext(ctx,
					"INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES (?,?,?,?)",
					catID, note, stamp, "web-admin"); err != nil {
					return err
				}
			}
			return logChange(ctx, tx, catID, "name", "", name, "web-admin", "web-admin")
		})
		return "../admin/cats?q=" + url.QueryEscape(catID)
	case "update":
		catID := first(form, "cat_id")
		if catID == "" {
			return "../admin/cats"
		}
		_ = h.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			var oldName, oldStatus string
			if err := tx.QueryRowContext(ctx, "SELECT name,status FROM cats WHERE cat_id=?", catID).Scan(&oldName, &oldStatus); err != nil {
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

// HandlePhotoPost processes POST /admin/photo (approve/reject/delete).
func (h *Handler) HandlePhotoPost(ctx context.Context, form map[string][]string) string {
	if !h.csrfOK(form) {
		return "../admin/photos"
	}
	photoID := first(form, "photo_id")
	switch first(form, "action") {
	case "approve":
		_ = h.cats.AdminApprovePhoto(ctx, photoID)
	case "reject":
		_ = h.cats.AdminRejectPhoto(ctx, photoID)
	case "delete":
		_, _ = h.cats.DeletePhoto(ctx, "", photoID, false, nil, true)
	case "restore":
		_ = h.cats.AdminRestoreRejectedPhoto(ctx, photoID)
	}
	return "../admin/photos"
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
