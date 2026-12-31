package tests_test

import (
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"nynu-campus/server-go/internal/campusmap"
	"nynu-campus/server-go/internal/cats"
	"nynu-campus/server-go/internal/config"
	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/feedback"
	"nynu-campus/server-go/internal/httpapi"
	"nynu-campus/server-go/internal/media"
	"nynu-campus/server-go/internal/update"
)

var noRedirectClient = &http.Client{CheckRedirect: func(req *http.Request, via []*http.Request) error {
	return http.ErrUseLastResponse
}}

const (
	adminToken = "test-admin-aaaaaaaa-0"
	userToken  = "test-user-bbbbbbbbb-0"
	otherToken = "test-user-ccccccccc-0"
	blockToken = "test-block-dddddddd-0"
	adminPass  = "test-admin-password-0123456789"
)

type testEnv struct {
	t       testing.TB
	dir     string
	cfg     *config.Config
	db      *database.DB
	store   *media.Store
	catSvc  *cats.Service
	httpSrv *httptest.Server
	image   string
	image2  string
	updateK string
	updateL string
}

func jpegDataURL(t testing.TB, w, h int, r, g, b uint8) string {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.Set(x, y, color.RGBA{r, g, b, 255})
		}
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: 85}); err != nil {
		t.Fatalf("encode jpeg: %v", err)
	}
	return "data:image/jpeg;base64," + base64.StdEncoding.EncodeToString(buf.Bytes())
}

type envOpts struct {
	rateLimitDisabled bool
	hdEnabled         bool
	hdProvider        string
	hdDir             string
	identity          campusmap.IdentityProvider
	hda               string
	baseEnabled       bool
	baseDir           string
	baseAccel         string
	existingDB        string
	existingCatDir    string
	monitorDisabled   bool
	quizWrite         bool
}

func newEnv(t testing.TB, opts ...func(*envOpts)) *testEnv {
	t.Helper()
	o := &envOpts{rateLimitDisabled: true}
	for _, f := range opts {
		f(o)
	}
	dir := t.TempDir()
	catDir := filepath.Join(dir, "cats")
	updateK := filepath.Join(dir, "update-kotlin.json")
	updateL := filepath.Join(dir, "update.json")
	writeManifest(t, updateK, map[string]any{
		"versionCode": 4, "minVersionCode": 1, "versionName": "0.2.0",
		"notes": "test notes", "apk": "/releases/nynu-campus-0.2.0-4.apk",
		"sha256": strings.Repeat("a", 64),
	})
	origin, _ := url.Parse("https://mimi.invalid/nynu")
	cfg := &config.Config{
		Env: "test", ListenAddr: "127.0.0.1:0", DBPath: filepath.Join(dir, "service.sqlite3"), CatDir: catDir,
		QuizDir: filepath.Join(dir, "quiz"), QuizWrite: o.quizWrite,
		PublicOrigin: origin, MediaPrefix: "/nynu/media", MediaBase: "https://mimi.invalid/nynu/media",
		AdminPassword: adminPass, UpdateManifest: updateL, KotlinUpdateManifest: updateK,
		RateLimitDisabled: o.rateLimitDisabled,
		HDEnabled:         o.hdEnabled, HDIdentityProvider: o.hdProvider,
		HDDir: o.hdDir, HDAccelPrefix: o.hda,
		MapBaseEnabled: o.baseEnabled, MapBaseDir: o.baseDir, MapBaseAccelPrefix: o.baseAccel,
		ReadHeaderTimeout: 10 * time.Second, ReadTimeout: 30 * time.Second, WriteTimeout: 60 * time.Second,
		IdleTimeout: 30 * time.Second, ShutdownTimeout: 5 * time.Second, RequestTimeout: 60 * time.Second,
		MediaWorkers: 1, MaxDecodePixels: 3_000_000, MonitoringEnabled: !o.monitorDisabled, LogLevel: "error",
	}
	dbPath := cfg.DBPath
	if o.existingDB != "" {
		dbPath = o.existingDB
		cfg.DBPath = dbPath
		cfg.CatDir = o.existingCatDir
	}
	db, err := database.Open(context.Background(), dbPath)
	if err != nil {
		t.Fatalf("open db: %v", err)
	}
	if o.existingDB == "" {
		if _, err := database.Migrate(context.Background(), db); err != nil {
			t.Fatalf("migrate: %v", err)
		}
	}
	var logOut io.Writer = io.Discard
	if os.Getenv("NYNU_TEST_LOG") != "" {
		logOut = os.Stderr
	}
	logger := slog.New(slog.NewTextHandler(logOut, nil))
	store := media.NewStore(cfg.CatDir, cfg.MediaBase, 2, 0)
	catSvc := cats.NewService(db, store)
	fbSvc := feedback.NewService(db)
	updSvc := update.NewService(updateL, updateK)
	ident := o.identity
	if ident == nil {
		ident = campusmap.DenyAllProvider{}
	}
	srv := httpapi.NewServer(cfg, db, store, catSvc, fbSvc, updSvc, ident, logger)
	hs := httptest.NewServer(srv.Router())
	t.Cleanup(func() {
		hs.Close()
		catSvc.StopCleanup()
		_ = db.Close()
	})
	env := &testEnv{t: t, dir: dir, cfg: cfg, db: db, store: store, catSvc: catSvc, httpSrv: hs,
		image: jpegDataURL(t, 144, 144, 35, 120, 160), image2: jpegDataURL(t, 200, 160, 160, 90, 40),
		updateK: updateK, updateL: updateL}
	if o.existingDB == "" {
		// Seed devices exactly like the Python contract tests do.
		for _, tok := range []string{adminToken, userToken, otherToken, blockToken} {
			env.v2("device", tok, 200)
		}
		env.exec("UPDATE devices SET role='admin' WHERE device_hash=?", hashToken(adminToken))
		env.exec("UPDATE devices SET status='blocked' WHERE device_hash=?", hashToken(blockToken))
	}
	return env
}

func hashToken(tok string) string {
	// local copy to avoid importing auth in tests' public API; same SHA-256 hex.
	return sha256Hex(tok)
}

func writeManifest(t testing.TB, path string, m map[string]any) {
	t.Helper()
	raw, _ := json.Marshal(m)
	if err := os.WriteFile(path, raw, 0o644); err != nil {
		t.Fatalf("write manifest: %v", err)
	}
}

func (e *testEnv) exec(query string, args ...any) {
	e.t.Helper()
	if err := e.db.Write(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, query, args...)
		return err
	}); err != nil {
		e.t.Fatalf("exec %q: %v", query, err)
	}
}

func (e *testEnv) queryInt(query string, args ...any) int64 {
	e.t.Helper()
	var n int64
	if err := e.db.Read(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, query, args...).Scan(&n)
	}); err != nil {
		e.t.Fatalf("query %q: %v", query, err)
	}
	return n
}

func (e *testEnv) queryString(query string, args ...any) string {
	e.t.Helper()
	var s sql.NullString
	if err := e.db.Read(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, query, args...).Scan(&s)
	}); err != nil {
		e.t.Fatalf("query %q: %v", query, err)
	}
	return s.String
}

type response struct {
	status int
	header http.Header
	body   []byte
}

func (r response) json(t testing.TB) map[string]any {
	t.Helper()
	dec := json.NewDecoder(bytes.NewReader(r.body))
	dec.UseNumber()
	var v map[string]any
	if err := dec.Decode(&v); err != nil {
		t.Fatalf("decode json (%d): %v body=%s", r.status, err, r.body)
	}
	return v
}

func (e *testEnv) do(method, path string, body []byte, headers map[string]string) response {
	e.t.Helper()
	req, err := http.NewRequest(method, e.httpSrv.URL+path, bytes.NewReader(body))
	if err != nil {
		e.t.Fatalf("new request: %v", err)
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	resp, err := noRedirectClient.Do(req)
	if err != nil {
		e.t.Fatalf("do %s %s: %v", method, path, err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(resp.Body)
	return response{status: resp.StatusCode, header: resp.Header, body: raw}
}

// v1Post sends a JSON POST to a legacy route (no X-NYNU-Version by default).
func (e *testEnv) v1Post(path string, payload any, headers ...map[string]string) response {
	e.t.Helper()
	raw, _ := json.Marshal(payload)
	h := map[string]string{"Content-Type": "application/json"}
	for _, extra := range headers {
		for k, v := range extra {
			h[k] = v
		}
	}
	return e.do("POST", path, raw, h)
}

// v2 sends a native request and asserts status/decodes envelope.
func (e *testEnv) v2Raw(op, token string, fields map[string]any, headers ...map[string]string) response {
	e.t.Helper()
	payload := map[string]any{}
	for k, v := range fields {
		payload[k] = v
	}
	if token != "" {
		payload["token"] = token
	}
	raw, _ := json.Marshal(payload)
	h := map[string]string{"Content-Type": "application/json"}
	for _, extra := range headers {
		for k, v := range extra {
			h[k] = v
		}
	}
	return e.do("POST", "/v2/mimi/"+op, raw, h)
}

func (e *testEnv) v2(op, token string, expected int, fields ...map[string]any) map[string]any {
	e.t.Helper()
	merged := map[string]any{}
	for _, f := range fields {
		for k, v := range f {
			merged[k] = v
		}
	}
	resp := e.v2Raw(op, token, merged)
	if resp.status != expected {
		e.t.Fatalf("v2 %s: expected %d got %d body=%s", op, expected, resp.status, resp.body)
	}
	decoded := resp.json(e.t)
	if expected < 400 {
		if ok, _ := decoded["ok"].(bool); !ok {
			e.t.Fatalf("v2 %s: ok != true: %s", op, resp.body)
		}
		data, _ := decoded["data"].(map[string]any)
		return data
	}
	if ok, _ := decoded["ok"].(bool); ok {
		e.t.Fatalf("v2 %s: expected error envelope: %s", op, resp.body)
	}
	errObj, _ := decoded["error"].(map[string]any)
	return errObj
}

func (e *testEnv) cat(name string) string {
	e.t.Helper()
	data := e.v2("admin/cat", adminToken, 200, map[string]any{"action": "create", "name": name})
	return data["cat_id"].(string)
}

func (e *testEnv) photo(catID string, direct bool, token string, extra ...map[string]any) map[string]any {
	e.t.Helper()
	f := map[string]any{"cat_id": catID, "image": e.image, "direct": direct}
	for _, x := range extra {
		for k, v := range x {
			f[k] = v
		}
	}
	return e.v2("photos", token, 202, f)
}

func (e *testEnv) basicAuthHeader() map[string]string {
	return map[string]string{"Authorization": "Basic " + base64.StdEncoding.EncodeToString([]byte("admin:"+adminPass))}
}

func (e *testEnv) adminGet(path string) response {
	e.t.Helper()
	return e.do("GET", path, nil, e.basicAuthHeader())
}

func num(v any) int64 {
	switch t := v.(type) {
	case json.Number:
		n, _ := t.Int64()
		return n
	case float64:
		return int64(t)
	case int64:
		return t
	case int:
		return int64(t)
	}
	return 0
}

func str(v any) string { s, _ := v.(string); return s }

type sqlTx = sql.Tx

func sha256Hex(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}

// readFileUnder reads a path relative to base (or absolute inside base) safely.
func readFileUnder(base, rel string) ([]byte, error) {
	if rel == "" {
		return nil, os.ErrNotExist
	}
	p := rel
	if !filepath.IsAbs(p) {
		p = filepath.Join(base, filepath.FromSlash(rel))
	}
	return os.ReadFile(p)
}
