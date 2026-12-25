package tests_test

import (
	"bytes"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"mime/multipart"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// Kotlin 正式发布签名证书 SHA-256（CN=NYNU Campus Kotlin）。Go OTA 信任配置与
// Windows 管理 API 测试必须固定此值；不得为兼容错误签名包修改。
const kotlinReleaseCertSHA256 = "27ee0941ac6fa72d382868e1adb6c9160a00aacaac196d96356f9fcbecf67d32"

func (e *testEnv) adminAPI(method, path string, payload any, withCSRF bool) response {
	e.t.Helper()
	var body []byte
	ctype := ""
	if payload != nil {
		switch v := payload.(type) {
		case []byte:
			body = v
		default:
			body, _ = json.Marshal(payload)
			ctype = "application/json"
		}
	}
	h := map[string]string{
		"Authorization": e.basicAuthHeader()["Authorization"],
		"Origin":        "https://mimi.invalid",
	}
	if ctype != "" {
		h["Content-Type"] = ctype
	}
	if withCSRF {
		h["X-NYNU-CSRF"] = e.csrfToken()
	}
	return e.do(method, path, body, h)
}

func (e *testEnv) csrfToken() string {
	e.t.Helper()
	resp := e.adminAPI("GET", "/admin/api/summary", nil, false)
	if resp.status != 200 {
		e.t.Fatalf("summary: %d %s", resp.status, resp.body)
	}
	obj := resp.json(e.t)
	tok, _ := obj["csrf_token"].(string)
	if tok == "" {
		e.t.Fatalf("summary missing csrf_token: %s", resp.body)
	}
	return tok
}

func TestAdminAPIAuthSessionCapabilitiesAndSummary(t *testing.T) {
	env := newEnv(t)

	// Unauthenticated requests are rejected with Basic challenge.
	req, _ := http.NewRequest("GET", env.httpSrv.URL+"/admin/api/summary", nil)
	resp, err := noRedirectClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != 401 || !strings.Contains(resp.Header.Get("WWW-Authenticate"), "Basic") {
		t.Fatalf("expected 401 basic challenge, got %d %q", resp.StatusCode, resp.Header.Get("WWW-Authenticate"))
	}

	// GET summary works with Basic auth and exposes csrf_token for the desktop.
	sum := env.adminAPI("GET", "/admin/api/summary", nil, false)
	if sum.status != 200 {
		t.Fatalf("summary: %d %s", sum.status, sum.body)
	}
	if ct := sum.header.Get("Content-Type"); !strings.HasPrefix(ct, "application/json") {
		t.Fatalf("unexpected content type %q", ct)
	}
	if cc := sum.header.Get("Cache-Control"); cc != "no-store" {
		t.Fatalf("unexpected cache-control %q", cc)
	}
	obj := sum.json(t)
	tok, _ := obj["csrf_token"].(string)
	if len(tok) != 32 {
		t.Fatalf("csrf_token invalid: %q", tok)
	}
	for _, key := range []string{"generated_at", "service_version", "feedback_total", "pending_feedback", "handled_feedback",
		"pending_reviews", "pending_photo_reviews", "pending_appeals", "suggestions_total", "devices_total", "cats_total", "photos"} {
		if _, ok := obj[key]; !ok {
			t.Fatalf("summary missing %s: %s", key, sum.body)
		}
	}
	if obj["service_version"] != "0.1.0-go.20261225d" {
		t.Fatalf("unexpected service_version %v", obj["service_version"])
	}
	public, _ := obj["public_version"].(map[string]any)
	if public == nil || public["versionName"] != "0.2.0" || public["versionCode"].(json.Number).String() != "4" {
		t.Fatalf("unexpected public_version: %v", obj["public_version"])
	}

	session := env.adminAPI("GET", "/admin/api/session", nil, false)
	if session.status != 200 || session.json(t)["csrf"] != tok {
		t.Fatalf("session csrf mismatch: %d %s", session.status, session.body)
	}

	capResp := env.adminAPI("GET", "/admin/api/capabilities", nil, false)
	if capResp.status != 200 {
		t.Fatalf("capabilities: %d %s", capResp.status, capResp.body)
	}
	caps := capResp.json(t)
	feats, _ := caps["features"].(map[string]any)
	if feats["cats_write"] != true || feats["update_read"] != true || feats["update_publish"] != false ||
		feats["map_publish"] != false || feats["ops_service_restart"] != false {
		t.Fatalf("unexpected feature flags: %v", feats)
	}
	limits, _ := caps["limits"].(map[string]any)
	if limits["page_size_max"].(json.Number).String() != "100" {
		t.Fatalf("unexpected limits: %v", limits)
	}

	// Exact /admin/api has no trailing route.
	root := env.adminAPI("GET", "/admin/api", nil, false)
	if root.status != 404 || root.json(t)["code"] != "not_found" {
		t.Fatalf("expected json 404, got %d %s", root.status, root.body)
	}
}

func TestAdminAPIWriteCSRFOriginAndAudit(t *testing.T) {
	env := newEnv(t)
	payload := map[string]any{"name": "测试猫", "status": "campus", "aliases": "小猫", "note": "性格温顺"}

	// Missing CSRF is rejected.
	noCSRF := env.adminAPI("POST", "/admin/api/cats", payload, false)
	if noCSRF.status != 403 || noCSRF.json(t)["code"] != "csrf_invalid" {
		t.Fatalf("expected csrf_invalid, got %d %s", noCSRF.status, noCSRF.body)
	}
	// Wrong origin is rejected even with a valid CSRF token.
	raw, _ := json.Marshal(payload)
	badOrigin := env.do("POST", "/admin/api/cats", raw, map[string]string{
		"Authorization": env.basicAuthHeader()["Authorization"],
		"Origin":        "https://evil.invalid",
		"X-NYNU-CSRF":   env.csrfToken(),
		"Content-Type":  "application/json",
	})
	if badOrigin.status != 403 || badOrigin.json(t)["code"] != "origin_not_allowed" {
		t.Fatalf("expected origin_not_allowed, got %d %s", badOrigin.status, badOrigin.body)
	}

	created := env.adminAPI("POST", "/admin/api/cats", payload, true)
	if created.status != 201 {
		t.Fatalf("create cat: %d %s", created.status, created.body)
	}
	catID := created.json(t)["cat_id"].(string)
	if !strings.HasPrefix(catID, "cat-local-") {
		t.Fatalf("unexpected cat_id %q", catID)
	}
	if n := env.queryInt("SELECT COUNT(*) FROM cat_change_log WHERE cat_id=? AND source='windows-desktop'", catID); n != 1 {
		t.Fatalf("expected change log entry, got %d", n)
	}

	// Duplicate/invalid bodies.
	bad := env.adminAPI("POST", "/admin/api/cats", []byte("{bad"), true)
	if bad.status != 400 || bad.json(t)["code"] != "invalid_json" {
		t.Fatalf("expected invalid_json, got %d %s", bad.status, bad.body)
	}

	// Patch updates fields and logs only changed ones.
	patched := env.adminAPI("PATCH", "/admin/api/cats/"+catID, map[string]any{
		"status": "adopted", "aliases": "小猫,咪咪", "note": "已领养",
	}, true)
	if patched.status != 200 {
		t.Fatalf("patch cat: %d %s", patched.status, patched.body)
	}
	changed, _ := patched.json(t)["changed"].([]any)
	if len(changed) != 3 {
		t.Fatalf("expected 3 changed fields, got %v", patched.body)
	}
	if got := env.queryString("SELECT status FROM cats WHERE cat_id=?", catID); got != "adopted" {
		t.Fatalf("status not updated: %q", got)
	}
	if n := env.queryInt("SELECT COUNT(*) FROM cat_change_log WHERE cat_id=? AND field='status' AND old_value='campus' AND new_value='adopted'", catID); n != 1 {
		t.Fatalf("missing status change log")
	}

	// List/search/detail.
	list := env.adminAPI("GET", "/admin/api/cats?q="+urlQuery("测试")+"&status=adopted&page=1&page_size=10", nil, false)
	if list.status != 200 {
		t.Fatalf("list cats: %d %s", list.status, list.body)
	}
	lobj := list.json(t)
	if lobj["total"].(json.Number).String() != "1" {
		t.Fatalf("expected 1 cat, got %s", list.body)
	}
	item := lobj["items"].([]any)[0].(map[string]any)
	if item["name"] != "测试猫" || item["status_label"] != "已领养" || item["note"] != "已领养" {
		t.Fatalf("unexpected cat item: %v", item)
	}
	detail := env.adminAPI("GET", "/admin/api/cats/"+catID, nil, false)
	if detail.status != 200 {
		t.Fatalf("cat detail: %d %s", detail.status, detail.body)
	}
	dobj := detail.json(t)
	if _, ok := dobj["cat"].(map[string]any); !ok {
		t.Fatalf("detail missing cat: %s", detail.body)
	}
	if _, ok := dobj["photos"].([]any); !ok {
		t.Fatalf("detail photos must be array: %s", detail.body)
	}
	if _, ok := dobj["changes"].([]any); !ok {
		t.Fatalf("detail changes must be array")
	}
	// Invalid ids / unknown routes / empty lists.
	if r := env.adminAPI("GET", "/admin/api/cats/bad%20id", nil, false); r.status != 400 {
		t.Fatalf("expected 400 invalid cat id, got %d", r.status)
	}
	if r := env.adminAPI("GET", "/admin/api/nope", nil, false); r.status != 404 || r.json(t)["code"] != "not_found" {
		t.Fatalf("expected 404, got %d %s", r.status, r.body)
	}
	empty := env.adminAPI("GET", "/admin/api/feedback", nil, false)
	if empty.status != 200 || !strings.Contains(string(empty.body), `"items":[]`) {
		t.Fatalf("empty feedback must return []: %d %s", empty.status, empty.body)
	}
}

func urlQuery(s string) string {
	return url.QueryEscape(s)
}

func TestAdminAPIPhotoReviewUploadTagsCoverAndRevisions(t *testing.T) {
	env := newEnv(t)
	catA := env.cat("甲猫")
	catB := env.cat("乙猫")
	// Create an approved photo through the existing admin import endpoint.
	imp := env.v1Post("/v1/admin/import", map[string]any{
		"cat_id": catA, "cat_name": "甲猫", "image": env.image, "status": "campus",
	}, map[string]string{"Authorization": env.basicAuthHeader()["Authorization"]})
	if imp.status != 201 && imp.status != 200 {
		t.Fatalf("import photo: %d %s", imp.status, imp.body)
	}
	photoID := imp.json(t)["photo_id"].(string)

	// Photos list contains the required review fields and tag names.
	pl := env.adminAPI("GET", "/admin/api/photos?cat_id="+catA, nil, false)
	if pl.status != 200 {
		t.Fatalf("photos list: %d %s", pl.status, pl.body)
	}
	pobj := pl.json(t)
	items := pobj["items"].([]any)
	if len(items) != 1 {
		t.Fatalf("expected 1 photo, got %s", pl.body)
	}
	pitem := items[0].(map[string]any)
	if pitem["cat_name"] != "甲猫" || !strings.HasPrefix(pitem["thumb_url"].(string), "admin/media/thumb/") {
		t.Fatalf("unexpected photo item: %v", pitem)
	}
	if _, ok := pitem["tag_cat_ids"].([]any); !ok {
		t.Fatalf("tag_cat_ids must be array: %v", pitem)
	}
	pd := env.adminAPI("GET", "/admin/api/photos/"+photoID, nil, false)
	if pd.status != 200 || pd.json(t)["photo"] == nil {
		t.Fatalf("photo detail: %d %s", pd.status, pd.body)
	}

	// Multi-cat tags update relation and gallery revisions.
	beforeA := env.queryInt("SELECT gallery_revision FROM cats WHERE cat_id=?", catA)
	beforeB := env.queryInt("SELECT gallery_revision FROM cats WHERE cat_id=?", catB)
	beforeCatalog := env.queryInt("SELECT revision FROM catalog_state WHERE id=1")
	tags := env.adminAPI("POST", "/admin/api/photos/"+photoID+"/tags", map[string]any{
		"cat_ids": []string{catA, catB}, "group_photo": true,
	}, true)
	if tags.status != 200 {
		t.Fatalf("tags: %d %s", tags.status, tags.body)
	}
	if got := env.queryInt("SELECT gallery_revision FROM cats WHERE cat_id=?", catB); got <= beforeB {
		t.Fatalf("cat B gallery_revision did not advance: %d -> %d", beforeB, got)
	}
	if got := env.queryInt("SELECT gallery_revision FROM cats WHERE cat_id=?", catA); got <= beforeA {
		t.Fatalf("cat A gallery_revision did not advance: %d -> %d", beforeA, got)
	}
	if got := env.queryInt("SELECT revision FROM catalog_state WHERE id=1"); got <= beforeCatalog {
		t.Fatalf("catalog revision did not advance: %d -> %d", beforeCatalog, got)
	}
	if got := env.queryInt("SELECT COUNT(*) FROM cat_photo_tags WHERE photo_id=? AND status='approved'", photoID); got != 2 {
		t.Fatalf("expected 2 approved tags, got %d", got)
	}
	primary := env.adminAPI("POST", "/admin/api/photos/"+photoID+"/tags", map[string]any{
		"cat_ids": []string{catA, catB}, "primary_cat_id": catB, "group_photo": true,
	}, true)
	if primary.status != 200 || env.queryString("SELECT cat_id FROM cat_photos WHERE photo_id=?", photoID) != catB {
		t.Fatalf("primary cat update failed: %d %s", primary.status, primary.body)
	}
	if got := env.queryInt("SELECT COUNT(*) FROM cat_gallery_members WHERE photo_id=?", photoID); got != 2 {
		t.Fatalf("group photo lost an approved gallery identity: members=%d", got)
	}
	legacyTags := env.adminAPI("POST", "/admin/api/photos/"+photoID+"/tags", map[string]any{
		"cat_ids": []string{catA, catB}, "group_photo": true,
	}, true)
	if legacyTags.status != 200 || env.queryString("SELECT cat_id FROM cat_photos WHERE photo_id=?", photoID) != catB {
		t.Fatalf("legacy tags call must preserve the primary cat: %d %s", legacyTags.status, legacyTags.body)
	}
	badPrimary := env.adminAPI("POST", "/admin/api/photos/"+photoID+"/tags", map[string]any{
		"cat_ids": []string{catA}, "primary_cat_id": catB,
	}, true)
	if badPrimary.status != 400 {
		t.Fatalf("primary cat outside cat_ids must fail: %d %s", badPrimary.status, badPrimary.body)
	}
	badTags := env.adminAPI("POST", "/admin/api/photos/"+photoID+"/tags", map[string]any{"cat_ids": []string{}}, true)
	if badTags.status != 400 {
		t.Fatalf("expected 400 for empty cat_ids, got %d", badTags.status)
	}

	// Cover set from approved photo: versioned cover asset + catalog revision.
	beforeCoverCatalog := env.queryInt("SELECT revision FROM catalog_state WHERE id=1")
	cover := env.adminAPI("POST", "/admin/api/cats/"+catA+"/cover", map[string]any{"photo_id": photoID}, true)
	if cover.status != 200 {
		t.Fatalf("set cover: %d %s", cover.status, cover.body)
	}
	cobj := cover.json(t)
	rev, _ := cobj["cover_revision"].(string)
	if rev == "" {
		t.Fatalf("missing cover_revision: %s", cover.body)
	}
	storeDir := env.cfg.CatDir
	if _, err := os.Stat(filepath.Join(storeDir, "covers", catA+"."+rev+".webp")); err != nil {
		t.Fatalf("cover asset missing: %v", err)
	}
	if got := env.queryInt("SELECT revision FROM catalog_state WHERE id=1"); got <= beforeCoverCatalog {
		t.Fatalf("catalog revision did not advance after cover")
	}
	// Cover for a cat that does not own the photo is rejected.
	coverWrong := env.adminAPI("POST", "/admin/api/cats/cat-nonexistent/cover", map[string]any{"photo_id": photoID}, true)
	if coverWrong.status != 404 && coverWrong.status != 409 {
		t.Fatalf("expected 404/409 for wrong cover, got %d %s", coverWrong.status, coverWrong.body)
	}

	// Photo actions on a pending user submission: reject -> restore -> approve.
	pendingID := env.photo(catA, false, userToken)["photo_id"].(string)
	if r := env.adminAPI("POST", "/admin/api/photos/"+pendingID+"/action", map[string]any{"action": "reject"}, true); r.status != 200 {
		t.Fatalf("reject: %d %s", r.status, r.body)
	}
	if got := env.queryString("SELECT status FROM cat_photos WHERE photo_id=?", pendingID); got != "rejected" {
		t.Fatalf("expected rejected, got %q", got)
	}
	if r := env.adminAPI("POST", "/admin/api/photos/"+pendingID+"/action", map[string]any{"action": "restore"}, true); r.status != 200 {
		t.Fatalf("restore: %d %s", r.status, r.body)
	}
	if got := env.queryString("SELECT status FROM cat_photos WHERE photo_id=?", pendingID); got != "pending" {
		t.Fatalf("expected pending after restore, got %q", got)
	}
	// Permanent delete requires the explicit confirmation string.
	delNoConfirm := env.adminAPI("POST", "/admin/api/photos/"+pendingID+"/action", map[string]any{"action": "delete"}, true)
	if delNoConfirm.status != 400 || delNoConfirm.json(t)["code"] != "confirm_required" {
		t.Fatalf("expected confirm_required, got %d %s", delNoConfirm.status, delNoConfirm.body)
	}
	del := env.adminAPI("POST", "/admin/api/photos/"+pendingID+"/action", map[string]any{
		"action": "delete", "confirm": "PERMANENT_DELETE",
	}, true)
	if del.status != 200 || del.json(t)["status"] != "deleted" {
		t.Fatalf("delete: %d %s", del.status, del.body)
	}
	// Another pending photo can be approved directly.
	pending2 := env.photo(catA, false, userToken)["photo_id"].(string)
	if r := env.adminAPI("POST", "/admin/api/photos/"+pending2+"/action", map[string]any{"action": "approve"}, true); r.status != 200 {
		t.Fatalf("approve: %d %s", r.status, r.body)
	}

	// Multipart streaming upload (JPEG body). Use a distinct image so it is not deduplicated.
	jpegRaw := decodeTestDataURL(t, env.image2)
	up := env.adminMultipart("/admin/api/photos/upload", map[string]string{
		"group_photo": "false", "caption": "接口上传测试",
	}, []string{"cat_ids", "cat_ids"}, []string{catA, catB}, "image", "upload.jpg", jpegRaw)
	if up.status != 201 {
		t.Fatalf("upload: %d %s", up.status, up.body)
	}
	uobj := up.json(t)
	newPhoto := uobj["photo_id"].(string)
	if uobj["status"] != "approved" || uobj["deduplicated"] != false {
		t.Fatalf("unexpected upload result: %s", up.body)
	}
	// Same bytes again -> deduplicated.
	up2 := env.adminMultipart("/admin/api/photos/upload", map[string]string{"caption": "重复"}, []string{"cat_ids"}, []string{catA}, "image", "dup.jpg", jpegRaw)
	if up2.status != 200 || up2.json(t)["deduplicated"] != true || up2.json(t)["photo_id"] != newPhoto {
		t.Fatalf("expected dedup response: %d %s", up2.status, up2.body)
	}
	// Upload with multiple cat tags marks group_photo.
	if got := env.queryInt("SELECT group_photo FROM cat_photos WHERE photo_id=?", newPhoto); got != 1 {
		t.Fatalf("expected group_photo=1, got %d", got)
	}
}

func decodeTestDataURL(t *testing.T, dataURL string) []byte {
	t.Helper()
	i := strings.Index(dataURL, ",")
	if i < 0 {
		t.Fatal("bad data url")
	}
	raw, err := base64.StdEncoding.DecodeString(dataURL[i+1:])
	if err != nil {
		t.Fatal(err)
	}
	return raw
}

func sha256HexBytes(raw []byte) string {
	sum := sha256.Sum256(raw)
	return hex.EncodeToString(sum[:])
}

func (e *testEnv) adminMultipart(path string, fields map[string]string, multiKeys []string, multiVals []string, fileField, fileName string, fileBytes []byte) response {
	e.t.Helper()
	var buf bytes.Buffer
	mw := multipart.NewWriter(&buf)
	for k, v := range fields {
		_ = mw.WriteField(k, v)
	}
	for i, k := range multiKeys {
		_ = mw.WriteField(k, multiVals[i])
	}
	fw, err := mw.CreateFormFile(fileField, fileName)
	if err != nil {
		e.t.Fatal(err)
	}
	_, _ = fw.Write(fileBytes)
	_ = mw.Close()
	return e.do("POST", path, buf.Bytes(), map[string]string{
		"Authorization": e.basicAuthHeader()["Authorization"],
		"Origin":        "https://mimi.invalid",
		"X-NYNU-CSRF":   e.csrfToken(),
		"Content-Type":  mw.FormDataContentType(),
	})
}

func TestAdminAPIFeedbackDevicesErrorsOpsAndLists(t *testing.T) {
	env := newEnv(t)
	// Seed synthetic feedback, device role, error report, review history, appeal.
	env.exec(`INSERT INTO suggestions(id,received,category,message,device_hash,status,image) VALUES (?,?,?,?,?,?,?)`,
		"s-1", "2026-12-22T01:00:00+08:00", "feature", "希望增加夜间模式", strings.Repeat("d", 64), "pending", "")
	env.exec(`INSERT INTO error_reports(received,version,version_code,device,kind,phase,code,message,detail) VALUES (?,?,?,?,?,?,?,?,?)`,
		"2026-12-22T01:05:00+08:00", "0.2.2", 6, strings.Repeat("e", 64), "crash", "start", "E1", "boom", strings.Repeat("详情", 400))

	fb := env.adminAPI("GET", "/admin/api/feedback?status=pending", nil, false)
	if fb.status != 200 {
		t.Fatalf("feedback list: %d %s", fb.status, fb.body)
	}
	fbObj := fb.json(t)
	if fbObj["total"].(json.Number).String() != "1" {
		t.Fatalf("expected 1 feedback: %s", fb.body)
	}
	fitem := fbObj["items"].([]any)[0].(map[string]any)
	if strings.Contains(string(fb.body), strings.Repeat("d", 64)) {
		t.Fatalf("feedback list leaked device_hash: %s", fb.body)
	}
	if len([]rune(fitem["message_excerpt"].(string))) > 280 {
		t.Fatalf("excerpt too long")
	}
	fd := env.adminAPI("GET", "/admin/api/feedback/s-1", nil, false)
	if fd.status != 200 || strings.Contains(string(fd.body), strings.Repeat("d", 64)) {
		t.Fatalf("feedback detail: %d %s", fd.status, fd.body)
	}
	res := env.adminAPI("POST", "/admin/api/feedback/s-1/resolve", map[string]any{"action": "handled"}, true)
	if res.status != 200 || res.json(t)["status"] != "handled" {
		t.Fatalf("resolve feedback: %d %s", res.status, res.body)
	}
	if r := env.adminAPI("POST", "/admin/api/feedback/missing/resolve", map[string]any{"action": "handled"}, true); r.status != 404 {
		t.Fatalf("expected 404 resolve unknown, got %d", r.status)
	}

	devs := env.adminAPI("GET", "/admin/api/devices?q=test-admin", nil, false)
	if devs.status != 200 {
		t.Fatalf("devices: %d %s", devs.status, devs.body)
	}
	dbody := string(devs.body)
	if strings.Contains(dbody, hashToken(adminToken)) || strings.Contains(dbody, "device_hash") || strings.Contains(dbody, adminToken) {
		t.Fatalf("devices list leaked credentials/hash: %s", dbody)
	}
	// Find the admin device code then ban/unban it (last admin protection is enforced).
	code := env.queryString("SELECT device_code FROM devices WHERE device_hash=?", hashToken(userToken))
	ban := env.adminAPI("POST", "/admin/api/devices/"+code+"/action", map[string]any{"action": "ban"}, true)
	if ban.status != 200 {
		t.Fatalf("ban device: %d %s", ban.status, ban.body)
	}
	if got := env.queryString("SELECT status FROM devices WHERE device_code=?", code); got != "blocked" {
		t.Fatalf("device not blocked: %q", got)
	}
	repeat := env.adminAPI("POST", "/admin/api/devices/"+code+"/action", map[string]any{"action": "unban"}, true)
	if repeat.status != 200 {
		t.Fatalf("unban device: %d %s", repeat.status, repeat.body)
	}

	errs := env.adminAPI("GET", "/admin/api/errors?client_version=0.2.2", nil, false)
	if errs.status != 200 {
		t.Fatalf("errors: %d %s", errs.status, errs.body)
	}
	eitems := errs.json(t)["items"].([]any)
	if len(eitems) != 1 {
		t.Fatalf("expected 1 error report: %s", errs.body)
	}
	excerpt := eitems[0].(map[string]any)["detail_excerpt"].(string)
	if len([]rune(excerpt)) > 280 || strings.Contains(string(errs.body), strings.Repeat("e", 64)) {
		t.Fatalf("error detail excerpt/masking invalid: %s", errs.body)
	}

	for _, p := range []string{"/admin/api/reviews", "/admin/api/reviews?status=history", "/admin/api/appeals", "/admin/api/changes"} {
		r := env.adminAPI("GET", p, nil, false)
		if r.status != 200 || !strings.Contains(string(r.body), `"items":[]`) && r.status == 200 && !strings.Contains(string(r.body), `"items":`) {
			t.Fatalf("%s: %d %s", p, r.status, r.body)
		}
	}

	// Export formats.
	jsonExp := env.adminAPI("GET", "/admin/api/export/cats?format=json", nil, false)
	if jsonExp.status != 200 {
		t.Fatalf("export json: %d %s", jsonExp.status, jsonExp.body)
	}
	eobj := jsonExp.json(t)
	if _, ok := eobj["cats"].([]any); !ok {
		t.Fatalf("export missing cats: %s", jsonExp.body)
	}
	csvExp := env.adminAPI("GET", "/admin/api/export/cats?format=csv", nil, false)
	if csvExp.status != 200 || !strings.Contains(string(csvExp.body), "cat_id,name,status,aliases") {
		t.Fatalf("export csv: %d %s", csvExp.status, csvExp.body)
	}
	zipExp := env.adminAPI("GET", "/admin/api/export/cats?format=zip", nil, false)
	if zipExp.status != 200 || !strings.HasPrefix(zipExp.header.Get("Content-Type"), "application/zip") {
		t.Fatalf("export zip: %d %q", zipExp.status, zipExp.header.Get("Content-Type"))
	}
}

func TestAdminAPIOpsBackupsDeploymentHealthAndLockedActions(t *testing.T) {
	env := newEnv(t)
	// Synthetic app root with current symlink + releases; synthetic backup dir.
	tmp := t.TempDir()
	appRoot := filepath.Join(tmp, "app")
	if err := os.MkdirAll(filepath.Join(appRoot, "releases", "0.1.0-go.20261222m"), 0o755); err != nil {
		t.Fatal(err)
	}
	symlinkOK := true
	if err := os.Symlink(filepath.Join("releases", "0.1.0-go.20261222m"), filepath.Join(appRoot, "current")); err != nil {
		// Windows without Developer Mode cannot create symlinks; deployment
		// symlink resolution is covered on Linux/CI and production.
		symlinkOK = false
	}
	_ = os.WriteFile(filepath.Join(appRoot, "releases", "0.1.0-go.20261222m", "notes.txt"), []byte("native admin api"), 0o644)
	backupDir := filepath.Join(tmp, "backups")
	bdir := filepath.Join(backupDir, "backup-20261222-033000")
	if err := os.MkdirAll(bdir, 0o755); err != nil {
		t.Fatal(err)
	}
	dbBytes := []byte("sqlite-sample")
	_ = os.WriteFile(filepath.Join(bdir, "service.sqlite3"), dbBytes, 0o644)
	manifest, _ := json.Marshal(map[string]any{
		"format_version": 1, "created_at": "2026-12-22T03:30:05Z",
		"db_sha256": strings.Repeat("a", 64), "db_bytes": len(dbBytes),
		"total_bytes": 1000, "file_count": 2, "photo_count": 0,
	})
	_ = os.WriteFile(filepath.Join(bdir, "backup-manifest.json"), manifest, 0o644)
	_ = os.WriteFile(filepath.Join(backupDir, "latest.txt"), []byte("backup-20261222-033000\n"), 0o644)

	env.cfg.AppRoot = appRoot
	env.cfg.BackupDir = backupDir

	bk := env.adminAPI("GET", "/admin/api/backups", nil, false)
	if bk.status != 200 {
		t.Fatalf("backups: %d %s", bk.status, bk.body)
	}
	bobj := bk.json(t)
	bitems := bobj["items"].([]any)
	if len(bitems) != 1 {
		t.Fatalf("expected 1 backup: %s", bk.body)
	}
	bi := bitems[0].(map[string]any)
	if bi["name"] != "backup-20261222-033000" || bi["is_latest"] != true || bi["integrity_ok"] != true ||
		bi["bytes"].(json.Number).String() != "1000" {
		t.Fatalf("unexpected backup item: %v", bi)
	}

	dep := env.adminAPI("GET", "/admin/api/ops/deployment", nil, false)
	if dep.status != 200 {
		t.Fatalf("deployment: %d %s", dep.status, dep.body)
	}
	dobj := dep.json(t)
	if symlinkOK && dobj["current_version"] != "0.1.0-go.20261222m" {
		t.Fatalf("unexpected current_version: %s", dep.body)
	}
	rels := dobj["releases"].([]any)
	if len(rels) != 1 || rels[0].(map[string]any)["notes"] != "native admin api" {
		t.Fatalf("unexpected releases: %s", dep.body)
	}

	cert := env.adminAPI("GET", "/admin/api/ops/cert", nil, false)
	if cert.status != 200 {
		t.Fatalf("cert: %d %s", cert.status, cert.body)
	}
	// Missing cert file must not fail; returns null fields.
	if cert.json(t)["not_after"] != nil {
		t.Fatalf("expected null not_after without cert file: %s", cert.body)
	}

	health := env.adminAPI("GET", "/admin/api/ops/health", nil, false)
	if health.status != 200 {
		t.Fatalf("health: %d %s", health.status, health.body)
	}
	hobj := health.json(t)
	for _, k := range []string{"go", "memory", "uptime_seconds", "load", "network", "disk", "backup"} {
		if _, ok := hobj[k]; !ok {
			t.Fatalf("health missing %s: %s", k, health.body)
		}
	}

	for _, p := range []string{"/admin/api/ops/service/restart", "/admin/api/ops/nginx/reload", "/admin/api/ops/nginx/check"} {
		r := env.adminAPI("POST", p, map[string]any{"confirm": "anything"}, true)
		if r.status != 403 || r.json(t)["code"] != "feature_disabled" {
			t.Fatalf("%s must be locked: %d %s", p, r.status, r.body)
		}
	}
}

func TestAdminAPIOTAAndMapContractWithLockedPublish(t *testing.T) {
	env := newEnv(t)
	// OTA history includes the current manifest from test env (versionCode 4).
	h := env.adminAPI("GET", "/admin/api/update/history?channel=kotlin", nil, false)
	if h.status != 200 {
		t.Fatalf("ota history: %d %s", h.status, h.body)
	}
	hobj := h.json(t)
	if hobj["channel"] != "kotlin" || hobj["current"] == nil {
		t.Fatalf("unexpected ota history: %s", h.body)
	}
	cur := hobj["current"].(map[string]any)
	if cur["versionCode"].(json.Number).String() != "4" || cur["is_current"] != true ||
		!strings.Contains(cur["release_url"].(string), "/releases/nynu-campus-0.2.0-4.apk") {
		t.Fatalf("unexpected current item: %v", cur)
	}
	// current endpoint
	cu := env.adminAPI("GET", "/admin/api/update/current?channel=kotlin", nil, false)
	if cu.status != 200 || cu.json(t)["published"] != true {
		t.Fatalf("ota current: %d %s", cu.status, cu.body)
	}
	// Base64 publish is never accepted (streaming only).
	b64 := env.adminAPI("POST", "/admin/api/update/publish", map[string]any{
		"channel": "kotlin", "versionCode": 7, "apk_base64": "AAAA",
	}, true)
	if b64.status != 413 || b64.json(t)["code"] != "apk_base64_not_allowed" {
		t.Fatalf("expected base64 rejection, got %d %s", b64.status, b64.body)
	}
	// Default locked publish.
	locked := env.adminAPI("POST", "/admin/api/update/publish", map[string]any{
		"channel": "kotlin", "versionCode": 7, "versionName": "0.2.3", "sha256": strings.Repeat("a", 64),
		"confirm": "PUBLISH OTA kotlin 7",
	}, true)
	if locked.status != 403 || locked.json(t)["code"] != "feature_disabled" {
		t.Fatalf("publish must be locked: %d %s", locked.status, locked.body)
	}
	rlocked := env.adminAPI("POST", "/admin/api/update/rollback", map[string]any{
		"channel": "kotlin", "to_versionCode": 3, "confirm": "ROLLBACK OTA kotlin 3",
	}, true)
	if rlocked.status != 403 || rlocked.json(t)["code"] != "feature_disabled" {
		t.Fatalf("rollback must be locked: %d %s", rlocked.status, rlocked.body)
	}
	// Stage endpoint requires multipart.
	stageBad := env.adminAPI("POST", "/admin/api/update/stage", map[string]any{"channel": "kotlin"}, true)
	if stageBad.status != 400 {
		t.Fatalf("expected 400 for non-multipart stage, got %d", stageBad.status)
	}

	// Map packs contract with a synthetic base store.
	mapRoot := t.TempDir()
	packBytes := []byte("PK\x03\x04synthetic-map-pack")
	packSum := sha256HexBytes(packBytes)
	_ = os.MkdirAll(filepath.Join(mapRoot, "versions", "2026.12.22"), 0o755)
	_ = os.WriteFile(filepath.Join(mapRoot, "versions", "2026.12.22", "pack.zip"), packBytes, 0o644)
	manifest := map[string]any{
		"schema": 1, "kind": "nynu-campus-base-pack", "version": "2026.12.22", "schemaVersion": 1,
		"requires": "none", "minAppVersionCode": 1, "file": "pack.zip", "bytes": len(packBytes),
		"sha256": packSum, "builtAt": "2026-12-22T00:00:00Z", "publishedAt": "2026-12-22T00:00:00Z",
		"notes": "synthetic", "distribution": "restricted",
		"downloadUrl": "/v1/campus-map/base/2026.12.22/pack.zip",
	}
	mraw, _ := json.Marshal(manifest)
	_ = os.WriteFile(filepath.Join(mapRoot, "latest.json"), mraw, 0o644)
	_ = os.MkdirAll(filepath.Join(mapRoot, "manifests"), 0o755)
	_ = os.WriteFile(filepath.Join(mapRoot, "manifests", "2026.12.22.json"), mraw, 0o644)
	env.cfg.MapBaseDir = mapRoot
	env.cfg.MapBaseEnabled = true

	mp := env.adminAPI("GET", "/admin/api/map/packs", nil, false)
	if mp.status != 200 {
		t.Fatalf("map packs: %d %s", mp.status, mp.body)
	}
	mobj := mp.json(t)
	packs := mobj["packs"].([]any)
	if len(packs) != 2 {
		t.Fatalf("expected 2 map packs: %s", mp.body)
	}
	baseState := packs[0].(map[string]any)
	if baseState["kind"] != "base" || baseState["download_switch"] != true || baseState["current"] == nil {
		t.Fatalf("unexpected base pack state: %v", baseState)
	}
	curPack := baseState["current"].(map[string]any)
	if curPack["version"] != "2026.12.22" || curPack["sha256"] != packSum {
		t.Fatalf("unexpected map pack info: %v", curPack)
	}
	hist := baseState["history"].([]any)
	if len(hist) != 1 {
		t.Fatalf("expected 1 history entry: %v", hist)
	}
	mh := env.adminAPI("GET", "/admin/api/map/packs/base/history", nil, false)
	if mh.status != 200 || len(mh.json(t)["items"].([]any)) != 1 {
		t.Fatalf("map history: %d %s", mh.status, mh.body)
	}
	if r := env.adminAPI("POST", "/admin/api/map/packs/base/rollback", map[string]any{
		"kind": "base", "version": "2026.12.22", "confirm": "ROLLBACK MAP base 2026.12.22",
	}, true); r.status != 403 || r.json(t)["code"] != "feature_disabled" {
		t.Fatalf("map rollback must be locked: %d %s", r.status, r.body)
	}

	// Enable release writes: publish still needs pinned cert; map rollback works
	// with the exact confirmation phrase and leaves an audit entry.
	env.cfg.ReleaseWrite = true
	if r := env.adminAPI("POST", "/admin/api/map/packs/base/rollback", map[string]any{
		"kind": "base", "version": "2026.12.22", "confirm": "wrong",
	}, true); r.status != 400 || r.json(t)["code"] != "confirm_required" {
		t.Fatalf("expected confirm error: %d %s", r.status, r.body)
	}
	if r := env.adminAPI("POST", "/admin/api/map/packs/base/rollback", map[string]any{
		"kind": "base", "version": "2026.12.22", "confirm": "ROLLBACK MAP base 2026.12.22",
	}, true); r.status != 200 || r.json(t)["ok"] != true {
		t.Fatalf("map rollback failed: %d %s", r.status, r.body)
	}
	capAfter := env.adminAPI("GET", "/admin/api/capabilities", nil, false)
	feats := capAfter.json(t)["features"].(map[string]any)
	if feats["update_publish"] != true || feats["map_publish"] != true {
		t.Fatalf("features should reflect release write: %v", feats)
	}
}

func TestAdminAPIOTAStageWithRealAPKWhenProvided(t *testing.T) {
	apk := os.Getenv("NYNU_APK_TEST_FILE")
	if apk == "" {
		t.Skip("NYNU_APK_TEST_FILE not set")
	}
	raw, err := os.ReadFile(apk)
	if err != nil {
		t.Fatal(err)
	}
	env := newEnv(t)
	// Bump current test manifest version below the candidate.
	env.exec("UPDATE devices SET status='active' WHERE 1=1")
	stage := env.adminMultipart("/admin/api/update/stage", map[string]string{
		"channel": "kotlin", "versionCode": "6", "versionName": "0.2.2", "minVersionCode": "1",
		"notes": "stage test", "sha256": sha256HexBytes(raw),
	}, nil, nil, "apk", "candidate.apk", raw)
	if stage.status != 201 {
		t.Fatalf("stage: %d %s", stage.status, stage.body)
	}
	obj := stage.json(t)
	if obj["validated"] != true || obj["versionCode"].(json.Number).String() != "6" ||
		obj["signing_cert_sha256"] != kotlinReleaseCertSHA256 || obj["publish_locked"] != true {
		t.Fatalf("unexpected stage result: %s", stage.body)
	}
	// A caller-provided wrong certificate expectation must be rejected.
	wrongCert := env.adminMultipart("/admin/api/update/stage", map[string]string{
		"channel": "kotlin", "versionCode": "6", "versionName": "0.2.2", "minVersionCode": "1",
		"notes": "wrong cert", "sha256": sha256HexBytes(raw),
		"expected_signing_cert_sha256": strings.Repeat("0", 64),
	}, nil, nil, "apk", "candidate.apk", raw)
	if wrongCert.status != 400 || wrongCert.json(t)["code"] != "cert_mismatch" {
		t.Fatalf("expected cert_mismatch: %d %s", wrongCert.status, wrongCert.body)
	}
	// A server pin that is not the Kotlin formal certificate must reject staging.
	env.cfg.SigningCertSHA256 = strings.Repeat("0", 64)
	pinWrong := env.adminMultipart("/admin/api/update/stage", map[string]string{
		"channel": "kotlin", "versionCode": "6", "versionName": "0.2.2", "minVersionCode": "1",
		"notes": "pin wrong", "sha256": sha256HexBytes(raw),
	}, nil, nil, "apk", "candidate.apk", raw)
	if pinWrong.status != 400 || pinWrong.json(t)["code"] != "cert_not_trusted" {
		t.Fatalf("expected cert_not_trusted: %d %s", pinWrong.status, pinWrong.body)
	}
	env.cfg.SigningCertSHA256 = ""
	// Metadata mismatch must be rejected by server-side manifest parsing.
	// (versionName in the APK is 0.2.2; requesting 9.9.9 should fail.)
	bad := env.adminMultipart("/admin/api/update/stage", map[string]string{
		"channel": "kotlin", "versionCode": "6", "versionName": "9.9.9", "minVersionCode": "1",
		"notes": "mismatch", "sha256": sha256HexBytes(raw),
	}, nil, nil, "apk", "candidate.apk", raw)
	if bad.status != 400 || bad.json(t)["code"] != "apk_version_mismatch" {
		t.Fatalf("expected version mismatch: %d %s", bad.status, bad.body)
	}
	// A tampered APK must fail server-side signature/digest verification.
	tampered := append([]byte(nil), raw...)
	tampered[len(tampered)/2] ^= 0xff
	tr := env.adminMultipart("/admin/api/update/stage", map[string]string{
		"channel": "kotlin", "versionCode": "6", "versionName": "0.2.2", "minVersionCode": "1",
		"notes": "tampered",
	}, nil, nil, "apk", "candidate.apk", tampered)
	if tr.status != 400 {
		t.Fatalf("tampered APK must be rejected: %d %s", tr.status, tr.body)
	}

	// Publish/rollback path is gated by explicit server config + pinned cert.
	releaseDir := t.TempDir()
	env.cfg.ReleaseWrite = true
	env.cfg.ReleaseAPKDir = releaseDir
	env.cfg.SigningCertSHA256 = kotlinReleaseCertSHA256
	stagedID := obj["staged_id"].(string)
	wrongConfirm := env.adminAPI("POST", "/admin/api/update/publish", map[string]any{
		"channel": "kotlin", "staged_id": stagedID, "confirm": "wrong",
	}, true)
	if wrongConfirm.status != 400 || wrongConfirm.json(t)["code"] != "confirm_required" {
		t.Fatalf("expected confirm_required: %d %s", wrongConfirm.status, wrongConfirm.body)
	}
	pub := env.adminAPI("POST", "/admin/api/update/publish", map[string]any{
		"channel": "kotlin", "staged_id": stagedID, "confirm": "PUBLISH OTA kotlin 6",
	}, true)
	if pub.status != 200 {
		t.Fatalf("publish: %d %s", pub.status, pub.body)
	}
	pobj := pub.json(t)
	if pobj["ok"] != true || pobj["previous_version"].(json.Number).String() != "4" {
		t.Fatalf("unexpected publish result: %s", pub.body)
	}
	// The public manifest now serves version 6 and the release APK exists.
	upd := env.do("GET", "/v1/kotlin/update", nil, nil)
	if upd.status != 200 || upd.json(t)["versionCode"].(json.Number).String() != "6" {
		t.Fatalf("public manifest not updated: %d %s", upd.status, upd.body)
	}
	if info, err := os.Stat(filepath.Join(releaseDir, "nynu-campus-0.2.2-6.apk")); err != nil || info.Size() != int64(len(raw)) {
		t.Fatalf("release APK missing: %v", err)
	}
	hist := env.adminAPI("GET", "/admin/api/update/history?channel=kotlin", nil, false)
	hobj := hist.json(t)
	if hobj["current"].(map[string]any)["versionCode"].(json.Number).String() != "6" {
		t.Fatalf("history current not 6: %s", hist.body)
	}
	if len(hobj["items"].([]any)) < 2 {
		t.Fatalf("history should retain previous version: %s", hist.body)
	}
	// Rollback requires the target version's APK to still exist in the release dir
	// (production keeps old APKs).
	if err := os.WriteFile(filepath.Join(releaseDir, "nynu-campus-0.2.0-4.apk"), []byte("old-release"), 0o644); err != nil {
		t.Fatal(err)
	}
	rb := env.adminAPI("POST", "/admin/api/update/rollback", map[string]any{
		"channel": "kotlin", "to_versionCode": 4, "confirm": "ROLLBACK OTA kotlin 4",
	}, true)
	if rb.status != 200 {
		t.Fatalf("rollback: %d %s", rb.status, rb.body)
	}
	upd2 := env.do("GET", "/v1/kotlin/update", nil, nil)
	if upd2.status != 200 || upd2.json(t)["versionCode"].(json.Number).String() != "4" {
		t.Fatalf("manifest not rolled back: %d %s", upd2.status, upd2.body)
	}
}
