package httpapi

import (
	"archive/zip"
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"nynu-campus/server-go/internal/config"
	"nynu-campus/server-go/internal/quiz"
)

func makeQuizAdminZIP(t *testing.T, files map[string][]byte) []byte {
	t.Helper()
	var b bytes.Buffer
	z := zip.NewWriter(&b)
	for name, data := range files {
		f, e := z.Create(name)
		if e != nil {
			t.Fatal(e)
		}
		if _, e = f.Write(data); e != nil {
			t.Fatal(e)
		}
	}
	if e := z.Close(); e != nil {
		t.Fatal(e)
	}
	return b.Bytes()
}
func callQuizAdmin(s *Server, method, path, ctype string, payload []byte) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, bytes.NewReader(payload))
	r.Header.Set("Content-Type", ctype)
	w := httptest.NewRecorder()
	s.dispatchAdminRoute(w, r)
	return w
}
func TestQuizAdminStagePublishRollback(t *testing.T) {
	root, manifest, book := writeQuizFixture(t)
	var m map[string]any
	if e := json.Unmarshal(manifest, &m); e != nil {
		t.Fatal(e)
	}
	m["version"] = "v2"
	book = bytes.Replace(book, []byte("题干"), []byte("新版"), 1)
	cs := m["courses"].([]any)[0].(map[string]any)
	sum := sha256.Sum256(book)
	cs["sha256"] = hex.EncodeToString(sum[:])
	cs["bytes"] = len(book)
	m2, _ := json.Marshal(m)
	z := makeQuizAdminZIP(t, map[string][]byte{"manifest.json": m2, "c1.json": book})
	cfg := &config.Config{QuizDir: root, AdminStagingDir: t.TempDir(), AdminPassword: "test"}
	s := &Server{cfg: cfg, quiz: quiz.NewStore(root), logger: slog.New(slog.NewTextHandler(io.Discard, nil))}
	if w := callQuizAdmin(s, http.MethodPost, "/admin/api/quiz/stage", "application/zip", z); w.Code != 403 {
		t.Fatalf("locked stage: %d", w.Code)
	}
	cfg.QuizWrite = true
	if w := callQuizAdmin(s, http.MethodGet, "/admin/api/quiz/status", "", nil); w.Code != 200 || !bytes.Contains(w.Body.Bytes(), []byte(`"current":"v1"`)) {
		t.Fatalf("status %d %s", w.Code, w.Body)
	}
	w := callQuizAdmin(s, http.MethodPost, "/admin/api/quiz/stage", "application/zip", z)
	if w.Code != 201 {
		t.Fatalf("stage: %d %s", w.Code, w.Body)
	}
	var staged map[string]any
	_ = json.Unmarshal(w.Body.Bytes(), &staged)
	id := staged["staged_id"].(string)
	st, _ := quiz.Inspect(root)
	if st.Current != "v1" || len(st.Releases) != 1 {
		t.Fatalf("stage leaked to public release tree: %+v", st)
	}
	if _, e := s.quiz.BookAt("c1", "v2"); e == nil {
		t.Fatal("staged version is public")
	}
	publish := func(expect, confirm string) *httptest.ResponseRecorder {
		raw, _ := json.Marshal(map[string]string{"version": "v2", "staged_id": id, "expected_current": expect, "confirm": confirm})
		return callQuizAdmin(s, http.MethodPost, "/admin/api/quiz/publish", "application/json", raw)
	}
	if w = publish("v1", "wrong"); w.Code != 400 {
		t.Fatalf("bad confirmation %d", w.Code)
	}
	if w = publish("v0", "PUBLISH QUIZ v2"); w.Code != 409 {
		t.Fatalf("stale version %d", w.Code)
	}
	if w = publish("v1", "PUBLISH QUIZ v2"); w.Code != 200 {
		t.Fatalf("publish %d %s", w.Code, w.Body)
	}
	st, _ = quiz.Inspect(root)
	if st.Current != "v2" || st.Previous != "v1" {
		t.Fatalf("switch %+v", st)
	}
	if _, e := s.quiz.BookAt("c1", "v1"); e != nil {
		t.Fatal(e)
	}
	raw, _ := json.Marshal(map[string]string{"version": "v1", "expected_current": "v2", "confirm": "ROLLBACK QUIZ v1"})
	w = callQuizAdmin(s, http.MethodPost, "/admin/api/quiz/rollback", "application/json", raw)
	if w.Code != 200 {
		t.Fatalf("rollback %d %s", w.Code, w.Body)
	}
	st, _ = quiz.Inspect(root)
	if st.Current != "v1" || st.Previous != "v2" || len(st.Releases) != 2 {
		t.Fatalf("rollback %+v", st)
	}
	if _, e := os.Stat(filepath.Join(cfg.AdminStagingDir, "quiz", id)); !os.IsNotExist(e) {
		t.Fatal("successful stage not cleaned")
	}
}
func TestQuizAdminRejectsArchiveTraversalAndUnknownFiles(t *testing.T) {
	root, manifest, book := writeQuizFixture(t)
	cfg := &config.Config{QuizDir: root, AdminStagingDir: t.TempDir(), AdminPassword: "test", QuizWrite: true}
	s := &Server{cfg: cfg, logger: slog.New(slog.NewTextHandler(io.Discard, nil))}
	for _, name := range []string{"../evil.json", "extra.json", "nested/c2.json", "manifest.JSON"} {
		z := makeQuizAdminZIP(t, map[string][]byte{"manifest.json": manifest, "c1.json": book, name: []byte("{}")})
		w := callQuizAdmin(s, http.MethodPost, "/admin/api/quiz/stage", "application/zip", z)
		if w.Code != 400 {
			t.Fatalf("%s accepted: %d", name, w.Code)
		}
	}
	st, _ := quiz.Inspect(root)
	if st.Current != "v1" || len(st.Releases) != 1 {
		t.Fatal("invalid stage altered releases")
	}
}
