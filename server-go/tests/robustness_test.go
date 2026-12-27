package tests_test

import (
	"bufio"
	"bytes"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"testing"
	"time"
)

// rawRequest writes a complete HTTP/1.1 request over a raw TCP connection and
// reads the response status line + body. Used to prove that early rejections
// still deliver a readable error response when a large body is attached
// (mirrors the Python _body_pending/_drain_pending_body fix).
func rawRequest(t *testing.T, addr, method, path string, headers map[string]string, body []byte) (string, string) {
	t.Helper()
	conn, err := net.DialTimeout("tcp", addr, 5*time.Second)
	if err != nil {
		t.Fatalf("dial: %v", err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(10 * time.Second))
	var b bytes.Buffer
	fmt.Fprintf(&b, "%s %s HTTP/1.1\r\nHost: mimi.invalid\r\nContent-Length: %d\r\nConnection: close\r\n", method, path, len(body))
	for k, v := range headers {
		fmt.Fprintf(&b, "%s: %s\r\n", k, v)
	}
	b.WriteString("\r\n")
	b.Write(body)
	if _, err := conn.Write(b.Bytes()); err != nil {
		t.Fatalf("write request: %v", err)
	}
	br := bufio.NewReader(conn)
	status, err := br.ReadString('\n')
	if err != nil {
		t.Fatalf("read status (connection reset before response?): %v", err)
	}
	rest := make([]byte, 0, 256)
	buf := make([]byte, 4096)
	for {
		n, rerr := br.Read(buf)
		rest = append(rest, buf[:n]...)
		if rerr != nil {
			break
		}
	}
	return strings.TrimSpace(status), string(rest)
}

func TestRejectedLargeBodiesDeliverReadableResponse(t *testing.T) {
	e := newEnv(t)
	addr := e.httpSrv.Listener.Addr().String()
	big := bytes.Repeat([]byte("x"), 200*1024)
	cases := []struct {
		name    string
		path    string
		headers map[string]string
		want    string
	}{
		{"v2 json over 24k limit -> 413", "/v2/mimi/device",
			map[string]string{"Content-Type": "application/json", "X-NYNU-Version": "4"}, "413"},
		{"v2 wrong content-type -> 415", "/v2/mimi/device",
			map[string]string{"Content-Type": "text/plain", "X-NYNU-Version": "4"}, "415"},
		{"v2 missing version -> 426", "/v2/mimi/device",
			map[string]string{"Content-Type": "application/json", "X-NYNU-Package": "cn.nynu.campus"}, "426"},
		{"v2 unknown op -> 404", "/v2/mimi/nope",
			map[string]string{"Content-Type": "application/json", "X-NYNU-Version": "4"}, "404"},
		{"v1 over 24k limit -> 413", "/v1/stats",
			map[string]string{"Content-Type": "application/json", "X-NYNU-Version": "4"}, "413"},
		{"v1 missing version -> 426", "/v1/device",
			map[string]string{"Content-Type": "application/json", "X-NYNU-Package": "cn.nynu.campus"}, "426"},
		{"v1 unknown route -> 404", "/v1/nope",
			map[string]string{"Content-Type": "application/json", "X-NYNU-Version": "4"}, "404"},
	}
	for _, tc := range cases {
		status, body := rawRequest(t, addr, "POST", tc.path, tc.headers, big)
		if !strings.Contains(status, " "+tc.want+" ") {
			t.Errorf("%s: status = %q, want %s (body=%q)", tc.name, status, tc.want, body)
		}
		if !strings.Contains(body, `"error"`) {
			t.Errorf("%s: error body missing: %q", tc.name, body)
		}
	}
}

func TestRateLimitQuotasMatchContract(t *testing.T) {
	e := newEnv(t, func(o *envOpts) { o.rateLimitDisabled = false })
	// v2 submissions quota is 60/minute per caller (untouched by setup).
	v2h := map[string]string{"Content-Type": "application/json", "X-NYNU-Version": "4"}
	payload := []byte(`{"token":"` + userToken + `"}`)
	for i := 1; i <= 60; i++ {
		r := e.do("POST", "/v2/mimi/submissions", payload, v2h)
		if r.status != 200 {
			t.Fatalf("v2 submissions request %d: got %d body=%s", i, r.status, r.body)
		}
	}
	r := e.do("POST", "/v2/mimi/submissions", payload, v2h)
	if r.status != 429 {
		t.Fatalf("v2 submissions 61st request: got %d body=%s", r.status, r.body)
	}
	if code := str(r.json(t)["error"].(map[string]any)["code"]); code != "rate_limited" {
		t.Fatalf("rate limit code = %q", code)
	}

	// v1 /v1/error-report quota is 20/minute per caller (separate scope).
	errBody := []byte(`{"message":"x"}`)
	v1h := map[string]string{"Content-Type": "application/json", "X-NYNU-Version": "4"}
	var last response
	for i := 1; i <= 21; i++ {
		last = e.do("POST", "/v1/error-report", errBody, v1h)
		if i <= 20 && last.status == 429 {
			t.Fatalf("v1 error-report request %d unexpectedly limited", i)
		}
	}
	if last.status != 429 {
		t.Fatalf("v1 error-report 21st request: got %d body=%s", last.status, last.body)
	}
}

func TestAdminFormsRequireCSRFAndOrigin(t *testing.T) {
	e := newEnv(t)
	auth := e.basicAuthHeader()
	form := func(fields map[string]string) []byte {
		v := url.Values{}
		for k, val := range fields {
			v.Set(k, val)
		}
		return []byte(v.Encode())
	}
	post := func(path string, fields map[string]string, extra map[string]string) response {
		h := map[string]string{"Content-Type": "application/x-www-form-urlencoded"}
		for k, v := range auth {
			h[k] = v
		}
		for k, v := range extra {
			h[k] = v
		}
		return e.do("POST", path, form(fields), h)
	}
	origin := map[string]string{"Origin": "https://mimi.invalid"}

	// Missing CSRF token: the action is silently skipped (redirect back).
	r := post("/admin/cat", map[string]string{"action": "create", "name": "无令牌猫"}, origin)
	if r.status != 303 && r.status != 400 {
		t.Fatalf("missing csrf: got %d body=%s", r.status, r.body)
	}
	// Wrong Origin is rejected even with a valid CSRF token later.
	page := e.adminGet("/admin/cats")
	if page.status != 200 {
		t.Fatalf("admin cats page: %d", page.status)
	}
	m := regexp.MustCompile(`name="csrf" value="([0-9a-f]{32})"`).FindSubmatch(page.body)
	if m == nil {
		t.Fatalf("admin page has no csrf token: %s", page.body[:min(400, len(page.body))])
	}
	csrf := string(m[1])
	r = post("/admin/cat", map[string]string{"csrf": csrf, "action": "create", "name": "跨站猫"},
		map[string]string{"Origin": "https://evil.invalid"})
	if r.status != 403 {
		t.Fatalf("bad origin: got %d body=%s", r.status, r.body)
	}
	// Valid CSRF + Origin succeeds and redirects.
	r = post("/admin/cat", map[string]string{"csrf": csrf, "action": "create", "name": "正常猫"}, origin)
	if r.status != 303 {
		t.Fatalf("valid admin cat form: got %d body=%s", r.status, r.body)
	}
	if loc := r.header.Get("Location"); loc == "" {
		t.Fatalf("redirect missing Location")
	}
	// Unauthenticated form POST never reaches the handler.
	h := map[string]string{"Content-Type": "application/x-www-form-urlencoded", "Origin": "https://mimi.invalid"}
	if r := e.do("POST", "/admin/cat", form(map[string]string{"csrf": csrf, "action": "create", "name": "匿名猫"}), h); r.status != 401 {
		t.Fatalf("unauthenticated admin form: got %d", r.status)
	}
	if got := e.queryInt("SELECT COUNT(*) FROM cats WHERE name='正常猫'"); got != 1 {
		t.Fatalf("created cat count = %d", got)
	}
	if got := e.queryInt("SELECT COUNT(*) FROM cats WHERE name IN ('无令牌猫','跨站猫','匿名猫')"); got != 0 {
		t.Fatalf("rejected form created %d cats", got)
	}
}

var _ = http.MethodPost

func TestAdminRejectedPhotoRestoreAndConfirmations(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("审核猫")
	pid := str(e.photo(cat, false, userToken)["photo_id"])
	auth := e.basicAuthHeader()

	// Pages include the external confirm script and destructive-action confirmations.
	page := e.adminGet("/admin/photos")
	if page.status != 200 {
		t.Fatalf("photos page: %d", page.status)
	}
	html := string(page.body)
	for _, want := range []string{"/admin/static/admin.js", "data-confirm=", "确认驳回这张投稿"} {
		if !strings.Contains(html, want) {
			t.Fatalf("photos page missing %q", want)
		}
	}
	if !strings.Contains(page.header.Get("Content-Security-Policy"), "script-src 'self'") {
		t.Fatalf("CSP must allow the external admin script: %s", page.header.Get("Content-Security-Policy"))
	}
	js := e.adminGet("/admin/static/admin.js")
	if js.status != 200 || !strings.Contains(js.header.Get("Content-Type"), "javascript") || !strings.Contains(string(js.body), "confirm(") {
		t.Fatalf("admin.js not served correctly: %d %s", js.status, js.header.Get("Content-Type"))
	}
	csrf := regexp.MustCompile(`name="csrf" value="([0-9a-f]{32})"`).FindStringSubmatch(html)[1]
	form := func(action string) response {
		body := url.Values{"csrf": {csrf}, "photo_id": {pid}, "action": {action}}.Encode()
		h := map[string]string{"Content-Type": "application/x-www-form-urlencoded", "Origin": "https://mimi.invalid"}
		for k, v := range auth {
			h[k] = v
		}
		return e.do("POST", "/admin/photo", []byte(body), h)
	}

	checkRedirect := func(r response, code, want string) {
		t.Helper()
		if r.status != 303 || r.header.Get("Location") != "../admin/photos?photo_result="+code {
			t.Fatalf("unexpected form result %d %q", r.status, r.header.Get("Location"))
		}
		html := string(e.adminGet("/admin/photos?photo_result=" + code).body)
		if !strings.Contains(html, want) || strings.Contains(html, "private-fixture") {
			t.Fatal("incorrect notice")
		}
	}
	e.exec("create trigger fail_photo before update on cat_photos begin select raise(abort,'private-fixture'); end")
	checkRedirect(form("reject"), "failed", "照片操作未确认")
	e.exec("drop trigger fail_photo")
	checkRedirect(form("invalid"), "failed", "照片操作未确认")
	// Reject: hidden from the public gallery, listed under "最近驳回（可恢复）".
	checkRedirect(form("reject"), "ok", "照片操作已完成")
	checkRedirect(form("reject"), "conflict", "照片状态已变化")
	if st := e.queryString("SELECT status FROM cat_photos WHERE photo_id=?", pid); st != "rejected" {
		t.Fatalf("photo status after reject = %q", st)
	}
	gal := e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat})
	if num(gal["total"]) != 0 {
		t.Fatalf("rejected photo leaked into gallery: %v", gal)
	}
	html = string(e.adminGet("/admin/photos").body)
	if !strings.Contains(html, "最近驳回（可恢复）") || !strings.Contains(html, "恢复公开") {
		t.Fatalf("rejected section missing")
	}

	// Restore: approved again, public derived files published, gallery shows it.
	if r := form("restore"); r.status != 303 {
		t.Fatalf("restore form: %d %s", r.status, r.body)
	}
	if st := e.queryString("SELECT status FROM cat_photos WHERE photo_id=?", pid); st != "approved" {
		t.Fatalf("photo status after restore = %q", st)
	}
	gal = e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat})
	if num(gal["total"]) != 1 {
		t.Fatalf("restored photo missing from gallery: %v", gal)
	}
	ph := gal["photos"].([]any)[0].(map[string]any)
	if !strings.Contains(str(ph["thumb"]), "/media/view/"+pid+".") {
		t.Fatalf("restored photo thumb URL wrong: %v", ph["thumb"])
	}
	// Approved photos expose the permanent-delete action with a strong confirmation.
	if html = string(e.adminGet("/admin/photos").body); !strings.Contains(html, "整张删除（不可恢复）") {
		t.Fatalf("approved photos page missing irreversible delete warning")
	}
	// Deleting a photo remains permanent: photo row and public derived files are removed.
	if r := form("delete"); r.status != 303 {
		t.Fatalf("delete form: %d %s", r.status, r.body)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM cat_photos WHERE photo_id=?", pid); n != 0 {
		t.Fatalf("photo row should be deleted")
	}
}
