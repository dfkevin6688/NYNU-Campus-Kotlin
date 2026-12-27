package tests_test

import (
	"context"
	"encoding/json"
	"net/http"
	"net/url"
	"strings"
	"testing"
)

func adminSessionLogin(t *testing.T, e *testEnv, username, password string) (token, csrf, role string) {
	t.Helper()
	raw, _ := json.Marshal(map[string]string{"username": username, "password": password})
	res := e.do("POST", "/admin/api/session/login", raw, map[string]string{
		"Content-Type": "application/json", "Origin": "https://mimi.invalid",
	})
	if res.status != 200 {
		t.Fatalf("login %s: %d %s", username, res.status, res.body)
	}
	obj := res.json(t)
	token, _ = obj["token"].(string)
	csrf, _ = obj["csrf"].(string)
	role, _ = obj["role"].(string)
	if token == "" || csrf == "" || role == "" {
		t.Fatalf("incomplete login response: %s", res.body)
	}
	return token, csrf, role
}

func adminSessionPost(t *testing.T, e *testEnv, path, token, csrf string, payload any) response {
	t.Helper()
	raw, _ := json.Marshal(payload)
	return e.do("POST", path, raw, map[string]string{
		"Authorization": "Bearer " + token,
		"Origin":        "https://mimi.invalid",
		"Content-Type":  "application/json",
		"X-NYNU-CSRF":   csrf,
	})
}

func adminFormPost(t *testing.T, e *testEnv, path string, values url.Values) response {
	t.Helper()
	headers := map[string]string{
		"Content-Type": "application/x-www-form-urlencoded",
		"Origin":       "https://mimi.invalid",
	}
	for k, v := range e.basicAuthHeader() {
		headers[k] = v
	}
	return e.do("POST", path, []byte(values.Encode()), headers)
}

// TestAdminRejectIndependentAppeal covers the independent info-correction
// appeal type (not a photo submission or tag vote): reject keeps the appeal
// record and vote history, accepts only a super administrator and refreshes
// app/Web list and summary counts consistently.
func TestAdminRejectIndependentAppeal(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("纠错目标猫")

	// Submit through the real public v2 endpoint.
	ap := e.v2("appeals", userToken, 202, map[string]any{
		"target_type": "cat", "target_id": cat, "reason_type": "name",
		"detail": "名字写错", "suggest_name": "不应被应用",
	})
	ticket := ap["ticket"].(string)
	taskID := ap["task_id"].(string)
	if len(ticket) != 16 || len(taskID) != 32 {
		t.Fatalf("unexpected appeal ids: %v", ap)
	}
	// A regular voter casts one vote before the administrator rejects.
	vote := e.v2("review/vote", otherToken, 200, map[string]any{"task_id": taskID, "vote": "yes"})
	if vote["decision"] != "pending" {
		t.Fatalf("single vote must keep appeal pending: %v", vote)
	}
	if got := e.queryInt("SELECT COUNT(*) FROM review_votes WHERE task_id=?", taskID); got != 1 {
		t.Fatalf("setup vote missing: %d", got)
	}

	// Pending visibility in native API and old Web pages.
	pending := e.adminAPI("GET", "/admin/api/appeals?status=pending", nil, false)
	if pending.status != 200 || !strings.Contains(string(pending.body), ticket) {
		t.Fatalf("pending appeal missing from admin list: %d %s", pending.status, pending.body)
	}
	page := e.adminGet("/admin/appeals?status=pending")
	if page.status != 200 || !strings.Contains(string(page.body), ticket) ||
		!strings.Contains(string(page.body), "../admin/appeals/reject") ||
		!strings.Contains(string(page.body), "驳回纠错") {
		t.Fatalf("old Web pending appeal page lacks reject action: %d %s", page.status, page.body)
	}
	caps := e.adminAPI("GET", "/admin/api/capabilities", nil, false)
	if caps.status != 200 || caps.json(t)["features"].(map[string]any)["appeals_reject"] != true {
		t.Fatalf("appeals_reject capability missing: %d %s", caps.status, caps.body)
	}
	sum := e.adminAPI("GET", "/admin/api/summary", nil, false)
	if num(sum.json(t)["pending_appeals"]) != 1 {
		t.Fatalf("pending_appeals before reject: %s", sum.body)
	}

	// Permission boundaries for the native endpoint.
	noAuthReq, _ := http.NewRequest("POST", e.httpSrv.URL+"/admin/api/appeals/"+ticket+"/reject", nil)
	noAuthRes, err := noRedirectClient.Do(noAuthReq)
	if err != nil {
		t.Fatal(err)
	}
	noAuthRes.Body.Close()
	if noAuthRes.StatusCode != 401 {
		t.Fatalf("reject without auth = %d, want 401", noAuthRes.StatusCode)
	}
	if r := e.adminAPI("POST", "/admin/api/appeals/"+ticket+"/reject", nil, false); r.status != 403 || r.json(t)["code"] != "csrf_invalid" {
		t.Fatalf("reject without CSRF must be 403 csrf_invalid: %d %s", r.status, r.body)
	}
	ok := e.adminAPI("POST", "/admin/api/appeals/"+ticket+"/reject", nil, true)
	if ok.status != 200 || ok.json(t)["ok"] != true || ok.json(t)["status"] != "rejected" {
		t.Fatalf("reject appeal: %d %s", ok.status, ok.body)
	}
	if got := e.queryString("SELECT status FROM review_tasks WHERE task_id=?", taskID); got != "rejected" {
		t.Fatalf("task state after basic reject = %q, want rejected", got)
	}
	// Reject again is a state conflict.
	if r := e.adminAPI("POST", "/admin/api/appeals/"+ticket+"/reject", nil, true); r.status != 409 || r.json(t)["code"] != "state_conflict" {
		t.Fatalf("repeat reject = %d %s, want 409 state_conflict", r.status, r.body)
	}
	if r := e.adminAPI("POST", "/admin/api/appeals/"+ticket+"/cancel", nil, true); r.status != 409 || r.json(t)["code"] != "state_conflict" {
		t.Fatalf("cancel after reject = %d %s, want 409 state_conflict", r.status, r.body)
	}
	if r := e.adminAPI("POST", "/admin/api/appeals/no-such-appeal/reject", nil, true); r.status != 404 || r.json(t)["code"] != "not_found" {
		t.Fatalf("unknown appeal = %d %s, want 404 not_found", r.status, r.body)
	}

	// The rejected appeal keeps history, votes and does not apply suggestions.
	if got := e.queryString("SELECT status FROM appeals WHERE appeal_id=?", ticket); got != "rejected" {
		t.Fatalf("appeal state=%q want rejected", got)
	}
	if got := e.queryString("SELECT resolved_at FROM appeals WHERE appeal_id=?", ticket); got == "" {
		t.Fatal("rejected appeal missing resolved_at")
	}
	if got := e.queryString("SELECT status FROM review_tasks WHERE task_id=?", taskID); got != "rejected" {
		t.Fatalf("task state=%q want rejected", got)
	}
	if got := e.queryString("SELECT decided_at FROM review_tasks WHERE task_id=?", taskID); got == "" {
		t.Fatal("rejected task missing decided_at")
	}
	if got := e.queryInt("SELECT COUNT(*) FROM review_votes WHERE task_id=?", taskID); got != 1 {
		t.Fatalf("reject must preserve vote history, got %d", got)
	}
	if got := e.queryString("SELECT name FROM cats WHERE cat_id=?", cat); got != "纠错目标猫" {
		t.Fatalf("reject applied suggested name: %q", got)
	}
	if got := e.queryInt("SELECT COUNT(*) FROM cat_change_log WHERE cat_id=?", cat); got != 0 {
		t.Fatalf("reject wrote change log rows: %d", got)
	}

	// Refreshed lists, counts and old Web pages exclude the rejected appeal.
	pendingAfter := e.adminAPI("GET", "/admin/api/appeals?status=pending", nil, false)
	if strings.Contains(string(pendingAfter.body), ticket) {
		t.Fatalf("rejected appeal still pending in API: %s", pendingAfter.body)
	}
	rejectedList := e.adminAPI("GET", "/admin/api/appeals?status=rejected", nil, false)
	if rejectedList.status != 200 || !strings.Contains(string(rejectedList.body), ticket) {
		t.Fatalf("rejected appeal missing from filtered list: %d %s", rejectedList.status, rejectedList.body)
	}
	if p := string(e.adminGet("/admin/appeals?status=pending").body); strings.Contains(p, ticket) {
		t.Fatalf("rejected appeal still in old Web pending list: %s", p)
	}
	full := string(e.adminGet("/admin/appeals").body)
	if !strings.Contains(full, ticket) || !strings.Contains(full, "未通过") {
		t.Fatalf("old Web full appeal list missing rejected state: %s", full)
	}
	summaryAfter := e.adminAPI("GET", "/admin/api/summary", nil, false).json(t)
	if num(summaryAfter["pending_appeals"]) != 0 {
		t.Fatalf("pending_appeals after reject = %v", summaryAfter["pending_appeals"])
	}
	if dash := string(e.adminGet("/admin").body); strings.Contains(dash, `href="admin/appeals?status=pending">待处理纠错 <b class="has-work">1</b>`) {
		t.Fatalf("dashboard still reports one pending appeal")
	}
	if health := string(e.adminGet("/admin/health").body); !strings.Contains(health, "纠错 0 ·") {
		t.Fatalf("health page still reports pending appeal")
	}
	revHistory := e.adminAPI("GET", "/admin/api/reviews?status=history", nil, false)
	if revHistory.status != 200 || !strings.Contains(string(revHistory.body), taskID) || !strings.Contains(string(revHistory.body), `"action":"rejected"`) {
		t.Fatalf("rejected appeal task missing from review history: %d %s", revHistory.status, revHistory.body)
	}
	next := e.v2("review/next", otherToken, 200, map[string]any{"kind": "appeal"})
	if next["task"] != nil {
		t.Fatalf("rejected appeal still offered for voting: %v", next)
	}

	// Role restriction: limited cat profile admins cannot reject appeals.
	if r := e.adminAPI("POST", "/admin/api/accounts", map[string]string{
		"username": "appeal-cat-admin", "password": "appeal-pass-2026-fixture",
	}, true); r.status != 201 {
		t.Fatalf("create limited account: %d %s", r.status, r.body)
	}
	tok, csrf, role := adminSessionLogin(t, e, "appeal-cat-admin", "appeal-pass-2026-fixture")
	if role != "cat_profile_admin" {
		t.Fatalf("unexpected limited role %q", role)
	}
	// Create a fresh pending appeal for the limited-role and old Web form paths.
	ap2 := e.v1Post("/v1/appeals", map[string]any{
		"token": userToken, "target_type": "cat", "target_id": cat, "reason_type": "status",
		"suggest_status": "adopted",
	})
	if ap2.status != 202 {
		t.Fatalf("v1 appeal submit: %d %s", ap2.status, ap2.body)
	}
	ticket2 := v1Data(t, ap2, 202)["ticket"].(string)
	task2 := v1Data(t, ap2, 202)["task_id"].(string)
	limited := adminSessionPost(t, e, "/admin/api/appeals/"+ticket2+"/reject", tok, csrf, map[string]any{})
	if limited.status != 403 || limited.json(t)["code"] != "permission_denied" {
		t.Fatalf("limited role reject = %d %s, want 403 permission_denied", limited.status, limited.body)
	}
	if got := e.queryString("SELECT status FROM appeals WHERE appeal_id=?", ticket2); got != "pending" {
		t.Fatalf("limited role changed appeal state to %q", got)
	}

	// Native API rejects a mismatched Origin even with valid CSRF.
	badOrigin := e.do("POST", "/admin/api/appeals/"+ticket2+"/reject", []byte("{}"), map[string]string{
		"Authorization": e.basicAuthHeader()["Authorization"],
		"Origin":        "https://evil.invalid",
		"Content-Type":  "application/json",
		"X-NYNU-CSRF":   e.csrfToken(),
	})
	if badOrigin.status != 403 || badOrigin.json(t)["code"] != "origin_not_allowed" {
		t.Fatalf("reject with bad Origin = %d %s", badOrigin.status, badOrigin.body)
	}
	if got := e.queryString("SELECT status FROM appeals WHERE appeal_id=?", ticket2); got != "pending" {
		t.Fatalf("bad Origin changed appeal state to %q", got)
	}

	// Old Web form: invalid CSRF is silently ignored; valid CSRF rejects.
	page2 := string(e.adminGet("/admin/appeals").body)
	formCSRF := between(page2, `name="csrf" value="`, `"`)
	if len(formCSRF) != 32 {
		t.Fatalf("missing old Web CSRF token")
	}
	bad := adminFormPost(t, e, "/admin/appeals/reject", url.Values{
		"csrf": {strings.Repeat("0", 32)}, "id": {ticket2}, "decision": {"reject"},
	})
	if bad.status != 303 {
		t.Fatalf("old Web bad CSRF status=%d body=%s", bad.status, bad.body)
	}
	if got := e.queryString("SELECT status FROM appeals WHERE appeal_id=?", ticket2); got != "pending" {
		t.Fatalf("old Web bad CSRF changed state to %q", got)
	}
	good := adminFormPost(t, e, "/admin/appeals/reject", url.Values{
		"csrf": {formCSRF}, "id": {ticket2}, "decision": {"reject"},
	})
	if good.status != 303 || good.header.Get("Location") != "../appeals" {
		t.Fatalf("old Web reject redirect=%d %q", good.status, good.header.Get("Location"))
	}
	if got := e.queryString("SELECT status FROM appeals WHERE appeal_id=?", ticket2); got != "rejected" {
		t.Fatalf("old Web reject left appeal %q", got)
	}
	if got := e.queryString("SELECT status FROM review_tasks WHERE task_id=?", task2); got != "rejected" {
		t.Fatalf("old Web reject left task %q", got)
	}
	if got := e.queryString("SELECT name FROM cats WHERE cat_id=?", cat); got != "纠错目标猫" {
		t.Fatalf("old Web reject applied suggestion: %q", got)
	}
	fullAfter := string(e.adminGet("/admin/appeals").body)
	if strings.Contains(betweenSection(fullAfter, ticket2), "驳回纠错") {
		t.Fatalf("processed old Web appeal still exposes reject action")
	}

	// Cancel on a fresh pending appeal still deletes its task/votes (unchanged policy).
	ap3 := e.v2("appeals", userToken, 202, map[string]any{
		"target_type": "cat", "target_id": cat, "reason_type": "other", "detail": "撤销测试",
	})
	ticket3 := ap3["ticket"].(string)
	task3 := ap3["task_id"].(string)
	e.v2("review/vote", otherToken, 200, map[string]any{"task_id": task3, "vote": "no"})
	if r := e.adminAPI("POST", "/admin/api/appeals/"+ticket3+"/cancel", nil, true); r.status != 200 {
		t.Fatalf("cancel appeal: %d %s", r.status, r.body)
	}
	if got := e.queryString("SELECT status FROM appeals WHERE appeal_id=?", ticket3); got != "cancelled" {
		t.Fatalf("cancelled appeal state=%q", got)
	}
	if got := e.queryInt("SELECT COUNT(*) FROM review_tasks WHERE target_type='appeal' AND target_id=?", ticket3); got != 0 {
		t.Fatalf("cancel kept %d appeal tasks", got)
	}
	if got := e.queryInt("SELECT COUNT(*) FROM review_votes WHERE task_id=?", task3); got != 0 {
		t.Fatalf("cancel kept %d appeal votes", got)
	}
}

// betweenSection returns the table row containing marker, bounded to the
// nearest row boundaries, to check per-appeal rendered actions.
func TestDeletingPhotoClosesPendingPhotoAppeal(t *testing.T) {
	e := newEnv(t)
	catID := e.cat("整图纠错猫")
	photoID := e.photo(catID, true, adminToken)["photo_id"].(string)
	submit := func() map[string]any {
		return e.v2("appeals", userToken, 202, map[string]any{
			"target_type": "photo", "target_id": photoID, "reason_type": "photo",
			"suggest_name": "待核实的猫名",
		})
	}
	decided := submit()
	if r := e.adminAPI("POST", "/admin/api/appeals/"+decided["ticket"].(string)+"/reject", nil, true); r.status != 200 {
		t.Fatalf("reject prior appeal: %d %s", r.status, r.body)
	}
	pending := submit()
	taskID := pending["task_id"].(string)
	e.v2("review/vote", otherToken, 200, map[string]any{"task_id": taskID, "vote": "yes"})
	assertPendingPhotoAppeals(t, e, 1)

	deleted := e.adminAPI("POST", "/admin/api/photos/"+photoID+"/action", map[string]any{
		"action": "delete", "confirm": "PERMANENT_DELETE",
	}, true)
	if deleted.status != 200 {
		t.Fatalf("delete photo: %d %s", deleted.status, deleted.body)
	}
	assertPendingPhotoAppeals(t, e, 0)
	assertCancelledPhotoAppeal(t, e, pending)
	next := e.v2("review/next", otherToken, 200, map[string]any{"kind": "appeal"})
	if next["task"] != nil || num(next["pending"]) != 0 {
		t.Fatalf("deleted photo still appears in public review: %v", next)
	}
	if got := e.queryString("SELECT status FROM appeals WHERE appeal_id=?", decided["ticket"]); got != "rejected" {
		t.Fatalf("prior decision changed to %q", got)
	}
	if got := e.queryInt("SELECT COUNT(*) FROM review_votes WHERE task_id=?", taskID); got != 1 {
		t.Fatalf("deletion should preserve the existing vote, got %d", got)
	}
}

func TestRemovingPhotoFromOneAlbumClosesOnlyThatAlbumsAppeal(t *testing.T) {
	e := newEnv(t)
	catA, catB := e.cat("纠错相册甲"), e.cat("纠错相册乙")
	photoID := e.photo(catA, true, adminToken)["photo_id"].(string)
	e.exec("INSERT INTO cat_photo_tags(tag_id,photo_id,cat_id,device_hash,status) VALUES (?,?,?,?,?)",
		"00000000000000000000000000004321", photoID, catB, hashToken(adminToken), "approved")
	submit := func(catID string) map[string]any {
		return e.v2("appeals", userToken, 202, map[string]any{
			"target_type": "photo", "target_id": photoID, "cat_id": catID, "reason_type": "photo",
		})
	}
	fromA, fromB := submit(catA), submit(catB)

	e.v2("admin/photo/delete", adminToken, 200, map[string]any{"photo_id": photoID, "cat_id": catA})
	assertCancelledPhotoAppeal(t, e, fromA)
	assertPendingPhotoAppeals(t, e, 1)
	next := e.v2("review/next", otherToken, 200, map[string]any{"kind": "appeal"})
	if task, ok := next["task"].(map[string]any); !ok || task["task_id"] != fromB["task_id"] || num(next["pending"]) != 1 {
		t.Fatalf("expected only the other album's appeal: %v", next)
	}
}

func TestCloseMissingPhotoAppealsReconcilesOldRemovals(t *testing.T) {
	e := newEnv(t)
	catID := e.cat("历史纠错猫")
	submit := func(targetType, targetID string) map[string]any {
		return e.v2("appeals", userToken, 202, map[string]any{
			"target_type": targetType, "target_id": targetID, "reason_type": "other",
		})
	}
	deletedID := e.photo(catID, true, adminToken)["photo_id"].(string)
	removedID := e.photo(catID, true, adminToken)["photo_id"].(string)
	hiddenID := e.photo(catID, true, adminToken)["photo_id"].(string)
	deleted, removed := submit("photo", deletedID), submit("photo", removedID)
	hidden, independent := submit("photo", hiddenID), submit("cat", catID)

	// Reproduce database states left by the old handlers.
	e.exec("DELETE FROM cat_photos WHERE photo_id=?", deletedID)
	e.exec("UPDATE cat_photos SET group_photo=1 WHERE photo_id=?", removedID)
	e.exec("UPDATE cat_photos SET status='rejected' WHERE photo_id=?", hiddenID)
	assertPendingPhotoAppeals(t, e, 4)

	if err := e.catSvc.CloseMissingPhotoAppeals(context.Background()); err != nil {
		t.Fatalf("reconcile old deletions: %v", err)
	}
	assertPendingPhotoAppeals(t, e, 2)
	assertCancelledPhotoAppeal(t, e, deleted)
	assertCancelledPhotoAppeal(t, e, removed)
	for _, appeal := range []map[string]any{hidden, independent} {
		if got := e.queryString("SELECT status FROM appeals WHERE appeal_id=?", appeal["ticket"]); got != "pending" {
			t.Fatalf("appeal %v changed to %q", appeal["ticket"], got)
		}
	}
	if err := e.catSvc.CloseMissingPhotoAppeals(context.Background()); err != nil {
		t.Fatalf("repeat reconciliation: %v", err)
	}
	assertPendingPhotoAppeals(t, e, 2)
}

func assertPendingPhotoAppeals(t *testing.T, e *testEnv, want int64) {
	t.Helper()
	for _, path := range []string{"/admin/api/appeals?status=pending", "/admin/api/reviews?status=pending"} {
		r := e.adminAPI("GET", path, nil, false)
		if r.status != 200 || num(r.json(t)["total"]) != want {
			t.Fatalf("%s: wanted %d pending, got %d %s", path, want, r.status, r.body)
		}
	}
}

func assertCancelledPhotoAppeal(t *testing.T, e *testEnv, appeal map[string]any) {
	t.Helper()
	ticket, taskID := appeal["ticket"], appeal["task_id"]
	if got := e.queryInt("SELECT COUNT(*) FROM appeals WHERE appeal_id=? AND status='cancelled' AND resolved_at IS NOT NULL", ticket); got != 1 {
		t.Fatalf("appeal %v must be cancelled with a resolution timestamp", ticket)
	}
	if got := e.queryInt("SELECT COUNT(*) FROM review_tasks WHERE task_id=? AND status='superseded' AND decided_at IS NOT NULL", taskID); got != 1 {
		t.Fatalf("task %v must be closed with a decision timestamp", taskID)
	}
	e.v2("review/vote", "closed-appeal-reviewer-0001", 409, map[string]any{"task_id": taskID, "vote": "yes"})
}

func betweenSection(html, marker string) string {
	i := strings.Index(html, marker)
	if i < 0 {
		return ""
	}
	start := strings.LastIndex(html[:i], "<tr>")
	end := strings.Index(html[i:], "</tr>")
	if start < 0 || end < 0 {
		return html[i:]
	}
	return html[start : i+end+5]
}
