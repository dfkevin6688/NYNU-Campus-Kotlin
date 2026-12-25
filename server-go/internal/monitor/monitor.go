// Package monitor implements lightweight in-process business monitoring for the
// Go backend. It uses fixed-size ring buffers, per-minute buckets and
// bounded route labels; it never stores request bodies, query strings, tokens,
// passwords, cookies, student ids, feedback text, photo data or locations.
// Monitoring is bounded far below the 10 MiB budget and can be disabled with
// NYNU_MONITOR_ENABLED=0.
package monitor

import (
	"math"
	"os"
	"runtime"
	runtimemetrics "runtime/metrics"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unsafe"
)

const (
	// MaxRoutes bounds the number of distinct normalized route labels.
	MaxRoutes = 128
	// MinuteBuckets covers 24 hours of per-minute request/status history.
	MinuteBuckets = 1440
	// DurationSamples is the global recent latency window (P50/P95/P99).
	DurationSamples = 2048
	// RouteDurationSamples is the per-route recent latency window.
	RouteDurationSamples = 256
	// UploadDurationSamples is the recent image-upload latency window.
	UploadDurationSamples = 256
	// RecentErrorSlots bounds the recent anomalies ring.
	RecentErrorSlots = 24
	// RPSWindowSeconds is the sliding window for current RPS.
	RPSWindowSeconds = 10
	maxSampleMs      = 600_000 // 10 minutes cap per sample (uint32 ms)
)

// Normalized route labels for special routes.
const (
	RouteHDLatest      = "/v1/campus-map/oblique-hd/latest.json"
	RouteHDFile        = "/v1/campus-map/oblique-hd/{version}/{file}"
	RouteHDOther       = "/v1/campus-map/oblique-hd/other"
	RouteBaseLatest    = "/v1/campus-map/base/latest.json"
	RouteBaseFile      = "/v1/campus-map/base/{version}/{file}"
	RouteBaseOther     = "/v1/campus-map/base/other"
	RouteV1Photos      = "/v1/cats/photos"
	RouteV1AdminImport = "/v1/admin/import"
	RouteV2Photos      = "/v2/mimi/photos"
	RouteOther         = "other"
)

var v2Ops = map[string]bool{
	"device": true, "catalog": true, "updates": true, "detail": true, "gallery": true,
	"ranking": true, "vote": true, "photo/original": true, "photo/preview": true,
	"photo/like": true, "photos": true, "submissions": true, "photo/cancel": true,
	"photo/tag": true, "note": true, "appeals": true, "appeals/cancel": true,
	"review/next": true, "review/references": true, "review/vote": true,
	"admin/cat": true, "admin/photo/identities": true, "admin/photo/delete": true,
	"admin/cover": true,
}

var v1Routes = map[string]bool{
	"/v1/update": true, "/v1/kotlin/update": true, "/v1/rules": true,
	"/v1/stats": true, "/v1/feedback": true, "/v1/suggestions": true,
	"/v1/suggestions/cancel": true, "/v1/suggestions/mine": true, "/v1/error-report": true, "/v1/device": true,
	"/v1/cats/photos": true, "/v1/cats/submissions": true, "/v1/cats/photo/cancel": true,
	"/v1/cats/note": true, "/v1/cats/catalog": true, "/v1/cats/updates": true,
	"/v1/cats/photo": true, "/v1/cats/preview": true, "/v1/cats/photo/delete": true,
	"/v1/cats/like": true, "/v1/cats/gallery": true, "/v1/appeals": true,
	"/v1/appeals/cancel": true, "/v1/review/next": true, "/v1/review/vote": true,
	"/v1/cats/photo/tag": true, "/v1/admin/photo/identities": true,
	"/v1/admin/import": true, "/v1/admin/preview": true, "/v1/admin/cover": true,
	"/v1/cats/ranking": true, "/v1/cats/vote": true, "/v1/admin/cat": true,
	"/v1/reviews/references": true,
}

var adminPages = map[string]bool{
	"/admin": true, "/admin/feedback": true, "/admin/courses": true, "/admin/devices": true,
	"/admin/errors": true, "/admin/photos": true, "/admin/cats": true, "/admin/reviews": true,
	"/admin/appeals": true, "/admin/changes": true, "/admin/update": true, "/admin/map": true,
	"/admin/health": true,
}

var adminForms = map[string]bool{
	"/admin/review": true, "/admin/device": true, "/admin/appeals/cancel": true,
	"/admin/cat": true, "/admin/photo": true,
}

// NormalizeRoute maps a request method/path to a bounded route label. Dynamic
// identifiers (photo ids, cat ids, HD versions/files, static file names) are
// collapsed so cardinality stays bounded (MaxRoutes) and no identifier leaks
// into metrics.
func NormalizeRoute(method, path string) string {
	if path == "" {
		return RouteOther
	}
	if path == "/healthz" || path == "/readyz" || path == "/admin/monitor.json" {
		return path
	}
	if strings.HasPrefix(path, "/v1/campus-map/oblique-hd") {
		if path == "/v1/campus-map/oblique-hd/latest.json" {
			return RouteHDLatest
		}
		rest := strings.TrimPrefix(path, "/v1/campus-map/oblique-hd/")
		parts := strings.Split(rest, "/")
		if len(parts) == 2 && validHDVersion(parts[0]) && validHDFile(parts[1]) {
			return RouteHDFile
		}
		return RouteHDOther
	}
	if strings.HasPrefix(path, "/v1/campus-map/base") {
		if path == "/v1/campus-map/base/latest.json" {
			return RouteBaseLatest
		}
		rest := strings.TrimPrefix(path, "/v1/campus-map/base/")
		parts := strings.Split(rest, "/")
		if len(parts) == 2 && validHDVersion(parts[0]) && validHDFile(parts[1]) {
			return RouteBaseFile
		}
		return RouteBaseOther
	}
	if strings.HasPrefix(path, "/v2/mimi/") {
		op := strings.TrimPrefix(path, "/v2/mimi/")
		if v2Ops[op] {
			return "/v2/mimi/" + op
		}
		return "/v2/mimi/other"
	}
	if strings.HasPrefix(path, "/v1/") {
		if v1Routes[path] {
			return path
		}
		return "/v1/other"
	}
	if strings.HasPrefix(path, "/admin/static/") {
		return "/admin/static/{file}"
	}
	if strings.HasPrefix(path, "/admin/media/thumb/") {
		return "/admin/media/thumb/{photo_id}"
	}
	if adminPages[path] || adminForms[path] {
		return path
	}
	if strings.HasPrefix(path, "/admin") {
		return "/admin/other"
	}
	if strings.HasPrefix(path, "/nynu/media/") {
		rest := strings.TrimPrefix(path, "/nynu/media/")
		kind := strings.SplitN(rest, "/", 2)[0]
		switch kind {
		case "view", "browse", "covers":
			return "/nynu/media/" + kind + "/{file}"
		default:
			return "/nynu/media/other"
		}
	}
	return RouteOther
}

func validHDVersion(s string) bool {
	if len(s) < 1 || len(s) > 64 {
		return false
	}
	for i, r := range s {
		if (r >= 'A' && r <= 'Z') || (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9') || r == '.' || r == '_' || r == '-' {
			if i == 0 && (r == '.' || r == '_' || r == '-') {
				return false
			}
			continue
		}
		return false
	}
	return true
}

func validHDFile(s string) bool {
	if len(s) < 1 || len(s) > 96 {
		return false
	}
	for _, r := range s {
		if (r >= 'A' && r <= 'Z') || (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9') || r == '.' || r == '_' || r == '-' {
			continue
		}
		return false
	}
	return true
}

// IsImageUploadRoute reports whether a normalized route is a photo upload.
func IsImageUploadRoute(route string) bool {
	return route == RouteV2Photos || route == RouteV1Photos || route == RouteV1AdminImport
}

type minuteBucket struct {
	minute                           int64
	requests, s2xx, s3xx, s4xx, s5xx int64
}

type secondBucket struct {
	sec   int64
	count int64
}

type routeStat struct {
	requests, s2xx, s3xx, s4xx, s5xx int64
	sumNs                            int64
	ring                             [RouteDurationSamples]uint32
	pos, n                           int
}

type uploadStat struct {
	uploads, success, fail int64
	sumNs                  int64
	ring                   [UploadDurationSamples]uint32
	pos, n                 int
}

type hdStats struct {
	ManifestRequests        int64  `json:"manifest_requests"`
	ManifestAuthorized      int64  `json:"manifest_authorized"`
	ManifestUnauthorized    int64  `json:"manifest_unauthorized"`
	ManifestForbidden       int64  `json:"manifest_forbidden"`
	ManifestNotFound        int64  `json:"manifest_not_found"`
	ManifestUpgradeRequired int64  `json:"manifest_upgrade_required"`
	ManifestRateLimited     int64  `json:"manifest_rate_limited"`
	ManifestDisabled        int64  `json:"manifest_disabled"`
	ManifestOther           int64  `json:"manifest_other"`
	FileRequests            int64  `json:"file_requests"`
	FileAuthorized200       int64  `json:"file_authorized_200"`
	FilePartial206          int64  `json:"file_partial_206"`
	FileNotModified304      int64  `json:"file_not_modified_304"`
	FileUnauthorized401     int64  `json:"file_unauthorized_401"`
	FileForbidden403        int64  `json:"file_forbidden_403"`
	FileNotFound404         int64  `json:"file_not_found_404"`
	FileUpgradeRequired426  int64  `json:"file_upgrade_required_426"`
	FileRateLimited429      int64  `json:"file_rate_limited_429"`
	FileDisabled503         int64  `json:"file_disabled_503"`
	FileRange416            int64  `json:"file_range_not_satisfiable_416"`
	FileOther               int64  `json:"file_other"`
	XAccelDelegatedRequests int64  `json:"xaccel_delegated_requests"`
	GoDirectBytes           int64  `json:"go_direct_bytes"`
	NginxTrafficNote        string `json:"nginx_traffic_note"`
}

// PackStats is the exported view of the map pack request counters.
type PackStats = hdStats

// ErrorEvent is a bounded, privacy-safe anomaly record (no request payload).
type ErrorEvent struct {
	Time   string `json:"time"`
	Route  string `json:"route"`
	Status int    `json:"status"`
	Kind   string `json:"kind"`
}

// Metrics is the per-server monitoring store.
type Metrics struct {
	mu      sync.Mutex
	enabled bool
	start   time.Time

	totalRequests int64
	totalDurNs    int64
	totalS2xx     int64
	totalS3xx     int64
	totalS4xx     int64
	totalS5xx     int64

	minutes [MinuteBuckets]minuteBucket
	seconds [60]secondBucket
	durRing [DurationSamples]uint32
	durPos  int
	durN    int

	routes    map[string]*routeStat
	uploads   uploadStat
	hd        hdStats
	base      hdStats
	recentErr [RecentErrorSlots]ErrorEvent
	recentPos int
	recentN   int

	activeJobs  atomic.Int64
	waitingJobs atomic.Int64
	panics      atomic.Int64
}

type buildInfo struct{ version, buildTime string }

var buildInfoVal atomic.Value

func init() {
	buildInfoVal.Store(buildInfo{version: "dev", buildTime: "unknown"})
}

// SetBuildInfo records the service version/build time for snapshots.
func SetBuildInfo(version, buildTime string) {
	if strings.TrimSpace(version) == "" {
		version = "dev"
	}
	if strings.TrimSpace(buildTime) == "" {
		buildTime = "unknown"
	}
	buildInfoVal.Store(buildInfo{version: version, buildTime: buildTime})
}

// New creates a monitor instance. When enabled is false every recorder is a no-op.
func New(enabled bool) *Metrics {
	return &Metrics{enabled: enabled, start: time.Now(), routes: map[string]*routeStat{}}
}

// Enabled reports whether metric recording is active.
func (m *Metrics) Enabled() bool { return m != nil && m.enabled }

// StartTime returns the process/service start time.
func (m *Metrics) StartTime() time.Time { return m.start }

func sampleMs(d time.Duration) uint32 {
	ms := d.Milliseconds()
	if ms < 0 {
		ms = 0
	}
	if ms > maxSampleMs {
		ms = maxSampleMs
	}
	return uint32(ms)
}

func pushRing(buf []uint32, pos, n *int, v uint32) {
	buf[*pos] = v
	*pos = (*pos + 1) % len(buf)
	if *n < len(buf) {
		*n++
	}
}

func (m *Metrics) addMinuteLocked(now time.Time, status int) {
	minute := now.Unix() / 60
	b := &m.minutes[int(minute%MinuteBuckets)]
	if b.minute != minute {
		*b = minuteBucket{minute: minute}
	}
	b.requests++
	switch {
	case status >= 500:
		b.s5xx++
		m.totalS5xx++
	case status >= 400:
		b.s4xx++
		m.totalS4xx++
	case status >= 300:
		b.s3xx++
		m.totalS3xx++
	default:
		b.s2xx++
		m.totalS2xx++
	}
	sec := now.Unix()
	sb := &m.seconds[int(sec%60)]
	if sb.sec != sec {
		*sb = secondBucket{sec: sec}
	}
	sb.count++
}

func (m *Metrics) addRecentLocked(now time.Time, route string, status int, kind string) {
	m.recentErr[m.recentPos] = ErrorEvent{Time: now.Format(time.RFC3339), Route: route, Status: status, Kind: kind}
	m.recentPos = (m.recentPos + 1) % RecentErrorSlots
	if m.recentN < RecentErrorSlots {
		m.recentN++
	}
}

// RecordHTTP records one completed HTTP request. route must already be a
// bounded normalized label (see NormalizeRoute).
func (m *Metrics) RecordHTTP(route string, status int, dur time.Duration, bytes int64) {
	if !m.Enabled() {
		return
	}
	if route == "" {
		route = RouteOther
	}
	if len(route) > 96 {
		route = RouteOther
	}
	now := time.Now()
	m.mu.Lock()
	m.totalRequests++
	m.totalDurNs += dur.Nanoseconds()
	m.addMinuteLocked(now, status)
	pushRing(m.durRing[:], &m.durPos, &m.durN, sampleMs(dur))
	st := m.routes[route]
	if st == nil {
		if route != RouteOther && len(m.routes) >= MaxRoutes-1 {
			route = RouteOther
			st = m.routes[route]
		}
		if st == nil {
			st = &routeStat{}
			m.routes[route] = st
		}
	}
	st.requests++
	st.sumNs += dur.Nanoseconds()
	switch {
	case status >= 500:
		st.s5xx++
	case status >= 400:
		st.s4xx++
	case status >= 300:
		st.s3xx++
	default:
		st.s2xx++
	}
	pushRing(st.ring[:], &st.pos, &st.n, sampleMs(dur))
	if status >= 500 {
		m.addRecentLocked(now, route, status, "http_5xx")
	}
	m.mu.Unlock()
}

// RecordHD records an HD manifest/file request outcome.
func (m *Metrics) RecordHD(kind string, status int, delegated bool, goBytes int64) {
	if !m.Enabled() {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	recordPackStats(&m.hd, kind, status, delegated, goBytes)
}

// RecordBase records a base map manifest/file request outcome. These are
// authorization/request counters only: they must not be read as unique
// successful downloaders (one client may issue many probes and Range requests).
func (m *Metrics) RecordBase(kind string, status int, delegated bool, goBytes int64) {
	if !m.Enabled() {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	recordPackStats(&m.base, kind, status, delegated, goBytes)
}

// recordPackStats records a manifest/file request outcome. For file responses
// delegated to Nginx (X-Accel-Redirect), bytes written by Go is zero and the
// actual transfer is explicitly not observable here.
func recordPackStats(dst *hdStats, kind string, status int, delegated bool, goBytes int64) {
	if kind == "manifest" {
		dst.ManifestRequests++
		switch status {
		case 200, 304:
			dst.ManifestAuthorized++
		case 401:
			dst.ManifestUnauthorized++
		case 403:
			dst.ManifestForbidden++
		case 404:
			dst.ManifestNotFound++
		case 426:
			dst.ManifestUpgradeRequired++
		case 429:
			dst.ManifestRateLimited++
		case 503:
			dst.ManifestDisabled++
		default:
			dst.ManifestOther++
		}
		return
	}
	dst.FileRequests++
	switch status {
	case 200:
		dst.FileAuthorized200++
	case 206:
		dst.FilePartial206++
	case 304:
		dst.FileNotModified304++
	case 401:
		dst.FileUnauthorized401++
	case 403:
		dst.FileForbidden403++
	case 404:
		dst.FileNotFound404++
	case 426:
		dst.FileUpgradeRequired426++
	case 429:
		dst.FileRateLimited429++
	case 503:
		dst.FileDisabled503++
	case 416:
		dst.FileRange416++
	default:
		dst.FileOther++
	}
	if delegated {
		if status == 200 || status == 206 {
			dst.XAccelDelegatedRequests++
		}
	} else if status == 200 || status == 206 {
		if goBytes > 0 {
			dst.GoDirectBytes += goBytes
		}
	}
}

// RecordImageUpload records one photo upload attempt and its end-to-end
// request duration (decode/resize/derive/store).
func (m *Metrics) RecordImageUpload(route string, status int, dur time.Duration) {
	if !m.Enabled() {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	m.uploads.uploads++
	if status >= 200 && status < 300 {
		m.uploads.success++
	} else {
		m.uploads.fail++
	}
	m.uploads.sumNs += dur.Nanoseconds()
	pushRing(m.uploads.ring[:], &m.uploads.pos, &m.uploads.n, sampleMs(dur))
}

// RecordPanic records a recovered handler panic (no message/stack is stored).
func (m *Metrics) RecordPanic(route string) {
	if !m.Enabled() {
		return
	}
	if route == "" {
		route = RouteOther
	}
	m.panics.Add(1)
	m.mu.Lock()
	m.addRecentLocked(time.Now(), route, 500, "panic")
	m.mu.Unlock()
}

// ImageJobQueued adjusts the number of image jobs waiting for a worker slot.
func (m *Metrics) ImageJobQueued(delta int64) {
	if !m.Enabled() {
		return
	}
	m.waitingJobs.Add(delta)
}

// ImageJobActive adjusts the number of image jobs currently holding a worker slot.
func (m *Metrics) ImageJobActive(delta int64) {
	if !m.Enabled() {
		return
	}
	m.activeJobs.Add(delta)
}

// Classes counts HTTP status classes since process start.
type Classes struct {
	S2xx int64 `json:"s2xx"`
	S3xx int64 `json:"s3xx"`
	S4xx int64 `json:"s4xx"`
	S5xx int64 `json:"s5xx"`
}

// Latency contains cumulative average and recent-window quantiles (mi, null=no data).
type Latency struct {
	AvgMs *float64 `json:"avg_ms"`
	P50Ms *float64 `json:"p50_ms"`
	P95Ms *float64 `json:"p95_ms"`
	P99Ms *float64 `json:"p99_ms"`
}

// RouteSnapshot is the per-route API performance row.
type RouteSnapshot struct {
	Route           string   `json:"route"`
	Requests        int64    `json:"requests"`
	S2xx            int64    `json:"s2xx"`
	S3xx            int64    `json:"s3xx"`
	S4xx            int64    `json:"s4xx"`
	S5xx            int64    `json:"s5xx"`
	ErrorRate       *float64 `json:"error_rate_pct"`
	ServerErrorRate *float64 `json:"server_error_rate_pct"`
	AvgMs           *float64 `json:"avg_ms"`
	P95Ms           *float64 `json:"p95_ms"`
}

// TrendPoint is one minute/hour bucket for the dashboard charts.
type TrendPoint struct {
	Bucket   int64 `json:"bucket"` // unix minute or unix hour
	Requests int64 `json:"requests"`
	S2xx     int64 `json:"s2xx"`
	S3xx     int64 `json:"s3xx"`
	S4xx     int64 `json:"s4xx"`
	S5xx     int64 `json:"s5xx"`
}

// Trend holds recent charts (last 60 minutes and last 24 hours).
type Trend struct {
	Minutes []TrendPoint `json:"minutes"`
	Hours   []TrendPoint `json:"hours"`
}

// UploadStats is the image upload / processing summary.
type UploadStats struct {
	Uploads     int64    `json:"uploads"`
	Success     int64    `json:"success"`
	Fail        int64    `json:"fail"`
	AvgMs       *float64 `json:"avg_ms"`
	P50Ms       *float64 `json:"p50_ms"`
	P95Ms       *float64 `json:"p95_ms"`
	ActiveJobs  int64    `json:"active_jobs"`
	WaitingJobs int64    `json:"waiting_jobs"`
}

// RuntimeSnapshot exposes native Go runtime state.
type RuntimeSnapshot struct {
	Version           string   `json:"version"`
	BuildTime         string   `json:"build_time"`
	GoVersion         string   `json:"go_version"`
	StartedAt         string   `json:"started_at"`
	UptimeSeconds     float64  `json:"uptime_seconds"`
	Goroutines        int      `json:"goroutines"`
	MetricsGoroutines uint64   `json:"runtime_metrics_goroutines"`
	HeapAllocMB       float64  `json:"heap_alloc_mb"`
	HeapInuseMB       float64  `json:"heap_inuse_mb"`
	HeapSysMB         float64  `json:"heap_sys_mb"`
	HeapObjectsMB     float64  `json:"heap_objects_mb"`
	GCCount           uint32   `json:"gc_count"`
	GCPauseTotalMs    float64  `json:"gc_pause_total_ms"`
	ProcessRSSMB      *float64 `json:"process_rss_mb"`
	NumCPU            int      `json:"num_cpu"`
	GOMAXPROCS        int      `json:"gomaxprocs"`
	Panics            int64    `json:"panics"`
}

// Snapshot is the JSON-safe view consumed by the admin console.
type Snapshot struct {
	Enabled          bool            `json:"enabled"`
	StartedAt        string          `json:"started_at"`
	UptimeSeconds    float64         `json:"uptime_seconds"`
	CurrentRPS       float64         `json:"current_rps"`
	RPSWindowSeconds int             `json:"rps_window_seconds"`
	Requests5m       int64           `json:"requests_5m"`
	Requests1h       int64           `json:"requests_1h"`
	Requests24h      int64           `json:"requests_24h"`
	TotalRequests    int64           `json:"total_requests"`
	Classes          Classes         `json:"classes"`
	Latency          Latency         `json:"latency"`
	LatencyWindow    int             `json:"latency_sample_window"`
	Routes           []RouteSnapshot `json:"routes"`
	Trend            Trend           `json:"trend"`
	HD               hdStats         `json:"hd"`
	Base             hdStats         `json:"base"`
	Image            UploadStats     `json:"image"`
	Runtime          RuntimeSnapshot `json:"runtime"`
	RecentErrors     []ErrorEvent    `json:"recent_errors"`
}

func round1(v float64) float64 {
	if math.IsNaN(v) || math.IsInf(v, 0) {
		return 0
	}
	return math.Round(v*10) / 10
}

func ptr(v float64) *float64 {
	r := round1(v)
	return &r
}

func quantile(samples []uint32, q float64) *float64 {
	n := len(samples)
	if n == 0 {
		return nil
	}
	vals := make([]float64, n)
	for i, v := range samples {
		vals[i] = float64(v)
	}
	sort.Float64s(vals)
	idx := int(math.Ceil(q*float64(n))) - 1
	if idx < 0 {
		idx = 0
	}
	if idx >= n {
		idx = n - 1
	}
	return ptr(vals[idx])
}

func avgPtr(sumNs, count int64) *float64 {
	if count <= 0 {
		return nil
	}
	return ptr(float64(sumNs) / 1e6 / float64(count))
}

func ringSamples(ring []uint32, n int) []uint32 {
	if n <= 0 {
		return nil
	}
	if n > len(ring) {
		n = len(ring)
	}
	out := make([]uint32, n)
	copy(out, ring[:n])
	return out
}

// Snapshot builds a consistent point-in-time view. When monitoring is
// disabled it returns Enabled=false with no fabricated statistics (runtime
// metadata remains available for the health page).
func (m *Metrics) Snapshot() Snapshot {
	now := time.Now()
	bi, _ := buildInfoVal.Load().(buildInfo)
	snap := Snapshot{Enabled: false}
	if m == nil || !m.enabled {
		snap.Runtime = runtimeSnapshot(now, time.Time{}, bi, 0)
		snap.StartedAt = ""
		return snap
	}
	m.mu.Lock()
	start := m.start
	snap.Enabled = true
	snap.StartedAt = start.Format(time.RFC3339)
	snap.UptimeSeconds = round1(now.Sub(start).Seconds())
	snap.TotalRequests = m.totalRequests
	snap.Classes = Classes{S2xx: m.totalS2xx, S3xx: m.totalS3xx, S4xx: m.totalS4xx, S5xx: m.totalS5xx}
	if m.totalRequests > 0 {
		snap.Latency.AvgMs = ptr(float64(m.totalDurNs) / 1e6 / float64(m.totalRequests))
	}
	ds := ringSamples(m.durRing[:], m.durN)
	snap.LatencyWindow = DurationSamples
	snap.Latency.P50Ms = quantile(ds, 0.50)
	snap.Latency.P95Ms = quantile(ds, 0.95)
	snap.Latency.P99Ms = quantile(ds, 0.99)

	nowSec := now.Unix()
	nowMin := nowSec / 60
	nowHour := nowSec / 3600
	last10 := int64(0)
	for i := range m.seconds {
		sb := &m.seconds[i]
		if sb.sec > nowSec-RPSWindowSeconds && sb.sec <= nowSec {
			last10 += sb.count
		}
	}
	windowSec := float64(RPSWindowSeconds)
	if up := now.Sub(start).Seconds(); up < windowSec {
		if up < 1 {
			windowSec = 1
		} else {
			windowSec = up
		}
	}
	snap.RPSWindowSeconds = RPSWindowSeconds
	snap.CurrentRPS = round1(float64(last10) / windowSec)

	var req5, req1h, req24 int64
	for i := range m.minutes {
		b := &m.minutes[i]
		if b.minute <= 0 {
			continue
		}
		diff := nowMin - b.minute
		if diff < 0 || diff >= MinuteBuckets {
			continue
		}
		req24 += b.requests
		if diff < 60 {
			req1h += b.requests
		}
		if diff < 5 {
			req5 += b.requests
		}
	}
	snap.Requests5m, snap.Requests1h, snap.Requests24h = req5, req1h, req24

	// minute trend (last 60 minutes, ascending)
	minutes := make([]TrendPoint, 0, 60)
	for min := nowMin - 59; min <= nowMin; min++ {
		pt := TrendPoint{Bucket: min}
		if min >= 0 {
			b := m.minutes[int(min%MinuteBuckets)]
			if b.minute == min {
				pt.Requests, pt.S2xx, pt.S3xx, pt.S4xx, pt.S5xx = b.requests, b.s2xx, b.s3xx, b.s4xx, b.s5xx
			}
		}
		minutes = append(minutes, pt)
	}
	hours := make([]TrendPoint, 0, 24)
	for h := nowHour - 23; h <= nowHour; h++ {
		hp := TrendPoint{Bucket: h}
		startMin := h * 60
		for off := int64(0); off < 60; off++ {
			b := m.minutes[int((startMin+off)%MinuteBuckets)]
			if b.minute == startMin+off {
				hp.Requests += b.requests
				hp.S2xx += b.s2xx
				hp.S3xx += b.s3xx
				hp.S4xx += b.s4xx
				hp.S5xx += b.s5xx
			}
		}
		hours = append(hours, hp)
	}
	snap.Trend = Trend{Minutes: minutes, Hours: hours}

	routes := make([]RouteSnapshot, 0, len(m.routes))
	for name, st := range m.routes {
		rs := RouteSnapshot{Route: name, Requests: st.requests, S2xx: st.s2xx, S3xx: st.s3xx, S4xx: st.s4xx, S5xx: st.s5xx}
		if st.requests > 0 {
			rs.ErrorRate = ptr(float64(st.s4xx+st.s5xx) * 100 / float64(st.requests))
			rs.ServerErrorRate = ptr(float64(st.s5xx) * 100 / float64(st.requests))
		}
		rs.AvgMs = avgPtr(st.sumNs, st.requests)
		rs.P95Ms = quantile(ringSamples(st.ring[:], st.n), 0.95)
		routes = append(routes, rs)
	}
	sort.Slice(routes, func(i, j int) bool { return routes[i].Requests > routes[j].Requests })
	snap.Routes = routes

	up := UploadStats{Uploads: m.uploads.uploads, Success: m.uploads.success, Fail: m.uploads.fail}
	up.AvgMs = avgPtr(m.uploads.sumNs, m.uploads.uploads)
	samples := ringSamples(m.uploads.ring[:], m.uploads.n)
	up.P50Ms = quantile(samples, 0.50)
	up.P95Ms = quantile(samples, 0.95)
	up.ActiveJobs = m.activeJobs.Load()
	up.WaitingJobs = m.waitingJobs.Load()
	if up.ActiveJobs < 0 {
		up.ActiveJobs = 0
	}
	if up.WaitingJobs < 0 {
		up.WaitingJobs = 0
	}
	snap.Image = up

	hd := m.hd
	hd.NginxTrafficNote = "Nginx 通过 X-Accel-Redirect 直接发送的文件流量不在 Go 进程可见范围，需以 Nginx access log 为准（不可得时显示暂无数据）；go_direct_bytes 仅统计未启用 X-Accel 时 Go 实际写出的字节，不等于完整下载流量。"
	snap.HD = hd
	base := m.base
	base.NginxTrafficNote = "授权/请求计数不等于成功下载人数或完整下载流量；X-Accel 发送的文件流量以 Nginx access log 为准，go_direct_bytes 仅统计未启用 X-Accel 时 Go 实际写出的字节。"
	snap.Base = base

	errs := make([]ErrorEvent, 0, m.recentN)
	for i := 0; i < m.recentN; i++ {
		idx := (m.recentPos - 1 - i + RecentErrorSlots*2) % RecentErrorSlots
		errs = append(errs, m.recentErr[idx])
	}
	snap.RecentErrors = errs
	panicCount := m.panics.Load()
	m.mu.Unlock()

	snap.Runtime = runtimeSnapshot(now, start, bi, panicCount)
	return snap
}

// MemoryEstimateBytes reports the fixed storage footprint of the monitor
// (including bounded route table) without scanning.
func (m *Metrics) MemoryEstimateBytes() int64 {
	if m == nil {
		return 0
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	return int64(unsafe.Sizeof(*m)) + int64(len(m.routes))*(int64(unsafe.Sizeof(routeStat{}))+96)
}

func runtimeSnapshot(now, start time.Time, bi buildInfo, panics int64) RuntimeSnapshot {
	var ms runtime.MemStats
	runtime.ReadMemStats(&ms)
	var goroutinesFromMetrics uint64
	var heapObjectsBytes uint64
	samples := []runtimemetrics.Sample{
		{Name: "/sched/goroutines:goroutines"},
		{Name: "/memory/classes/heap/objects:bytes"},
	}
	runtimemetrics.Read(samples)
	if samples[0].Value.Kind() == runtimemetrics.KindUint64 {
		goroutinesFromMetrics = samples[0].Value.Uint64()
	}
	if samples[1].Value.Kind() == runtimemetrics.KindUint64 {
		heapObjectsBytes = samples[1].Value.Uint64()
	}
	rs := RuntimeSnapshot{
		Version: bi.version, BuildTime: bi.buildTime, GoVersion: runtime.Version(),
		Goroutines: runtime.NumGoroutine(), MetricsGoroutines: goroutinesFromMetrics,
		HeapAllocMB:   round1(float64(ms.HeapAlloc) / (1024 * 1024)),
		HeapInuseMB:   round1(float64(ms.HeapInuse) / (1024 * 1024)),
		HeapSysMB:     round1(float64(ms.HeapSys) / (1024 * 1024)),
		HeapObjectsMB: round1(float64(heapObjectsBytes) / (1024 * 1024)),
		GCCount:       ms.NumGC, GCPauseTotalMs: round1(float64(ms.PauseTotalNs) / 1e6),
		NumCPU: runtime.NumCPU(), GOMAXPROCS: runtime.GOMAXPROCS(0), Panics: panics,
	}
	if !start.IsZero() {
		rs.StartedAt = start.Format(time.RFC3339)
		rs.UptimeSeconds = round1(now.Sub(start).Seconds())
	}
	if rss, ok := processRSSMB(); ok {
		rs.ProcessRSSMB = ptr(rss)
	}
	return rs
}

func processRSSMB() (float64, bool) {
	raw, err := os.ReadFile("/proc/self/status")
	if err != nil {
		return 0, false
	}
	for _, line := range strings.Split(string(raw), "\n") {
		if strings.HasPrefix(line, "VmRSS:") {
			fields := strings.Fields(line)
			if len(fields) >= 2 {
				if kb, err := strconv.ParseFloat(fields[1], 64); err == nil && kb >= 0 {
					return kb / 1024.0, true
				}
			}
		}
	}
	return 0, false
}
