package admin

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/media"
	"nynu-campus/server-go/internal/monitor"
)

type mediaDirInfo struct {
	Name  string `json:"name"`
	Files int    `json:"files"`
	Bytes int64  `json:"bytes"`
}

type mediaGroupInfo struct {
	Files int   `json:"files"`
	Bytes int64 `json:"bytes"`
}

type mediaMonitorData struct {
	Encoder media.WebPBackendInfo     `json:"encoder"`
	Dirs    []mediaDirInfo            `json:"dirs"`
	Groups  map[string]mediaGroupInfo `json:"groups"`
}

type databaseMonitorData struct {
	Path         string         `json:"path"`
	FileBytes    *int64         `json:"file_bytes"`
	WALBytes     *int64         `json:"wal_bytes"`
	Pools        database.Stats `json:"pools"`
	SQLiteBusy   int64          `json:"sqlite_busy"`
	SQLiteLocked int64          `json:"sqlite_locked"`
}

// MonitorData assembles the admin-only monitoring snapshot. It never runs an
// expensive SQLite check on refresh: DB/WAL sizes come from os.Stat, pool
// counters from database/sql Stats(), conflicts from in-process counters and
// backup status from the small status file written by cmd/backup.
func (h *Handler) MonitorData(ctx context.Context) map[string]any {
	var snap monitor.Snapshot
	if h.mon != nil {
		snap = h.mon.Snapshot()
	} else {
		snap = monitor.New(false).Snapshot()
	}
	out := map[string]any{
		"generated_at": time.Now().Format(time.RFC3339),
		"monitor":      snap,
		"database":     h.databaseMonitorData(),
		"media":        h.mediaMonitorData(),
		"backup":       h.backupMonitorData(),
	}
	return out
}

func (h *Handler) databaseMonitorData() databaseMonitorData {
	d := databaseMonitorData{Path: h.db.Path()}
	if info, err := os.Stat(h.db.Path()); err == nil && info.Mode().IsRegular() {
		n := info.Size()
		d.FileBytes = &n
	}
	if info, err := os.Stat(h.db.Path() + "-wal"); err == nil && info.Mode().IsRegular() {
		n := info.Size()
		d.WALBytes = &n
	}
	d.Pools = h.db.PoolStats()
	d.SQLiteBusy, d.SQLiteLocked = h.db.ConflictCounts()
	return d
}

func (h *Handler) mediaMonitorData() mediaMonitorData {
	out := mediaMonitorData{
		Encoder: media.WebPBackend(),
		Dirs:    make([]mediaDirInfo, 0, 8),
		Groups:  map[string]mediaGroupInfo{},
	}
	dirNames := []string{"original", "thumb", "view", "browse", "covers", "cover-sources", "pending/view", "pending/browse"}
	byDir := map[string]mediaDirInfo{}
	for _, name := range dirNames {
		info := mediaDirInfo{Name: name}
		entries, err := os.ReadDir(filepath.Join(h.media.Dir, filepath.FromSlash(name)))
		if err == nil {
			for _, e := range entries {
				if e.IsDir() {
					continue
				}
				if fi, ierr := e.Info(); ierr == nil {
					info.Files++
					info.Bytes += fi.Size()
				}
			}
		}
		out.Dirs = append(out.Dirs, info)
		byDir[name] = info
	}
	addGroup := func(group string, names ...string) {
		total := mediaGroupInfo{}
		for _, n := range names {
			if info, ok := byDir[n]; ok {
				total.Files += info.Files
				total.Bytes += info.Bytes
			}
		}
		out.Groups[group] = total
	}
	addGroup("originals", "original")
	addGroup("thumbs", "thumb")
	addGroup("public_derived", "view", "browse", "covers")
	addGroup("cover_sources", "cover-sources")
	addGroup("pending", "pending/view", "pending/browse")
	return out
}

func (h *Handler) backupMonitorData() map[string]any {
	path := os.Getenv("NYNU_BACKUP_STATUS_FILE")
	if path == "" {
		path = filepath.Join(filepath.Dir(h.db.Path()), "backup-status.json")
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		return map[string]any{"available": false, "message": "暂无备份记录（未找到状态文件）"}
	}
	var status map[string]any
	if err := json.Unmarshal(raw, &status); err != nil {
		return map[string]any{"available": false, "message": "备份状态文件无法解析（暂无数据）"}
	}
	status["available"] = true
	if ok, known := status["backup_ok"].(bool); known {
		status["ok"] = ok && status["verify_ok"] != false && status["integrity"] != "failed"
		status["last_success_at"] = status["backup_at"]
	}
	status["source"] = path
	return status
}

// monitorPanelHTML renders the reusable monitoring panel placeholder; admin.js
// fills it from <root>/monitor.json (authenticated, same-origin).
func (h *Handler) monitorPanelHTML(page string, compact bool) string {
	root := "admin"
	if page != "" {
		root = "../admin"
	}
	sub := "轻量进程内指标 · 仅管理员可见 · 不记录令牌/密码/请求体/图片内容 · 统计起始于服务启动（重启清零）"
	if compact {
		sub = "轻量进程内指标 · 仅管理员可见 · 重启清零"
	}
	return `<section class="card wide monitor-panel" data-monitor-root data-monitor-url="` + esc(root) + `/monitor.json" data-monitor-compact="` + map[bool]string{true: "1", false: "0"}[compact] + `" aria-live="polite">` +
		`<div class="section-head"><div><h2>业务监控</h2><p class="sub">` + esc(sub) + `</p></div>` +
		`<div class="monitor-tools"><span class="monitor-updated" data-monitor-updated>尚未刷新</span>` +
		`<button type="button" class="button quiet" data-monitor-refresh>手动刷新</button></div></div>` +
		`<div class="monitor-body" data-monitor-body><p class="empty">正在加载监控数据…</p></div></section>`
}

func formatBytes(b int64) string {
	if b < 0 {
		return "暂无数据"
	}
	const unit = 1024
	if b < unit {
		return fmt.Sprintf("%d B", b)
	}
	div, exp := int64(unit), 0
	for n := b / unit; n >= unit && exp < 4; n /= unit {
		div *= unit
		exp++
	}
	return fmt.Sprintf("%.1f %cB", float64(b)/float64(div), "KMGTP"[exp])
}
