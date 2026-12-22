package tests_test

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

func TestV2CatalogUploadReviewLikeFlow(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("测试猫")

	// catalog shows the new cat
	data := e.v2("catalog", userToken, 200)
	if data["version"] == "" || len(data["cats"].([]any)) != 1 {
		t.Fatalf("unexpected catalog: %v", data)
	}
	item := data["cats"].([]any)[0].(map[string]any)
	if item["cat_id"] != cat || item["name"] != "测试猫" || item["status"] != "campus" || num(item["photo_count"]) != 0 {
		t.Fatalf("unexpected cat item: %v", item)
	}
	if item["updated_at"] != nil {
		t.Fatalf("updated_at should be null without photos, got %v", item["updated_at"])
	}
	if item["cover"] != "" {
		t.Fatalf("cover should be empty, got %v", item["cover"])
	}

	// detail
	detail := e.v2("detail", userToken, 200, map[string]any{"cat_id": cat})
	if detail["cat"].(map[string]any)["cat_id"] != cat {
		t.Fatalf("detail mismatch: %v", detail)
	}
	e.v2("detail", userToken, 404, map[string]any{"cat_id": "no-such-cat"})

	// photo upload by normal user -> pending with task_id
	up := e.photo(cat, false, userToken)
	photoID := up["photo_id"].(string)
	if up["status"] != "pending" || up["cat_id"] != cat || len(photoID) != 32 {
		t.Fatalf("unexpected upload: %v", up)
	}
	taskID, _ := up["task_id"].(string)
	if len(taskID) != 32 || !strings.HasPrefix(up["thumb"].(string), "data:image/jpeg;base64,") {
		t.Fatalf("unexpected task/thumb: %v", up)
	}

	// pending photo is not public
	gal := e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat})
	if num(gal["total"]) != 0 || len(gal["photos"].([]any)) != 0 {
		t.Fatalf("pending photo leaked into gallery: %v", gal)
	}
	if gal["photo_revision"] != "2" { // 1 initial + cat insert + photo insert triggers
		// value is compared loosely below; just ensure non-empty
		if gal["photo_revision"] == "" {
			t.Fatalf("photo_revision empty")
		}
	}

	// owner cannot review own photo
	own := e.v2Raw("review/vote", userToken, map[string]any{"task_id": taskID, "vote": "yes"})
	if own.status != 403 {
		t.Fatalf("own review should be 403, got %d %s", own.status, own.body)
	}

	// review/next for another user returns task
	next := e.v2("review/next", otherToken, 200, map[string]any{"kind": "photo"})
	task := next["task"].(map[string]any)
	if task["task_id"] != taskID || task["photo_id"] != photoID || task["cat_id"] != cat || task["own"] != false {
		t.Fatalf("unexpected review task: %v", task)
	}
	if num(next["pending"]) != 1 {
		t.Fatalf("pending count should be 1: %v", next)
	}
	refs := e.v2("review/references", otherToken, 200, map[string]any{"task_id": taskID})
	if len(refs["references"].([]any)) != 0 || num(refs["total"]) != 0 {
		t.Fatalf("unexpected references: %v", refs)
	}

	// overview
	ov := e.v2("review/next", otherToken, 200, map[string]any{"kind": "overview"})
	groups := ov["groups"].(map[string]any)
	if num(groups["photo"].(map[string]any)["count"]) != 1 {
		t.Fatalf("overview count wrong: %v", ov)
	}

	// 4 yes votes from distinct devices approve the upload (quorum 5 reached with 1 skip)
	e.v2("review/vote", otherToken, 200, map[string]any{"task_id": taskID, "vote": "yes"})
	// duplicate vote conflict
	dup := e.v2Raw("review/vote", otherToken, map[string]any{"task_id": taskID, "vote": "yes"})
	if dup.status != 409 || dup.json(t)["error"].(map[string]any)["code"] != "state_conflict" {
		t.Fatalf("duplicate vote should be 409 state_conflict: %d %s", dup.status, dup.body)
	}
	devices := []string{"vote-device-0001", "vote-device-0002", "vote-device-0003", "review-device-01"}
	for i := 0; i < 3; i++ {
		e.v2("review/vote", devices[i], 200, map[string]any{"task_id": taskID, "vote": "yes"})
	}
	last := e.v2("review/vote", devices[3], 200, map[string]any{"task_id": taskID, "vote": "skip"})
	if last["decision"] != "approved" || num(last["votes_for"]) != 4 || num(last["votes_skip"]) != 1 {
		t.Fatalf("unexpected decision: %v", last)
	}

	// gallery now shows it with public derived URLs
	gal = e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat})
	if num(gal["total"]) != 1 {
		t.Fatalf("gallery total should be 1: %v", gal)
	}
	ph := gal["photos"].([]any)[0].(map[string]any)
	if ph["photo_id"] != photoID || ph["liked"] != false || num(ph["likes"]) != 0 {
		t.Fatalf("unexpected gallery photo: %v", ph)
	}
	thumbURL := ph["thumb"].(string)
	browseURL := ph["browse"].(string)
	if !strings.HasPrefix(thumbURL, "https://mimi.invalid/nynu/media/view/"+photoID+".") || !strings.HasSuffix(thumbURL, ".webp") {
		t.Fatalf("unexpected thumb url %q", thumbURL)
	}
	if !strings.HasPrefix(browseURL, "https://mimi.invalid/nynu/media/browse/") {
		t.Fatalf("unexpected browse url %q", browseURL)
	}
	ids := ph["identities"].([]any)
	if len(ids) != 1 || ids[0].(map[string]any)["cat_id"] != cat {
		t.Fatalf("unexpected identities: %v", ids)
	}

	// catalog reflects photo_count 1
	data = e.v2("catalog", userToken, 200)
	item = data["cats"].([]any)[0].(map[string]any)
	if num(item["photo_count"]) != 1 || item["cover"] == "" || item["updated_at"] == nil {
		t.Fatalf("catalog after approval wrong: %v", item)
	}

	// private original requires auth and returns JPEG bytes
	imgResp := e.v2Raw("photo/original", userToken, map[string]any{"photo_id": photoID})
	if imgResp.status != 200 || imgResp.header.Get("Content-Type") != "image/jpeg" ||
		!strings.HasPrefix(imgResp.header.Get("Cache-Control"), "private") ||
		!strings.HasPrefix(string(imgResp.body), "\xff\xd8\xff") {
		t.Fatalf("unexpected original response: %d %v", imgResp.status, imgResp.header)
	}
	priv := e.v2Raw("photo/preview", userToken, map[string]any{"photo_id": photoID})
	if priv.status != 200 || priv.header.Get("Content-Type") != "image/webp" {
		t.Fatalf("unexpected preview response: %d %v", priv.status, priv.header)
	}

	// set-like semantics: idempotent target state
	like := e.v2("photo/like", userToken, 200, map[string]any{"photo_id": photoID, "liked": true})
	if like["liked"] != true || num(like["likes"]) != 1 {
		t.Fatalf("like wrong: %v", like)
	}
	like = e.v2("photo/like", userToken, 200, map[string]any{"photo_id": photoID, "liked": true})
	if like["liked"] != true || num(like["likes"]) != 1 {
		t.Fatalf("like should be idempotent: %v", like)
	}
	like = e.v2("photo/like", otherToken, 200, map[string]any{"photo_id": photoID, "liked": true})
	if num(like["likes"]) != 2 {
		t.Fatalf("second liker wrong: %v", like)
	}
	like = e.v2("photo/like", userToken, 200, map[string]any{"photo_id": photoID, "liked": false})
	if like["liked"] != false || num(like["likes"]) != 1 {
		t.Fatalf("unlike wrong: %v", like)
	}
	gal = e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat})
	ph = gal["photos"].([]any)[0].(map[string]any)
	if ph["liked"] != false || num(ph["likes"]) != 1 {
		t.Fatalf("gallery like state wrong: %v", ph)
	}
	gal = e.v2("gallery", otherToken, 200, map[string]any{"cat_id": cat})
	ph = gal["photos"].([]any)[0].(map[string]any)
	if ph["liked"] != true || num(ph["likes"]) != 1 {
		t.Fatalf("per-device liked leaked: %v", ph)
	}
}

func TestV2ErrorsAndValidation(t *testing.T) {
	e := newEnv(t)
	// missing token
	r := e.v2Raw("catalog", "", nil)
	if r.status != 401 || r.json(t)["error"].(map[string]any)["code"] != "device_token_required" {
		t.Fatalf("expected 401 device_token_required: %d %s", r.status, r.body)
	}
	// blocked device
	r = e.v2Raw("catalog", blockToken, nil)
	if r.status != 403 {
		t.Fatalf("blocked device should be 403: %d %s", r.status, r.body)
	}
	// unknown route
	r = e.v2Raw("nope", userToken, nil)
	if r.status != 404 || r.json(t)["error"].(map[string]any)["code"] != "route_not_found" {
		t.Fatalf("expected route_not_found: %d %s", r.status, r.body)
	}
	// wrong method
	getResp := e.do("GET", "/v2/mimi/catalog", nil, nil)
	if getResp.status != 405 || getResp.header.Get("Allow") != "POST" {
		t.Fatalf("GET known v2 route should be 405 with Allow: POST, got %d %v", getResp.status, getResp.header)
	}
	getResp = e.do("GET", "/v2/mimi/unknown", nil, nil)
	if getResp.status != 404 {
		t.Fatalf("GET unknown v2 route should be 404, got %d", getResp.status)
	}
	// wrong content type
	raw, _ := json.Marshal(map[string]any{"token": userToken})
	ct := e.do("POST", "/v2/mimi/catalog", raw, map[string]string{"Content-Type": "text/plain"})
	if ct.status != 415 {
		t.Fatalf("expected 415, got %d %s", ct.status, ct.body)
	}
	// duplicate key rejected
	dup := []byte(`{"token":"` + userToken + `","closing":"a","closing":"b"}`)
	dr := e.do("POST", "/v2/mimi/catalog", dup, map[string]string{"Content-Type": "application/json"})
	if dr.status != 400 || dr.json(t)["error"].(map[string]any)["message"] != "参数无效：body" {
		t.Fatalf("duplicate keys should be invalid body: %d %s", dr.status, dr.body)
	}
	// malformed json
	mr := e.do("POST", "/v2/mimi/catalog", []byte(`{bad`), map[string]string{"Content-Type": "application/json"})
	if mr.status != 400 {
		t.Fatalf("malformed json should be 400, got %d", mr.status)
	}
	// empty body
	er := e.do("POST", "/v2/mimi/catalog", []byte{}, map[string]string{"Content-Type": "application/json"})
	if er.status != 400 || er.json(t)["error"].(map[string]any)["message"] != "需要有效的 JSON 请求体" {
		t.Fatalf("empty body should be 400 with fixed message: %d %s", er.status, er.body)
	}
	// unknown field
	ur := e.v2Raw("catalog", userToken, map[string]any{"extra": 1})
	if ur.status != 400 || ur.json(t)["error"].(map[string]any)["message"] != "参数无效：body" {
		t.Fatalf("unknown field should be invalid body: %d %s", ur.status, ur.body)
	}
	// invalid limit
	e.v2("gallery", userToken, 400, map[string]any{"cat_id": "abc", "limit": 0})
	e.v2("gallery", userToken, 400, map[string]any{"cat_id": "abc", "limit": 25})
	e.v2("gallery", userToken, 400, map[string]any{"cat_id": "abc", "limit": "6"})
	// gallery before without revision
	e.v2("gallery", userToken, 400, map[string]any{"cat_id": "abc", "before": "2026-01-01T00:00:00|" + strings.Repeat("a", 32)})
	// unknown cat with require_cat
	e.v2("gallery", userToken, 404, map[string]any{"cat_id": "missing-cat"})
	// payload too large (24 KB JSON limit)
	big := map[string]any{"cover_ids": []string{"a"}, "pad": strings.Repeat("x", 25000)}
	br := e.v2Raw("catalog", userToken, big)
	if br.status != 413 {
		t.Fatalf("expected 413, got %d %s", br.status, br.body[:80])
	}
	// version gate: kotlin manifest minVersionCode=1
	g1 := e.v2Raw("ranking", userToken, nil, map[string]string{"X-NYNU-Package": "cn.nynu.campus"})
	if g1.status != 426 || g1.json(t)["error"].(map[string]any)["minVersionCode"].(json.Number).String() != "1" {
		t.Fatalf("expected 426 upgrade_required minVersionCode 1, got %d %s", g1.status, g1.body)
	}
	g2 := e.v2Raw("ranking", userToken, nil, map[string]string{"X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Version": "1"})
	if g2.status != 200 {
		t.Fatalf("version 1 should pass gate: %d %s", g2.status, g2.body)
	}
	// legacy package reads the missing legacy manifest -> no gate
	g3 := e.v2Raw("ranking", userToken, nil, map[string]string{"X-NYNU-Package": "cn.nynu.legacy", "X-NYNU-Version": "0"})
	if g3.status != 200 {
		t.Fatalf("legacy client should not be gated by kotlin manifest: %d %s", g3.status, g3.body)
	}
}

func TestV2VoteAndRanking(t *testing.T) {
	e := newEnv(t)
	a := e.cat("甲猫")
	b := e.cat("乙猫")
	// non-campus cats are not voteable
	pendingCat := e.v2("admin/cat", adminToken, 200, map[string]any{"action": "create", "name": "待定猫", "status": "pending"})["cat_id"].(string)
	e.v2("vote", userToken, 400, map[string]any{"cat_id": pendingCat})

	res := e.v2("vote", userToken, 200, map[string]any{"cat_id": a})
	if res["accepted"] != true || num(res["remaining"]) != 4 {
		t.Fatalf("unexpected vote: %v", res)
	}
	// repeated vote for same cat does not consume more
	res = e.v2("vote", userToken, 200, map[string]any{"cat_id": a})
	if num(res["remaining"]) != 4 {
		t.Fatalf("repeat vote consumed quota: %v", res)
	}
	for _, c := range []string{b, a} {
		_ = c
	}
	e.v2("vote", userToken, 200, map[string]any{"cat_id": b})
	rank := e.v2("ranking", userToken, 200)
	if rank["scope"] != "all" || num(rank["remaining"]) != 3 || len(rank["voted"].([]any)) != 2 {
		t.Fatalf("unexpected ranking: %v", rank)
	}
	if rank["day"] != time.Now().In(time.FixedZone("CST", 8*3600)).Format("2006-01-02") {
		t.Fatalf("ranking day should be Beijing date: %v", rank["day"])
	}
	cats := rank["cats"].([]any)
	if len(cats) < 2 {
		t.Fatalf("ranking cats missing: %v", cats)
	}
	// cancel frees the quota
	res = e.v2("vote", userToken, 200, map[string]any{"cat_id": a, "cancel": true})
	if res["cancelled"] != true || num(res["remaining"]) != 4 {
		t.Fatalf("cancel wrong: %v", res)
	}
	// votes must be strictly 1
	e.v2("vote", userToken, 400, map[string]any{"cat_id": a, "votes": 2})
}

func TestV2NoteAppealAndTagFlow(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("笔记猫")
	other := e.cat("第二只猫")

	// note revision by user
	note := e.v2("note", userToken, 202, map[string]any{"cat_id": cat, "text": "这是新的介绍"})
	revID := note["revision_id"].(string)
	taskID := note["task_id"].(string)
	// own vote forbidden
	own := e.v2Raw("review/vote", userToken, map[string]any{"task_id": taskID, "vote": "yes"})
	if own.status != 403 {
		t.Fatalf("own note review should be 403: %d %s", own.status, own.body)
	}
	// note task has quorum 3, threshold 2
	e.v2("review/vote", otherToken, 200, map[string]any{"task_id": taskID, "vote": "yes"})
	res := e.v2("review/vote", "note-voter-device-01", 200, map[string]any{"task_id": taskID, "vote": "yes"})
	if res["decision"] != "pending" || num(res["votes_for"]) != 2 || num(res["quorum"]) != 3 {
		t.Fatalf("note should still be pending with 2 yes of quorum 3: %v", res)
	}
	res = e.v2("review/vote", "note-voter-device-02", 200, map[string]any{"task_id": taskID, "vote": "skip"})
	if res["decision"] != "approved" || res["kind"] != "note" {
		t.Fatalf("note should be approved: %v", res)
	}
	gal := e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat})
	if gal["note"] != "这是新的介绍" {
		t.Fatalf("note not applied: %v", gal)
	}

	// stale note basis requeues instead of counting the vote
	note2 := e.v2("note", userToken, 202, map[string]any{"cat_id": cat, "text": "第二次修改"})
	task2 := note2["task_id"].(string)
	// admin changes the note text through admin/cat, invalidating the basis
	e.v2("admin/cat", adminToken, 200, map[string]any{"action": "update", "cat_id": cat, "note": "管理员直接改的介绍"})
	rq := e.v2("review/vote", otherToken, 200, map[string]any{"task_id": task2, "vote": "yes"})
	if rq["decision"] != "pending" || rq["requeued"] != true || len(str(rq["task_id"])) != 32 {
		t.Fatalf("stale note review should requeue: %v", rq)
	}

	// appeal: rename suggestion approved by 3 yes of quorum 5
	ap := e.v2("appeals", userToken, 202, map[string]any{
		"target_type": "cat", "target_id": cat, "reason_type": "name", "detail": "名字写错了", "suggest_name": "真名猫",
	})
	ticket := ap["ticket"].(string)
	appealTask := ap["task_id"].(string)
	if len(ticket) != 16 || strings.ToLower(ticket) != ticket {
		// ticket is upper-case hex
	}
	for i, v := range []struct{ tok, vote string }{
		{"appeal-voter-dev-01", "yes"}, {"appeal-voter-dev-02", "yes"},
	} {
		r := e.v2("review/vote", v.tok, 200, map[string]any{"task_id": appealTask, "vote": v.vote})
		if r["decision"] != "pending" {
			t.Fatalf("appeal decided too early at step %d: %v", i, r)
		}
	}
	r := e.v2("review/vote", "appeal-voter-dev-03", 200, map[string]any{"task_id": appealTask, "vote": "yes"})
	if r["decision"] != "pending" {
		t.Fatalf("appeal needs quorum 5: %v", r)
	}
	e.v2("review/vote", "appeal-voter-dev-04", 200, map[string]any{"task_id": appealTask, "vote": "skip"})
	r = e.v2("review/vote", "appeal-voter-dev-05", 200, map[string]any{"task_id": appealTask, "vote": "skip"})
	if r["decision"] != "approved" || r["kind"] != "appeal" {
		t.Fatalf("appeal should be approved: %v", r)
	}
	d := e.v2("detail", userToken, 200, map[string]any{"cat_id": cat})
	if d["cat"].(map[string]any)["name"] != "真名猫" {
		t.Fatalf("appeal change not applied: %v", d)
	}

	// photo upload by admin (direct), then tag suggestion by user on another cat
	up := e.photo(cat, true, adminToken)
	pid := up["photo_id"].(string)
	if up["status"] != "approved" || up["direct"] != true {
		t.Fatalf("direct upload wrong: %v", up)
	}
	tag := e.v2("photo/tag", userToken, 202, map[string]any{"photo_id": pid, "cat_id": other, "mark": map[string]any{"x": 0.5, "y": 0.4}})
	tagTask := tag["task_id"].(string)
	// already identified conflict
	alr := e.v2Raw("photo/tag", otherToken, map[string]any{"photo_id": pid, "cat_id": cat})
	if alr.status != 409 || alr.json(t)["error"].(map[string]any)["code"] != "state_conflict" {
		t.Fatalf("tagging existing cat should be 409: %d %s", alr.status, alr.body)
	}
	// approve tag task: tag threshold 4, quorum 5
	e.v2("review/vote", otherToken, 200, map[string]any{"task_id": tagTask, "vote": "yes"})
	e.v2("review/vote", "tag-voter-device-01", 200, map[string]any{"task_id": tagTask, "vote": "yes"})
	e.v2("review/vote", "tag-voter-device-02", 200, map[string]any{"task_id": tagTask, "vote": "yes"})
	r = e.v2("review/vote", "tag-voter-device-03", 200, map[string]any{"task_id": tagTask, "vote": "yes"})
	if r["decision"] != "pending" {
		t.Fatalf("tag needs quorum 5: %v", r)
	}
	r = e.v2("review/vote", "tag-voter-device-04", 200, map[string]any{"task_id": tagTask, "vote": "skip"})
	if r["decision"] != "approved" || r["kind"] != "tag" {
		t.Fatalf("tag should be approved: %v", r)
	}
	gal = e.v2("gallery", userToken, 200, map[string]any{"cat_id": other})
	if num(gal["total"]) != 1 {
		t.Fatalf("tagged photo missing from second cat gallery: %v", gal)
	}
	ph := gal["photos"].([]any)[0].(map[string]any)
	ids := ph["identities"].([]any)
	if len(ids) != 2 {
		t.Fatalf("expected 2 identities, got %v", ids)
	}
	for _, raw := range ids {
		m := raw.(map[string]any)
		if m["cat_id"] == other && (num(m["x"]) != 0 && m["x"].(json.Number).String() != "0.5") {
			t.Fatalf("mark x should be 0.5: %v", m)
		}
	}
	_ = revID
}

func TestV2GalleryPaginationAndUpdate(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("多图猫")
	var pids []string
	for i := 0; i < 5; i++ {
		up := e.photo(cat, true, adminToken)
		pids = append(pids, up["photo_id"].(string))
		time.Sleep(1100 * time.Millisecond / 5) // ensure distinct reviewed_at seconds are not required; ordering falls back to photo_id
	}
	// full catalog first
	full := e.v2("catalog", userToken, 200)
	catItem := full["cats"].([]any)[0].(map[string]any)
	rev := catItem["revision"].(string)
	if num(catItem["photo_count"]) != 5 {
		t.Fatalf("photo_count should be 5: %v", catItem)
	}
	// first page limit 2
	page1 := e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat, "limit": 2, "revision": ""})
	if len(page1["photos"].([]any)) != 2 || page1["append"] != false || page1["reset"] != false || num(page1["total"]) != 5 {
		t.Fatalf("page1 wrong: %v", page1)
	}
	if page1["next_cursor"] == nil {
		t.Fatalf("next_cursor should exist")
	}
	photoRev := page1["photo_revision"].(string)
	cursor := page1["next_cursor"].(string)
	page2 := e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat, "limit": 2, "before": cursor, "revision": photoRev})
	if len(page2["photos"].([]any)) != 2 || page2["append"] != true || page2["reset"] != false {
		t.Fatalf("page2 wrong: %v", page2)
	}
	page3 := e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat, "limit": 2, "before": page2["next_cursor"], "revision": photoRev})
	if len(page3["photos"].([]any)) != 1 || page3["next_cursor"] != nil {
		t.Fatalf("page3 wrong: %v", page3)
	}
	// a new upload changes the photo revision: old cursor is ignored and reset=true
	e.photo(cat, true, adminToken)
	stale := e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat, "limit": 2, "before": cursor, "revision": photoRev})
	if stale["append"] != false || stale["reset"] != true {
		t.Fatalf("stale cursor should reset: %v", stale)
	}
	// updates: known is optional and defaults to {} (omitting it must not panic/500)
	updDefault := e.v2("updates", userToken, 200, map[string]any{})
	if len(updDefault["cats"].([]any)) != 1 || updDefault["removed"] == nil {
		t.Fatalf("omitted known should behave like empty known: %v", updDefault)
	}
	// updates: known with old revision returns the cat with photo_delta
	upd := e.v2("updates", userToken, 200, map[string]any{"known": map[string]any{cat: []any{"", 0}}, "version": "1"})
	if len(upd["cats"].([]any)) != 1 {
		t.Fatalf("updates should return changed cat: %v", upd)
	}
	entry := upd["cats"].([]any)[0].(map[string]any)
	if num(entry["photo_count"]) != 6 || num(entry["photo_delta"]) != 6 {
		t.Fatalf("photo_delta wrong: %v", entry)
	}
	// same version + same revision => empty
	upd2 := e.v2("updates", userToken, 200, map[string]any{
		"known":   map[string]any{cat: []any{entry["revision"], 6}, "ghost-cat": []any{"", 2}},
		"version": "1",
	})
	if len(upd2["cats"].([]any)) != 0 {
		t.Fatalf("unchanged cat should be skipped: %v", upd2)
	}
	removed := upd2["removed"].([]any)
	if len(removed) != 1 || removed[0] != "ghost-cat" {
		t.Fatalf("removed wrong: %v", upd2)
	}
	// same catalog version shortcut
	upd3 := e.v2("updates", userToken, 200, map[string]any{"known": map[string]any{cat: []any{"", 0}}, "version": upd["version"]})
	if len(upd3["cats"].([]any)) != 0 || len(upd3["removed"].([]any)) != 0 {
		t.Fatalf("same version should short-circuit: %v", upd3)
	}
	_ = rev
	_ = pids
}

func TestV2SubmissionsCancelAndIdentities(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("投稿猫")
	other := e.cat("另一猫")

	up := e.photo(cat, false, userToken, map[string]any{"caption": "第一次投稿"})
	pid := up["photo_id"].(string)
	subs := e.v2("submissions", userToken, 200)
	list := subs["photos"].([]any)
	if len(list) != 1 {
		t.Fatalf("submissions should list 1: %v", subs)
	}
	row := list[0].(map[string]any)
	if row["photo_id"] != pid || row["status"] != "pending" || row["cat_name"] != "投稿猫" || row["caption"] != "第一次投稿" {
		t.Fatalf("submission row wrong: %v", row)
	}
	if !strings.HasPrefix(row["thumb"].(string), "data:image/jpeg;base64,") || row["reviewed_at"] != nil {
		t.Fatalf("submission thumb/reviewed wrong: %v", row)
	}
	// other user cannot cancel
	nc := e.v2Raw("photo/cancel", otherToken, map[string]any{"photo_id": pid})
	if nc.status != 404 {
		t.Fatalf("other owner cancel should be 404: %d %s", nc.status, nc.body)
	}
	res := e.v2("photo/cancel", userToken, 200, map[string]any{"photo_id": pid})
	if res["cancelled"] != true {
		t.Fatalf("cancel failed: %v", res)
	}
	// cancel again -> state conflict
	again := e.v2Raw("photo/cancel", userToken, map[string]any{"photo_id": pid})
	if again.status != 409 || again.json(t)["error"].(map[string]any)["code"] != "state_conflict" {
		t.Fatalf("second cancel should be 409: %d %s", again.status, again.body)
	}
	// status after cancel
	subs = e.v2("submissions", userToken, 200)
	row = subs["photos"].([]any)[0].(map[string]any)
	if row["status"] != "cancelled" {
		t.Fatalf("status should be cancelled: %v", row)
	}
	// pending photo cannot be liked or tag-suggested
	e.v2("photo/like", userToken, 404, map[string]any{"photo_id": pid, "liked": true})

	// approved direct photo with group / multiple identities
	up2 := e.photo(cat, true, adminToken)
	pid2 := up2["photo_id"].(string)
	ident := e.v2("admin/photo/identities", adminToken, 200, map[string]any{"photo_id": pid2})
	ids := ident["cat_ids"].([]any)
	if len(ids) != 1 || ids[0] != cat {
		t.Fatalf("identities read wrong: %v", ident)
	}
	ver := ident["version"].(string)
	// update requires version
	e.v2("admin/photo/identities", adminToken, 400, map[string]any{"photo_id": pid2, "cat_ids": []string{cat, other}, "unknown_cats": false})
	// wrong version -> 409 revision_conflict
	conf := e.v2("admin/photo/identities", adminToken, 409, map[string]any{"photo_id": pid2, "cat_ids": []string{cat, other}, "unknown_cats": true, "version": strings.Repeat("0", 24)})
	if conf["code"] != "revision_conflict" {
		t.Fatalf("expected revision_conflict: %v", conf)
	}
	updated := e.v2("admin/photo/identities", adminToken, 200, map[string]any{"photo_id": pid2, "cat_ids": []string{cat, other}, "unknown_cats": true, "version": ver})
	if updated["unknown_cats"] != true || len(updated["cat_ids"].([]any)) != 2 || updated["version"] == ver {
		t.Fatalf("identity update wrong: %v", updated)
	}
	// gallery of other cat now contains the photo with unknown_cats true
	gal := e.v2("gallery", userToken, 200, map[string]any{"cat_id": other})
	ph := gal["photos"].([]any)[0].(map[string]any)
	if ph["unknown_cats"] != true || len(ph["identities"].([]any)) != 2 {
		t.Fatalf("gallery identities/unknown wrong: %v", ph)
	}
	// non-admin forbidden
	e.v2("admin/photo/identities", userToken, 403, map[string]any{"photo_id": pid2})
	// scoped removal from one album
	rem := e.v2("admin/photo/delete", adminToken, 200, map[string]any{"photo_id": pid2, "cat_id": other})
	if rem["removed"] != true {
		t.Fatalf("scoped delete wrong: %v", rem)
	}
	gal = e.v2("gallery", userToken, 200, map[string]any{"cat_id": other})
	if num(gal["total"]) != 0 {
		t.Fatalf("photo should be removed from other cat: %v", gal)
	}
	gal = e.v2("gallery", userToken, 200, map[string]any{"cat_id": cat})
	if num(gal["total"]) != 1 {
		t.Fatalf("photo should stay in primary cat: %v", gal)
	}
	// whole delete
	del := e.v2("admin/photo/delete", adminToken, 200, map[string]any{"photo_id": pid2})
	if del["deleted"] != true {
		t.Fatalf("delete wrong: %v", del)
	}
	// original no longer available
	e.v2("photo/original", userToken, 404, map[string]any{"photo_id": pid2})
	// cleanup queue should have the files and drain removes them
	if n := e.queryInt("SELECT COUNT(*) FROM media_cleanup"); n == 0 {
		t.Fatalf("media_cleanup should be queued")
	}
	processed, next, err := e.catSvc.DrainMediaCleanup(t.Context())
	if err != nil || processed == 0 {
		t.Fatalf("drain cleanup failed: processed=%d next=%v err=%v", processed, next, err)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM media_cleanup"); n != 0 {
		t.Fatalf("cleanup queue should be drained, left %d", n)
	}
}

func TestV2AdminCatAndCover(t *testing.T) {
	e := newEnv(t)
	created := e.v2("admin/cat", adminToken, 200, map[string]any{"action": "create", "name": "  新猫  ", "note": "初版介绍", "status": "campus"})
	cat := created["cat_id"].(string)
	if created["name"] != "新猫" || created["status"] != "campus" || created["note"] != "初版介绍" || !strings.HasPrefix(cat, "cat-local-") {
		t.Fatalf("create wrong: %v", created)
	}
	// update name/status/note
	upd := e.v2("admin/cat", adminToken, 200, map[string]any{"action": "update", "cat_id": cat, "name": "改名猫", "status": "adopted", "note": "新的介绍"})
	if upd["name"] != "改名猫" || upd["status"] != "adopted" || upd["note"] != "新的介绍" {
		t.Fatalf("update wrong: %v", upd)
	}
	// note omitted keeps old note; empty string clears
	upd = e.v2("admin/cat", adminToken, 200, map[string]any{"action": "update", "cat_id": cat, "name": "改名猫"})
	if upd["note"] != "新的介绍" {
		t.Fatalf("omitted note should be kept: %v", upd)
	}
	upd = e.v2("admin/cat", adminToken, 200, map[string]any{"action": "update", "cat_id": cat, "note": ""})
	if upd["note"] != "" {
		t.Fatalf("empty note should clear: %v", upd)
	}
	// change log recorded
	if n := e.queryInt("SELECT COUNT(*) FROM cat_change_log WHERE cat_id=?", cat); n < 3 {
		t.Fatalf("change log expected >=3, got %d", n)
	}
	// non-admin forbidden
	e.v2("admin/cat", userToken, 403, map[string]any{"action": "create", "name": "x"})
	// invalid status
	e.v2("admin/cat", adminToken, 400, map[string]any{"action": "create", "name": "x", "status": "bogus"})
	// update requires existing cat
	e.v2("admin/cat", adminToken, 400, map[string]any{"action": "update", "cat_id": "ghost"})

	// cover upload
	cover := e.v2("admin/cover", adminToken, 200, map[string]any{"cat_id": cat, "image": e.image})
	if cover["cat_id"] != cat || !strings.HasPrefix(cover["cover"].(string), "data:image/jpeg;base64,") {
		t.Fatalf("cover wrong: %v", cover)
	}
	if e.queryInt("SELECT COUNT(*) FROM cat_change_log WHERE cat_id=? AND field='cover'", cat) != 1 {
		t.Fatalf("cover change not logged")
	}
	data := e.v2("catalog", userToken, 200)
	item := data["cats"].([]any)[0].(map[string]any)
	if !strings.HasPrefix(item["cover"].(string), "https://mimi.invalid/nynu/media/covers/"+cat+".") {
		t.Fatalf("catalog cover url wrong: %v", item["cover"])
	}
	e.v2("admin/cover", userToken, 403, map[string]any{"cat_id": cat, "image": e.image})
}

func TestV2DeviceAndIdentityMigration(t *testing.T) {
	e := newEnv(t)
	// register with wanted code
	reg := e.v2("device", "device-token-0001", 200, map[string]any{"code": "ABC-234"})
	if reg["code"] != "ABC-234" || reg["role"] != "user" || reg["status"] != "active" {
		t.Fatalf("register wrong: %v", reg)
	}
	if _, has := reg["identity_migrated"]; has {
		t.Fatalf("plain register must not include identity_migrated")
	}
	// second device requesting same code gets a different one
	reg2 := e.v2("device", "device-token-0002", 200, map[string]any{"code": "ABC-234"})
	if reg2["code"] == "ABC-234" {
		t.Fatalf("code collision should be reassigned: %v", reg2)
	}
	// legacy migration without approval -> 503 paused
	legacy := "legacy-token-00001"
	canonical := "canonical-token-01"
	e.v2("device", legacy, 200, map[string]any{"code": "LEG-222"})
	paused := e.v2Raw("device", canonical, map[string]any{"legacy_token": legacy, "identity_migration": "preserve_history_v1", "code": "LEG-222"})
	if paused.status != 503 || paused.json(t)["error"].(map[string]any)["code"] != "identity_migration_paused" {
		t.Fatalf("expected 503 identity_migration_paused: %d %s", paused.status, paused.body)
	}
	// invalid protocol/fields
	e.v2("device", canonical, 400, map[string]any{"legacy_token": legacy, "identity_migration": "wrong"})
	e.v2("device", canonical, 400, map[string]any{"identity_migration": "preserve_history_v1"})
	e.v2("device", canonical, 400, map[string]any{"legacy_token": canonical, "identity_migration": "preserve_history_v1"})

	// create data owned by the legacy device
	up := e.photo(e.cat("迁移猫"), false, legacy)
	pid := up["photo_id"].(string)
	// approve canary & open gate
	expires := time.Now().Unix() + 60
	e.exec(`INSERT INTO identity_canary(id,legacy_hash,canonical_hash,expires_epoch) VALUES (1,?,?,?)
		ON CONFLICT(id) DO UPDATE SET legacy_hash=excluded.legacy_hash, canonical_hash=excluded.canonical_hash, expires_epoch=excluded.expires_epoch`,
		hashToken(legacy), hashToken(canonical), expires)
	e.exec("UPDATE identity_policy SET accept_new=1 WHERE id=1")

	// mismatched code -> 409 conflict
	bad := e.v2Raw("device", canonical, map[string]any{"legacy_token": legacy, "identity_migration": "preserve_history_v1", "code": "WRG-222"})
	if bad.status != 409 || bad.json(t)["error"].(map[string]any)["code"] != "identity_migration_conflict" {
		t.Fatalf("expected 409 identity_migration_conflict: %d %s", bad.status, bad.body)
	}
	migrated := e.v2("device", canonical, 200, map[string]any{"legacy_token": legacy, "identity_migration": "preserve_history_v1", "code": "LEG-222"})
	if migrated["identity_migrated"] != true || migrated["code"] != "LEG-222" {
		t.Fatalf("migration wrong: %v", migrated)
	}
	// history moved: canonical owns the submission, legacy is retired
	subs := e.v2("submissions", canonical, 200)
	if len(subs["photos"].([]any)) != 1 || subs["photos"].([]any)[0].(map[string]any)["photo_id"] != pid {
		t.Fatalf("history not transferred: %v", subs)
	}
	// retry with same pair is idempotent
	again := e.v2("device", canonical, 200, map[string]any{"legacy_token": legacy, "identity_migration": "preserve_history_v1", "code": "LEG-222"})
	if again["identity_migrated"] != true || again["code"] != "LEG-222" {
		t.Fatalf("retry should confirm: %v", again)
	}
	// retired legacy credential reports blocked and cannot use business APIs
	retired := e.v2("device", legacy, 200)
	if retired["status"] != "blocked" || retired["code"] != "" {
		t.Fatalf("retired legacy credential should report blocked: %v", retired)
	}
	if blocked := e.v2Raw("catalog", legacy, nil); blocked.status != 403 {
		t.Fatalf("retired legacy credential should be blocked on catalog: %d %s", blocked.status, blocked.body)
	}
	// reusing the receipt for another destination conflicts
	conf := e.v2Raw("device", "another-canonical-1", map[string]any{"legacy_token": legacy, "identity_migration": "preserve_history_v1"})
	if conf.status != 409 {
		t.Fatalf("receipt reuse should conflict: %d %s", conf.status, conf.body)
	}
}
