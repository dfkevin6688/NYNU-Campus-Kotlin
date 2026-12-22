package tests_test

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
)

type baseFixture struct {
	root, version, file, sha, etag string
	content                        []byte
}

func buildBasePack(t *testing.T, version string, size int) baseFixture {
	t.Helper()
	root := t.TempDir()
	file := "campus-map-base-" + version + ".zip"
	content := make([]byte, size)
	for i := range content {
		content[i] = byte((i*13 + 7) % 251)
	}
	if err := os.MkdirAll(filepath.Join(root, "versions", version), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "versions", version, file), content, 0o644); err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256(content)
	sha := hex.EncodeToString(sum[:])
	meta := map[string]any{
		"schema": 1, "kind": "nynu-campus-base-pack", "version": version, "schemaVersion": 1,
		"requires": "none", "minAppVersionCode": 5, "file": file, "bytes": len(content), "sha256": sha,
		"builtAt": "2026-12-22T00:00:00Z", "publishedAt": "2026-12-22T01:00:00Z",
		"notes": "首次发布基础地图", "distribution": "restricted",
		"downloadUrl": "/v1/campus-map/base/" + version + "/" + file,
	}
	raw, _ := json.Marshal(meta)
	if err := os.MkdirAll(filepath.Join(root, "manifests"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "manifests", version+".json"), raw, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "latest.json"), raw, 0o644); err != nil {
		t.Fatal(err)
	}
	mraw := sha256.Sum256(raw)
	return baseFixture{root: root, version: version, file: file, sha: sha, etag: `"` + hex.EncodeToString(mraw[:]) + `"`, content: content}
}

func TestBaseMapSwitchDefaultOffAndSeparateFromHD(t *testing.T) {
	fx := buildBasePack(t, "2026.12.22", 4096)
	auth := map[string]string{"Authorization": "Bearer campus-token-1234"}
	// Default config: base disabled even with valid store and provider.
	e := newEnv(t, func(o *envOpts) {
		o.baseDir = fx.root
		o.hdProvider = "test-tokens"
		o.identity = testIdentityProvider(t)
		o.hda = "/__nynu_hd_internal"
		o.baseAccel = "/__nynu_map_base_internal"
	})
	for _, tc := range []struct{ method, path string }{
		{"GET", "/v1/campus-map/base/latest.json"},
		{"HEAD", "/v1/campus-map/base/latest.json"},
		{"GET", "/v1/campus-map/base/" + fx.version + "/" + fx.file},
		{"GET", "/v1/campus-map/base/other/path"},
	} {
		r := e.do(tc.method, tc.path, nil, auth)
		if r.status != 503 {
			t.Fatalf("%s %s: want 503, got %d %s", tc.method, tc.path, r.status, r.body)
		}
		if tc.method != "HEAD" && !strings.Contains(string(r.body), "base_download_disabled") {
			t.Fatalf("%s %s: wrong error body %s", tc.method, tc.path, r.body)
		}
		if len(r.body) > 200 || r.header.Get("X-Accel-Redirect") != "" {
			t.Fatalf("%s %s leaked data/accel", tc.method, tc.path)
		}
		if r.header.Get("Cache-Control") != "private, no-store" || r.header.Get("Vary") != "Authorization" {
			t.Fatalf("pack headers wrong: %v", r.header)
		}
	}
	// Base switch on does not open HD, and HD switch on does not open base.
	e2 := newEnv(t, func(o *envOpts) {
		o.baseEnabled = true
		o.baseDir = fx.root
		o.hdProvider = "test-tokens"
		o.identity = testIdentityProvider(t)
	})
	r := e2.do("GET", "/v1/campus-map/base/latest.json", nil, auth)
	if r.status != 200 || !bytes.Equal(r.body, mustLatest(t, fx.root)) {
		t.Fatalf("base enabled should serve latest: %d %s", r.status, r.body)
	}
	r = e2.do("GET", "/v1/campus-map/oblique-hd/latest.json", nil, auth)
	if r.status != 503 || !strings.Contains(string(r.body), "hd_download_disabled") {
		t.Fatalf("HD must stay closed when only base enabled: %d %s", r.status, r.body)
	}
}

func mustLatest(t *testing.T, root string) []byte {
	t.Helper()
	raw, err := os.ReadFile(filepath.Join(root, "latest.json"))
	if err != nil {
		t.Fatal(err)
	}
	return raw
}

func TestBaseMapAuthRangeIfRangeAndXAccel(t *testing.T) {
	fx := buildBasePack(t, "2026.12.22", 5000)
	e := newEnv(t, func(o *envOpts) {
		o.baseEnabled = true
		o.baseDir = fx.root
		o.baseAccel = "/__nynu_map_base_internal"
		o.hdProvider = "device-token"
	})
	latest := "/v1/campus-map/base/latest.json"
	filePath := "/v1/campus-map/base/" + fx.version + "/" + fx.file

	// Missing / malformed / spoofed credentials -> 401, blocked -> 403.
	for name, hdr := range map[string]map[string]string{
		"no header":    nil,
		"not bearer":   {"Authorization": "Basic abc"},
		"short token":  {"Authorization": "Bearer short"},
		"self report":  {"X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "5", "X-Student-Id": "20230001"},
		"binding only": {"X-NYNU-Binding": "bind-" + strings.Repeat("a", 64)},
	} {
		r := e.do("GET", latest, nil, hdr)
		if r.status != 401 || !strings.Contains(string(r.body), "device_token_required") {
			t.Fatalf("%s: want 401 device_token_required, got %d %s", name, r.status, r.body)
		}
		if r.header.Get("WWW-Authenticate") != `Bearer realm="nynu-campus-map"` {
			t.Fatalf("%s: realm wrong: %v", name, r.header)
		}
	}
	// A syntactically valid installation token that has never been registered
	// (user never opened the Mimi module) is registered on first map request,
	// mirroring the other device-credential endpoints.
	freshToken := "bind-" + strings.Repeat("b", 64)
	freshAuth := map[string]string{
		"Authorization":  "Bearer " + freshToken,
		"X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "6", "X-NYNU-Channel": "release",
	}
	if n := e.queryInt("SELECT COUNT(*) FROM devices WHERE device_hash=?", hashToken(freshToken)); n != 0 {
		t.Fatalf("fresh device should not exist before first request: %d", n)
	}
	if r := e.do("GET", latest, nil, freshAuth); r.status != 200 {
		t.Fatalf("unregistered valid token should auto-register: %d %s", r.status, r.body)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM devices WHERE device_hash=? AND status='active' AND client_package='cn.nynu.campus'", hashToken(freshToken)); n != 1 {
		t.Fatalf("fresh device row should be active with client package, got %d", n)
	}
	// Once blocked, the same token is rejected with 403 (auto-registration never unblocks).
	e.exec("UPDATE devices SET status='blocked' WHERE device_hash=?", hashToken(freshToken))
	if r := e.do("GET", latest, nil, freshAuth); r.status != 403 || !strings.Contains(string(r.body), "device_blocked") {
		t.Fatalf("blocked fresh device should be 403: %d %s", r.status, r.body)
	}
	r := e.do("GET", latest, nil, map[string]string{"Authorization": "Bearer " + blockToken})
	if r.status != 403 || !strings.Contains(string(r.body), "device_blocked") {
		t.Fatalf("blocked device should be 403: %d %s", r.status, r.body)
	}
	if r = e.do("HEAD", latest, nil, nil); r.status != 401 {
		t.Fatalf("HEAD without auth should be 401: %d", r.status)
	}
	// Unknown subpath must still authorize first.
	if r = e.do("GET", "/v1/campus-map/base/anything/else", nil, nil); r.status != 401 {
		t.Fatalf("unknown subpath without auth must be 401: %d", r.status)
	}
	if r = e.do("POST", latest, []byte("{}"), nil); r.status != 405 {
		t.Fatalf("POST should be 405: %d", r.status)
	}

	auth := map[string]string{"Authorization": "Bearer " + userToken}
	r = e.do("GET", latest, nil, auth)
	if r.status != 200 || r.header.Get("Etag") != fx.etag {
		t.Fatalf("latest wrong: %d etag=%s want %s", r.status, r.header.Get("Etag"), fx.etag)
	}
	if r = e.do("GET", latest, nil, map[string]string{"Authorization": "Bearer " + userToken, "If-None-Match": fx.etag}); r.status != 304 {
		t.Fatalf("If-None-Match should be 304: %d", r.status)
	}
	r = e.do("HEAD", latest, nil, auth)
	if r.status != 200 || len(r.body) != 0 {
		t.Fatalf("HEAD latest wrong: %d len=%d", r.status, len(r.body))
	}

	// File: full non-range response delegated via X-Accel, no Go body bytes.
	r = e.do("GET", filePath, nil, auth)
	if r.status != 200 || len(r.body) != 0 || r.header.Get("X-Accel-Redirect") != "/__nynu_map_base_internal/versions/"+fx.version+"/"+fx.file {
		t.Fatalf("base accel GET wrong: %d len=%d hdr=%v", r.status, len(r.body), r.header)
	}
	if r.header.Get("Etag") != `"`+fx.sha+`"` || r.header.Get("Accept-Ranges") != "bytes" ||
		r.header.Get("Content-Disposition") != `attachment; filename="campus-map-base.zip"` ||
		r.header.Get("Cache-Control") != "private, no-store" || r.header.Get("Vary") != "Authorization" {
		t.Fatalf("base file headers wrong: %v", r.header)
	}
	// Bounded Range: streamed directly by Go so the strong ETag survives to the client.
	r = e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=0-99"})
	if r.status != 206 || len(r.body) != 100 || r.header.Get("Content-Range") != "bytes 0-99/5000" ||
		r.header.Get("Etag") != `"`+fx.sha+`"` || r.header.Get("X-Accel-Redirect") != "" {
		t.Fatalf("base bounded range wrong: %d len=%d %v", r.status, len(r.body), r.header)
	}
	// If-Range: exact strong match -> 206; weak/mismatch -> full 200 even with Range.
	strong := `"` + fx.sha + `"`
	r = e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=10-19", "If-Range": strong})
	if r.status != 206 || r.header.Get("Content-Range") != "bytes 10-19/5000" {
		t.Fatalf("base If-Range match should 206: %d %v", r.status, r.header)
	}
	r = e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=10-19", "If-Range": "W/" + strong})
	if r.status != 200 {
		t.Fatalf("weak If-Range must send full 200: %d", r.status)
	}
	// 416 with Content-Range bytes */total.
	for _, rng := range []string{"bytes=5000-", "bytes=9-2", "bytes=0-1,3-4", "items=0-1"} {
		r = e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": rng})
		if r.status != 416 || r.header.Get("Content-Range") != "bytes */5000" {
			t.Fatalf("range %q should be 416: %d cr=%s", rng, r.status, r.header.Get("Content-Range"))
		}
	}
	// 304 on file with matching ETag.
	if r = e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "If-None-Match": strong}); r.status != 304 {
		t.Fatalf("file 304 expected: %d", r.status)
	}
	// 404s and traversal.
	for _, p := range []string{
		"/v1/campus-map/base/" + fx.version + "/other.zip",
		"/v1/campus-map/base/2099.01/" + fx.file,
		"/v1/campus-map/base/" + fx.version + "/..%2F..%2Fetc%2Fpasswd",
	} {
		if r = e.do("GET", p, nil, auth); r.status != 404 {
			t.Fatalf("%s should be 404: %d", p, r.status)
		}
	}
	// Version gate -> 426.
	r = e.do("GET", latest, nil, map[string]string{
		"Authorization": "Bearer " + userToken, "X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "0",
	})
	if r.status != 426 || !strings.Contains(string(r.body), "upgrade_required") {
		t.Fatalf("version gate should be 426: %d %s", r.status, r.body)
	}
}

func TestBaseMapDirectServingWithoutAccelAndStoreErrors(t *testing.T) {
	fx := buildBasePack(t, "2026.12.22", 5000)
	e := newEnv(t, func(o *envOpts) {
		o.baseEnabled = true
		o.baseDir = fx.root
		o.hdProvider = "device-token"
	})
	auth := map[string]string{"Authorization": "Bearer " + userToken}
	filePath := "/v1/campus-map/base/" + fx.version + "/" + fx.file
	// No accel prefix: Go streams the file with exact Content-Length and Range support.
	r := e.do("GET", filePath, nil, auth)
	if r.status != 200 || !bytes.Equal(r.body, fx.content) || r.header.Get("X-Accel-Redirect") != "" {
		t.Fatalf("direct GET wrong: %d len=%d", r.status, len(r.body))
	}
	r = e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=100-199"})
	if r.status != 206 || !bytes.Equal(r.body, fx.content[100:200]) || r.header.Get("Content-Range") != "bytes 100-199/5000" {
		t.Fatalf("direct range wrong: %d len=%d cr=%s", r.status, len(r.body), r.header.Get("Content-Range"))
	}
	r = e.do("HEAD", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=0-9"})
	if r.status != 206 || len(r.body) != 0 || r.header.Get("Content-Range") != "bytes 0-9/5000" {
		t.Fatalf("direct HEAD range wrong: %d len=%d", r.status, len(r.body))
	}

	// Unconfigured store -> 503 base_store_unconfigured.
	e2 := newEnv(t, func(o *envOpts) { o.baseEnabled = true; o.hdProvider = "device-token" })
	if r = e2.do("GET", "/v1/campus-map/base/latest.json", nil, auth); r.status != 503 || !strings.Contains(string(r.body), "base_store_unconfigured") {
		t.Fatalf("unconfigured store should be 503: %d %s", r.status, r.body)
	}
	// Tampered pack (size mismatch) -> 404 not_published, no bytes.
	e3 := newEnv(t, func(o *envOpts) { o.baseEnabled = true; o.baseDir = fx.root; o.hdProvider = "device-token" })
	if err := os.WriteFile(filepath.Join(fx.root, "versions", fx.version, fx.file), append(fx.content, 1), 0o644); err != nil {
		t.Fatal(err)
	}
	if r = e3.do("GET", "/v1/campus-map/base/latest.json", nil, auth); r.status != 404 || !strings.Contains(string(r.body), "not_published") {
		t.Fatalf("tampered base pack should be 404: %d %s", r.status, r.body)
	}
	// Invalid manifest (downloadUrl outside controlled path) -> 404 not_published.
	fx2 := buildBasePack(t, "2026.12.22", 5000)
	p := filepath.Join(fx2.root, "latest.json")
	raw, _ := os.ReadFile(p)
	var m map[string]any
	_ = json.Unmarshal(raw, &m)
	m["downloadUrl"] = "https://evil.example/base.zip"
	raw2, _ := json.Marshal(m)
	_ = os.WriteFile(p, raw2, 0o644)
	e4 := newEnv(t, func(o *envOpts) { o.baseEnabled = true; o.baseDir = fx2.root; o.hdProvider = "device-token" })
	if r = e4.do("GET", "/v1/campus-map/base/latest.json", nil, auth); r.status != 404 {
		t.Fatalf("invalid manifest should be 404: %d %s", r.status, r.body)
	}
}

func TestBaseMapRollbackKeepsOldVersionAndAdminForm(t *testing.T) {
	fx := buildBasePack(t, "2026.12.22", 5000)
	// Publish a second version while keeping the first one.
	v2file := "campus-map-base-2026.12.29.zip"
	v2content := make([]byte, 6000)
	for i := range v2content {
		v2content[i] = byte((i*3 + 1) % 251)
	}
	if err := os.MkdirAll(filepath.Join(fx.root, "versions", "2026.12.29"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(fx.root, "versions", "2026.12.29", v2file), v2content, 0o644); err != nil {
		t.Fatal(err)
	}
	v2sum := sha256.Sum256(v2content)
	meta2 := map[string]any{
		"schema": 1, "kind": "nynu-campus-base-pack", "version": "2026.12.29", "schemaVersion": 1,
		"requires": "none", "minAppVersionCode": 5, "file": v2file, "bytes": len(v2content),
		"sha256": hex.EncodeToString(v2sum[:]), "builtAt": "2026-12-29T00:00:00Z",
		"publishedAt": "2026-12-29T01:00:00Z", "notes": "更新 45° 实景底图", "distribution": "restricted",
		"downloadUrl": "/v1/campus-map/base/2026.12.29/" + v2file,
	}
	raw2, _ := json.Marshal(meta2)
	if err := os.WriteFile(filepath.Join(fx.root, "manifests", "2026.12.29.json"), raw2, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(fx.root, "latest.json"), raw2, 0o644); err != nil {
		t.Fatal(err)
	}
	e := newEnv(t, func(o *envOpts) { o.baseEnabled = true; o.baseDir = fx.root; o.hdProvider = "device-token" })
	auth := map[string]string{"Authorization": "Bearer " + userToken}
	r := e.do("GET", "/v1/campus-map/base/latest.json", nil, auth)
	if r.status != 200 || !bytes.Contains(r.body, []byte(`"2026.12.29"`)) {
		t.Fatalf("latest should be v2: %d %s", r.status, r.body)
	}
	// Admin map page renders both packs and rollback forms (requires Basic auth).
	r = e.do("GET", "/admin/map", nil, map[string]string{"Authorization": "Basic " + basicAuth("admin", adminPass)})
	if r.status != 200 || !strings.Contains(string(r.body), "基础地图") || !strings.Contains(string(r.body), "高清实景") ||
		!strings.Contains(string(r.body), "回滚到此版本") {
		t.Fatalf("admin map page missing base/HD/rollback content: %d", r.status)
	}
	// Rollback form POST (admin Basic + same Origin + CSRF).
	adminEnv := newEnv(t, func(o *envOpts) { o.baseEnabled = true; o.baseDir = fx.root; o.hdProvider = "device-token" })
	// Fetch csrf from the rendered admin page.
	ar := adminEnv.do("GET", "/admin/map", nil, map[string]string{"Authorization": "Basic " + basicAuth("admin", adminPass)})
	csrf := extractCSRF(t, string(ar.body))
	form := "csrf=" + csrf + "&pack=base&version=2026.12.22"
	r = adminEnv.do("POST", "/admin/map/rollback", []byte(form), map[string]string{
		"Authorization": "Basic " + basicAuth("admin", adminPass),
		"Origin":        "https://mimi.invalid",
		"Content-Type":  "application/x-www-form-urlencoded",
	})
	if r.status != 303 || !strings.Contains(r.header.Get("Location"), "rollback=ok") {
		t.Fatalf("rollback POST should redirect ok: %d %s loc=%s", r.status, r.body, r.header.Get("Location"))
	}
	// After rollback old version is served again; new version remains stored.
	r = adminEnv.do("GET", "/v1/campus-map/base/latest.json", nil, auth)
	if r.status != 200 || !bytes.Contains(r.body, []byte(`"2026.12.22"`)) {
		t.Fatalf("latest should be rolled back to v1: %d %s", r.status, r.body)
	}
	if _, err := os.Stat(filepath.Join(fx.root, "versions", "2026.12.29", v2file)); err != nil {
		t.Fatalf("rollback must not delete newer pack: %v", err)
	}
	// A third publish is not affected by stale manifests: latest again serves v2.
	if err := os.WriteFile(filepath.Join(fx.root, "latest.json"), raw2, 0o644); err != nil {
		t.Fatal(err)
	}
	r = adminEnv.do("GET", "/v1/campus-map/base/latest.json", nil, auth)
	if r.status != 200 || !bytes.Contains(r.body, []byte(`"2026.12.29"`)) {
		t.Fatalf("republish should serve v2: %d", r.status)
	}
}

func basicAuth(user, pass string) string {
	req, _ := http.NewRequest("GET", "http://x/", nil)
	req.SetBasicAuth(user, pass)
	return strings.TrimPrefix(req.Header.Get("Authorization"), "Basic ")
}

func extractCSRF(t *testing.T, html string) string {
	t.Helper()
	idx := strings.Index(html, `name="csrf" value="`)
	if idx < 0 {
		t.Fatal("csrf token not found in admin page")
	}
	rest := html[idx+len(`name="csrf" value="`):]
	end := strings.Index(rest, `"`)
	if end <= 0 {
		t.Fatal("csrf token malformed")
	}
	return rest[:end]
}

// Released 0.2.1/0.2.2 clients send open-ended Range requests ("bytes=N-") but
// treat any response with Content-Length > 256 KiB as a network failure. The
// server caps open-ended ranges to 256 KiB and streams all Range responses
// directly (Nginx X-Accel would re-apply the client's original Range, send the
// remainder, and drop the strong ETag required for resumable downloads).
func TestBaseMapOpenEndedRangeCompatCap(t *testing.T) {
	const size = 600_000
	const chunk = 256 * 1024
	fx := buildBasePack(t, "2026.12.22", size)
	e := newEnv(t, func(o *envOpts) {
		o.baseEnabled = true
		o.baseDir = fx.root
		o.baseAccel = "/__nynu_map_base_internal"
		o.hdProvider = "device-token"
	})
	filePath := "/v1/campus-map/base/" + fx.version + "/" + fx.file

	// First open-ended segment: 206 with exactly 256 KiB, served by Go (no X-Accel).
	r := e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=0-"})
	if r.status != 206 || len(r.body) != chunk || r.header.Get("Content-Length") != strconv.Itoa(chunk) {
		t.Fatalf("first capped segment wrong: %d len=%d cl=%s", r.status, len(r.body), r.header.Get("Content-Length"))
	}
	if r.header.Get("Content-Range") != "bytes 0-262143/600000" {
		t.Fatalf("first capped Content-Range wrong: %s", r.header.Get("Content-Range"))
	}
	if r.header.Get("X-Accel-Redirect") != "" {
		t.Fatalf("capped segment must not delegate to X-Accel: %v", r.header)
	}
	if !bytes.Equal(r.body, fx.content[:chunk]) {
		t.Fatal("first capped segment bytes mismatch")
	}
	strong := `"` + fx.sha + `"`
	// Second open-ended segment with If-Range.
	r = e.do("GET", filePath, nil, map[string]string{
		"Authorization": "Bearer " + userToken, "Range": "bytes=262144-", "If-Range": strong,
	})
	if r.status != 206 || len(r.body) != chunk || r.header.Get("Content-Range") != "bytes 262144-524287/600000" {
		t.Fatalf("second capped segment wrong: %d len=%d cr=%s", r.status, len(r.body), r.header.Get("Content-Range"))
	}
	if !bytes.Equal(r.body, fx.content[chunk:2*chunk]) {
		t.Fatal("second capped segment bytes mismatch")
	}
	// Final open-ended segment is smaller than the cap and is still streamed directly by Go.
	r = e.do("GET", filePath, nil, map[string]string{
		"Authorization": "Bearer " + userToken, "Range": "bytes=524288-", "If-Range": strong,
	})
	if r.status != 206 || len(r.body) != 75_712 || r.header.Get("X-Accel-Redirect") != "" || r.header.Get("Content-Range") != "bytes 524288-599999/600000" {
		t.Fatalf("final open-ended segment wrong: %d len=%d cr=%s hdr=%v", r.status, len(r.body), r.header.Get("Content-Range"), r.header)
	}
	if !bytes.Equal(r.body, fx.content[524288:]) {
		t.Fatal("final open-ended segment bytes mismatch")
	}
	// Explicit bounded ranges are streamed directly by Go (no X-Accel) and keep the
	// strong ETag so the Android client can resume with If-Range.
	r = e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=0-262143"})
	if r.status != 206 || len(r.body) != chunk || r.header.Get("X-Accel-Redirect") != "" ||
		r.header.Get("Content-Range") != "bytes 0-262143/600000" || r.header.Get("Etag") != strong {
		t.Fatalf("bounded range wrong: %d len=%d hdr=%v", r.status, len(r.body), r.header)
	}
	if !bytes.Equal(r.body, fx.content[:chunk]) {
		t.Fatal("bounded range bytes mismatch")
	}
	// Suffix ranges are bounded and streamed directly with strong ETag too.
	r = e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=-100"})
	if r.status != 206 || len(r.body) != 100 || r.header.Get("Content-Range") != "bytes 599900-599999/600000" ||
		r.header.Get("X-Accel-Redirect") != "" || r.header.Get("Etag") != strong {
		t.Fatalf("suffix range wrong: %d len=%d cr=%s hdr=%v", r.status, len(r.body), r.header.Get("Content-Range"), r.header)
	}
}
