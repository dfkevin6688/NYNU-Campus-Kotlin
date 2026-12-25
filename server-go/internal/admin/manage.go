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
	"nynu-campus/server-go/internal/monitor"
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
			// A photo belongs to a cat through the non-group primary owner or a
			// non-removed tag. Group photos never use a stale primary cat_id.
			const assoc = "((p.group_photo=0 AND p.cat_id=?) OR EXISTS(SELECT 1 FROM cat_photo_tags t WHERE t.photo_id=p.photo_id AND t.cat_id=? AND t.status<>'removed'))"
			pending, e = fetch(tx, "WHERE p.status='pending' AND "+assoc+" ORDER BY p.created_at DESC, p.photo_id DESC LIMIT 50", catFilter, catFilter)
			if e != nil {
				return e
			}
			approved, e = fetch(tx, "WHERE p.status='approved' AND "+assoc+" ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30", catFilter, catFilter)
			if e != nil {
				return e
			}
			flagged, e = fetch(tx, "WHERE p.status='pending' AND (p.group_photo=1 OR p.unknown_cats=1) AND "+assoc+" ORDER BY p.created_at DESC LIMIT 30", catFilter, catFilter)
			if e != nil {
				return e
			}
			if rejected, e = fetch(tx, "WHERE p.status='rejected' AND "+assoc+" ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30", catFilter, catFilter); e != nil {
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
		return `<form method="post" action="` + root + `/photo" class="inline-form" data-photo-action` + attr + `>` +
			`<input type="hidden" name="csrf" value="` + esc(h.csrf) + `">` +
			`<input type="hidden" name="photo_id" value="` + esc(p.photoID) + `">` +
			`<input type="hidden" name="action" value="` + esc(action) + `">` +
			`<button type="submit" class="` + class + `">` + esc(label) + `</button></form>`
	}
	renderList := func(items []prow, empty string, actions func(p prow) string) string {
		var b strings.Builder
		hidden := ""
		if len(items) > 0 {
			hidden = " hidden"
		}
		b.WriteString(`<p class="empty" data-photo-empty` + hidden + `>` + esc(empty) + `</p><ul class="feedback-list" data-photo-list>`)
		for _, p := range items {
			b.WriteString(`<li class="feedback-entry cat-photo-row" data-photo-id="` + esc(p.photoID) + `">` +
				`<img class="thumb" src="` + root + `/media/thumb/` + esc(p.photoID) + `?v=` + esc(p.thumbRev) + `" alt="照片缩略图" loading="lazy">` +
				`<div class="cat-photo-content"><div data-photo-summary><div><strong>` + esc(p.catName) + `</strong> <small><code>` + esc(p.catID) + `</code></small></div>` +
				`<div class="sub" style="margin:2px 0">` + esc(shortTime(p.createdAt)) + ` · 照片 <code>` + esc(p.photoID) + `</code></div>` +
				`<div>` + esc(p.caption) + `</div></div><div class="actions">` + actions(p) + `</div>` +
				`<details data-photo-sighting><summary>目击信息与归属</summary><div data-photo-detail></div></details></div></li>`)
		}
		b.WriteString(`</ul>`)
		return b.String()
	}
	var b strings.Builder
	b.WriteString(`<div data-cats-admin data-admin-root="` + root + `" data-cat-filter="` + esc(catFilter) + `">
<section class="card wide" data-cat-upload hidden aria-labelledby="cat-upload-heading">
<h2 id="cat-upload-heading">批量上传照片</h2>
<form data-upload-form>
<fieldset data-upload-fields>
<div class="form-grid">
<label>照片（1–9 张）<input type="file" name="images" accept="image/*" multiple required></label>
<label>猫咪编号（多个用逗号分隔）<input type="text" name="cats" value="` + esc(catFilter) + `" aria-describedby="cat-upload-help"></label>
<label>拍摄区域<select name="region"><option value="">未知</option></select></label>
</div>
<p id="cat-upload-help" class="sub">每张最多 4 MiB。<a href="cats" target="_blank" rel="noopener">查看猫咪编号</a></p>
</fieldset>
<ol class="cat-upload-items" data-upload-items></ol>
<div class="actions cat-actions"><button type="submit" data-upload-send disabled>上传本批</button><button type="button" class="quiet" data-upload-clear disabled>清空本批</button></div>
</form>
<div class="cat-progress" data-upload-progress hidden><progress max="1" value="0" aria-label="批次处理进度"></progress></div>
<p class="sub" role="status" data-upload-status></p>
</section>
<section class="card wide" id="cat-sightings" data-cat-sightings hidden aria-labelledby="cat-sightings-heading">
<h2 id="cat-sightings-heading">猫咪目击记录</h2>
<p class="sub" data-sighting-cat></p>
<div class="actions cat-actions"><button type="button" class="quiet" data-sighting-open>查看目击记录</button><button type="button" class="quiet" data-sighting-more hidden>加载更多</button></div>
<p class="sub" role="status" data-sighting-status></p><ol class="feedback-list" data-sighting-list></ol>
</section>
<section class="card wide"><p class="sub" data-photo-counts>共 ` + fmt.Sprint(counts["pending"]) + ` 张待审 · ` + fmt.Sprint(counts["approved"]) + ` 张已公开 · ` +
		fmt.Sprint(counts["rejected"]) + ` 张驳回 · ` + fmt.Sprint(counts["cancelled"]) + ` 张已撤销` +
		` · 以下仅列最近 50 张待审、最近 30 张已公开与最近 30 张已驳回（可恢复）</p>` +
		`<form method="get" action="photos" class="device-search"><label>按猫咪筛选（cat_id）<input type="search" name="cat_id" value="` +
		esc(catFilter) + `" maxlength="64"></label><button type="submit">筛选</button><a class="button" href="photos">清除</a></form>
<div class="actions cat-actions" data-review-controls hidden><button type="button" class="quiet" data-photo-refresh>刷新照片列表</button><span role="status" data-photo-notice></span></div>
</section>`)
	b.WriteString(`<section class="card wide" data-photo-section="pending"><h2>待审核投稿</h2><p class="sub">通过后公开并发布派生图；驳回后不再展示，但可在下方“最近驳回”中恢复公开。多人合照与未知身份照片请先在客户端管理员端核对身份后再处理。</p><p class="sub">当前审核接口不接收意见，审核操作只提交通过或驳回。</p>` +
		renderList(pending, "没有待审核的投稿", func(p prow) string {
			return photoForm(p, "approve", "通过并公开", "", "") +
				photoForm(p, "reject", "驳回", "quiet", "确认驳回这张投稿？驳回后照片将不再展示，但可在“最近驳回”中恢复公开。")
		}) + `</section>`)
	b.WriteString(`<section class="card wide" data-photo-section="flagged"><h2>待核对的合照 / 未知身份</h2>` +
		renderList(flagged, "没有需要核对的合照投稿", func(p prow) string {
			return photoForm(p, "approve", "通过并公开", "", "") +
				photoForm(p, "reject", "驳回", "quiet", "确认驳回这张投稿？驳回后照片将不再展示，但可在“最近驳回”中恢复公开。")
		}) + `</section>`)
	b.WriteString(`<section class="card wide" data-photo-section="approved"><h2>最近公开照片</h2><p class="sub">“整张删除”会永久移除照片记录，并在后台清理原图、缩略图与派生图，<strong>无法恢复</strong>；仅需下架时请改用驳回或客户端管理员撤回。</p>` +
		renderList(approved, "暂无已公开照片", func(p prow) string {
			return photoForm(p, "delete", "整张删除（不可恢复）", "danger",
				"确认整张删除这张照片？原图、缩略图与派生图都会被永久清理，无法恢复。")
		}) + `</section>`)
	b.WriteString(`<section class="card wide" data-photo-section="rejected"><h2>最近驳回（可恢复）</h2><p class="sub">被驳回的投稿不会出现在公开相册；点击“恢复公开”可重新发布（派生图从待审目录发布为公开文件）。</p>` +
		renderList(rejected, "没有已驳回的投稿", func(p prow) string {
			return photoForm(p, "restore", "恢复公开", "", "确认恢复公开这张照片？")
		}) + `</section>`)
	b.WriteString(`</div>`)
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
// ---------------------------------------------------------------------------
// /admin/map — 地图资源管理（基础地图包 + 高清扩展包）
// ---------------------------------------------------------------------------

type packAdminMeta struct {
	Version, Dep, File, SHA, BuiltAt, PublishedAt, Distribution, Notes, Extra string
	Bytes, MinApp                                                             int64
}

type packCardSpec struct {
	Name        string // 基础地图 / 高清实景
	Enabled     bool
	Root        string
	Accel       string
	LatestAPI   string
	FileAPI     string
	SwitchEnv   string
	StoreEnv    string
	DisabledTxt string
	Meta        *packAdminMeta
	Verify      string // 校验状态文本（ok / bad / 空）
	Versions    []packAdminMeta
	Stats       string
}

// HandleMapPackRollback repoints latest.json to a previously stored, validated
// version manifest. It never deletes packs and never touches the production
// server when run locally; the admin must confirm through the POST form.
func (h *Handler) HandleMapPackRollback(form map[string][]string) string {
	dest := "../map"
	if !h.csrfOK(form) {
		return dest
	}
	pack := first(form, "pack")
	version := strings.TrimSpace(first(form, "version"))
	if version == "" || len(version) > 64 {
		return dest
	}
	var root string
	var parse func([]byte) (string, error)
	switch pack {
	case "base":
		root = h.cfg.MapBaseDir
		parse = func(raw []byte) (string, error) {
			m, err := campusmap.ParseBaseManifest(raw)
			if err != nil {
				return "", err
			}
			if m.Version != version {
				return "", fmt.Errorf("version mismatch")
			}
			return m.SHA256, nil
		}
	case "hd":
		root = h.cfg.HDDir
		parse = func(raw []byte) (string, error) {
			m, err := campusmap.ParseManifest(raw)
			if err != nil {
				return "", err
			}
			if m.Version != version {
				return "", fmt.Errorf("version mismatch")
			}
			return m.SHA256, nil
		}
	default:
		return dest
	}
	if root == "" {
		return dest
	}
	raw, err := os.ReadFile(filepath.Join(root, "manifests", version+".json"))
	if err != nil {
		// The current latest may not have a separate manifests copy yet.
		if lraw, rerr := os.ReadFile(filepath.Join(root, "latest.json")); rerr == nil {
			if _, perr := parse(lraw); perr == nil {
				var probe struct {
					Version string `json:"version"`
				}
				if json.Unmarshal(lraw, &probe) == nil && probe.Version == version {
					raw = lraw
				}
			}
		}
	}
	if len(raw) == 0 || len(raw) > 64*1024 {
		return dest + "?rollback=failed"
	}
	if _, err := parse(raw); err != nil {
		return dest + "?rollback=failed"
	}
	// Only repoint to a version whose pack file is still present and matches
	// the manifest size; the Go handler re-validates everything on serve.
	if pack == "base" {
		m, err := campusmap.ParseBaseManifest(raw)
		if err != nil {
			return dest + "?rollback=failed"
		}
		if _, _, _, ok := campusmap.BaseResolveFile(root, version, m.File); !ok {
			return dest + "?rollback=failed"
		}
	} else {
		m, err := campusmap.ParseManifest(raw)
		if err != nil {
			return dest + "?rollback=failed"
		}
		if _, _, _, ok := campusmap.ResolveFile(root, version, m.File); !ok {
			return dest + "?rollback=failed"
		}
	}
	if err := campusmap.RepointLatest(root, raw); err != nil {
		return dest + "?rollback=failed"
	}
	return dest + "?rollback=ok&pack=" + pack + "&version=" + url.QueryEscape(version)
}

func (h *Handler) renderMap(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	var b strings.Builder
	snap := monitor.New(false).Snapshot()
	if h.mon != nil {
		snap = h.mon.Snapshot()
	}
	if q := r.URL.Query().Get("rollback"); q == "failed" {
		b.WriteString(`<section class="card wide"><p class="bad">回滚失败：目标版本不存在、清单无效或文件校验不通过；当前 latest.json 未改动。</p></section>`)
	} else if q == "ok" {
		b.WriteString(`<section class="card wide"><p class="ok">已回滚 latest.json 到 ` + esc(r.URL.Query().Get("pack")) + ` 版本 ` + esc(r.URL.Query().Get("version")) + `（旧版本文件仍保留）。</p></section>`)
	}

	// ---- 基础地图包 ----
	baseSpec := packCardSpec{
		Name: "基础地图", Enabled: h.cfg.MapBaseEnabled, Root: h.cfg.MapBaseDir, Accel: h.cfg.MapBaseAccelPrefix,
		LatestAPI: "/v1/campus-map/base/latest.json", FileAPI: "/v1/campus-map/base/{version}/{file}",
		SwitchEnv: "NYNU_MAP_BASE_ENABLED", StoreEnv: "NYNU_MAP_BASE_DIR",
		DisabledTxt: "base_download_disabled", Stats: packStatsBlock("基础地图", snap.Base),
	}
	if baseSpec.Root != "" {
		if _, m, _, ok := campusmap.BaseLatest(baseSpec.Root); ok {
			meta := packAdminMeta{
				Version: m.Version, Dep: m.Requires, File: m.File, SHA: m.SHA256, BuiltAt: m.BuiltAt,
				PublishedAt: m.PublishedAt, Distribution: m.Distribution, Notes: m.Notes,
				Bytes: m.Bytes, MinApp: m.MinAppVersionCode,
				Extra: fmt.Sprintf("schema v%d", m.SchemaVersion),
			}
			baseSpec.Meta = &meta
			baseSpec.Verify = h.verifyPack(baseSpec.Root, m.Version, m.File, m.SHA256, true)
		}
		if entries, err := os.ReadDir(filepath.Join(baseSpec.Root, "versions")); err == nil {
			for _, e := range entries {
				if !e.IsDir() {
					continue
				}
				if m, ok := campusmap.BaseManifestForVersion(baseSpec.Root, e.Name()); ok {
					baseSpec.Versions = append(baseSpec.Versions, packAdminMeta{
						Version: m.Version, Dep: m.Requires, File: m.File, SHA: m.SHA256, Bytes: m.Bytes,
						MinApp: m.MinAppVersionCode, PublishedAt: m.PublishedAt, Notes: m.Notes,
					})
				} else {
					baseSpec.Versions = append(baseSpec.Versions, packAdminMeta{Version: e.Name()})
				}
			}
		}
	}
	renderPackCard(&b, "base", baseSpec, h.csrf)

	// ---- 高清扩展包 ----
	hdSpec := packCardSpec{
		Name: "高清实景", Enabled: h.cfg.HDEnabled, Root: h.cfg.HDDir, Accel: h.cfg.HDAccelPrefix,
		LatestAPI: "/v1/campus-map/oblique-hd/latest.json", FileAPI: "/v1/campus-map/oblique-hd/{version}/{file}",
		SwitchEnv: "NYNU_HD_ENABLED", StoreEnv: "NYNU_HD_DIR",
		DisabledTxt: "hd_download_disabled", Stats: packStatsBlock("高清实景", snap.HD),
	}
	if hdSpec.Root != "" {
		if _, m, _, ok := campusmap.Latest(hdSpec.Root); ok {
			meta := packAdminMeta{
				Version: m.Version, Dep: m.BaseVersion, File: m.File, SHA: m.SHA256, BuiltAt: m.BuiltAt,
				PublishedAt: m.PublishedAt, Distribution: m.Distribution, Notes: m.Notes,
				Bytes: m.Bytes, MinApp: m.MinAppVersionCode,
				Extra: fmt.Sprintf("z%d–z%d · %d 块", m.MinZoom, m.MaxZoom, m.TileCount),
			}
			hdSpec.Meta = &meta
			hdSpec.Verify = h.verifyPack(hdSpec.Root, m.Version, m.File, m.SHA256, false)
		}
		if entries, err := os.ReadDir(filepath.Join(hdSpec.Root, "versions")); err == nil {
			for _, e := range entries {
				if !e.IsDir() {
					continue
				}
				if m, ok := campusmap.ManifestForVersion(hdSpec.Root, e.Name()); ok {
					hdSpec.Versions = append(hdSpec.Versions, packAdminMeta{
						Version: m.Version, Dep: m.BaseVersion, File: m.File, SHA: m.SHA256, Bytes: m.Bytes,
						MinApp: m.MinAppVersionCode, PublishedAt: m.PublishedAt, Notes: m.Notes,
					})
				} else {
					hdSpec.Versions = append(hdSpec.Versions, packAdminMeta{Version: e.Name()})
				}
			}
		}
	}
	renderPackCard(&b, "hd", hdSpec, h.csrf)

	// ---- 访问控制说明 ----
	b.WriteString(`<section class="card wide"><h2>访问控制与统计口径</h2><dl class="kv">` +
		`<dt>身份策略</dt><dd>` + esc(h.identityPolicyText()) + `</dd>` +
		`<dt>授权方式</dt><dd>客户端本地校园登录仅作入口门槛；服务端逐次校验设备凭据（<code>Authorization: Bearer &lt;device token&gt;</code>）与封禁状态；不上传学校密码、Cookie 或学号。</dd>` +
		`<dt>端点</dt><dd><code>/v1/campus-map/base/latest.json</code> · <code>/v1/campus-map/base/{version}/{file}</code> · <code>/v1/campus-map/oblique-hd/latest.json</code> · <code>/v1/campus-map/oblique-hd/{version}/{file}</code>（GET/HEAD；Range/If-Range/304/206/416/426/429/503）</dd>` +
		`<dt>口径说明</dt><dd>下载授权请求数只反映鉴权与请求次数，<strong>不能当作成功下载人数</strong>；同一用户可能多次检查清单、分段续传或重复失败。X-Accel 发送的流量以 Nginx access log 为准。真实地图分发开关默认关闭，需维护者确认分发权限后再开启。</dd></dl></section>`)
	h.render(w, "/map", "查看基础地图与高清扩展包的发布清单、校验状态、版本回滚与下载授权统计", b.String())
	return nil
}

func (h *Handler) identityPolicyText() string {
	if h.cfg.HDIdentityProvider == "test-tokens" && !h.cfg.IsProduction() && h.cfg.HDTestMode {
		return "测试令牌（test-tokens，仅非生产联调；生产拒绝启动）"
	}
	if h.cfg.HDIdentityProvider == "deny" {
		return "拒绝全部（deny；地图包接口恒定 503）"
	}
	return "设备凭据（device-token）+ 封禁校验；测试身份提供方在生产被拒绝"
}

func (h *Handler) verifyPack(root, version, file, sha string, base bool) string {
	var p string
	var ok bool
	if base {
		_, p, _, ok = campusmap.BaseResolveFile(root, version, file)
	} else {
		_, p, _, ok = campusmap.ResolveFile(root, version, file)
	}
	if !ok {
		return "bad"
	}
	sum, err := fileSHA256(p)
	if err != nil || !strings.EqualFold(sum, sha) {
		return "bad"
	}
	return "ok"
}

func packPrefix(pack string) string { return pack }

func renderPackCard(b *strings.Builder, pack string, s packCardSpec, csrf string) {
	b.WriteString(`<section class="card wide"><h2>` + esc(s.Name) + `</h2><dl class="kv">`)
	if s.Meta == nil {
		if s.Root == "" {
			b.WriteString(`<dt>存储</dt><dd><span class="bad">未配置 ` + esc(s.StoreEnv) + `：接口返回 503 ` + esc(packPrefix(pack)+"_store_unconfigured") + `</span></dd>`)
		} else {
			b.WriteString(`<dt>发布状态</dt><dd><span class="bad">未发布或 latest.json 无效</span></dd>`)
		}
	} else {
		m := s.Meta
		state := `<span class="ok">已启用</span>`
		if !s.Enabled {
			state = `<span class="bad">已关闭（` + esc(s.SwitchEnv) + `=0，接口返回 503 ` + esc(s.DisabledTxt) + `）</span>`
		}
		b.WriteString(`<dt>启用状态</dt><dd>` + state + `</dd>`)
		b.WriteString(`<dt>当前版本</dt><dd><code>` + esc(m.Version) + `</code></dd>`)
		b.WriteString(`<dt>数据大小</dt><dd>` + esc(fmtBytes(m.Bytes)) + `（<code>` + fmt.Sprint(m.Bytes) + `</code> 字节）</dd>`)
		if s.Verify == "ok" {
			b.WriteString(`<dt>文件校验</dt><dd><span class="ok">文件大小与 SHA-256 校验通过</span></dd>`)
		} else if s.Verify == "bad" {
			b.WriteString(`<dt>文件校验</dt><dd><span class="bad">文件缺失、大小不符或 SHA-256 不一致</span></dd>`)
		}
		b.WriteString(`<dt>数据版本 / schema</dt><dd>` + esc(m.Extra) + `</dd>`)
		b.WriteString(`<dt>资源依赖</dt><dd><code>` + esc(m.Dep) + `</code></dd>`)
		b.WriteString(`<dt>最低 App versionCode</dt><dd>` + fmt.Sprint(m.MinApp) + `</dd>`)
		b.WriteString(`<dt>文件</dt><dd><code>` + esc(m.File) + `</code></dd>`)
		b.WriteString(`<dt>SHA-256</dt><dd><code>` + esc(m.SHA) + `</code></dd>`)
		b.WriteString(`<dt>构建 / 发布时间</dt><dd>` + esc(orDash(m.BuiltAt)) + ` · ` + esc(orDash(m.PublishedAt)) + `</dd>`)
		if m.Notes != "" {
			b.WriteString(`<dt>更新说明</dt><dd>` + esc(m.Notes) + `</dd>`)
		}
		b.WriteString(`<dt>分发方式</dt><dd>` + esc(m.Distribution) + `（仅受控接口，不进入公开静态目录）</dd>`)
	}
	b.WriteString(`<dt>私有目录</dt><dd><code>` + esc(orDash(s.Root)) + `</code></dd>`)
	b.WriteString(`<dt>Nginx 内部前缀</dt><dd><code>` + esc(orDash(s.Accel)) + `</code></dd>`)
	b.WriteString(`<dt>下载端点</dt><dd><code>` + esc(s.LatestAPI) + `</code> · <code>` + esc(s.FileAPI) + `</code></dd></dl>`)
	b.WriteString(s.Stats)

	if len(s.Versions) > 0 && s.Meta != nil {
		b.WriteString(`<h3 style="margin-top:14px">已存储版本与回滚</h3>`)
		b.WriteString(`<table class="table"><thead><tr><th>版本</th><th>依赖</th><th>大小</th><th>发布时间</th><th>操作</th></tr></thead><tbody>`)
		for _, v := range s.Versions {
			b.WriteString(`<tr><td><code>` + esc(v.Version) + `</code>`)
			if v.Version == s.Meta.Version {
				b.WriteString(` <span class="ok">当前</span>`)
			}
			b.WriteString(`</td><td>` + esc(orDash(v.Dep)) + `</td><td>` + esc(fmtBytes(v.Bytes)) + `</td><td>` + esc(orDash(v.PublishedAt)) + `</td><td>`)
			if v.Version != s.Meta.Version && v.File != "" {
				b.WriteString(`<form method="post" action="../admin/map/rollback" data-confirm="确认将 ` + esc(s.Name) + ` 的 latest.json 回滚到 ` + esc(v.Version) + `？旧版本文件会保留。">` +
					`<input type="hidden" name="csrf" value="` + esc(csrf) + `"><input type="hidden" name="pack" value="` + esc(pack) + `">` +
					`<input type="hidden" name="version" value="` + esc(v.Version) + `"><button type="submit">回滚到此版本</button></form>`)
			} else {
				b.WriteString(`—`)
			}
			b.WriteString(`</td></tr>`)
		}
		b.WriteString(`</tbody></table>`)
	} else if len(s.Versions) > 0 {
		b.WriteString(`<h3 style="margin-top:14px">已存储目录</h3><p class="sub">` + esc(fmt.Sprint(len(s.Versions))) + ` 个版本目录，latest.json 无效时无法回滚。</p>`)
	}
	b.WriteString(`</section>`)
}

func packStatsBlock(name string, st monitor.PackStats) string {
	var b strings.Builder
	b.WriteString(`<h3 style="margin-top:14px">下载授权 / 请求统计（` + esc(name) + `，仅进程启动以来）</h3><dl class="kv">`)
	rows := [][2]string{
		{"清单请求", fmt.Sprint(st.ManifestRequests)},
		{"清单已授权响应（200/304）", fmt.Sprint(st.ManifestAuthorized)},
		{"清单未授权（401）", fmt.Sprint(st.ManifestUnauthorized)},
		{"清单被拒绝（403）", fmt.Sprint(st.ManifestForbidden)},
		{"清单未发布/未找到（404）", fmt.Sprint(st.ManifestNotFound)},
		{"清单需升级（426）", fmt.Sprint(st.ManifestUpgradeRequired)},
		{"清单限流（429）", fmt.Sprint(st.ManifestRateLimited)},
		{"清单开关关闭（503）", fmt.Sprint(st.ManifestDisabled)},
		{"文件请求", fmt.Sprint(st.FileRequests)},
		{"文件完整响应（200）", fmt.Sprint(st.FileAuthorized200)},
		{"文件分段响应（206）", fmt.Sprint(st.FilePartial206)},
		{"文件未修改（304）", fmt.Sprint(st.FileNotModified304)},
		{"文件未授权（401）", fmt.Sprint(st.FileUnauthorized401)},
		{"文件被拒绝（403）", fmt.Sprint(st.FileForbidden403)},
		{"文件不存在（404）", fmt.Sprint(st.FileNotFound404)},
		{"文件区间无效（416）", fmt.Sprint(st.FileRange416)},
		{"文件需升级（426）", fmt.Sprint(st.FileUpgradeRequired426)},
		{"文件限流（429）", fmt.Sprint(st.FileRateLimited429)},
		{"文件开关关闭（503）", fmt.Sprint(st.FileDisabled503)},
		{"Nginx X-Accel 委托请求", fmt.Sprint(st.XAccelDelegatedRequests)},
		{"Go 直发字节（未启用 X-Accel 时）", fmt.Sprint(st.GoDirectBytes)},
	}
	for _, kv := range rows {
		b.WriteString(`<dt>` + esc(kv[0]) + `</dt><dd>` + esc(kv[1]) + `</dd>`)
	}
	b.WriteString(`</dl><p class="sub">` + esc(st.NginxTrafficNote) + ` 授权请求计数不等于成功下载人数。</p>`)
	return b.String()
}

func fmtBytes(n int64) string {
	if n <= 0 {
		return "—"
	}
	return fmt.Sprintf("%.2f MB", float64(n)/(1024*1024))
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
			{"SELECT COUNT(*) FROM review_tasks t WHERE t.status='pending' AND (t.target_type!='tag' OR EXISTS (SELECT 1 FROM cat_photo_tags rt WHERE rt.tag_id=t.target_id AND rt.status='pending'))", &pendingTasks},
			{"SELECT COUNT(*) FROM appeals WHERE status='pending'", &pendingAppeals},
			{"SELECT COUNT(*) FROM media_cleanup", &cleanupJobs},
			{"SELECT COUNT(*) FROM suggestions WHERE status='pending'", &suggestions},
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

// HandleAppealReject processes POST /admin/appeals/reject.
func (h *Handler) HandleAppealReject(ctx context.Context, form map[string][]string) {
	if !h.csrfOK(form) {
		return
	}
	_ = h.cats.AdminRejectAppeal(ctx, first(form, "id"))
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
