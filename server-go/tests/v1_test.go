package tests_test

import (
	"encoding/json"
	"net/url"
	"strings"
	"testing"
)

func v1Data(t *testing.T, r response, expected int) map[string]any {
	t.Helper()
	if r.status != expected {
		t.Fatalf("expected status %d, got %d body=%s", expected, r.status, r.body)
	}
	m := r.json(t)
	return m
}

func TestV1DeviceCatalogAndVersionGate(t *testing.T) {
	e := newEnv(t)
	// /v1/device without version header is gated (kotlin min=1 applies to legacy manifest? no: legacy manifest missing -> ungated)
	r := e.v1Post("/v1/device", map[string]any{"token": "v1-device-token-01"})
	if r.status != 200 {
		t.Fatalf("legacy client should be ungated when legacy manifest is absent: %d %s", r.status, r.body)
	}
	m := r.json(t)
	if m["role"] != "user" || m["status"] != "active" || len(str(m["code"])) != 7 {
		t.Fatalf("unexpected device response: %v", m)
	}
	// kotlin package uses kotlin manifest (min=1): version 0 -> 426
	hdr := map[string]string{"X-NYNU-Package": "cn.nynu.campus"}
	r = e.v1Post("/v1/device", map[string]any{"token": "v1-device-token-02"}, hdr)
	if r.status != 426 {
		t.Fatalf("expected 426 for kotlin client without version: %d %s", r.status, r.body)
	}
	em := r.json(t)
	if em["error"] != "upgrade_required" || num(em["minVersionCode"]) != 1 {
		t.Fatalf("unexpected 426 body: %v", em)
	}
	hdr["X-NYNU-Version"] = "1"
	r = e.v1Post("/v1/device", map[string]any{"token": "v1-device-token-02", "code": "XYZ-789"}, hdr)
	if r.status != 200 || r.json(t)["code"] != "XYZ-789" {
		t.Fatalf("expected code registration: %d %s", r.status, r.body)
	}
	// invalid token -> 400 generic body
	r = e.v1Post("/v1/device", map[string]any{"token": "short"})
	if r.status != 400 || r.json(t)["error"] != "请求暂时无法处理" {
		t.Fatalf("expected generic 400: %d %s", r.status, r.body)
	}
	// non-JSON content type -> 415
	raw, _ := json.Marshal(map[string]any{"token": "v1-device-token-01"})
	r = e.do("POST", "/v1/device", raw, map[string]string{"Content-Type": "text/plain"})
	if r.status != 415 {
		t.Fatalf("expected 415: %d %s", r.status, r.body)
	}
	// unknown route -> 404, empty body -> 413
	if r = e.v1Post("/v1/nope", map[string]any{}); r.status != 404 {
		t.Fatalf("expected 404, got %d", r.status)
	}
	if r = e.do("POST", "/v1/device", nil, map[string]string{"Content-Type": "application/json"}); r.status != 413 {
		t.Fatalf("expected 413 for empty body, got %d", r.status)
	}
	// catalog via v1: cover_ids validation
	r = e.v1Post("/v1/cats/catalog", map[string]any{"token": userToken})
	m = v1Data(t, r, 200)
	if m["version"] == nil || len(m["cats"].([]any)) != 0 || len(m["removed"].([]any)) != 0 {
		t.Fatalf("unexpected v1 catalog: %v", m)
	}
	r = e.v1Post("/v1/cats/catalog", map[string]any{"token": userToken, "cover_ids": []string{}})
	if r.status != 400 {
		t.Fatalf("empty cover_ids should be 400: %d", r.status)
	}
	// GET /v1/rules requires term
	rr := e.do("GET", "/v1/rules?term=2026-1", nil, nil)
	if rr.status != 200 || rr.json(t)["term"] != "2026-1" {
		t.Fatalf("rules wrong: %d %s", rr.status, rr.body)
	}
	rr = e.do("GET", "/v1/rules?term=bad", nil, nil)
	if rr.status != 400 {
		t.Fatalf("bad term should be 400: %d", rr.status)
	}
	// update: kotlin manifest served, legacy missing -> 404
	rr = e.do("GET", "/v1/kotlin/update", nil, nil)
	if rr.status != 200 || num(rr.json(t)["versionCode"]) != 4 {
		t.Fatalf("kotlin update wrong: %d %s", rr.status, rr.body)
	}
	rr = e.do("GET", "/v1/update", nil, nil)
	if rr.status != 404 {
		t.Fatalf("missing legacy manifest should be 404: %d", rr.status)
	}
}

func TestV1CatsFlowAndAdminTools(t *testing.T) {
	e := newEnv(t)
	// admin creates cat via v1
	r := e.v1Post("/v1/admin/cat", map[string]any{"token": adminToken, "action": "create", "name": "旧接口猫"})
	created := v1Data(t, r, 200)
	cat := created["cat_id"].(string)
	if !strings.HasPrefix(cat, "cat-local-") || created["status"] != "campus" {
		t.Fatalf("v1 admin/cat wrong: %v", created)
	}
	// admin direct upload via v1 (direct is True)
	r = e.v1Post("/v1/cats/photos", map[string]any{
		"token": adminToken, "cat_id": cat, "image": e.image, "direct": true, "caption": " 首图 ",
	})
	up := v1Data(t, r, 202)
	pid := up["photo_id"].(string)
	if up["status"] != "approved" || up["direct"] != true || up["cat_id"] != cat {
		t.Fatalf("v1 direct upload wrong: %v", up)
	}
	if !strings.HasPrefix(up["thumb"].(string), "data:image/jpeg;base64,") {
		t.Fatalf("v1 upload thumb missing: %v", up)
	}
	// non-admin direct request falls back to pending review
	r = e.v1Post("/v1/cats/photos", map[string]any{"token": userToken, "cat_id": cat, "image": e.image, "direct": true})
	pendingUp := v1Data(t, r, 202)
	if pendingUp["status"] != "pending" || pendingUp["task_id"] == nil {
		t.Fatalf("v1 non-admin direct should be pending: %v", pendingUp)
	}
	// catalog shows 1 public photo
	r = e.v1Post("/v1/cats/catalog", map[string]any{"token": userToken})
	catEntry := v1Data(t, r, 200)["cats"].([]any)[0].(map[string]any)
	if num(catEntry["photo_count"]) != 1 || catEntry["cover"] == "" || catEntry["cover_revision"] == "" {
		t.Fatalf("v1 catalog entry wrong: %v", catEntry)
	}
	// gallery v1
	r = e.v1Post("/v1/cats/gallery", map[string]any{"token": userToken, "cat_id": cat})
	gal := v1Data(t, r, 200)
	if num(gal["total"]) != 1 || gal["append"] != false {
		t.Fatalf("v1 gallery wrong: %v", gal)
	}
	photoRev := gal["photo_revision"].(string)
	ph := gal["photos"].([]any)[0].(map[string]any)
	// v1 like is a toggle
	r = e.v1Post("/v1/cats/like", map[string]any{"token": userToken, "photo_id": pid})
	if like := v1Data(t, r, 200); like["liked"] != true || num(like["likes"]) != 1 {
		t.Fatalf("v1 like toggle on wrong: %v", like)
	}
	r = e.v1Post("/v1/cats/like", map[string]any{"token": userToken, "photo_id": pid})
	if like := v1Data(t, r, 200); like["liked"] != false || num(like["likes"]) != 0 {
		t.Fatalf("v1 like toggle off wrong: %v", like)
	}
	// v1 original / preview return data URLs
	r = e.v1Post("/v1/cats/photo", map[string]any{"token": userToken, "photo_id": pid})
	orig := v1Data(t, r, 200)
	if !strings.HasPrefix(orig["image"].(string), "data:image/jpeg;base64,") {
		t.Fatalf("v1 original not a data url")
	}
	r = e.v1Post("/v1/cats/preview", map[string]any{"token": userToken, "photo_id": pid})
	prev := v1Data(t, r, 200)
	if !strings.HasPrefix(prev["image"].(string), "data:image/webp;base64,") {
		t.Fatalf("v1 preview not a webp data url")
	}
	// pending uploads visible in submissions; cancel via v1
	r = e.v1Post("/v1/cats/submissions", map[string]any{"token": userToken})
	subs := v1Data(t, r, 200)["photos"].([]any)
	if len(subs) != 1 || subs[0].(map[string]any)["status"] != "pending" {
		t.Fatalf("v1 submissions wrong: %v", subs)
	}
	pendID := pendingUp["photo_id"].(string)
	r = e.v1Post("/v1/cats/photo/cancel", map[string]any{"token": userToken, "photo_id": pendID})
	if v1Data(t, r, 200)["cancelled"] != true {
		t.Fatalf("v1 cancel failed")
	}
	// v1 vote flow + ranking
	r = e.v1Post("/v1/cats/vote", map[string]any{"token": userToken, "cat_id": cat})
	if v1Data(t, r, 200)["remaining"] != json.Number("4") {
		t.Fatalf("v1 vote remaining wrong: %s", r.body)
	}
	r = e.v1Post("/v1/cats/ranking", map[string]any{"token": userToken})
	rank := v1Data(t, r, 200)
	if rank["scope"] != "all" || len(rank["voted"].([]any)) != 1 {
		t.Fatalf("v1 ranking wrong: %v", rank)
	}
	// v1 note -> next review overview + vote
	r = e.v1Post("/v1/cats/note", map[string]any{"token": userToken, "cat_id": cat, "text": "旧接口介绍"})
	note := v1Data(t, r, 202)
	if note["status"] != "pending" || len(str(note["revision_id"])) != 32 {
		t.Fatalf("v1 note wrong: %v", note)
	}
	r = e.v1Post("/v1/review/next", map[string]any{"token": otherToken, "kind": "overview"})
	ov := v1Data(t, r, 200)
	if num(ov["groups"].(map[string]any)["note"].(map[string]any)["count"]) != 1 {
		t.Fatalf("v1 review overview wrong: %v", ov)
	}
	r = e.v1Post("/v1/review/next", map[string]any{"token": otherToken, "kind": "note"})
	nt := v1Data(t, r, 200)["task"].(map[string]any)
	if nt["text"] != "旧接口介绍" || nt["kind"] != "note" || nt["quorum"] != json.Number("3") {
		t.Fatalf("v1 review next note wrong: %v", nt)
	}
	// v1 references page
	r = e.v1Post("/v1/reviews/references", map[string]any{"token": otherToken, "task_id": note["task_id"], "offset": 0})
	refs := v1Data(t, r, 200)
	if len(refs["references"].([]any)) != 1 || num(refs["offset"]) != 1 {
		t.Fatalf("v1 references wrong: %v", refs)
	}
	// v1 appeals + cancel
	r = e.v1Post("/v1/appeals", map[string]any{"token": userToken, "target_type": "cat", "target_id": cat, "reason_type": "status", "suggest_status": "adopted"})
	ap := v1Data(t, r, 202)
	if len(ap["ticket"].(string)) != 16 {
		t.Fatalf("v1 appeal wrong: %v", ap)
	}
	r = e.v1Post("/v1/appeals/cancel", map[string]any{"token": userToken, "ticket": ap["ticket"]})
	if v1Data(t, r, 200)["cancelled"] != true {
		t.Fatalf("v1 appeal cancel failed")
	}
	// v1 photo tag with marks and delete / identities
	r = e.v1Post("/v1/admin/cat", map[string]any{"token": adminToken, "action": "create", "name": "第二猫"})
	cat2 := v1Data(t, r, 200)["cat_id"].(string)
	// direct upload with marks for both cats
	r = e.v1Post("/v1/cats/photos", map[string]any{
		"token": adminToken, "cat_id": cat, "image": e.image2, "direct": true, "marks": []map[string]any{
			{"cat_id": cat, "x": 0.2, "y": 0.3}, {"cat_id": cat2, "x": 0.7, "y": 0.8},
		},
	})
	groupUp := v1Data(t, r, 202)
	if groupUp["status"] != "approved" || groupUp["direct"] != true {
		t.Fatalf("v1 group upload wrong: %v", groupUp)
	}
	gpid := groupUp["photo_id"].(string)
	r = e.v1Post("/v1/admin/photo/identities", map[string]any{"token": adminToken, "photo_id": gpid})
	ident := v1Data(t, r, 200)
	if len(ident["cat_ids"].([]any)) != 2 || ident["version"] == "" {
		t.Fatalf("v1 identities wrong: %v", ident)
	}
	// stale version returns 200 with conflict flag on v1
	r = e.v1Post("/v1/admin/photo/identities", map[string]any{"token": adminToken, "photo_id": gpid, "cat_ids": []string{cat}, "version": "000000000000000000000000"})
	if v1Data(t, r, 200)["conflict"] != true {
		t.Fatalf("v1 stale identities should report conflict flag: %s", r.body)
	}
	// scoped removal then whole delete
	r = e.v1Post("/v1/cats/photo/delete", map[string]any{"token": adminToken, "photo_id": gpid, "cat_id": cat2})
	if v1Data(t, r, 200)["removed"] != true {
		t.Fatalf("v1 scoped delete failed")
	}
	if n := e.queryInt("SELECT COUNT(*) FROM cat_gallery_members WHERE photo_id=? AND cat_id=?", gpid, cat2); n != 0 {
		t.Fatalf("photo still in cat2 gallery")
	}
	r = e.v1Post("/v1/cats/photo/delete", map[string]any{"token": adminToken, "photo_id": gpid})
	if v1Data(t, r, 200)["deleted"] != true {
		t.Fatalf("v1 whole delete failed")
	}
	_ = photoRev
	_ = ph
	_ = catEntry
}

func TestV1AdminImportPreviewAndCover(t *testing.T) {
	e := newEnv(t)
	auth := e.basicAuthHeader()
	// admin import (Basic auth)
	photoID := "0123456789abcdef0123456789abcdef"
	r := e.v1Post("/v1/admin/import", map[string]any{
		"cat_id": "import-cat", "cat_name": "导入猫", "status": "campus", "photo_id": photoID,
		"image": e.image, "raw": true,
	}, auth)
	imp := v1Data(t, r, 201)
	if imp["status"] != "approved" || imp["photo_id"] != photoID {
		t.Fatalf("import wrong: %v", imp)
	}
	// re-import without replace -> exists
	r = e.v1Post("/v1/admin/import", map[string]any{
		"cat_id": "import-cat", "cat_name": "导入猫", "photo_id": photoID, "image": e.image,
	}, auth)
	if v1Data(t, r, 201)["status"] != "exists" {
		t.Fatalf("re-import should report exists: %s", r.body)
	}
	// import without Basic auth -> 401
	r = e.v1Post("/v1/admin/import", map[string]any{"cat_id": "x"})
	if r.status != 401 || r.header.Get("Www-Authenticate") != `Basic realm="NYNU"` {
		t.Fatalf("import without auth should be 401: %d %v", r.status, r.header)
	}
	// preview update
	r = e.v1Post("/v1/admin/preview", map[string]any{"photo_id": photoID, "preview": e.image2}, auth)
	if pv := v1Data(t, r, 201); pv["status"] != "preview" {
		t.Fatalf("preview wrong: %v", pv)
	}
	// cover via v1 admin token
	r = e.v1Post("/v1/admin/cover", map[string]any{"token": adminToken, "cat_id": "import-cat", "image": e.image})
	cover := v1Data(t, r, 200)
	if cover["cat_id"] != "import-cat" || !strings.HasPrefix(cover["cover"].(string), "data:image/jpeg;base64,") {
		t.Fatalf("v1 cover wrong: %v", cover)
	}
	// replace import with explicit whitelisted thumb
	r = e.v1Post("/v1/admin/import", map[string]any{
		"cat_id": "import-cat", "cat_name": "导入猫", "photo_id": photoID, "image": e.image2, "replace": true,
	}, auth)
	if v1Data(t, r, 201)["status"] != "replaced" {
		t.Fatalf("replace import failed: %s", r.body)
	}
}

func TestV1SuggestionsFeedbackStatsErrors(t *testing.T) {
	e := newEnv(t)
	uid := "11111111-1111-4111-8111-111111111111"
	// single image suggestion
	r := e.v1Post("/v1/suggestions", map[string]any{
		"id": uid, "category": "feature", "message": "希望增加\n夜间模式\r\n谢谢", "token": userToken, "image": e.image,
	})
	if r.status != 202 || r.json(t)["accepted"] != true {
		t.Fatalf("single suggestion failed: %d %s", r.status, r.body)
	}
	// identical retry is idempotent
	r = e.v1Post("/v1/suggestions", map[string]any{
		"id": uid, "category": "feature", "message": "希望增加\n夜间模式\r\n谢谢", "token": userToken, "image": e.image,
	})
	if r.status != 202 {
		t.Fatalf("idempotent suggestion retry failed: %d %s", r.status, r.body)
	}
	// same id different content rejected
	r = e.v1Post("/v1/suggestions", map[string]any{
		"id": uid, "category": "issue", "message": "changed", "token": userToken,
	})
	if r.status != 400 {
		t.Fatalf("reused id with different content should be 400: %d", r.status)
	}
	// multi image (2..5)
	uid2 := "22222222-2222-4222-8222-222222222222"
	r = e.v1Post("/v1/suggestions", map[string]any{
		"id": uid2, "category": "issue", "message": "多图反馈", "token": otherToken,
		"images": []string{e.image, e.image2},
	})
	if r.status != 202 {
		t.Fatalf("multi suggestion failed: %d %s", r.status, r.body)
	}
	// both image and images rejected
	r = e.v1Post("/v1/suggestions", map[string]any{
		"id": "33333333-3333-4333-8333-333333333333", "category": "issue", "message": "both", "token": userToken,
		"image": e.image, "images": []string{e.image},
	})
	if r.status != 400 {
		t.Fatalf("image+images should be 400: %d", r.status)
	}
	// stored formats: single raw data URL; multi JSON array
	if got := e.queryString("SELECT image FROM suggestions WHERE id=?", uid); got != e.image {
		t.Fatalf("single image should be raw data URL")
	}
	if got := e.queryString("SELECT image FROM suggestions WHERE id=?", uid2); !strings.HasPrefix(got, `["data:image/jpeg;base64,`) || !strings.Contains(got, `", "data:image/jpeg;base64,`) {
		t.Fatalf("multi image should be JSON array with default separators, got %.60s", got)
	}
	// cancel suggestion
	r = e.v1Post("/v1/suggestions/cancel", map[string]any{"id": uid, "token": userToken})
	if r.status != 200 || r.json(t)["accepted"] != true {
		t.Fatalf("cancel suggestion failed: %d %s", r.status, r.body)
	}
	if e.queryString("SELECT message FROM suggestions WHERE id=?", uid) != "" || e.queryString("SELECT status FROM suggestions WHERE id=?", uid) != "cancelled" {
		t.Fatalf("cancel should clear message and set cancelled")
	}
	// cancel by other token -> 400
	r = e.v1Post("/v1/suggestions/cancel", map[string]any{"id": uid2, "token": userToken})
	if r.status != 400 {
		t.Fatalf("cancel by other should be 400: %d", r.status)
	}

	// course feedback and approval into rules
	r = e.v1Post("/v1/feedback", map[string]any{"term": "2026-1", "course": "CS101", "method": "考试", "name": "计算机导论"})
	if r.status != 202 {
		t.Fatalf("feedback failed: %d %s", r.status, r.body)
	}
	r = e.v1Post("/v1/feedback", map[string]any{"term": "2026-1", "course": "CS101", "method": "考试"})
	if r.status != 202 {
		t.Fatalf("feedback upsert without name failed: %d", r.status)
	}
	if got := e.queryString("SELECT name FROM feedback WHERE term='2026-1' AND course='CS101'"); got != "计算机导论" {
		t.Fatalf("empty name should keep existing name, got %q", got)
	}
	r = e.v1Post("/v1/feedback", map[string]any{"term": "bad", "course": "CS101", "method": "考试"})
	if r.status != 400 {
		t.Fatalf("bad term should be 400: %d", r.status)
	}

	// error reports: sanitize, hash device, hourly rate limit 5
	report := map[string]any{
		"version": "0.2.0", "version_code": 4, "device": "android-id-123", "kind": "sync",
		"phase": "grades", "code": "E1", "message": "同步失败<script>", "detail": map[string]any{"a": 1},
	}
	for i := 0; i < 5; i++ {
		r = e.v1Post("/v1/error-report", report)
		if r.status != 200 || r.json(t)["accepted"] != true {
			t.Fatalf("error report #%d failed: %d %s", i, r.status, r.body)
		}
	}
	r = e.v1Post("/v1/error-report", report)
	if r.status != 200 || r.json(t)["accepted"] != false || r.json(t)["reason"] != "rate" {
		t.Fatalf("6th error report should be rate limited: %d %s", r.status, r.body)
	}
	if got := e.queryString("SELECT message FROM error_reports LIMIT 1"); got != "同步失败script" {
		t.Fatalf("error message not sanitized: %q", got)
	}
	if got := e.queryString("SELECT length(device) FROM error_reports LIMIT 1"); got != "16" {
		t.Fatalf("device should be a 16-char hash: %q", got)
	}
	r = e.v1Post("/v1/error-report", map[string]any{"kind": "", "message": "x"})
	if r.status != 400 {
		t.Fatalf("missing kind should be 400: %d", r.status)
	}

	// stats batch: accepted once, duplicate second time, validation strict
	batch := map[string]any{
		"batch": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "install": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "version": "0.2.0",
		"events": []map[string]any{
			{"day": "2026-12-21", "event": "open", "target": "app", "n": 1},
			{"day": "2026-12-21", "event": "module", "target": "library", "n": 2},
			{"day": "2026-12-21", "event": "module", "target": "sportsGrades", "n": 2},
			{"day": "2026-12-21", "event": "sync_ok", "target": "grades", "n": 3},
		},
	}
	r = e.v1Post("/v1/stats", batch, map[string]string{"X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "1"})
	if r.status != 200 || r.json(t)["duplicate"] != false {
		t.Fatalf("stats first ingest failed: %d %s", r.status, r.body)
	}
	r = e.v1Post("/v1/stats", batch, map[string]string{"X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "1"})
	if r.status != 200 || r.json(t)["duplicate"] != true {
		t.Fatalf("stats duplicate should be flagged: %d %s", r.status, r.body)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM activity"); n != 3 {
		t.Fatalf("activity rows should exclude retired sportsGrades, got %d", n)
	}
	if got := e.queryString("SELECT client FROM activity WHERE target='grades'"); got != "kotlin" {
		t.Fatalf("client family should be kotlin, got %q", got)
	}
	bad := map[string]any{"batch": "not-a-uuid", "install": "x", "version": "0.2.0", "events": []any{}}
	if r = e.v1Post("/v1/stats", bad); r.status != 400 {
		t.Fatalf("bad batch should be 400: %d", r.status)
	}
}

func TestAdminPagesAndForms(t *testing.T) {
	e := newEnv(t)
	// create some data to render
	cat := e.cat("后台猫")
	e.photo(cat, false, userToken)
	e.v1Post("/v1/feedback", map[string]any{"term": "2026-1", "course": "MATH1", "method": "考查", "name": "高数"})

	// all admin pages require Basic auth
	r := e.do("GET", "/admin", nil, nil)
	if r.status != 401 {
		t.Fatalf("admin without auth should be 401: %d", r.status)
	}
	for _, page := range []string{"", "/feedback", "/courses", "/devices", "/reviews", "/appeals", "/changes", "/errors",
		"/cats", "/photos", "/update", "/map", "/health"} {
		r = e.adminGet("/admin" + page)
		if r.status != 200 || !strings.Contains(r.header.Get("Content-Type"), "text/html") {
			t.Fatalf("admin%s failed: %d %s", page, r.status, r.body[:min(200, len(r.body))])
		}
		if !strings.Contains(string(r.body), "南师一览管理") {
			t.Fatalf("admin%s missing layout", page)
		}
	}
	// static css requires auth too
	if r = e.adminGet("/admin/static/admin.css"); r.status != 200 || !strings.Contains(r.header.Get("Content-Type"), "text/css") {
		t.Fatalf("admin css failed: %d", r.status)
	}
	// dashboard contains queue and sections
	dash := string(e.adminGet("/admin").body)
	for _, want := range []string{"待处理事项", "每日活跃安装", "进度反馈", "模块打开次数", "版本分布", "登录与同步", "课程反馈与规则"} {
		if !strings.Contains(dash, want) {
			t.Fatalf("dashboard missing %q", want)
		}
	}
	// extract csrf token from a form on courses page
	courses := string(e.adminGet("/admin/courses").body)
	if !strings.Contains(courses, `name="csrf" value="`) {
		t.Fatalf("courses page missing csrf field")
	}
	csrf := between(courses, `name="csrf" value="`, `"`)
	form := url.Values{}
	form.Set("id", "1")
	form.Set("decision", "approve")
	form.Set("next", "courses")
	form.Set("csrf", csrf)
	headers := e.basicAuthHeader()
	headers["Content-Type"] = "application/x-www-form-urlencoded"
	headers["Origin"] = "https://mimi.invalid"
	r = e.do("POST", "/admin/review", []byte(form.Encode()), headers)
	if r.status != 303 || r.header.Get("Location") != "courses" {
		t.Fatalf("admin review approve failed: %d loc=%s body=%s", r.status, r.header.Get("Location"), r.body)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM rules WHERE term='2026-1' AND course='MATH1'"); n != 1 {
		t.Fatalf("rule not created by approval")
	}
	// wrong origin -> 403
	form.Set("id", "1")
	bad := e.basicAuthHeader()
	bad["Content-Type"] = "application/x-www-form-urlencoded"
	bad["Origin"] = "https://evil.example"
	if r = e.do("POST", "/admin/review", []byte(form.Encode()), bad); r.status != 403 {
		t.Fatalf("bad origin should be 403: %d", r.status)
	}
	// missing csrf -> 400 for review
	form2 := url.Values{"id": {"1"}, "decision": {"approve"}}
	if r = e.do("POST", "/admin/review", []byte(form2.Encode()), headers); r.status != 400 {
		t.Fatalf("missing csrf should be 400: %d", r.status)
	}

	// photos page shows pending upload and approve via form
	photosHTML := string(e.adminGet("/admin/photos").body)
	pid := e.queryString("SELECT photo_id FROM cat_photos WHERE status='pending' LIMIT 1")
	if !strings.Contains(photosHTML, pid) {
		t.Fatalf("photos admin page missing pending photo %s", pid)
	}
	form = url.Values{"photo_id": {pid}, "action": {"approve"}, "csrf": {csrf}}
	r = e.do("POST", "/admin/photo", []byte(form.Encode()), headers)
	if r.status != 303 {
		t.Fatalf("admin photo approve failed: %d %s", r.status, r.body)
	}
	if e.queryString("SELECT status FROM cat_photos WHERE photo_id=?", pid) != "approved" {
		t.Fatalf("photo not approved by admin form")
	}
	// thumb endpoint serves jpeg
	r = e.adminGet("/admin/media/thumb/" + pid)
	if r.status != 200 || r.header.Get("Content-Type") != "image/jpeg" || !strings.HasPrefix(string(r.body), "\xff\xd8\xff") {
		t.Fatalf("thumb endpoint failed: %d %v", r.status, r.header)
	}
	// cats page: create and update with csrf
	form = url.Values{"action": {"create"}, "name": {"表单新猫"}, "status": {"adopted"}, "note": {"来自网页后台"}, "csrf": {csrf}}
	r = e.do("POST", "/admin/cat", []byte(form.Encode()), headers)
	if r.status != 303 || !strings.HasPrefix(r.header.Get("Location"), "../admin/cats?q=cat-web-") {
		t.Fatalf("admin cat create failed: %d loc=%s", r.status, r.header.Get("Location"))
	}
	newID := e.queryString("SELECT cat_id FROM cats WHERE name='表单新猫'")
	if newID == "" || e.queryString("SELECT text FROM cat_notes WHERE cat_id=?", newID) != "来自网页后台" {
		t.Fatalf("web cat not created properly: %q", newID)
	}
	form = url.Values{"action": {"update"}, "cat_id": {newID}, "name": {"改名后的猫"}, "status": {"missing"}, "note": {"改过的介绍"}, "csrf": {csrf}}
	r = e.do("POST", "/admin/cat", []byte(form.Encode()), headers)
	if r.status != 303 {
		t.Fatalf("admin cat update failed: %d", r.status)
	}
	if e.queryString("SELECT name FROM cats WHERE cat_id=?", newID) != "改名后的猫" ||
		e.queryString("SELECT status FROM cats WHERE cat_id=?", newID) != "missing" {
		t.Fatalf("web cat update not applied")
	}
	if n := e.queryInt("SELECT COUNT(*) FROM cat_change_log WHERE cat_id=? AND source='web-admin'", newID); n < 3 {
		t.Fatalf("web-admin change log entries expected >=3, got %d", n)
	}
	// device form: promote device to reviewer using its code
	code := e.queryString("SELECT device_code FROM devices WHERE device_hash=?", hashToken(userToken))
	form = url.Values{"code": {code}, "action": {"reviewer"}, "csrf": {csrf}}
	r = e.do("POST", "/admin/device", []byte(form.Encode()), headers)
	if r.status != 303 || !strings.HasPrefix(r.header.Get("Location"), "../admin/devices") {
		t.Fatalf("admin device action failed: %d %s", r.status, r.header.Get("Location"))
	}
	if e.queryString("SELECT role FROM devices WHERE device_hash=?", hashToken(userToken)) != "reviewer" {
		t.Fatalf("device role not updated")
	}
	// device page with search
	if r = e.adminGet("/admin/devices?q=" + url.QueryEscape(code)); r.status != 200 || !strings.Contains(string(r.body), code) {
		t.Fatalf("device search failed: %d", r.status)
	}
	// invalid range -> 400
	if r = e.adminGet("/admin?from=bad&to=2026-01-01"); r.status != 400 {
		t.Fatalf("invalid dashboard range should be 400: %d", r.status)
	}
}

func TestV1SuggestionMineListsOnlyOwnSubmissions(t *testing.T) {
	e := newEnv(t)
	first := "aaaaaaaa-1111-4111-8111-111111111111"
	second := "bbbbbbbb-2222-4222-8222-222222222222"
	foreign := "cccccccc-3333-4333-8333-333333333333"
	for _, s := range []struct{ id, msg, token string }{
		{first, "我的第一条反馈", userToken},
		{second, "我的第二条反馈", userToken},
		{foreign, "别人的反馈", otherToken},
	} {
		r := e.v1Post("/v1/suggestions", map[string]any{"id": s.id, "category": "issue", "message": s.msg, "token": s.token})
		if r.status != 202 {
			t.Fatalf("submit failed: %d %s", r.status, r.body)
		}
	}
	if r := e.v1Post("/v1/suggestions/cancel", map[string]any{"id": second, "token": userToken}); r.status != 200 {
		t.Fatalf("cancel failed: %d %s", r.status, r.body)
	}
	r := e.v1Post("/v1/suggestions/mine", map[string]any{"token": userToken})
	if r.status != 200 {
		t.Fatalf("mine failed: %d %s", r.status, r.body)
	}
	items, _ := r.json(t)["items"].([]any)
	if len(items) != 2 {
		t.Fatalf("want 2 own items, got %d: %s", len(items), r.body)
	}
	if items[0].(map[string]any)["id"] != second {
		t.Fatalf("newest item should come first: %v", items)
	}
	got := map[string]map[string]any{}
	for _, it := range items {
		m := it.(map[string]any)
		got[m["id"].(string)] = m
	}
	if _, ok := got[foreign]; ok {
		t.Fatalf("foreign suggestion leaked: %s", r.body)
	}
	if got[first]["status"] != "pending" || got[first]["message"] != "我的第一条反馈" || got[first]["received"] == "" {
		t.Fatalf("pending item wrong: %v", got[first])
	}
	if got[second]["status"] != "cancelled" || got[second]["message"] != "" {
		t.Fatalf("withdrawn item wrong: %v", got[second])
	}
	// handled keeps the admin's cancelled status with its message; it is
	// presented as handled so the client can show 已处理 rather than 已撤销.
	e.exec("UPDATE suggestions SET status='cancelled' WHERE id=?", first)
	r = e.v1Post("/v1/suggestions/mine", map[string]any{"token": userToken})
	items, _ = r.json(t)["items"].([]any)
	for _, it := range items {
		if m := it.(map[string]any); m["id"] == first && m["status"] != "handled" {
			t.Fatalf("handled item should report handled: %v", m)
		}
	}
	// invalid payloads are rejected
	for _, payload := range []map[string]any{
		{"token": "short"},
		{"token": userToken, "extra": true},
		{},
	} {
		if r = e.v1Post("/v1/suggestions/mine", payload); r.status != 400 {
			t.Fatalf("invalid mine payload should be 400: %d %s", r.status, r.body)
		}
	}
}

func between(s, start, end string) string {
	i := strings.Index(s, start)
	if i < 0 {
		return ""
	}
	rest := s[i+len(start):]
	j := strings.Index(rest, end)
	if j < 0 {
		return ""
	}
	return rest[:j]
}
