package tests_test

import (
	"archive/zip"
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"testing"
)

func TestAdminQuizAuthorizationAndDefaultWriteLock(t *testing.T) {
	env := newEnv(t)
	req, _ := http.NewRequest("GET", env.httpSrv.URL+"/admin/api/quiz/status", nil)
	res, e := noRedirectClient.Do(req)
	if e != nil {
		t.Fatal(e)
	}
	res.Body.Close()
	if res.StatusCode != 401 {
		t.Fatalf("unauthenticated status %d", res.StatusCode)
	}
	status := env.adminAPI("GET", "/admin/api/quiz/status", nil, false)
	if status.status != 200 {
		t.Fatalf("read status %d %s", status.status, status.body)
	}
	if status.json(t)["write_enabled"] != false {
		t.Fatal("default write lock absent")
	}
	for _, path := range []string{"/admin/api/quiz/stage", "/admin/api/quiz/publish", "/admin/api/quiz/rollback"} {
		a := env.adminAPI("POST", path, map[string]string{}, false)
		if a.status != 403 {
			t.Fatalf("missing CSRF %s %d", path, a.status)
		}
		a = env.adminAPI("POST", path, map[string]string{}, true)
		if a.status != 403 || a.json(t)["code"] != "feature_disabled" {
			t.Fatalf("write not locked %s %d %s", path, a.status, a.body)
		}
	}
}

func TestAdminQuizFullHTTPPublishAndRollback(t *testing.T) {
	env := newEnv(t, func(o *envOpts) { o.quizWrite = true })
	fixture := func(version, stem string) []byte {
		t.Helper()
		book, _ := json.Marshal(map[string]any{"schemaVersion": 1, "courseId": "c1", "questions": []any{map[string]any{"id": "q1", "type": "single", "chapter": "Chapter 1", "no": 1, "stem": stem, "options": [][]string{{"A", "甲"}, {"B", "乙"}}, "answer": "A"}}})
		hash := sha256.Sum256(book)
		manifest, _ := json.Marshal(map[string]any{"schemaVersion": 1, "version": version, "courses": []any{map[string]any{"id": "c1", "title": "Test course", "order": 1, "counts": map[string]int{"single": 1}, "questions": 1, "file": "c1.json", "sha256": hex.EncodeToString(hash[:]), "bytes": len(book)}}})
		var b bytes.Buffer
		zw := zip.NewWriter(&b)
		for name, data := range map[string][]byte{"manifest.json": manifest, "c1.json": book} {
			f, e := zw.Create(name)
			if e != nil {
				t.Fatal(e)
			}
			if _, e = f.Write(data); e != nil {
				t.Fatal(e)
			}
		}
		if e := zw.Close(); e != nil {
			t.Fatal(e)
		}
		return b.Bytes()
	}
	stage := func(v, stem string) string {
		t.Helper()
		h := env.basicAuthHeader()
		h["Origin"] = "https://mimi.invalid"
		h["Content-Type"] = "application/zip"
		h["X-NYNU-CSRF"] = env.csrfToken()
		r := env.do("POST", "/admin/api/quiz/stage", fixture(v, stem), h)
		if r.status != 201 {
			t.Fatalf("stage %s %d %s", v, r.status, r.body)
		}
		return r.json(t)["staged_id"].(string)
	}
	publish := func(id, v, current string) {
		t.Helper()
		r := env.adminAPI("POST", "/admin/api/quiz/publish", map[string]string{"staged_id": id, "version": v, "expected_current": current, "confirm": "PUBLISH QUIZ " + v}, true)
		if r.status != 200 {
			t.Fatalf("publish %d %s", r.status, r.body)
		}
	}
	id := stage("v1", "First question")
	if r := env.do("GET", "/v1/quiz/catalog", nil, nil); r.status != 503 {
		t.Fatalf("unpublished stage public %d", r.status)
	}
	publish(id, "v1", "")
	id = stage("v2", "Second question")
	publish(id, "v2", "v1")
	if r := env.do("GET", "/v1/quiz/books/c1?version=v1", nil, nil); r.status != 200 || !bytes.Contains([]byte(r.body), []byte("First question")) {
		t.Fatalf("fixed release %d %s", r.status, r.body)
	}
	r := env.adminAPI("POST", "/admin/api/quiz/rollback", map[string]string{"version": "v1", "expected_current": "v2", "confirm": "ROLLBACK QUIZ v1"}, true)
	if r.status != 200 {
		t.Fatalf("rollback %d %s", r.status, r.body)
	}
	if r = env.do("GET", "/v1/quiz/catalog", nil, nil); r.status != 200 || r.json(t)["version"] != "v1" {
		t.Fatalf("public after rollback %d %s", r.status, r.body)
	}
}
