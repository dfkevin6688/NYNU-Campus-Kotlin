package httpapi

import (
	"context"
	"database/sql"
	"log/slog"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/go-chi/chi/v5"

	"nynu-campus/server-go/internal/admin"
	"nynu-campus/server-go/internal/campusmap"
	"nynu-campus/server-go/internal/cats"
	"nynu-campus/server-go/internal/config"
	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/feedback"
	"nynu-campus/server-go/internal/hot"
	"nynu-campus/server-go/internal/media"
	"nynu-campus/server-go/internal/monitor"
	"nynu-campus/server-go/internal/quiz"
	"nynu-campus/server-go/internal/update"
)

// Server holds every dependency of the HTTP layer.
type Server struct {
	cfg           *config.Config
	db            *database.DB
	media         *media.Store
	cats          *cats.Service
	fb            *feedback.Service
	upd           *update.Service
	hot           *hot.Service
	quiz          *quiz.Store
	quizAdminMu   sync.Mutex
	admin         *admin.Handler
	adminSessions *adminSessions
	hdRoot        string
	baseRoot      string
	ident         campusmap.IdentityProvider
	limiter       *rateLimiter
	monitor       *monitor.Metrics
	uploadSem     chan struct{}
	logger        *slog.Logger
	startedAt     time.Time
	idemMu        sync.Mutex
	idemLocks     map[string]*idempotencyLock
}

// acquireUpload reserves one of the bounded in-flight upload slots. It rejects
// immediately (with 503) when the single media worker plus its configured wait
// queue are full, so concurrent requests never accumulate large JSON bodies.
func (s *Server) acquireUpload() (func(), bool) {
	if s.uploadSem == nil {
		return func() {}, true
	}
	select {
	case s.uploadSem <- struct{}{}:
		return func() { <-s.uploadSem }, true
	default:
		return nil, false
	}
}

// NewServer wires the HTTP server. identity nil means DenyAllProvider.
func NewServer(cfg *config.Config, db *database.DB, store *media.Store, catSvc *cats.Service,
	fbSvc *feedback.Service, updSvc *update.Service, ident campusmap.IdentityProvider, logger *slog.Logger) *Server {
	if ident == nil {
		ident = campusmap.DenyAllProvider{}
	}
	mon := monitor.New(cfg.MonitoringEnabled)
	if store != nil {
		store.SetMetrics(mon)
	}
	workers := cfg.MediaWorkers
	if workers < 1 {
		workers = 1
	}
	queue := cfg.MediaQueueLimit
	if queue <= 0 {
		queue = 4 // zero-value config in tests/embedding keeps historical concurrency
	}
	s := &Server{
		cfg: cfg, db: db, media: store, cats: catSvc, fb: fbSvc, upd: updSvc,
		hdRoot: cfg.HDDir, baseRoot: cfg.MapBaseDir, ident: ident, limiter: newRateLimiter(), monitor: mon,
		uploadSem: make(chan struct{}, workers+queue), logger: logger, startedAt: time.Now(),
		idemLocks: map[string]*idempotencyLock{},
	}
	s.hot = hot.NewService(db, cfg.HotConfigPath, logger)
	s.quiz = quiz.NewStore(cfg.QuizDir)
	s.admin = admin.NewHandler(cfg, db, catSvc, updSvc, store, logger)
	s.admin.SetMonitor(mon)
	s.adminSessions = newAdminSessions()
	return s
}

// StartHot launches the hot-list scheduler goroutine.
func (s *Server) StartHot(ctx context.Context) {
	if s.hot != nil {
		s.hot.Start(ctx)
	}
}

// Router builds the chi router with the middleware chain.
func (s *Server) Router() http.Handler {
	r := chi.NewRouter()
	r.Use(s.middleware)
	r.Get("/healthz", func(w http.ResponseWriter, r *http.Request) {
		replyJSON(w, 200, map[string]any{"status": "ok", "service": "nynu-campus-go"})
	})
	r.Get("/readyz", func(w http.ResponseWriter, r *http.Request) {
		var one int
		err := s.db.Read(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
			return tx.QueryRowContext(ctx, "SELECT 1").Scan(&one)
		})
		if err != nil {
			replyJSON(w, 503, map[string]any{"status": "unavailable", "error": "database"})
			return
		}
		replyJSON(w, 200, map[string]any{"status": "ready"})
	})
	r.Get("/v1/update", func(w http.ResponseWriter, r *http.Request) { s.v1Update(w, r, false) })
	r.Get("/v1/kotlin/update", func(w http.ResponseWriter, r *http.Request) { s.v1Update(w, r, true) })
	r.Get("/v1/hot/topics", s.v1HotTopics)
	r.Get("/v1/hot/history", s.v1HotHistory)
	r.Get("/v1/hot/hidden", s.v1HotHidden)
	s.registerQuizRoutes(r)
	r.Get("/v1/rules", s.v1Rules)
	r.HandleFunc("/v1/campus-map/oblique-hd/*", s.mapPackAny)
	r.HandleFunc("/v1/campus-map/oblique-hd", s.mapPackAny)
	r.HandleFunc("/v1/campus-map/base/*", s.mapPackAny)
	r.HandleFunc("/v1/campus-map/base", s.mapPackAny)
	r.HandleFunc("/v2/mimi/*", s.v2Any)
	// Native admin JSON API must be registered before the legacy /admin HTML
	// wildcard routes so chi prefers the more specific static prefix.
	r.HandleFunc("/admin/api", s.adminAPI)
	r.HandleFunc("/admin/api/*", s.adminAPI)
	r.Get("/admin/static/*", s.adminStatic)
	r.Get("/admin/media/thumb/*", s.adminThumb)
	r.Get("/admin/monitor.json", s.adminMonitorData)
	for _, page := range admin.Pages {
		p := page
		r.Get("/admin"+p.Path, func(w http.ResponseWriter, r *http.Request) { s.adminGet(w, r, p.Path) })
	}
	r.Post("/admin", s.v1Post)
	r.Post("/admin/*", s.v1Post)
	r.Get("/admin/*", func(w http.ResponseWriter, r *http.Request) {
		s.adminGet(w, r, strings.TrimPrefix(r.URL.Path, "/admin"))
	})
	r.Post("/v1/*", s.v1Post)
	r.NotFound(s.notFound)
	r.MethodNotAllowed(s.methodNotAllowed)
	return r
}

func (s *Server) v2Any(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodPost {
		if isDesktopAdminToken(r) {
			adminAPIErr(w, 403, "permission_denied", "Use the desktop admin API")
			return
		}
		s.handleMimi(w, r)
		return
	}
	mimiMethodError(w, r.URL.Path)
}

func (s *Server) notFound(w http.ResponseWriter, r *http.Request) {
	if (strings.HasPrefix(r.URL.Path, campusmap.Prefix) || strings.HasPrefix(r.URL.Path, campusmap.BasePrefix)) &&
		(r.Method == http.MethodGet || r.Method == http.MethodHead) {
		s.mapPackAny(w, r)
		return
	}
	v1Error(w, 404)
}

func (s *Server) methodNotAllowed(w http.ResponseWriter, r *http.Request) {
	if strings.HasPrefix(r.URL.Path, mimiPrefix) {
		mimiMethodError(w, r.URL.Path)
		return
	}
	// The legacy Python handler only implements GET on a handful of paths and
	// answers everything else with 404; keep that for /v1/* (e.g. GET on a
	// POST-only API route is 404, not 405).
	if strings.HasPrefix(r.URL.Path, "/v1/") {
		v1Error(w, 404)
		return
	}
	replyJSON(w, 405, map[string]any{"error": "method not allowed"})
}

func (s *Server) adminGet(w http.ResponseWriter, r *http.Request, page string) {
	if s.limited(r, 80, r.URL.Path) {
		v1Error(w, 429)
		return
	}
	if !s.requireAdmin(w, r) {
		return
	}
	if !admin.IsPage(page) {
		v1Error(w, 404)
		return
	}
	if err := s.admin.RenderPage(r.Context(), w, r, page); err != nil {
		s.logger.Error("admin page error", "request_id", RequestIDFrom(r.Context()), "page", page, "error", err)
		if !headerWritten(w) {
			v1Error(w, 400)
		}
	}
}

func (s *Server) adminStatic(w http.ResponseWriter, r *http.Request) {
	if s.cfg.RateLimitDisabled == false && s.limited(r, 240, "admin_static") {
		v1Error(w, 429)
		return
	}
	if !s.requireAdmin(w, r) {
		return
	}
	s.admin.ServeStatic(w, r, strings.TrimPrefix(r.URL.Path, "/admin/static/"))
}

func (s *Server) adminThumb(w http.ResponseWriter, r *http.Request) {
	if s.cfg.RateLimitDisabled == false && s.limited(r, 600, "admin_thumb") {
		v1Error(w, 429)
		return
	}
	if !s.requireAdmin(w, r) {
		return
	}
	id := strings.TrimPrefix(r.URL.Path, "/admin/media/thumb/")
	if i := strings.IndexAny(id, "/?"); i >= 0 {
		id = id[:i]
	}
	s.admin.ServeThumb(w, r, id)
}

// requireAdmin protects every legacy administrative surface.
func (s *Server) requireAdmin(w http.ResponseWriter, r *http.Request) bool {
	w.Header().Set("Cache-Control", "no-store")
	if p, ok := s.adminIdentity(r); ok {
		if p.Role == roleSuper {
			return true
		}
		adminAPIErr(w, 403, "permission_denied", "需要超级管理员权限")
		return false
	}
	replyJSON(w, 401, map[string]any{"error": "请登录管理后台"},
		[2]string{"WWW-Authenticate", `Basic realm="` + config.AdminBasicRealm + `"`})
	return false
}
