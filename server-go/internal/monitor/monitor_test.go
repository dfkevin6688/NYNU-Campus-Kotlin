package monitor

import (
	"fmt"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestNormalizeRouteBounded(t *testing.T) {
	// Dynamic HD version/file names collapse into one label.
	if got := NormalizeRoute("GET", "/v1/campus-map/oblique-hd/latest.json"); got != RouteHDLatest {
		t.Fatalf("latest route = %q", got)
	}
	for _, p := range []string{
		"/v1/campus-map/oblique-hd/2026.12/oblique-hd-2026.12.zip",
		"/v1/campus-map/oblique-hd/2027.01/another.pack",
	} {
		if got := NormalizeRoute("GET", p); got != RouteHDFile {
			t.Fatalf("%s -> %q, want %q", p, got, RouteHDFile)
		}
	}
	if got := NormalizeRoute("GET", "/v1/campus-map/oblique-hd/../../etc/passwd"); got != RouteHDOther {
		t.Fatalf("traversal path must map to HD other, got %q", got)
	}
	if got := NormalizeRoute("POST", "/v2/mimi/catalog"); got != "/v2/mimi/catalog" {
		t.Fatalf("v2 catalog = %q", got)
	}
	if got := NormalizeRoute("POST", "/v2/mimi/some-random-op-12345"); got != "/v2/mimi/other" {
		t.Fatalf("unknown v2 op = %q", got)
	}
	if got := NormalizeRoute("POST", "/v1/unknown/with/id/123"); got != "/v1/other" {
		t.Fatalf("unknown v1 = %q", got)
	}
	if got := NormalizeRoute("GET", "/admin/media/thumb/0123456789abcdef0123456789abcdef"); got != "/admin/media/thumb/{photo_id}" {
		t.Fatalf("thumb route = %q", got)
	}
	if got := NormalizeRoute("GET", "/admin/static/admin.js"); got != "/admin/static/{file}" {
		t.Fatalf("static route = %q", got)
	}
	if got := NormalizeRoute("GET", "/admin/health"); got != "/admin/health" {
		t.Fatalf("health page = %q", got)
	}
	if got := NormalizeRoute("GET", "/admin/monitor.json"); got != "/admin/monitor.json" {
		t.Fatalf("monitor endpoint = %q", got)
	}
	if got := NormalizeRoute("GET", "/admin/some-random"); got != "/admin/other" {
		t.Fatalf("unknown admin = %q", got)
	}
	if got := NormalizeRoute("GET", "/nynu/media/view/abc.def.webp"); got != "/nynu/media/view/{file}" {
		t.Fatalf("public media = %q", got)
	}
	if got := NormalizeRoute("GET", "/nynu/media/original/abc.jpg"); got != "/nynu/media/other" {
		t.Fatalf("private media path must not become a public media label: %q", got)
	}
	if got := NormalizeRoute("GET", "/totally/unknown/path/with/id"); got != RouteOther {
		t.Fatalf("unknown route = %q", got)
	}
	if got := NormalizeRoute("GET", ""); got != RouteOther {
		t.Fatalf("empty route = %q", got)
	}
	// Many dynamic IDs must never create unbounded labels.
	seen := map[string]bool{}
	for i := 0; i < 5000; i++ {
		p := fmt.Sprintf("/admin/media/thumb/%032x", i)
		r := NormalizeRoute("GET", p)
		if strings.Contains(r, fmt.Sprintf("%032x", i)) {
			t.Fatalf("route label leaked identifier: %q", r)
		}
		seen[r] = true
		if len(seen) > 8 {
			t.Fatalf("normalized route cardinality grew unexpectedly: %d", len(seen))
		}
	}
	if !IsImageUploadRoute(RouteV2Photos) || !IsImageUploadRoute(RouteV1Photos) || !IsImageUploadRoute(RouteV1AdminImport) {
		t.Fatalf("upload routes not recognised")
	}
	if IsImageUploadRoute("/v2/mimi/catalog") {
		t.Fatalf("catalog is not an image upload route")
	}
}

func TestRecordHTTPClassesQuantilesAndHistory(t *testing.T) {
	m := New(true)
	for i := 0; i < 10; i++ {
		m.RecordHTTP("/v2/mimi/catalog", 200, 10*time.Millisecond, 100)
	}
	for i := 0; i < 2; i++ {
		m.RecordHTTP("/v2/mimi/catalog", 404, 5*time.Millisecond, 10)
	}
	m.RecordHTTP("/v2/mimi/catalog", 500, 100*time.Millisecond, 20)
	s := m.Snapshot()
	if !s.Enabled || s.TotalRequests != 13 {
		t.Fatalf("total requests = %d enabled=%v", s.TotalRequests, s.Enabled)
	}
	if s.Classes.S2xx != 10 || s.Classes.S4xx != 2 || s.Classes.S5xx != 1 || s.Classes.S3xx != 0 {
		t.Fatalf("classes wrong: %+v", s.Classes)
	}
	wantAvg := (10*10.0 + 2*5.0 + 100.0) / 13.0
	if s.Latency.AvgMs == nil || *s.Latency.AvgMs < wantAvg-0.1 || *s.Latency.AvgMs > wantAvg+0.1 {
		t.Fatalf("avg latency = %v want ~%.1f", s.Latency.AvgMs, wantAvg)
	}
	if s.Latency.P50Ms == nil || s.Latency.P95Ms == nil || s.Latency.P99Ms == nil {
		t.Fatalf("quantiles must be present after requests: %+v", s.Latency)
	}
	if *s.Latency.P50Ms < 10 || *s.Latency.P50Ms > 10 {
		t.Fatalf("p50 should be 10ms, got %v", *s.Latency.P50Ms)
	}
	if *s.Latency.P99Ms < 100 || *s.Latency.P99Ms > 100 {
		t.Fatalf("p99 should be 100ms, got %v", *s.Latency.P99Ms)
	}
	if s.Requests5m != 13 || s.Requests1h != 13 || s.Requests24h != 13 {
		t.Fatalf("history windows wrong: %d %d %d", s.Requests5m, s.Requests1h, s.Requests24h)
	}
	if s.CurrentRPS <= 0 {
		t.Fatalf("current rps should be > 0")
	}
	if len(s.Trend.Minutes) != 60 || len(s.Trend.Hours) != 24 {
		t.Fatalf("trend lengths wrong: %d/%d", len(s.Trend.Minutes), len(s.Trend.Hours))
	}
	lastMinute := s.Trend.Minutes[len(s.Trend.Minutes)-1]
	if lastMinute.Requests != 13 || lastMinute.S5xx != 1 {
		t.Fatalf("latest minute trend wrong: %+v", lastMinute)
	}
	lastHour := s.Trend.Hours[len(s.Trend.Hours)-1]
	if lastHour.Requests != 13 {
		t.Fatalf("latest hour trend wrong: %+v", lastHour)
	}
	if len(s.Routes) != 1 {
		t.Fatalf("routes = %+v", s.Routes)
	}
	r := s.Routes[0]
	if r.Route != "/v2/mimi/catalog" || r.Requests != 13 || r.AvgMs == nil || r.P95Ms == nil || r.ErrorRate == nil {
		t.Fatalf("route snapshot wrong: %+v", r)
	}
	if *r.ErrorRate < 23.0 || *r.ErrorRate > 23.2 {
		t.Fatalf("error rate = %v (want 300/13)", *r.ErrorRate)
	}
	if len(s.RecentErrors) != 1 || s.RecentErrors[0].Status != 500 || s.RecentErrors[0].Kind != "http_5xx" {
		t.Fatalf("recent errors wrong: %+v", s.RecentErrors)
	}
	if s.Runtime.Version == "" || s.Runtime.GoVersion == "" || s.Runtime.Goroutines <= 0 {
		t.Fatalf("runtime snapshot incomplete: %+v", s.Runtime)
	}
}

func TestNoDataIsNullNotFakeZero(t *testing.T) {
	m := New(true)
	s := m.Snapshot()
	if !s.Enabled || s.TotalRequests != 0 {
		t.Fatalf("unexpected total: %+v", s)
	}
	if s.Latency.AvgMs != nil || s.Latency.P50Ms != nil || s.Latency.P95Ms != nil || s.Latency.P99Ms != nil {
		t.Fatalf("empty latency must be null, got %+v", s.Latency)
	}
	if len(s.Routes) != 0 || len(s.RecentErrors) != 0 {
		t.Fatalf("empty monitor should have no routes/errors")
	}
	if s.Image.AvgMs != nil || s.Image.P50Ms != nil || s.Image.P95Ms != nil {
		t.Fatalf("empty upload latency must be null")
	}
	if len(s.Trend.Minutes) != 60 || s.Trend.Minutes[0].Requests != 0 {
		t.Fatalf("empty trend should be 60 zero buckets, not fabricated requests")
	}
	// Disabled monitor records nothing and allocates no route data.
	d := New(false)
	d.RecordHTTP("/v2/mimi/catalog", 200, time.Millisecond, 1)
	d.RecordImageUpload(RouteV2Photos, 202, time.Millisecond)
	d.RecordHD("file", 200, false, 123)
	ds := d.Snapshot()
	if ds.Enabled || ds.TotalRequests != 0 || len(ds.Routes) != 0 || ds.Image.Uploads != 0 || ds.HD.FileRequests != 0 {
		t.Fatalf("disabled monitor must not record: %+v", ds)
	}
}

func TestImageHDQueueAndPanicMetrics(t *testing.T) {
	m := New(true)
	m.RecordImageUpload(RouteV2Photos, 202, 20*time.Millisecond)
	m.RecordImageUpload(RouteV2Photos, 202, 40*time.Millisecond)
	m.RecordImageUpload(RouteV2Photos, 429, 1*time.Millisecond)
	m.ImageJobQueued(1)
	m.ImageJobActive(1)
	m.RecordPanic(RouteV2Photos)
	s := m.Snapshot()
	if s.Image.Uploads != 3 || s.Image.Success != 2 || s.Image.Fail != 1 {
		t.Fatalf("upload counters wrong: %+v", s.Image)
	}
	if s.Image.AvgMs == nil || s.Image.P95Ms == nil {
		t.Fatalf("upload latency missing")
	}
	if s.Image.ActiveJobs != 1 || s.Image.WaitingJobs != 1 {
		t.Fatalf("queue gauges wrong: %+v", s.Image)
	}
	if s.Runtime.Panics != 1 {
		t.Fatalf("panic count = %d", s.Runtime.Panics)
	}
	if len(s.RecentErrors) != 1 || s.RecentErrors[0].Kind != "panic" {
		t.Fatalf("panic recent error missing: %+v", s.RecentErrors)
	}
	// HD manifest/status outcomes and Nginx-visible vs Go-direct bytes.
	m.RecordHD("manifest", 200, false, 0)
	m.RecordHD("manifest", 304, false, 0)
	m.RecordHD("manifest", 503, false, 0)
	m.RecordHD("manifest", 401, false, 0)
	m.RecordHD("file", 200, true, 0)     // delegated to Nginx
	m.RecordHD("file", 206, true, 0)     // delegated partial
	m.RecordHD("file", 200, false, 1024) // Go direct stream
	m.RecordHD("file", 401, false, 0)
	m.RecordHD("file", 403, false, 0)
	m.RecordHD("file", 416, false, 0)
	m.RecordHD("file", 429, false, 0)
	s = m.Snapshot()
	h := s.HD
	if h.ManifestRequests != 4 || h.ManifestAuthorized != 2 || h.ManifestDisabled != 1 || h.ManifestUnauthorized != 1 {
		t.Fatalf("manifest HD metrics wrong: %+v", h)
	}
	if h.FileRequests != 7 || h.FileAuthorized200 != 2 || h.FilePartial206 != 1 || h.FileUnauthorized401 != 1 ||
		h.FileForbidden403 != 1 || h.FileRange416 != 1 || h.FileRateLimited429 != 1 {
		t.Fatalf("file HD metrics wrong: %+v", h)
	}
	if h.XAccelDelegatedRequests != 2 || h.GoDirectBytes != 1024 {
		t.Fatalf("HD traffic split wrong: delegated=%d direct=%d", h.XAccelDelegatedRequests, h.GoDirectBytes)
	}
	if h.NginxTrafficNote == "" {
		t.Fatalf("missing Nginx traffic explanation")
	}
}

func TestConcurrentSafetyRouteCapAndMemoryBudget(t *testing.T) {
	m := New(true)
	const workers = 24
	const perWorker = 800
	statuses := []int{200, 200, 202, 400, 404, 500, 503}
	var wg sync.WaitGroup
	for w := 0; w < workers; w++ {
		wg.Add(1)
		go func(w int) {
			defer wg.Done()
			for i := 0; i < perWorker; i++ {
				route := NormalizeRoute("POST", fmt.Sprintf("/v2/mimi/catalog?x=%d", i)) // query never stored
				if i%5 == 0 {
					route = NormalizeRoute("GET", fmt.Sprintf("/v1/campus-map/oblique-hd/ver%d/file%d.zip", i, w))
				}
				if i%11 == 0 {
					route = fmt.Sprintf("/custom/dynamic/%d/%d", w, i) // would exceed cap if unbounded
				}
				m.RecordHTTP(route, statuses[(i+w)%len(statuses)], time.Duration(1+i%5)*time.Millisecond, int64(i))
				if i%9 == 0 {
					m.RecordImageUpload(RouteV2Photos, 202, time.Millisecond)
					m.ImageJobQueued(1)
					m.ImageJobQueued(-1)
				}
				if i%13 == 0 {
					m.RecordHD("file", 200, true, 0)
				}
			}
		}(w)
	}
	wg.Wait()
	s := m.Snapshot()
	want := int64(workers * perWorker)
	if s.TotalRequests != want {
		t.Fatalf("concurrent total = %d want %d", s.TotalRequests, want)
	}
	if len(s.Routes) > MaxRoutes {
		t.Fatalf("route cardinality %d exceeds MaxRoutes %d", len(s.Routes), MaxRoutes)
	}
	est := m.MemoryEstimateBytes()
	if est <= 0 || est > 10*1024*1024 {
		t.Fatalf("monitor memory estimate %d exceeds 10MiB budget", est)
	}
	t.Logf("routes=%d memory_estimate_bytes=%d", len(s.Routes), est)
	// Ensure all class totals add up to the recorded requests.
	if s.Classes.S2xx+s.Classes.S3xx+s.Classes.S4xx+s.Classes.S5xx != want {
		t.Fatalf("class totals %+v do not add to %d", s.Classes, want)
	}
}
