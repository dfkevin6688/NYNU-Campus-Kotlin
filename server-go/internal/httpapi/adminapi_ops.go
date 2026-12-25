package httpapi

import (
	"bufio"
	"crypto/x509"
	"encoding/json"
	"encoding/pem"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"
)

// ---- shared safe file helpers -------------------------------------------------

func adminReadSmallFile(path string, max int64) ([]byte, bool) {
	if path == "" {
		return nil, false
	}
	info, err := os.Stat(path)
	if err != nil || !info.Mode().IsRegular() || info.Size() > max {
		return nil, false
	}
	raw, err := os.ReadFile(path)
	if err != nil || int64(len(raw)) > max {
		return nil, false
	}
	return raw, true
}

func (s *Server) adminBackupStatus() map[string]any {
	path := strings.TrimSpace(os.Getenv("NYNU_BACKUP_STATUS_FILE"))
	if path == "" {
		path = filepath.Join(filepath.Dir(s.cfg.DBPath), "backup-status.json")
	}
	raw, ok := adminReadSmallFile(path, 65536)
	if !ok {
		return nil
	}
	var parsed map[string]any
	if json.Unmarshal(raw, &parsed) != nil {
		return nil
	}
	return parsed
}

func (s *Server) adminCertInfo() map[string]any {
	path := strings.TrimSpace(s.cfg.TLSCertPath)
	if path == "" && s.cfg.PublicOrigin != nil {
		if host := s.cfg.PublicOrigin.Hostname(); host != "" && host != "localhost" {
			path = filepath.Join("/etc/letsencrypt/live", host, "fullchain.pem")
		}
	}
	out := map[string]any{"not_after": nil, "days_left": nil, "renew_timer": nil}
	if path != "" {
		raw, ok := adminReadSmallFile(path, 1024*1024)
		if ok {
			if block, _ := pem.Decode(raw); block != nil && block.Type == "CERTIFICATE" {
				if cert, err := x509.ParseCertificate(block.Bytes); err == nil {
					days := int(time.Until(cert.NotAfter).Hours() / 24)
					out["not_after"] = cert.NotAfter.UTC().Format(time.RFC3339)
					out["days_left"] = days
					out["subject_cn"] = cert.Subject.CommonName
				}
			}
		}
	}
	// certbot.timer presence (read-only check; never exposes paths).
	for _, p := range []string{
		"/etc/systemd/system/timers.target.wants/certbot.timer",
		"/lib/systemd/system/certbot.timer",
	} {
		if _, err := os.Lstat(p); err == nil {
			out["renew_timer"] = "certbot.timer"
			break
		}
	}
	return out
}

// ---- GET /admin/api/backups ---------------------------------------------------

type adminBackupManifest struct {
	FormatVersion int    `json:"format_version"`
	CreatedAt     string `json:"created_at"`
	DBSHA256      string `json:"db_sha256"`
	DBBytes       int64  `json:"db_bytes"`
	TotalBytes    int64  `json:"total_bytes"`
	FileCount     int    `json:"file_count"`
	PhotoCount    int    `json:"photo_count"`
	OriginalCount int    `json:"original_count"`
	OriginalBytes int64  `json:"original_bytes"`
}

func (s *Server) adminGetBackups(w http.ResponseWriter, r *http.Request) {
	dir := strings.TrimSpace(s.cfg.BackupDir)
	items := make([]map[string]any, 0)
	keep := 14
	if v, err := strconv.Atoi(strings.TrimSpace(os.Getenv("NYNU_BACKUP_KEEP"))); err == nil && v >= 1 && v <= 1000 {
		keep = v
	}
	latest := ""
	if dir != "" {
		if raw, ok := adminReadSmallFile(filepath.Join(dir, "latest.txt"), 256); ok {
			latest = strings.TrimSpace(string(raw))
		}
		if entries, err := os.ReadDir(dir); err == nil {
			for _, e := range entries {
				if !e.IsDir() || !strings.HasPrefix(e.Name(), "backup-") || strings.HasSuffix(e.Name(), ".partial") {
					continue
				}
				item := map[string]any{
					"name": e.Name(), "created_at": "", "bytes": int64(0),
					"integrity_ok": false, "is_latest": e.Name() == latest,
				}
				mf, err := os.Open(filepath.Join(dir, e.Name(), "backup-manifest.json"))
				if err == nil {
					var m adminBackupManifest
					dec := json.NewDecoder(bufio.NewReader(mf))
					derr := dec.Decode(&m)
					_ = mf.Close()
					if derr == nil && m.FormatVersion > 0 && m.CreatedAt != "" && len(m.DBSHA256) == 64 {
						info, _ := os.Stat(filepath.Join(dir, e.Name(), "service.sqlite3"))
						item["created_at"] = m.CreatedAt
						item["bytes"] = m.TotalBytes
						item["original_count"] = m.OriginalCount
						item["original_bytes"] = m.OriginalBytes
						item["integrity_scope"] = "metadata_only"
						item["photos"] = m.PhotoCount
						item["files"] = m.FileCount
						item["integrity_ok"] = info != nil && info.Mode().IsRegular() && info.Size() == m.DBBytes
					}
				}
				if item["created_at"] == "" {
					if info, err := e.Info(); err == nil {
						item["created_at"] = info.ModTime().UTC().Format(time.RFC3339)
					}
				}
				items = append(items, item)
			}
		}
	}
	// Newest first by created_at then name.
	for i := 1; i < len(items); i++ {
		for j := i; j > 0; j-- {
			a := items[j-1]["created_at"].(string) + items[j-1]["name"].(string)
			b := items[j]["created_at"].(string) + items[j]["name"].(string)
			if a >= b {
				break
			}
			items[j-1], items[j] = items[j], items[j-1]
		}
	}
	if len(items) > 0 && latest == "" {
		items[0]["is_latest"] = true
	}
	adminAPIJSON(w, 200, map[string]any{"keep": keep, "items": items})
}

// ---- GET /admin/api/ops/deployment -------------------------------------------

func (s *Server) adminGetDeployment(w http.ResponseWriter, r *http.Request) {
	deployment := map[string]any{
		"current_version": "", "service_active": true, "nginx_active": nil, "nginx_version": nil,
		"releases": []map[string]any{}, "backup_timer": nil, "certificate": s.adminCertInfo(),
		"updated_at": adminNow(),
	}
	root := strings.TrimSpace(s.cfg.AppRoot)
	if root != "" {
		cur := ""
		if target, err := os.Readlink(filepath.Join(root, "current")); err == nil {
			cur = filepath.Base(strings.TrimSpace(target))
			deployment["current_version"] = cur
		}
		releases := make([]map[string]any, 0)
		if entries, err := os.ReadDir(filepath.Join(root, "releases")); err == nil {
			for _, e := range entries {
				if !e.IsDir() {
					continue
				}
				item := map[string]any{"version": e.Name(), "deployed_at": "", "current": e.Name() == cur, "notes": nil}
				if info, err := e.Info(); err == nil {
					item["deployed_at"] = info.ModTime().UTC().Format(time.RFC3339)
				}
				if raw, ok := adminReadSmallFile(filepath.Join(root, "releases", e.Name(), "notes.txt"), 512); ok {
					item["notes"] = strings.TrimSpace(string(raw))
				} else if raw, ok := adminReadSmallFile(filepath.Join(root, "releases", e.Name(), "release-notes.txt"), 512); ok {
					item["notes"] = strings.TrimSpace(string(raw))
				}
				releases = append(releases, item)
			}
		}
		// Sort newest deployed_at first.
		for i := 1; i < len(releases); i++ {
			for j := i; j > 0; j-- {
				if releases[j-1]["deployed_at"].(string) >= releases[j]["deployed_at"].(string) {
					break
				}
				releases[j-1], releases[j] = releases[j], releases[j-1]
			}
		}
		deployment["releases"] = releases
	}
	// Backup timer/status: read-only symlink checks; never runs systemctl or any shell.
	active := false
	for _, p := range []string{
		"/etc/systemd/system/timers.target.wants/nynu-backup.timer",
		"/lib/systemd/system/nynu-backup.timer",
	} {
		if _, err := os.Lstat(p); err == nil {
			active = true
			break
		}
	}
	var last any
	if st := s.adminBackupStatus(); st != nil {
		if v, ok := st["backup_at"].(string); ok && v != "" {
			last = v
		}
	}
	deployment["backup_timer"] = map[string]any{"active": active, "next": nil, "last": last}
	adminAPIJSON(w, 200, deployment)
}

// ---- GET /admin/api/ops/cert --------------------------------------------------

func (s *Server) adminGetCert(w http.ResponseWriter, r *http.Request) {
	adminAPIJSON(w, 200, s.adminCertInfo())
}

// ---- GET /admin/api/ops/health ------------------------------------------------

func adminParseMemInfo() map[string]any {
	f, err := os.Open("/proc/meminfo")
	if err != nil {
		return nil
	}
	defer f.Close()
	out := map[string]any{}
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		line := sc.Text()
		i := strings.IndexByte(line, ':')
		if i <= 0 {
			continue
		}
		key := line[:i]
		fields := strings.Fields(strings.TrimSpace(line[i+1:]))
		if len(fields) == 0 {
			continue
		}
		n, err := strconv.ParseInt(fields[0], 10, 64)
		if err != nil {
			continue
		}
		switch key {
		case "MemTotal":
			out["total_bytes"] = n * 1024
		case "MemAvailable":
			out["available_bytes"] = n * 1024
		case "SwapTotal":
			out["swap_total_bytes"] = n * 1024
		case "SwapFree":
			out["swap_free_bytes"] = n * 1024
		}
	}
	if v, ok := out["total_bytes"].(int64); ok {
		if a, ok2 := out["available_bytes"].(int64); ok2 {
			out["used_bytes"] = v - a
		}
	}
	if v, ok := out["swap_total_bytes"].(int64); ok {
		if free, ok2 := out["swap_free_bytes"].(int64); ok2 {
			out["swap_used_bytes"] = v - free
		}
	}
	return out
}

func adminParseUptime() map[string]any {
	raw, ok := adminReadSmallFile("/proc/uptime", 256)
	if !ok {
		return nil
	}
	fields := strings.Fields(string(raw))
	if len(fields) < 2 {
		return nil
	}
	up, err1 := strconv.ParseFloat(fields[0], 64)
	idle, err2 := strconv.ParseFloat(fields[1], 64)
	if err1 != nil || err2 != nil {
		return nil
	}
	return map[string]any{"uptime_seconds": up, "idle_seconds": idle}
}

func adminParseLoadAvg() map[string]any {
	raw, ok := adminReadSmallFile("/proc/loadavg", 256)
	if !ok {
		return nil
	}
	fields := strings.Fields(string(raw))
	if len(fields) < 4 {
		return nil
	}
	f := func(s string) any {
		v, err := strconv.ParseFloat(s, 64)
		if err != nil {
			return nil
		}
		return v
	}
	return map[string]any{"load1": f(fields[0]), "load5": f(fields[1]), "load15": f(fields[2])}
}

func adminParseNetDev() map[string]any {
	f, err := os.Open("/proc/net/dev")
	if err != nil {
		return nil
	}
	defer f.Close()
	var rx, tx uint64
	interfaces := 0
	sc := bufio.NewScanner(f)
	first := true
	for sc.Scan() {
		if first {
			first = false
			continue
		}
		line := sc.Text()
		i := strings.IndexByte(line, ':')
		if i < 0 {
			continue
		}
		name := strings.TrimSpace(line[:i])
		if name == "lo" {
			continue
		}
		fields := strings.Fields(line[i+1:])
		if len(fields) < 9 {
			continue
		}
		r, _ := strconv.ParseUint(fields[0], 10, 64)
		t, _ := strconv.ParseUint(fields[8], 10, 64)
		rx += r
		tx += t
		interfaces++
	}
	return map[string]any{"rx_bytes": rx, "tx_bytes": tx, "interfaces": interfaces}
}

func (s *Server) adminGetOpsHealth(w http.ResponseWriter, r *http.Request) {
	var ms runtime.MemStats
	runtime.ReadMemStats(&ms)
	uptime := time.Since(s.startedAt).Seconds()
	if up := adminParseUptime(); up != nil {
		uptime = up["uptime_seconds"].(float64)
	}
	out := map[string]any{
		"generated_at": adminNow(),
		"go": map[string]any{
			"version": runtime.Version(), "goos": runtime.GOOS, "goarch": runtime.GOARCH,
			"num_cpu": runtime.NumCPU(), "num_goroutine": runtime.NumGoroutine(),
			"heap_alloc_bytes": ms.HeapAlloc, "heap_sys_bytes": ms.HeapSys,
			"alloc_bytes": ms.Alloc, "sys_bytes": ms.Sys, "stack_inuse_bytes": ms.StackInuse,
			"num_gc": ms.NumGC, "gomaxprocs": runtime.GOMAXPROCS(0),
			"service_uptime_seconds": int64(time.Since(s.startedAt).Seconds()),
		},
		"uptime_seconds": uptime,
		"memory":         adminParseMemInfo(),
		"swap":           nil,
		"load":           adminParseLoadAvg(),
		"network":        adminParseNetDev(),
		"disk":           adminDiskUsage(filepath.Dir(s.cfg.DBPath)),
		"backup":         s.adminBackupStatus(),
		"certificate":    s.adminCertInfo(),
	}
	if mem, ok := out["memory"].(map[string]any); ok {
		out["swap"] = map[string]any{
			"total_bytes": mem["swap_total_bytes"], "free_bytes": mem["swap_free_bytes"],
			"used_bytes": mem["swap_used_bytes"],
		}
	}
	if mon := s.monitor.Snapshot(); mon.Enabled {
		out["service"] = map[string]any{
			"enabled": true, "started_at": mon.StartedAt, "uptime_seconds": mon.UptimeSeconds,
			"total_requests": mon.TotalRequests, "requests_5m": mon.Requests5m,
			"requests_1h": mon.Requests1h, "requests_24h": mon.Requests24h,
		}
	}
	adminAPIJSON(w, 200, out)
}

// ---- POST /admin/api/ops/... (controlled, locked by default) ------------------

func (s *Server) adminOpsAction(w http.ResponseWriter, r *http.Request, parts []string) {
	// No reliable restricted executor is configured in this build; refuse all
	// controlled operations rather than faking success. No shell is ever run.
	action := strings.Join(parts, "/")
	s.adminAudit(r, "ops.denied", map[string]any{"action": action})
	switch action {
	case "service/restart", "nginx/reload", "nginx/check":
		adminAPIErr(w, 403, "feature_disabled",
			"受控服务操作未启用：当前版本未配置受限执行器，请在服务器上人工执行")
	default:
		adminAPIErr(w, 404, "not_found", "route not found")
	}
}
