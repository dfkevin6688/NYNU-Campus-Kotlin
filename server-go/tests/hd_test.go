package tests_test

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"nynu-campus/server-go/internal/campusmap"
)

func buildHDPack(t *testing.T) (root, version, file, sha, etag string, content []byte) {
	t.Helper()
	root = t.TempDir()
	version = "2026.12"
	file = "oblique-hd-2026.12.zip"
	content = make([]byte, 5000)
	for i := range content {
		content[i] = byte(i % 251)
	}
	if err := os.MkdirAll(filepath.Join(root, "versions", version), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "versions", version, file), content, 0o644); err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256(content)
	sha = hex.EncodeToString(sum[:])
	meta := map[string]any{
		"schema": 1, "kind": "nynu-45deg-hd-pack", "version": version, "baseVersion": "2026.12",
		"minAppVersionCode": 4, "file": file, "bytes": len(content), "sha256": sha,
		"minZoom": 16, "maxZoom": 20, "tileCount": 1234,
		"builtAt": "2026-12-01T00:00:00+08:00", "publishedAt": "2026-12-02T00:00:00+08:00",
		"distribution": "restricted", "downloadUrl": "/v1/campus-map/oblique-hd/" + version + "/" + file,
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
	etag = `"` + hex.EncodeToString(mraw[:]) + `"`
	return root, version, file, sha, etag, content
}

func testIdentityProvider(t *testing.T) campusmap.IdentityProvider {
	t.Helper()
	p, err := campusmap.NewTestTokenProvider(map[string]map[string]any{
		"campus-token-1234":   {"status": "campus", "subject": "student-1"},
		"noncampus-token-12":  {"status": "non_campus"},
		"expired-token-12345": {"status": "expired"},
	}, time.Now)
	if err != nil {
		t.Fatal(err)
	}
	return p
}

func TestHDMapDefaultDenyAndAuthorization(t *testing.T) {
	root, version, file, sha, _, _ := buildHDPack(t)
	// Default provider (deny all) -> 503, no file bytes leaked.
	e := newEnv(t, func(o *envOpts) { o.hdDir = root; o.hdEnabled = true })
	r := e.do("GET", "/v1/campus-map/oblique-hd/latest.json", nil, map[string]string{"Authorization": "Bearer campus-token-1234"})
	if r.status != 503 || !strings.Contains(string(r.body), "campus_identity_unconfigured") {
		t.Fatalf("default deny should be 503: %d %s", r.status, r.body)
	}
	if r.header.Get("Cache-Control") != "private, no-store" || r.header.Get("Vary") != "Authorization" {
		t.Fatalf("HD headers missing: %v", r.header)
	}
	// A device token / self-reported header is never accepted as campus identity.
	r = e.do("GET", "/v1/campus-map/oblique-hd/latest.json", nil, map[string]string{
		"Authorization": "Bearer " + userToken, "X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "4",
	})
	if r.status != 503 {
		t.Fatalf("device token must not authenticate HD: %d", r.status)
	}

	// Test-token provider: 401/403/200 paths.
	e2 := newEnv(t, func(o *envOpts) {
		o.hdDir = root
		o.hdEnabled = true
		o.hdProvider = "test-tokens"
		o.identity = testIdentityProvider(t)
	})
	hd := func(method, path string, hdr map[string]string) response {
		return e2.do(method, path, nil, hdr)
	}
	r = hd("GET", "/v1/campus-map/oblique-hd/latest.json", nil)
	if r.status != 401 || !strings.Contains(string(r.body), "login_required") ||
		r.header.Get("WWW-Authenticate") != `Bearer realm="nynu-campus-hd"` {
		t.Fatalf("missing credential should be 401: %d %s %v", r.status, r.body, r.header)
	}
	r = hd("GET", "/v1/campus-map/oblique-hd/latest.json", map[string]string{"Authorization": "Bearer unknown-token-xxxx"})
	if r.status != 401 {
		t.Fatalf("unknown credential should be 401: %d", r.status)
	}
	r = hd("GET", "/v1/campus-map/oblique-hd/latest.json", map[string]string{"Authorization": "Bearer expired-token-12345"})
	if r.status != 401 {
		t.Fatalf("expired credential should be 401: %d", r.status)
	}
	r = hd("GET", "/v1/campus-map/oblique-hd/latest.json", map[string]string{"Authorization": "Bearer noncampus-token-12"})
	if r.status != 403 || !strings.Contains(string(r.body), "campus_member_required") {
		t.Fatalf("non-campus should be 403: %d %s", r.status, r.body)
	}
	auth := map[string]string{"Authorization": "Bearer campus-token-1234"}
	// unauthenticated HEAD is also rejected before touching files
	if r = hd("HEAD", "/v1/campus-map/oblique-hd/latest.json", nil); r.status != 401 {
		t.Fatalf("HEAD without auth should be 401: %d", r.status)
	}
	// manifest
	_, etag, raw := readLatest(t, root)
	r = hd("GET", "/v1/campus-map/oblique-hd/latest.json", auth)
	if r.status != 200 || !bytes.Equal(r.body, raw) || r.header.Get("Etag") != etag {
		t.Fatalf("latest mismatch: %d etag=%s want %s", r.status, r.header.Get("Etag"), etag)
	}
	r = hd("GET", "/v1/campus-map/oblique-hd/latest.json", map[string]string{"Authorization": "Bearer campus-token-1234", "If-None-Match": etag})
	if r.status != 304 || len(r.body) != 0 {
		t.Fatalf("If-None-Match should be 304: %d len=%d", r.status, len(r.body))
	}
	r = hd("GET", "/v1/campus-map/oblique-hd/latest.json", map[string]string{"Authorization": "Bearer campus-token-1234", "If-None-Match": "W/" + etag})
	if r.status != 304 {
		t.Fatalf("weak If-None-Match should still be 304: %d", r.status)
	}
	r = hd("HEAD", "/v1/campus-map/oblique-hd/latest.json", map[string]string{"Authorization": "Bearer campus-token-1234"})
	if r.status != 200 || len(r.body) != 0 || numStr(r.header.Get("Content-Length")) != int64(len(raw)) {
		t.Fatalf("HEAD latest wrong: %d len=%d cl=%s", r.status, len(r.body), r.header.Get("Content-Length"))
	}

	// file: full GET
	filePath := "/v1/campus-map/oblique-hd/" + version + "/" + file
	r = hd("GET", filePath, auth)
	if r.status != 200 || len(r.body) != 5000 || r.header.Get("Content-Type") != "application/zip" {
		t.Fatalf("file GET wrong: %d len=%d ct=%s", r.status, len(r.body), r.header.Get("Content-Type"))
	}
	if r.header.Get("Etag") != `"`+sha+`"` || r.header.Get("Accept-Ranges") != "bytes" ||
		r.header.Get("Content-Disposition") != `attachment; filename="oblique-hd.zip"` ||
		r.header.Get("Cache-Control") != "private, no-store" || r.header.Get("Vary") != "Authorization" {
		t.Fatalf("file headers wrong: %v", r.header)
	}
	// Range first bytes
	r = hd("GET", filePath, map[string]string{"Authorization": "Bearer campus-token-1234", "Range": "bytes=0-99"})
	if r.status != 206 || len(r.body) != 100 || r.header.Get("Content-Range") != "bytes 0-99/5000" {
		t.Fatalf("Range 0-99 wrong: %d len=%d cr=%s", r.status, len(r.body), r.header.Get("Content-Range"))
	}
	// suffix range
	r = hd("GET", filePath, map[string]string{"Authorization": "Bearer campus-token-1234", "Range": "bytes=-100"})
	if r.status != 206 || len(r.body) != 100 || r.header.Get("Content-Range") != "bytes 4900-4999/5000" {
		t.Fatalf("suffix range wrong: %d %s", r.status, r.header.Get("Content-Range"))
	}
	// open-ended range
	r = hd("GET", filePath, map[string]string{"Authorization": "Bearer campus-token-1234", "Range": "bytes=4990-"})
	if r.status != 206 || len(r.body) != 10 || !strings.HasPrefix(r.header.Get("Content-Range"), "bytes 4990-4999/") {
		t.Fatalf("open range wrong: %d %s", r.status, r.header.Get("Content-Range"))
	}
	// clamped end
	r = hd("GET", filePath, map[string]string{"Authorization": "Bearer campus-token-1234", "Range": "bytes=4000-99999"})
	if r.status != 206 || len(r.body) != 1000 || r.header.Get("Content-Range") != "bytes 4000-4999/5000" {
		t.Fatalf("clamped range wrong: %d %s", r.status, r.header.Get("Content-Range"))
	}
	// unsatisfiable / malformed ranges -> 416 with bytes */total
	for _, rng := range []string{"bytes=5000-", "bytes=100-50", "bytes=0-1,3-4", "items=0-1", "bytes=abc", "bytes=-0"} {
		r = hd("GET", filePath, map[string]string{"Authorization": "Bearer campus-token-1234", "Range": rng})
		if r.status != 416 || r.header.Get("Content-Range") != "bytes */5000" {
			t.Fatalf("range %q should be 416: %d cr=%s", rng, r.status, r.header.Get("Content-Range"))
		}
	}
	// If-Range: exact strong match resumes; weak or mismatched sends full 200
	strong := `"` + sha + `"`
	r = hd("GET", filePath, map[string]string{"Authorization": "Bearer campus-token-1234", "Range": "bytes=0-9", "If-Range": strong})
	if r.status != 206 || len(r.body) != 10 {
		t.Fatalf("If-Range match should 206: %d", r.status)
	}
	for _, ifr := range []string{"W/" + strong, `"0000"`, ""} {
		r = hd("GET", filePath, map[string]string{"Authorization": "Bearer campus-token-1234", "Range": "bytes=0-9", "If-Range": ifr})
		if r.status != 200 || len(r.body) != 5000 {
			t.Fatalf("If-Range %q should send full 200: %d len=%d", ifr, r.status, len(r.body))
		}
	}
	// HEAD file with range
	r = hd("HEAD", filePath, map[string]string{"Authorization": "Bearer campus-token-1234", "Range": "bytes=0-9"})
	if r.status != 206 || len(r.body) != 0 || r.header.Get("Content-Range") != "bytes 0-9/5000" {
		t.Fatalf("HEAD range wrong: %d len=%d %s", r.status, len(r.body), r.header.Get("Content-Range"))
	}
	// 304 on file
	r = hd("GET", filePath, map[string]string{"Authorization": "Bearer campus-token-1234", "If-None-Match": `"` + sha + `"`})
	if r.status != 304 {
		t.Fatalf("file 304 expected: %d", r.status)
	}
	// not found / traversal
	if r = hd("GET", "/v1/campus-map/oblique-hd/"+version+"/other.zip", auth); r.status != 404 {
		t.Fatalf("unknown file should be 404: %d", r.status)
	}
	if r = hd("GET", "/v1/campus-map/oblique-hd/2099.01/"+file, auth); r.status != 404 {
		t.Fatalf("unknown version should be 404: %d", r.status)
	}
	if r = hd("GET", "/v1/campus-map/oblique-hd/2026.12/..%2F..%2Fetc%2Fpasswd", auth); r.status != 404 && r.status != 401 {
		t.Fatalf("traversal should be 404: %d", r.status)
	}
	if r = hd("GET", "/v1/campus-map/oblique-hd/other/path", map[string]string{"Authorization": "Bearer noncampus-token-12"}); r.status != 403 {
		t.Fatalf("unauthorized unknown subpath must still authorize first: %d", r.status)
	}
	// version gate applies to HD too
	r = hd("GET", "/v1/campus-map/oblique-hd/latest.json", map[string]string{"Authorization": "Bearer campus-token-1234", "X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "0"})
	if r.status != 426 {
		t.Fatalf("kotlin version gate should apply to HD: %d %s", r.status, r.body)
	}
}

func TestHDMapXAccelAndCorruptStore(t *testing.T) {
	root, version, file, _, _, _ := buildHDPack(t)
	e := newEnv(t, func(o *envOpts) {
		o.hdDir = root
		o.hdEnabled = true
		o.hdProvider = "test-tokens"
		o.identity = testIdentityProvider(t)
		o.hda = "/__nynu_hd_internal"
	})
	auth := map[string]string{"Authorization": "Bearer campus-token-1234"}
	filePath := "/v1/campus-map/oblique-hd/" + version + "/" + file
	r := e.do("GET", filePath, nil, auth)
	if r.status != 200 || len(r.body) != 0 || r.header.Get("X-Accel-Redirect") != "/__nynu_hd_internal/versions/"+version+"/"+file {
		t.Fatalf("accel redirect wrong: %d len=%d hdr=%v", r.status, len(r.body), r.header)
	}
	if r.header.Get("Content-Disposition") == "" || r.header.Get("Etag") == "" {
		t.Fatalf("accel headers missing: %v", r.header)
	}
	// Range requests are streamed directly by Go with a strong ETag (no X-Accel).
	r = e.do("GET", filePath, nil, map[string]string{"Authorization": "Bearer campus-token-1234", "Range": "bytes=10-19"})
	if r.status != 206 || len(r.body) != 10 || r.header.Get("Content-Range") != "bytes 10-19/5000" ||
		r.header.Get("X-Accel-Redirect") != "" || r.header.Get("Etag") == "" || r.header.Get("Etag")[0] != '"' {
		t.Fatalf("range response wrong: %d len=%d %v", r.status, len(r.body), r.header)
	}

	// tampered pack file (size mismatch) -> latest becomes not_published
	bad := t.TempDir()
	root2, _, file2, _, _, content := buildHDPack(t)
	if err := os.WriteFile(filepath.Join(root2, "versions", "2026.12", file2), append(content, 1), 0o644); err != nil {
		t.Fatal(err)
	}
	e2 := newEnv(t, func(o *envOpts) {
		o.hdDir = root2
		o.hdEnabled = true
		o.hdProvider = "test-tokens"
		o.identity = testIdentityProvider(t)
	})
	r = e2.do("GET", "/v1/campus-map/oblique-hd/latest.json", nil, auth)
	if r.status != 404 || !strings.Contains(string(r.body), "not_published") {
		t.Fatalf("tampered pack should make latest 404: %d %s", r.status, r.body)
	}
	_ = bad
	// unconfigured store -> 503 hd_store_unconfigured
	e3 := newEnv(t, func(o *envOpts) {
		o.hdEnabled = true
		o.hdProvider = "test-tokens"
		o.identity = testIdentityProvider(t)
	})
	r = e3.do("GET", "/v1/campus-map/oblique-hd/latest.json", nil, auth)
	if r.status != 503 || !strings.Contains(string(r.body), "hd_store_unconfigured") {
		t.Fatalf("unconfigured store should be 503: %d %s", r.status, r.body)
	}
	// invalid manifest (downloadUrl not controlled path) -> treated as not published
	root4, _, _, _, _, _ := buildHDPack(t)
	p := filepath.Join(root4, "latest.json")
	raw, _ := os.ReadFile(p)
	var m map[string]any
	_ = json.Unmarshal(raw, &m)
	m["downloadUrl"] = "https://evil.example/file.zip"
	raw2, _ := json.Marshal(m)
	_ = os.WriteFile(p, raw2, 0o644)
	e4 := newEnv(t, func(o *envOpts) {
		o.hdDir = root4
		o.hdEnabled = true
		o.hdProvider = "test-tokens"
		o.identity = testIdentityProvider(t)
	})
	r = e4.do("GET", "/v1/campus-map/oblique-hd/latest.json", nil, auth)
	if r.status != 404 {
		t.Fatalf("invalid manifest should be 404 not_published: %d %s", r.status, r.body)
	}
}

func TestOnlinePathParsing(t *testing.T) {
	if _, _, err := campusmap.ParseRange("bytes=0-0", 10); err != nil {
		t.Fatalf("valid range failed: %v", err)
	}
	s, e, err := campusmap.ParseRange("bytes=-3", 10)
	if err != nil || s != 7 || e != 9 {
		t.Fatalf("suffix range: %d %d %v", s, e, err)
	}
	if !campusmap.ETagMatches(`"a", W/"b"`, `"b"`) || campusmap.ETagMatches(`"a"`, `"b"`) {
		t.Fatalf("ETagMatches wrong")
	}
	if campusmap.IfRangeMatches("W/\"x\"", `"x"`) || !campusmap.IfRangeMatches(`"x"`, `"x"`) {
		t.Fatalf("IfRangeMatches wrong")
	}
}

func readLatest(t *testing.T, root string) ([]byte, string, []byte) {
	t.Helper()
	raw, m, etag, ok := campusmap.Latest(root)
	if !ok {
		t.Fatalf("latest manifest invalid")
	}
	_ = m
	return nil, etag, raw
}

func numStr(s string) int64 {
	var n int64
	fmt.Sscan(s, &n)
	return n
}

// publishHDPackVersion adds a new immutable pack version and points latest.json
// at it, keeping the previous version's manifest/file in place (old pack retention).
func publishHDPackVersion(t *testing.T, root, version string, size int) (file, sha, etag string, content []byte) {
	t.Helper()
	file = "oblique-hd-" + version + ".zip"
	content = make([]byte, size)
	for i := range content {
		content[i] = byte((i*7 + 3) % 251)
	}
	if err := os.MkdirAll(filepath.Join(root, "versions", version), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "versions", version, file), content, 0o644); err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256(content)
	sha = hex.EncodeToString(sum[:])
	meta := map[string]any{
		"schema": 1, "kind": "nynu-45deg-hd-pack", "version": version, "baseVersion": "2026.12",
		"minAppVersionCode": 4, "file": file, "bytes": len(content), "sha256": sha,
		"minZoom": 16, "maxZoom": 20, "tileCount": 4321,
		"builtAt": "2027-01-01T00:00:00+08:00", "publishedAt": "2027-01-02T00:00:00+08:00",
		"distribution": "restricted", "downloadUrl": "/v1/campus-map/oblique-hd/" + version + "/" + file,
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
	etag = `"` + hex.EncodeToString(mraw[:]) + `"`
	return
}

// TestHDDownloadSwitchDefaultOff: the HD download switch defaults to off and
// every HD endpoint answers 503 hd_download_disabled without leaking bytes,
// even when a valid credential is supplied.
func TestHDDownloadSwitchDefaultOff(t *testing.T) {
	root, _, _, _, _, _ := buildHDPack(t)
	e := newEnv(t, func(o *envOpts) {
		o.hdDir = root
		o.hdProvider = "test-tokens"
		o.identity = testIdentityProvider(t)
		o.hda = "/__nynu_hd_internal"
	})
	auth := map[string]string{"Authorization": "Bearer campus-token-1234"}
	for _, tc := range []struct{ method, path string }{
		{"GET", "/v1/campus-map/oblique-hd/latest.json"},
		{"HEAD", "/v1/campus-map/oblique-hd/latest.json"},
		{"GET", "/v1/campus-map/oblique-hd/2026.12/oblique-hd-2026.12.zip"},
		{"GET", "/v1/campus-map/oblique-hd/other/path"},
	} {
		r := e.do(tc.method, tc.path, nil, auth)
		if r.status != 503 || (tc.method != "HEAD" && !strings.Contains(string(r.body), "hd_download_disabled")) {
			t.Fatalf("%s %s: want 503 hd_download_disabled, got %d %s", tc.method, tc.path, r.status, r.body)
		}
		if r.header.Get("X-Accel-Redirect") != "" || len(r.body) > 200 {
			t.Fatalf("disabled HD leaked data/accel: %v", r.header)
		}
		if r.header.Get("Cache-Control") != "private, no-store" || r.header.Get("Vary") != "Authorization" {
			t.Fatalf("disabled HD headers wrong: %v", r.header)
		}
	}
	// Without credentials the switch state is still reported first.
	r := e.do("GET", "/v1/campus-map/oblique-hd/latest.json", nil, nil)
	if r.status != 503 || !strings.Contains(string(r.body), "hd_download_disabled") {
		t.Fatalf("no-auth disabled state wrong: %d %s", r.status, r.body)
	}
}

// TestHDDeviceTokenAuthAndRateLimit covers the new device-credential policy:
// active device token -> allowed; missing/invalid/unknown -> 401;
// blocked -> 403; rate limit -> 429; no school identity is involved.
func TestHDDeviceTokenAuthAndRateLimit(t *testing.T) {
	root, version, file, sha, _, _ := buildHDPack(t)
	e := newEnv(t, func(o *envOpts) {
		o.hdDir = root
		o.hdEnabled = true
		o.hdProvider = "device-token"
		o.hda = "/__nynu_hd_internal"
	})
	latest := "/v1/campus-map/oblique-hd/latest.json"
	filePath := "/v1/campus-map/oblique-hd/" + version + "/" + file

	// Missing / malformed credentials. Unknown valid-format tokens are
	// auto-registered on first use (see below), like other device endpoints.
	for name, hdr := range map[string]map[string]string{
		"no header":    nil,
		"not bearer":   {"Authorization": "Basic abc"},
		"short token":  {"Authorization": "Bearer short"},
		"self report":  {"X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "4", "X-Student-Id": "20230001"},
		"binding only": {"X-NYNU-Binding": "bind-" + strings.Repeat("a", 64)},
		"token query":  nil,
	} {
		r := e.do("GET", latest, nil, hdr)
		if r.status != 401 || !strings.Contains(string(r.body), "device_token_required") ||
			r.header.Get("WWW-Authenticate") != `Bearer realm="nynu-campus-hd"` {
			t.Fatalf("%s: want 401 device_token_required, got %d %s %v", name, r.status, r.body, r.header)
		}
		if r.header.Get("X-Accel-Redirect") != "" {
			t.Fatalf("%s: must not accel before auth", name)
		}
	}
	// A fresh valid installation token is registered on first HD request too.
	freshToken := "bind-" + strings.Repeat("c", 64)
	freshAuth := map[string]string{"Authorization": "Bearer " + freshToken, "X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "6"}
	if n := e.queryInt("SELECT COUNT(*) FROM devices WHERE device_hash=?", hashToken(freshToken)); n != 0 {
		t.Fatalf("fresh HD device should not exist before first request: %d", n)
	}
	if r := e.do("GET", latest, nil, freshAuth); r.status != 200 {
		t.Fatalf("unregistered valid HD token should auto-register: %d %s", r.status, r.body)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM devices WHERE device_hash=? AND status='active'", hashToken(freshToken)); n != 1 {
		t.Fatalf("fresh HD device row should be active, got %d", n)
	}
	// Blocked device -> 403 device_blocked.
	r := e.do("GET", latest, nil, map[string]string{"Authorization": "Bearer " + blockToken})
	if r.status != 403 || !strings.Contains(string(r.body), "device_blocked") {
		t.Fatalf("blocked device: want 403 device_blocked, got %d %s", r.status, r.body)
	}
	// Active device token -> manifest + file with X-Accel after auth.
	auth := map[string]string{"Authorization": "Bearer " + userToken}
	r = e.do("GET", latest, nil, auth)
	if r.status != 200 || !strings.Contains(string(r.body), `"version"`) {
		t.Fatalf("active device manifest: %d %s", r.status, r.body)
	}
	r = e.do("GET", filePath, nil, auth)
	if r.status != 200 || r.header.Get("X-Accel-Redirect") != "/__nynu_hd_internal/versions/"+version+"/"+file ||
		r.header.Get("Etag") != `"`+sha+`"` {
		t.Fatalf("active device file/accel: %d %v", r.status, r.header)
	}
	// Version gate still applies and keeps HD headers.
	r = e.do("GET", latest, nil, map[string]string{
		"Authorization": "Bearer " + userToken, "X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "0",
	})
	if r.status != 426 || !strings.Contains(string(r.body), "upgrade_required") ||
		!strings.Contains(string(r.body), `"minVersionCode":`) ||
		r.header.Get("Cache-Control") != "private, no-store" {
		t.Fatalf("version gate: %d %s %v", r.status, r.body, r.header)
	}

	// Rate limit (240/min for latest): 241st request -> 429.
	rl := newEnv(t, func(o *envOpts) {
		o.rateLimitDisabled = false
		o.hdDir = root
		o.hdEnabled = true
		o.hdProvider = "device-token"
	})
	var last response
	for i := 1; i <= 241; i++ {
		last = rl.do("GET", latest, nil, auth)
		if i <= 240 && last.status != 200 {
			t.Fatalf("request %d unexpectedly limited: %d %s", i, last.status, last.body)
		}
	}
	if last.status != 429 || !strings.Contains(string(last.body), "rate_limited") {
		t.Fatalf("241st request should be 429 rate_limited: %d %s", last.status, last.body)
	}
}

// TestHDPauseResumeUpdateAndOldPackRetention simulates a paused download that
// resumes with Range+If-Range, a pack update (new latest.json), continued
// access to the old pack, and a stale ETag falling back to a full 200.
func TestHDPauseResumeUpdateAndOldPackRetention(t *testing.T) {
	root, v1, f1, sha1, _, content1 := buildHDPack(t)
	// No X-Accel prefix here: the handler streams bytes directly so the
	// resumed payload can be assembled and compared byte-for-byte.
	e := newEnv(t, func(o *envOpts) {
		o.hdDir = root
		o.hdEnabled = true
		o.hdProvider = "device-token"
	})
	auth := map[string]string{"Authorization": "Bearer " + userToken}
	p1 := "/v1/campus-map/oblique-hd/" + v1 + "/" + f1
	etag1 := `"` + sha1 + `"`

	// Pause/resume in three chunks: 0-1999, 2000-3999, 4000-end with If-Range.
	r1 := e.do("GET", p1, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=0-1999"})
	if r1.status != 206 || len(r1.body) != 2000 || r1.header.Get("Content-Range") != "bytes 0-1999/5000" {
		t.Fatalf("chunk1: %d %d %s", r1.status, len(r1.body), r1.header.Get("Content-Range"))
	}
	r2 := e.do("GET", p1, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=2000-3999", "If-Range": etag1})
	if r2.status != 206 || len(r2.body) != 2000 {
		t.Fatalf("chunk2: %d %d", r2.status, len(r2.body))
	}
	r3 := e.do("GET", p1, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=4000-", "If-Range": etag1})
	if r3.status != 206 || len(r3.body) != 1000 {
		t.Fatalf("chunk3: %d %d", r3.status, len(r3.body))
	}
	joined := append(append(append([]byte{}, r1.body...), r2.body...), r3.body...)
	if !bytes.Equal(joined, content1) {
		t.Fatalf("resumed download bytes differ from pack")
	}
	// Resume with a stale ETag (e.g. after reinstall) -> full 200 restart.
	r := e.do("GET", p1, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=2000-", "If-Range": `"stale"`})
	if r.status != 200 || len(r.body) != 5000 {
		t.Fatalf("stale If-Range should restart with 200: %d %d", r.status, len(r.body))
	}

	// Publish a newer pack version; old manifest/file stay retained.
	v2, f2, sha2, etag2, content2 := "", "", "", "", []byte(nil)
	{
		v2 = "2027.01"
		var sha string
		var etag string
		f2, sha, etag, content2 = publishHDPackVersion(t, root, v2, 7000)
		sha2, etag2 = sha, etag
	}
	_ = content2
	r = e.do("GET", "/v1/campus-map/oblique-hd/latest.json", nil, map[string]string{"Authorization": "Bearer " + userToken, "If-None-Match": etag1})
	if r.status != 200 || r.header.Get("Etag") != etag2 || !strings.Contains(string(r.body), `"version":"2027.01"`) {
		t.Fatalf("latest should move to new pack: %d etag=%s %s", r.status, r.header.Get("Etag"), r.body)
	}
	// Old pack remains downloadable by its immutable version path.
	r = e.do("GET", p1, nil, auth)
	if r.status != 200 || len(r.body) != 5000 || r.header.Get("Etag") != etag1 {
		t.Fatalf("old pack should stay downloadable: %d len=%d", r.status, len(r.body))
	}
	// New pack downloadable; resuming an old partial against the new version
	// with the old ETag falls back to full 200.
	p2 := "/v1/campus-map/oblique-hd/" + v2 + "/" + f2
	fileEtag2 := `"` + sha2 + `"`
	r = e.do("GET", p2, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=0-99", "If-Range": fileEtag2})
	if r.status != 206 || len(r.body) != 100 || r.header.Get("Etag") != fileEtag2 {
		t.Fatalf("new pack range resume: %d %d", r.status, len(r.body))
	}
	r = e.do("GET", p2, nil, map[string]string{"Authorization": "Bearer " + userToken, "Range": "bytes=2000-", "If-Range": etag1})
	if r.status != 200 || len(r.body) != 7000 {
		t.Fatalf("old etag on new version must restart with 200: %d %d", r.status, len(r.body))
	}
}

// TestHDMethodNotAllowedKeepsContractHeaders guarantees the documented HD
// response headers are present on 405 as well (Android contract docs/11).
func TestHDMethodNotAllowedKeepsContractHeaders(t *testing.T) {
	root, version, file, _, _, _ := buildHDPack(t)
	e := newEnv(t, func(o *envOpts) {
		o.hdDir = root
		o.hdEnabled = true
		o.hdProvider = "device-token"
		o.hda = "/__nynu_hd_internal"
	})
	path := "/v1/campus-map/oblique-hd/" + version + "/" + file
	r := e.do("POST", path, []byte(`{}`), map[string]string{"Authorization": "Bearer " + userToken})
	if r.status != 405 || !strings.Contains(string(r.body), "method not allowed") || len(r.body) == 0 {
		t.Fatalf("POST HD file: %d %s", r.status, r.body)
	}
	if r.header.Get("Cache-Control") != "private, no-store" || r.header.Get("Vary") != "Authorization" ||
		r.header.Get("X-Content-Type-Options") != "nosniff" || r.header.Get("Pragma") != "no-cache" {
		t.Fatalf("405 lost HD contract headers: %v", r.header)
	}
	if r.header.Get("X-Accel-Redirect") != "" {
		t.Fatalf("405 must not accel: %v", r.header)
	}
}
