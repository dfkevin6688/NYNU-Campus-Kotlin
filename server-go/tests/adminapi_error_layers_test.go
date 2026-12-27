package tests_test

import (
	"encoding/json"
	"strings"
	"testing"

	"nynu-campus/server-go/internal/feedback"
)

func TestAdminPhotoActionSeparatesNotFoundConflictAndDatabaseFailure(t *testing.T) {
	env := newEnv(t)
	cat := env.cat("错误分层猫")
	photoID := env.photo(cat, false, userToken)["photo_id"].(string)
	actionPath := "/admin/api/photos/" + photoID + "/action"

	missing := env.adminAPI("POST", "/admin/api/photos/"+strings.Repeat("0", 32)+"/action",
		map[string]any{"action": "approve"}, true)
	if missing.status != 404 || missing.json(t)["code"] != "not_found" {
		t.Fatalf("missing photo: expected 404 not_found, got %d %s", missing.status, missing.body)
	}
	if r := env.adminAPI("POST", actionPath, map[string]any{"action": "approve"}, true); r.status != 200 {
		t.Fatalf("first approve: %d %s", r.status, r.body)
	}
	conflict := env.adminAPI("POST", actionPath, map[string]any{"action": "approve"}, true)
	if conflict.status != 409 || conflict.json(t)["code"] != "action_failed" {
		t.Fatalf("state conflict: expected 409 action_failed, got %d %s", conflict.status, conflict.body)
	}

	// Database failures must not be reported as 404/409. Reuse the CSRF token
	// minted before dropping the table so authentication itself still works.
	csrf := env.csrfToken()
	env.exec("DROP TABLE cat_photos")
	body, _ := json.Marshal(map[string]any{"action": "approve"})
	failed := env.do("POST", actionPath, body, map[string]string{
		"Authorization": env.basicAuthHeader()["Authorization"],
		"Origin":        "https://mimi.invalid",
		"Content-Type":  "application/json",
		"X-NYNU-CSRF":   csrf,
	})
	if failed.status != 500 || failed.json(t)["code"] != "internal_error" {
		t.Fatalf("database failure: expected 500 internal_error, got %d %s", failed.status, failed.body)
	}
	tags := env.do("POST", "/admin/api/photos/"+photoID+"/tags", []byte(`{"cat_ids":["`+cat+`"]}`), map[string]string{
		"Authorization": env.basicAuthHeader()["Authorization"],
		"Origin":        "https://mimi.invalid",
		"Content-Type":  "application/json",
		"X-NYNU-CSRF":   csrf,
	})
	if tags.status != 500 {
		t.Fatalf("tags database failure: expected 500, got %d %s", tags.status, tags.body)
	}
}

func TestFeedbackListCountsComeFromQueryAndFailClosed(t *testing.T) {
	env := newEnv(t)
	owner, err := feedback.SuggestionOwner(userToken)
	if err != nil {
		t.Fatal(err)
	}
	seed := []struct {
		id, status, message, image string
	}{
		{"s-array", "pending", "多条图片", `["data:image/jpeg;base64,AA","data:image/jpeg;base64,BB"]`},
		{"s-single", "pending", "单张旧格式", "data:image/jpeg;base64,CC"},
		{"s-empty", "pending", "无图片", ""},
		{"s-revoked", "cancelled", "", ""},
	}
	for i, row := range seed {
		env.exec(`INSERT INTO suggestions(id,received,category,message,device_hash,status,image) VALUES (?,?,?,?,?,?,?)`,
			row.id, "2026-12-25T0"+string(rune('1'+i))+":00:00+08:00", "issue", row.message,
			owner, row.status, row.image)
	}
	list := env.adminAPI("GET", "/admin/api/feedback", nil, false)
	if list.status != 200 {
		t.Fatalf("feedback list: %d %s", list.status, list.body)
	}
	obj := list.json(t)
	if obj["total"].(json.Number).String() != "4" {
		t.Fatalf("expected total 4: %s", list.body)
	}
	counts := map[string]int{}
	for _, item := range obj["items"].([]any) {
		row := item.(map[string]any)
		counts[row["id"].(string)] = int(num(row["images_count"]))
	}
	if counts["s-array"] != 2 || counts["s-single"] != 1 || counts["s-empty"] != 0 || counts["s-revoked"] != 0 {
		t.Fatalf("unexpected list image counts: %v (%s)", counts, list.body)
	}

	// Personal history must report the same counts as the admin list.
	mine := env.v1Post("/v1/suggestions/mine", map[string]any{"token": userToken})
	if mine.status != 200 {
		t.Fatalf("mine: %d %s", mine.status, mine.body)
	}
	mineCounts := map[string]int{}
	for _, item := range mine.json(t)["items"].([]any) {
		row := item.(map[string]any)
		mineCounts[row["id"].(string)] = int(num(row["images"]))
	}
	if mineCounts["s-array"] != 2 || mineCounts["s-single"] != 1 || mineCounts["s-empty"] != 0 || mineCounts["s-revoked"] != 0 {
		t.Fatalf("unexpected mine image counts: %v (%s)", mineCounts, mine.body)
	}

	// A broken count query must return a fixed 500, never "0 total with items".
	env.exec("DROP TABLE suggestions")
	broken := env.adminAPI("GET", "/admin/api/feedback", nil, false)
	if broken.status != 500 || broken.json(t)["code"] != "internal_error" {
		t.Fatalf("feedback count failure: expected 500 internal_error, got %d %s", broken.status, broken.body)
	}
}
