package tests_test

import (
	"testing"
)

func TestFeedbackCancelledIsTerminalAndRestoreRequiresContent(t *testing.T) {
	env := newEnv(t)
	id := "cccccccc-5555-4555-8555-555555555555"
	submit := env.v1Post("/v1/suggestions", map[string]any{
		"id": id, "category": "issue", "message": "需要保留的反馈内容", "token": userToken,
	})
	if submit.status != 202 {
		t.Fatalf("submit: %d %s", submit.status, submit.body)
	}
	resolve := func(action string) response {
		return env.adminAPI("POST", "/admin/api/feedback/"+id+"/resolve", map[string]any{"action": action}, true)
	}
	if r := resolve("restore"); r.status != 409 || r.json(t)["code"] != "state_conflict" {
		t.Fatalf("restoring pending must conflict, got %d %s", r.status, r.body)
	}
	if r := resolve("handled"); r.status != 200 {
		t.Fatalf("handle: %d %s", r.status, r.body)
	}
	if r := resolve("restore"); r.status != 200 || r.json(t)["status"] != "pending" {
		t.Fatalf("restore handled: %d %s", r.status, r.body)
	}
	if r := resolve("cancel"); r.status != 200 || r.json(t)["status"] != "cancelled" {
		t.Fatalf("cancel: %d %s", r.status, r.body)
	}
	if got := env.queryString("SELECT message FROM suggestions WHERE id=?", id); got != "" {
		t.Fatalf("cancel must clear message, got %q", got)
	}
	// Withdrawal is terminal: no resurrection into an empty pending row.
	if r := resolve("restore"); r.status != 409 || r.json(t)["code"] != "state_conflict" {
		t.Fatalf("restore cancelled must conflict, got %d %s", r.status, r.body)
	}
	if r := resolve("handled"); r.status != 409 {
		t.Fatalf("handling cancelled must conflict, got %d %s", r.status, r.body)
	}
	if r := resolve("cancel"); r.status != 200 || r.json(t)["status"] != "cancelled" {
		t.Fatalf("cancel should be idempotent: %d %s", r.status, r.body)
	}
	if got := env.queryString("SELECT status FROM suggestions WHERE id=?", id); got != "cancelled" {
		t.Fatalf("cancelled status changed to %q", got)
	}
	if r := env.adminAPI("POST", "/admin/api/feedback/missing/resolve", map[string]any{"action": "restore"}, true); r.status != 404 {
		t.Fatalf("missing feedback should be 404, got %d %s", r.status, r.body)
	}
}

func TestSuggestionWriteFastPathAndDeviceIndex(t *testing.T) {
	env := newEnv(t)
	if got := env.queryInt("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='suggestions_device_received'"); got != 1 {
		t.Fatalf("suggestions_device_received index missing")
	}
	id := "dddddddd-6666-4666-8666-666666666666"
	payload := map[string]any{
		"id": id, "category": "issue", "message": "带图反馈幂等", "image": env.image, "token": userToken,
	}
	if r := env.v1Post("/v1/suggestions", payload); r.status != 202 {
		t.Fatalf("first submit: %d %s", r.status, r.body)
	}
	// Fresh insert skips the read-back; an exact replay still hits the conflict path and matches.
	if r := env.v1Post("/v1/suggestions", payload); r.status != 202 {
		t.Fatalf("same payload replay: %d %s", r.status, r.body)
	}
	changed := map[string]any{
		"id": id, "category": "issue", "message": "不同的正文", "image": env.image, "token": userToken,
	}
	if r := env.v1Post("/v1/suggestions", changed); r.status != 400 {
		t.Fatalf("same id different payload must reject: %d %s", r.status, r.body)
	}
	if got := env.queryInt("SELECT COUNT(*) FROM suggestions WHERE id=?", id); got != 1 {
		t.Fatalf("expected single suggestion row, got %d", got)
	}
}
