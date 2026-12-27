package tests_test

import (
	"strings"
	"testing"
)

func TestAdminFeedbackHTMLListOmitsInlineImagesAndDetailLoadsThem(t *testing.T) {
	env := newEnv(t)
	marker := "data:image/jpeg;base64,TESTMARKERIMAGE"
	env.exec(`INSERT INTO suggestions(id,received,category,message,device_hash,status,image) VALUES (?,?,?,?,?,?,?)`,
		"s-img", "2026-12-25T10:00:00+08:00", "issue", "带图反馈正文", strings.Repeat("a", 64), "pending",
		`["`+marker+`","`+marker+`"]`)
	env.exec(`INSERT INTO suggestions(id,received,category,message,device_hash,status,image) VALUES (?,?,?,?,?,?,?)`,
		"s-txt", "2026-12-25T11:00:00+08:00", "feature", "无图反馈正文", strings.Repeat("b", 64), "pending", "")

	list := env.adminAPI("GET", "/admin/feedback", nil, false)
	if list.status != 200 {
		t.Fatalf("feedback html: %d %s", list.status, list.body)
	}
	body := string(list.body)
	if strings.Contains(body, "data:image") || strings.Contains(body, "TESTMARKERIMAGE") {
		t.Fatalf("list page must not inline image bodies: %s", body)
	}
	if !strings.Contains(body, "带图反馈正文") || !strings.Contains(body, "附图 2 张") {
		t.Fatalf("list summary missing: %s", body)
	}
	if !strings.Contains(body, "?id=s-img") {
		t.Fatalf("list should link to detail page: %s", body)
	}

	detail := env.adminAPI("GET", "/admin/feedback?id=s-img", nil, false)
	if detail.status != 200 || !strings.Contains(string(detail.body), marker) {
		t.Fatalf("detail should load the single record's image: %d", detail.status)
	}
	if strings.Contains(string(detail.body), "无图反馈正文") {
		t.Fatalf("detail must only render the requested record")
	}
	if missing := env.adminAPI("GET", "/admin/feedback?id=missing-id", nil, false); missing.status != 404 {
		t.Fatalf("missing detail should be 404, got %d", missing.status)
	}

	// Dashboard preview may show counts/text but never inline image bodies.
	dash := env.adminAPI("GET", "/admin", nil, false)
	if dash.status == 200 && strings.Contains(string(dash.body), "TESTMARKERIMAGE") {
		t.Fatalf("dashboard preview must not inline feedback images")
	}
}

func TestAdminExportConsistentSnapshotAndErrorVisibility(t *testing.T) {
	env := newEnv(t)
	_ = env.cat("导出猫")

	csvResp := env.adminAPI("GET", "/admin/api/export/cats?format=csv", nil, false)
	if csvResp.status != 200 || !strings.Contains(string(csvResp.body), "导出猫") {
		t.Fatalf("csv export: %d %s", csvResp.status, csvResp.body)
	}
	jsonResp := env.adminAPI("GET", "/admin/api/export/cats?format=json", nil, false)
	if jsonResp.status != 200 || !strings.Contains(string(jsonResp.body), `"photo_tags"`) {
		t.Fatalf("json export: %d %s", jsonResp.status, jsonResp.body)
	}
	zipResp := env.adminAPI("GET", "/admin/api/export/cats?format=zip", nil, false)
	if zipResp.status != 200 || len(zipResp.body) < 4 || string(zipResp.body[:2]) != "PK" {
		t.Fatalf("zip export: %d bytes=%d", zipResp.status, len(zipResp.body))
	}
	if bad := env.adminAPI("GET", "/admin/api/export/cats?format=xml", nil, false); bad.status != 400 {
		t.Fatalf("invalid format must be 400, got %d", bad.status)
	}

	// Break the tag table so the later export query fails; JSON/ZIP must fail closed.
	env.exec("DROP TABLE cat_photo_tags")
	for _, format := range []string{"json", "zip"} {
		failed := env.adminAPI("GET", "/admin/api/export/cats?format="+format, nil, false)
		if failed.status != 500 || !strings.Contains(string(failed.body), "internal_error") {
			t.Fatalf("%s export must fail closed when a query fails: %d %s", format, failed.status, failed.body)
		}
		if len(failed.body) > 0 && strings.Contains(string(failed.body), "manifest.json") {
			t.Fatalf("%s export leaked partial content", format)
		}
	}
	// Format validation happens before touching the database.
	env.exec("DROP TABLE cats")
	if bad := env.adminAPI("GET", "/admin/api/export/cats?format=xml", nil, false); bad.status != 400 {
		t.Fatalf("invalid format should be rejected before querying, got %d", bad.status)
	}
}
