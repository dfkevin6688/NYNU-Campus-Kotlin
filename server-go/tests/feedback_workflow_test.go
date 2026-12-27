package tests_test

import (
	"context"
	"encoding/json"
	"path/filepath"
	"strings"
	"testing"

	"nynu-campus/server-go/internal/database"
)

func TestSuggestionClientMetadataAndWorkflow(t *testing.T) {
	e := newEnv(t)
	s1 := "aaaaaaaa-1111-4111-8111-111111111111"
	s2 := "bbbbbbbb-2222-4222-8222-222222222222"
	s3 := "cccccccc-3333-4333-8333-333333333333"
	s4 := "dddddddd-4444-4444-8444-444444444444"
	post := func(id string, extra map[string]any) response {
		payload := map[string]any{"id": id, "category": "issue", "message": "反馈 " + id[:8], "token": userToken}
		for k, v := range extra {
			payload[k] = v
		}
		return e.v1Post("/v1/suggestions", payload)
	}

	// New app: sanitised metadata is stored; identical retry stays idempotent.
	meta := map[string]any{
		"client_model":   "  HUAWEI \t CLS-AL30\x00 ",
		"client_version": "0.2.5 (9)",
		"os_version":     "Android 12 (API 31)",
	}
	if r := post(s1, meta); r.status != 202 {
		t.Fatalf("submit with metadata: %d %s", r.status, r.body)
	}
	if r := post(s1, meta); r.status != 202 {
		t.Fatalf("idempotent retry: %d %s", r.status, r.body)
	}
	changed := map[string]any{"client_model": meta["client_model"], "client_version": "0.2.6 (10)", "os_version": meta["os_version"]}
	if r := post(s1, changed); r.status != 400 {
		t.Fatalf("same id with different metadata should be 400: %d", r.status)
	}
	if got := e.queryString("SELECT client_model FROM suggestions WHERE id=?", s1); got != "HUAWEI CLS-AL30" {
		t.Fatalf("model not sanitised: %q", got)
	}
	if got := e.queryString("SELECT os_version FROM suggestions WHERE id=?", s1); got != "Android 12 (API 31)" {
		t.Fatalf("os version wrong: %q", got)
	}

	// Legacy app without metadata still submits.
	if r := post(s2, map[string]any{}); r.status != 202 {
		t.Fatalf("legacy payload: %d %s", r.status, r.body)
	}
	if r := post(s3, nil); r.status != 202 {
		t.Fatalf("legacy payload 2: %d %s", r.status, r.body)
	}
	// Long values are truncated instead of rejected; wrong types are rejected.
	if r := post(s4, map[string]any{"client_model": strings.Repeat("x", 100)}); r.status != 202 {
		t.Fatalf("long model: %d %s", r.status, r.body)
	}
	if got := len([]rune(e.queryString("SELECT client_model FROM suggestions WHERE id=?", s4))); got != 64 {
		t.Fatalf("long model should be truncated to 64 runes, got %d", got)
	}
	if r := post("eeeeeeee-5555-4555-8555-555555555555", map[string]any{"client_model": 123}); r.status != 400 {
		t.Fatalf("non-string metadata should be 400: %d", r.status)
	}

	// Resolution statuses are now explicit.
	if r := e.adminAPI("POST", "/admin/api/feedback/"+s1+"/resolve", map[string]any{"action": "handled"}, true); r.status != 200 || r.json(t)["status"] != "handled" {
		t.Fatalf("handled: %d %s", r.status, r.body)
	}
	if r := e.adminAPI("POST", "/admin/api/feedback/"+s3+"/resolve", map[string]any{"action": "dismiss"}, true); r.status != 200 || r.json(t)["status"] != "dismissed" {
		t.Fatalf("dismiss: %d %s", r.status, r.body)
	}
	if r := e.adminAPI("POST", "/admin/api/feedback/"+s4+"/resolve", map[string]any{"action": "cancel"}, true); r.status != 200 || r.json(t)["status"] != "cancelled" {
		t.Fatalf("cancel: %d %s", r.status, r.body)
	}
	if got := e.queryString("SELECT status FROM suggestions WHERE id=?", s1); got != "handled" {
		t.Fatalf("s1 status = %q", got)
	}
	if got := e.queryString("SELECT message FROM suggestions WHERE id=?", s4); got != "" {
		t.Fatalf("admin cancel should clear message, got %q", got)
	}

	// Summary counts separate pending / resolved / withdrawn.
	sum := e.adminAPI("GET", "/admin/api/summary", nil, false)
	if sum.status != 200 {
		t.Fatalf("summary: %d %s", sum.status, sum.body)
	}
	sumObj := sum.json(t)
	if sumObj["pending_feedback"].(json.Number).String() != "1" ||
		sumObj["handled_feedback"].(json.Number).String() != "2" ||
		sumObj["feedback_total"].(json.Number).String() != "3" ||
		sumObj["suggestions_total"].(json.Number).String() != "4" {
		t.Fatalf("summary counts wrong: %s", sum.body)
	}

	// "handled" filter includes dismissed; labels use client metadata.
	fb := e.adminAPI("GET", "/admin/api/feedback?status=handled", nil, false)
	if fb.status != 200 {
		t.Fatalf("handled list: %d %s", fb.status, fb.body)
	}
	if fb.json(t)["total"].(json.Number).String() != "2" {
		t.Fatalf("handled total should include dismissed: %s", fb.body)
	}
	byID := map[string]map[string]any{}
	for _, raw := range fb.json(t)["items"].([]any) {
		item := raw.(map[string]any)
		byID[item["id"].(string)] = item
	}
	if byID[s1] == nil || byID[s3] == nil || byID[s2] != nil || byID[s4] != nil {
		t.Fatalf("unexpected handled filter set: %s", fb.body)
	}
	if byID[s1]["handled"] != true || byID[s1]["device_label"] != "HUAWEI CLS-AL30 · 0.2.5 (9) · Android 12 (API 31)" {
		t.Fatalf("s1 item wrong: %v", byID[s1])
	}
	if byID[s3]["handled"] != true || byID[s3]["device_label"] != "旧版本未上报" {
		t.Fatalf("dismissed legacy item wrong: %v", byID[s3])
	}

	all := e.adminAPI("GET", "/admin/api/feedback", nil, false)
	if all.status != 200 || all.json(t)["total"].(json.Number).String() != "4" {
		t.Fatalf("all list: %d %s", all.status, all.body)
	}
	for _, raw := range all.json(t)["items"].([]any) {
		item := raw.(map[string]any)
		switch item["id"] {
		case s4:
			if item["status"] != "cancelled" || item["handled"] != false {
				t.Fatalf("cancelled item should not be handled: %v", item)
			}
		case s2:
			if item["status"] != "pending" || item["handled"] != false || item["device_label"] != "旧版本未上报" {
				t.Fatalf("pending legacy item wrong: %v", item)
			}
		}
	}
	if strings.Contains(string(all.body), strings.Repeat("b", 64)) {
		t.Fatalf("admin list leaked device hash: %s", all.body)
	}

	det := e.adminAPI("GET", "/admin/api/feedback/"+s1, nil, false)
	if det.status != 200 {
		t.Fatalf("detail: %d %s", det.status, det.body)
	}
	detail := det.json(t)["feedback"].(map[string]any)
	if detail["client_model"] != "HUAWEI CLS-AL30" || detail["client_version"] != "0.2.5 (9)" ||
		detail["os_version"] != "Android 12 (API 31)" || detail["device_label"] != "HUAWEI CLS-AL30 · 0.2.5 (9) · Android 12 (API 31)" {
		t.Fatalf("detail metadata wrong: %s", det.body)
	}
	if strings.Contains(string(det.body), strings.Repeat("b", 64)) || detail["handled"] != true {
		t.Fatalf("detail wrong: %s", det.body)
	}

	// The author still sees handled/dismissed as handled, withdrawal as cancelled.
	mine := e.v1Post("/v1/suggestions/mine", map[string]any{"token": userToken})
	if mine.status != 200 {
		t.Fatalf("mine: %d %s", mine.status, mine.body)
	}
	states := map[string]string{}
	for _, raw := range mine.json(t)["items"].([]any) {
		m := raw.(map[string]any)
		states[m["id"].(string)] = m["status"].(string)
	}
	if states[s1] != "handled" || states[s3] != "handled" || states[s2] != "pending" || states[s4] != "cancelled" {
		t.Fatalf("mine states wrong: %v", states)
	}

	// Restore puts it back into the pending queue.
	if r := e.adminAPI("POST", "/admin/api/feedback/"+s1+"/resolve", map[string]any{"action": "restore"}, true); r.status != 200 || r.json(t)["status"] != "pending" {
		t.Fatalf("restore: %d %s", r.status, r.body)
	}
	pending := e.adminAPI("GET", "/admin/api/feedback?status=pending", nil, false)
	if pending.status != 200 || pending.json(t)["total"].(json.Number).String() != "2" {
		t.Fatalf("pending after restore: %d %s", pending.status, pending.body)
	}
	sum = e.adminAPI("GET", "/admin/api/summary", nil, false)
	sumObj = sum.json(t)
	if sumObj["pending_feedback"].(json.Number).String() != "2" || sumObj["handled_feedback"].(json.Number).String() != "1" {
		t.Fatalf("summary after restore wrong: %s", sum.body)
	}
	// Unknown action is rejected.
	if r := e.adminAPI("POST", "/admin/api/feedback/"+s1+"/resolve", map[string]any{"action": "bogus"}, true); r.status != 400 {
		t.Fatalf("bogus action should be 400: %d", r.status)
	}
}

func TestSuggestionWorkflowMigrationBackfill(t *testing.T) {
	ctx := context.Background()
	db, err := database.Open(ctx, filepath.Join(t.TempDir(), "migrate5.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	list, err := database.LoadMigrations()
	if err != nil {
		t.Fatal(err)
	}
	var upTo4 []database.Migration
	for _, m := range list {
		if m.Version <= 4 {
			upTo4 = append(upTo4, m)
		}
	}
	if _, err := database.MigrateFS(ctx, db, upTo4); err != nil {
		t.Fatalf("migrate to 4: %v", err)
	}
	seed := func(q string, args ...any) {
		t.Helper()
		if err := db.Write(ctx, func(ctx context.Context, tx *sqlTx) error {
			_, err := tx.ExecContext(ctx, q, args...)
			return err
		}); err != nil {
			t.Fatalf("seed: %v", err)
		}
	}
	seed(`INSERT INTO suggestions(id,received,category,message,device_hash,status,image) VALUES (?,?,?,?,?,?,?)`,
		"pending-1", "2026-12-25T01:00:00+08:00", "issue", "待处理", strings.Repeat("a", 64), "pending", "")
	seed(`INSERT INTO suggestions(id,received,category,message,device_hash,status,image) VALUES (?,?,?,?,?,?,?)`,
		"handled-1", "2026-12-25T02:00:00+08:00", "feature", "以前标记过的已处理", strings.Repeat("b", 64), "cancelled", "")
	seed(`INSERT INTO suggestions(id,received,category,message,device_hash,status,image) VALUES (?,?,?,?,?,?,?)`,
		"withdrawn-1", "2026-12-25T03:00:00+08:00", "improvement", "", strings.Repeat("c", 64), "cancelled", "")
	applied, err := database.Migrate(ctx, db)
	if err != nil || len(applied) != 4 || applied[0] != 5 || applied[1] != 6 || applied[2] != 7 || applied[3] != 8 {
		t.Fatalf("migrate 5..8: %v applied=%v", err, applied)
	}
	want := map[string]string{"pending-1": "pending", "handled-1": "handled", "withdrawn-1": "cancelled"}
	for id, status := range want {
		got := ""
		var model, version, osVersion string
		if err := db.Read(ctx, func(ctx context.Context, tx *sqlTx) error {
			return tx.QueryRowContext(ctx, "SELECT status,client_model,client_version,os_version FROM suggestions WHERE id=?", id).
				Scan(&got, &model, &version, &osVersion)
		}); err != nil {
			t.Fatalf("read %s: %v", id, err)
		}
		if got != status {
			t.Fatalf("%s status = %q, want %q", id, got, status)
		}
		if model != "" || version != "" || osVersion != "" {
			t.Fatalf("%s new columns should default empty: %q %q %q", id, model, version, osVersion)
		}
	}
	// The rebuilt CHECK accepts the new workflow states and still rejects junk.
	seed(`INSERT INTO suggestions(id,received,category,message,device_hash,status,image,client_model,client_version,os_version) VALUES (?,?,?,?,?,?,?,?,?,?)`,
		"dismissed-1", "2026-12-25T04:00:00+08:00", "issue", "x", strings.Repeat("d", 64), "dismissed", "", "HUAWEI CLS-AL30", "0.2.5 (9)", "Android 12")
	if err := db.Write(ctx, func(ctx context.Context, tx *sqlTx) error {
		_, err := tx.ExecContext(ctx, `INSERT INTO suggestions(id,received,category,message,device_hash,status,image) VALUES (?,?,?,?,?,?,?)`,
			"bad-1", "2026-12-25T05:00:00+08:00", "issue", "x", "h", "bogus", "")
		return err
	}); err == nil {
		t.Fatal("CHECK should reject unknown status")
	}
	// Index was recreated.
	var indexes int
	if err := db.Read(ctx, func(ctx context.Context, tx *sqlTx) error {
		return tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='suggestions_received'").Scan(&indexes)
	}); err != nil || indexes != 1 {
		t.Fatalf("index missing: n=%d err=%v", indexes, err)
	}
}
