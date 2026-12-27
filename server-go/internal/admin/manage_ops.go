package admin

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"nynu-campus/server-go/internal/update"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"time"
)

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
