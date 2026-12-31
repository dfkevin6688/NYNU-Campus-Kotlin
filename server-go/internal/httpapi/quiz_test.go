package httpapi

import (
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"testing"

	"github.com/go-chi/chi/v5"

	"nynu-campus/server-go/internal/quiz"
)

func newQuizRouter(t *testing.T, dir string) http.Handler {
	t.Helper()
	s := &Server{quiz: quiz.NewStore(dir), logger: slog.New(slog.NewTextHandler(io.Discard, nil))}
	r := chi.NewRouter()
	s.registerQuizRoutes(r)
	return r
}

// writeQuizFixture publishes one release (v1) with one course (c1) under dir.
func writeQuizFixture(t *testing.T) (dir string, catalog, book []byte) {
	t.Helper()
	dir = t.TempDir()
	release := filepath.Join(dir, "releases", "v1")
	if err := os.MkdirAll(release, 0o755); err != nil {
		t.Fatal(err)
	}
	book = []byte(`{"schemaVersion":1,"courseId":"c1","course":"课程一","questions":[{"id":"C1-0001","type":"single","chapter":"第一章","no":1,"stem":"题干","explanation":"","note":"","options":[["A","甲"],["B","乙"]],"answer":"A","blanks":null}]}`)
	sum := sha256.Sum256(book)
	catalog, _ = json.Marshal(map[string]any{
		"schemaVersion": 1, "version": "v1", "title": "课程一",
		"courses": []map[string]any{{
			"id": "c1", "title": "课程一", "shortName": "一", "order": 1,
			"counts": map[string]int{"single": 1}, "questions": 1,
			"file": "c1.json", "sha256": hex.EncodeToString(sum[:]), "bytes": len(book),
		}},
	})
	if err := os.WriteFile(filepath.Join(release, "manifest.json"), catalog, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(release, "c1.json"), book, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "current"), []byte("v1\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	return dir, catalog, book
}

func quizRequest(h http.Handler, method, target string, headers map[string]string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, target, nil)
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func quizErrorCode(t *testing.T, rec *httptest.ResponseRecorder) string {
	t.Helper()
	var payload map[string]string
	if err := json.Unmarshal(rec.Body.Bytes(), &payload); err != nil {
		t.Fatalf("error body is not JSON: %q", rec.Body.String())
	}
	return payload["error"]
}

func TestQuizCatalogServesManifestWithETagAndNotModified(t *testing.T) {
	dir, catalog, _ := writeQuizFixture(t)
	h := newQuizRouter(t, dir)
	sum := sha256.Sum256(catalog)
	etag := `"` + hex.EncodeToString(sum[:]) + `"`

	rec := quizRequest(h, http.MethodGet, "/v1/quiz/catalog", nil)
	if rec.Code != http.StatusOK || rec.Body.String() != string(catalog) {
		t.Fatalf("catalog = %d %q", rec.Code, rec.Body.String())
	}
	if got := rec.Header().Get("ETag"); got != etag {
		t.Fatalf("ETag = %q, want %q", got, etag)
	}
	if got := rec.Header().Get("Cache-Control"); got != "no-cache" {
		t.Fatalf("Cache-Control = %q, want no-cache", got)
	}
	if got := rec.Header().Get("Vary"); got != "Accept-Encoding" {
		t.Fatalf("Vary = %q, want Accept-Encoding", got)
	}
	if got := rec.Header().Get("Content-Encoding"); got != "" {
		t.Fatalf("identity response must not be encoded, got %q", got)
	}

	for _, inm := range []string{etag, "W/" + etag, `"stale", ` + etag, "*"} {
		rec = quizRequest(h, http.MethodGet, "/v1/quiz/catalog", map[string]string{"If-None-Match": inm})
		if rec.Code != http.StatusNotModified || rec.Body.Len() != 0 {
			t.Fatalf("If-None-Match %q => %d body=%q, want 304 empty", inm, rec.Code, rec.Body.String())
		}
		if rec.Header().Get("ETag") != etag {
			t.Fatalf("304 must keep ETag, got %q", rec.Header().Get("ETag"))
		}
	}

	rec = quizRequest(h, http.MethodGet, "/v1/quiz/catalog", map[string]string{"If-None-Match": `"other"`})
	if rec.Code != http.StatusOK || rec.Body.String() != string(catalog) {
		t.Fatalf("stale If-None-Match => %d, want full 200 body", rec.Code)
	}
}

func TestQuizGzipNegotiationServesCompressedRepresentation(t *testing.T) {
	dir, catalog, _ := writeQuizFixture(t)
	h := newQuizRouter(t, dir)
	sum := sha256.Sum256(catalog)
	identityETag := `"` + hex.EncodeToString(sum[:]) + `"`
	gzipETag := `"` + hex.EncodeToString(sum[:]) + `-gzip"`

	rec := quizRequest(h, http.MethodGet, "/v1/quiz/catalog", map[string]string{"Accept-Encoding": "gzip, deflate"})
	if rec.Code != http.StatusOK || rec.Header().Get("Content-Encoding") != "gzip" {
		t.Fatalf("gzip response = %d encoding=%q", rec.Code, rec.Header().Get("Content-Encoding"))
	}
	if got := rec.Header().Get("ETag"); got != gzipETag {
		t.Fatalf("gzip ETag = %q, want %q", got, gzipETag)
	}
	if got := rec.Header().Get("Vary"); got != "Accept-Encoding" {
		t.Fatalf("gzip Vary = %q", got)
	}
	if got := rec.Header().Get("Content-Length"); got != strconv.Itoa(rec.Body.Len()) {
		t.Fatalf("Content-Length = %q, body = %d", got, rec.Body.Len())
	}
	zr, err := gzip.NewReader(bytes.NewReader(rec.Body.Bytes()))
	if err != nil {
		t.Fatalf("gzip reader: %v", err)
	}
	plain, err := io.ReadAll(zr)
	if err != nil {
		t.Fatalf("gunzip: %v", err)
	}
	if string(plain) != string(catalog) {
		t.Fatalf("gunzipped catalog differs from identity body")
	}
	if rec.Body.Len() >= len(catalog) {
		t.Fatalf("gzip payload (%d) is not smaller than identity (%d)", rec.Body.Len(), len(catalog))
	}

	rec = quizRequest(h, http.MethodGet, "/v1/quiz/catalog", map[string]string{
		"Accept-Encoding": "gzip", "If-None-Match": gzipETag,
	})
	if rec.Code != http.StatusNotModified || rec.Body.Len() != 0 {
		t.Fatalf("conditional gzip = %d body=%d, want 304 empty", rec.Code, rec.Body.Len())
	}

	for _, ae := range []string{"", "identity", "gzip;q=0", "br, gzip;q=0.0"} {
		rec = quizRequest(h, http.MethodGet, "/v1/quiz/catalog", map[string]string{"Accept-Encoding": ae})
		if rec.Code != http.StatusOK || rec.Header().Get("Content-Encoding") != "" || rec.Header().Get("ETag") != identityETag {
			t.Fatalf("Accept-Encoding %q => code=%d encoding=%q etag=%q, want identity", ae, rec.Code, rec.Header().Get("Content-Encoding"), rec.Header().Get("ETag"))
		}
	}
	for _, ae := range []string{"*", "br, gzip;q=0.5", "GZIP"} {
		rec = quizRequest(h, http.MethodGet, "/v1/quiz/catalog", map[string]string{"Accept-Encoding": ae})
		if rec.Header().Get("Content-Encoding") != "gzip" {
			t.Fatalf("Accept-Encoding %q must select gzip, got %q", ae, rec.Header().Get("Content-Encoding"))
		}
	}
}

func TestQuizCatalogHeadSendsHeadersWithoutBody(t *testing.T) {
	dir, catalog, _ := writeQuizFixture(t)
	h := newQuizRouter(t, dir)

	rec := quizRequest(h, http.MethodHead, "/v1/quiz/catalog", nil)
	if rec.Code != http.StatusOK || rec.Body.Len() != 0 {
		t.Fatalf("HEAD = %d body=%q, want 200 empty", rec.Code, rec.Body.String())
	}
	if got := rec.Header().Get("Content-Length"); got != strconv.Itoa(len(catalog)) {
		t.Fatalf("HEAD Content-Length = %q, want %d", got, len(catalog))
	}
	if rec.Header().Get("ETag") == "" {
		t.Fatalf("HEAD must include ETag")
	}

	rec = quizRequest(h, http.MethodHead, "/v1/quiz/catalog", map[string]string{"Accept-Encoding": "gzip"})
	if rec.Code != http.StatusOK || rec.Body.Len() != 0 || rec.Header().Get("Content-Encoding") != "gzip" {
		t.Fatalf("compressed HEAD = %d body=%d encoding=%q", rec.Code, rec.Body.Len(), rec.Header().Get("Content-Encoding"))
	}
	length, err := strconv.Atoi(rec.Header().Get("Content-Length"))
	if err != nil || length <= 0 || length >= len(catalog) {
		t.Fatalf("compressed HEAD Content-Length = %q, want compressed size", rec.Header().Get("Content-Length"))
	}
}

func TestQuizBookServesPackAndSupportsConditionalGet(t *testing.T) {
	dir, _, book := writeQuizFixture(t)
	h := newQuizRouter(t, dir)
	sum := sha256.Sum256(book)
	etag := `"` + hex.EncodeToString(sum[:]) + `"`

	rec := quizRequest(h, http.MethodGet, "/v1/quiz/books/c1", nil)
	if rec.Code != http.StatusOK || rec.Body.String() != string(book) {
		t.Fatalf("book = %d %q", rec.Code, rec.Body.String())
	}
	if rec.Header().Get("ETag") != etag || rec.Header().Get("Cache-Control") != "no-cache" {
		t.Fatalf("book headers ETag=%q Cache-Control=%q", rec.Header().Get("ETag"), rec.Header().Get("Cache-Control"))
	}
	rec = quizRequest(h, http.MethodGet, "/v1/quiz/books/c1", map[string]string{"If-None-Match": etag})
	if rec.Code != http.StatusNotModified {
		t.Fatalf("conditional book = %d, want 304", rec.Code)
	}
	// Encoded dot segments and plain traversal attempts must not resolve.
	for _, id := range []string{"..%2Fmanifest", "c1.json", "C1", "unknown"} {
		rec = quizRequest(h, http.MethodGet, "/v1/quiz/books/"+id, nil)
		if rec.Code != http.StatusNotFound || quizErrorCode(t, rec) != "quiz_course_not_found" {
			t.Fatalf("book %q => %d %s, want 404 quiz_course_not_found", id, rec.Code, rec.Body.String())
		}
		if rec.Header().Get("Cache-Control") != "no-store" {
			t.Fatalf("404 must be no-store, got %q", rec.Header().Get("Cache-Control"))
		}
	}
}

func TestQuizBookListedButNotYetPublishedReturns503(t *testing.T) {
	dir, _, _ := writeQuizFixture(t)
	if err := os.Remove(filepath.Join(dir, "releases", "v1", "c1.json")); err != nil {
		t.Fatal(err)
	}
	rec := quizRequest(newQuizRouter(t, dir), http.MethodGet, "/v1/quiz/books/c1", nil)
	if rec.Code != http.StatusServiceUnavailable || quizErrorCode(t, rec) != "quiz_book_unavailable" {
		t.Fatalf("missing pack => %d %s", rec.Code, rec.Body.String())
	}
	if rec.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("503 must be no-store, got %q", rec.Header().Get("Cache-Control"))
	}
}

func TestQuizEndpointsReportUnavailableCatalog(t *testing.T) {
	for name, dir := range map[string]string{"missing dir": filepath.Join(t.TempDir(), "absent"), "empty dir": t.TempDir()} {
		t.Run(name, func(t *testing.T) {
			h := newQuizRouter(t, dir)
			for _, target := range []string{"/v1/quiz/catalog", "/v1/quiz/books/c1"} {
				rec := quizRequest(h, http.MethodGet, target, nil)
				if rec.Code != http.StatusServiceUnavailable || quizErrorCode(t, rec) != "quiz_catalog_unavailable" {
					t.Fatalf("%s => %d %s", target, rec.Code, rec.Body.String())
				}
			}
		})
	}
	s := &Server{logger: slog.New(slog.NewTextHandler(io.Discard, nil))}
	r := chi.NewRouter()
	s.registerQuizRoutes(r)
	rec := quizRequest(r, http.MethodGet, "/v1/quiz/catalog", nil)
	if rec.Code != http.StatusServiceUnavailable || quizErrorCode(t, rec) != "quiz_catalog_unavailable" {
		t.Fatalf("nil store => %d %s", rec.Code, rec.Body.String())
	}
}

func TestQuizBookSupportsPinnedReleaseVersion(t *testing.T) {
	dir, _, v1Book := writeQuizFixture(t)
	// Publish v2 next to v1 and switch current, like quizpublish does.
	v2Release := filepath.Join(dir, "releases", "v2")
	if err := os.MkdirAll(v2Release, 0o755); err != nil {
		t.Fatal(err)
	}
	v2Book := []byte(`{"schemaVersion":1,"courseId":"c1","course":"课程一","questions":[{"id":"C1-0001","type":"single","chapter":"第一章","no":1,"stem":"新版题干","explanation":"","note":"","options":[["A","甲"],["B","乙"]],"answer":"A","blanks":null}]}`)
	v2Sum := sha256.Sum256(v2Book)
	v2Catalog, _ := json.Marshal(map[string]any{
		"schemaVersion": 1, "version": "v2",
		"courses": []map[string]any{{
			"id": "c1", "title": "课程一", "shortName": "一", "order": 1,
			"counts": map[string]int{"single": 1}, "questions": 1,
			"file": "c1.json", "sha256": hex.EncodeToString(v2Sum[:]), "bytes": len(v2Book),
		}},
	})
	if err := os.WriteFile(filepath.Join(v2Release, "manifest.json"), v2Catalog, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(v2Release, "c1.json"), v2Book, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "current"), []byte("v2\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	h := newQuizRouter(t, dir)

	rec := quizRequest(h, http.MethodGet, "/v1/quiz/catalog", nil)
	if rec.Code != http.StatusOK || !bytes.Contains(rec.Body.Bytes(), []byte(`"version":"v2"`)) {
		t.Fatalf("current catalog => %d %q, want v2", rec.Code, rec.Body.String())
	}
	rec = quizRequest(h, http.MethodGet, "/v1/quiz/books/c1", nil)
	if rec.Code != http.StatusOK || !bytes.Equal(rec.Body.Bytes(), v2Book) {
		t.Fatalf("unpinned book must serve current release, got %d", rec.Code)
	}
	rec = quizRequest(h, http.MethodGet, "/v1/quiz/books/c1?version=v1", nil)
	if rec.Code != http.StatusOK || !bytes.Equal(rec.Body.Bytes(), v1Book) {
		t.Fatalf("pinned v1 book => %d %q, want v1 pack", rec.Code, rec.Body.String())
	}
	rec = quizRequest(h, http.MethodGet, "/v1/quiz/books/c1?version=v2", nil)
	if rec.Code != http.StatusOK || !bytes.Equal(rec.Body.Bytes(), v2Book) {
		t.Fatalf("pinned v2 book => %d, want v2 pack", rec.Code)
	}
	rec = quizRequest(h, http.MethodGet, "/v1/quiz/books/c1?version=v9", nil)
	if rec.Code != http.StatusNotFound || quizErrorCode(t, rec) != "quiz_release_not_found" {
		t.Fatalf("missing pinned release => %d %s", rec.Code, rec.Body.String())
	}
	rec = quizRequest(h, http.MethodGet, "/v1/quiz/books/c1?version=..%2Fv1", nil)
	if rec.Code != http.StatusNotFound || quizErrorCode(t, rec) != "quiz_release_not_found" {
		t.Fatalf("invalid pinned release => %d %s", rec.Code, rec.Body.String())
	}
	rec = quizRequest(h, http.MethodGet, "/v1/quiz/books/nope?version=v1", nil)
	if rec.Code != http.StatusNotFound || quizErrorCode(t, rec) != "quiz_course_not_found" {
		t.Fatalf("pinned unknown course => %d %s", rec.Code, rec.Body.String())
	}
}
