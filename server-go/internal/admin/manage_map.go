package admin

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"nynu-campus/server-go/internal/campusmap"
	"nynu-campus/server-go/internal/monitor"
	"os"
	"path/filepath"
	"strings"
)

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
