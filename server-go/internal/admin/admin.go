// Package admin renders the server-side web admin console and handles its
// form actions. HTML is built with strict escaping (html.EscapeString) and
// composed into an embedded html/template layout; CSS lives in web/static.
package admin

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"fmt"
	"html"
	"html/template"
	"log/slog"
	"net/http"
	"path"
	"strings"
	"time"

	"nynu-campus/server-go/internal/cats"
	"nynu-campus/server-go/internal/config"
	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/media"
	"nynu-campus/server-go/internal/monitor"
	"nynu-campus/server-go/internal/update"
	"nynu-campus/server-go/web"
)

// ErrUnknownPage is returned for an unknown admin page path.
var ErrUnknownPage = fmt.Errorf("unknown admin page")

// PageDef describes one admin page mounted under /admin.
type PageDef struct {
	Path  string // "" for the dashboard, otherwise "/feedback" etc.
	Title string
}

// Pages lists every admin page in navigation order (also used for routing).
var Pages = []PageDef{
	{"", "使用概览"},
	{"/feedback", "进度反馈"},
	{"/courses", "课程反馈与规则"},
	{"/devices", "设备与权限"},
	{"/errors", "错误报告"},
	{"/photos", "投稿与相册"},
	{"/cats", "猫咪档案"},
	{"/reviews", "公审历史"},
	{"/appeals", "纠错记录"},
	{"/changes", "变更记录"},
	{"/update", "版本更新"},
	{"/map", "地图资源"},
	{"/health", "服务健康"},
}

var navGroups = []struct {
	Name    string
	Entries [][2]string
}{
	{"数据", [][2]string{{"", "使用概览"}}},
	{"运营", [][2]string{{"/feedback", "进度反馈"}, {"/courses", "课程反馈与规则"}, {"/devices", "设备与权限"}, {"/errors", "错误报告"}, {"/photos", "投稿与相册"}}},
	{"咪咪档案", [][2]string{{"/cats", "猫咪档案"}, {"/reviews", "公审历史"}, {"/appeals", "纠错记录"}, {"/changes", "变更记录"}}},
	{"系统", [][2]string{{"/update", "版本更新"}, {"/map", "地图资源"}, {"/health", "服务健康"}}},
}

// IsPage reports whether p is a known admin page path.
func IsPage(p string) bool {
	for _, def := range Pages {
		if def.Path == p {
			return true
		}
	}
	return false
}

// Handler owns the admin pages and form actions.
type Handler struct {
	cfg     *config.Config
	db      *database.DB
	cats    *cats.Service
	upd     *update.Service
	media   *media.Store
	logger  *slog.Logger
	layout  *template.Template
	csrf    string
	started time.Time
	mon     *monitor.Metrics
}

// NewHandler builds the admin handler and parses the embedded layout template.
func NewHandler(cfg *config.Config, db *database.DB, catSvc *cats.Service, upd *update.Service,
	store *media.Store, logger *slog.Logger) *Handler {
	tmpl := template.Must(template.ParseFS(web.FS, "templates/admin/layout.html"))
	mac := hmac.New(sha256.New, []byte(cfg.AdminPassword))
	mac.Write([]byte("nynu-admin-csrf-v1"))
	return &Handler{
		cfg: cfg, db: db, cats: catSvc, upd: upd, media: store, logger: logger,
		layout: tmpl, csrf: hex.EncodeToString(mac.Sum(nil))[:32], started: time.Now(),
	}
}

// SetMonitor attaches the shared business monitor used by the admin data
// endpoint and the dashboard/health monitoring panels.
func (h *Handler) SetMonitor(m *monitor.Metrics) { h.mon = m }

// CSRF returns the hidden-field token that admin POST forms must carry.
func (h *Handler) CSRF() string { return h.csrf }

func (h *Handler) csrfOK(form map[string][]string) bool {
	got := first(form, "csrf")
	return got != "" && hmac.Equal([]byte(got), []byte(h.csrf))
}

// AdminCSP is the Content-Security-Policy for admin pages.
const AdminCSP = "default-src 'none'; style-src 'self' 'unsafe-inline'; script-src 'self'; connect-src 'self'; img-src 'self' data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"

type layoutData struct {
	Title, Subtitle, Root, CSSHref, ScriptHref string
	Nav                                        template.HTML
	Content                                    template.HTML
}

func (h *Handler) render(w http.ResponseWriter, p, subtitle string, content string) {
	root := "admin"
	if p != "" {
		root = "../admin"
	}
	var nav strings.Builder
	for _, g := range navGroups {
		nav.WriteString(`<div class="nav-group"><h2>` + esc(g.Name) + `</h2>`)
		for _, e := range g.Entries {
			href := root
			if e[0] != "" {
				href = root + e[0]
			}
			cur := ""
			if e[0] == p {
				cur = ` aria-current="page"`
			}
			nav.WriteString(`<a class="nav-link" href="` + esc(href) + `"` + cur + `>` + esc(e[1]) + `</a>`)
		}
		nav.WriteString(`</div>`)
	}
	title := "使用概览"
	for _, def := range Pages {
		if def.Path == p {
			title = def.Title
		}
	}
	data := layoutData{
		Title: title, Subtitle: subtitle, Root: root, CSSHref: root + "/static/admin.css",
		ScriptHref: root + "/static/admin.js",
		Nav:        template.HTML(nav.String()), Content: template.HTML(content),
	}
	var buf bytes.Buffer
	if err := h.layout.ExecuteTemplate(&buf, "layout", data); err != nil {
		h.logger.Error("admin template error", "page", p, "error", err)
		http.Error(w, "template error", http.StatusInternalServerError)
		return
	}
	wd := w.Header()
	wd.Set("Content-Type", "text/html; charset=utf-8")
	wd.Set("Cache-Control", "no-store")
	wd.Set("X-Content-Type-Options", "nosniff")
	wd.Set("Content-Security-Policy", AdminCSP)
	wd.Set("Content-Length", fmt.Sprint(buf.Len()))
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(buf.Bytes())
}

// RenderPage renders the requested admin page.
func (h *Handler) RenderPage(ctx context.Context, w http.ResponseWriter, r *http.Request, page string) error {
	switch page {
	case "":
		return h.renderDashboard(ctx, w, r)
	case "/feedback":
		return h.renderFeedback(ctx, w, r)
	case "/courses":
		return h.renderCourses(ctx, w, r)
	case "/devices":
		return h.renderDevices(ctx, w, r)
	case "/errors":
		return h.renderErrors(ctx, w, r)
	case "/reviews":
		return h.renderReviews(ctx, w, r)
	case "/appeals":
		return h.renderAppeals(ctx, w, r)
	case "/changes":
		return h.renderChanges(ctx, w, r)
	case "/cats":
		return h.renderCats(ctx, w, r)
	case "/photos":
		return h.renderPhotos(ctx, w, r)
	case "/update":
		return h.renderUpdate(ctx, w, r)
	case "/map":
		return h.renderMap(ctx, w, r)
	case "/health":
		return h.renderHealth(ctx, w, r)
	}
	return ErrUnknownPage
}

// ServeStatic serves embedded admin CSS/JS with Basic auth already enforced by caller.
func (h *Handler) ServeStatic(w http.ResponseWriter, r *http.Request, name string) {
	clean := path.Base(name)
	if clean == "." || clean == "/" || strings.Contains(clean, "..") {
		http.NotFound(w, r)
		return
	}
	raw, err := web.FS.ReadFile("static/admin/" + clean)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	ct := "text/css; charset=utf-8"
	if strings.HasSuffix(clean, ".js") {
		ct = "application/javascript; charset=utf-8"
	}
	w.Header().Set("Content-Type", ct)
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.WriteHeader(200)
	_, _ = w.Write(raw)
}

// ServeThumb streams an approved or pending photo's 300px JPEG thumbnail.
func (h *Handler) ServeThumb(w http.ResponseWriter, r *http.Request, photoID string) {
	if !photoIDRe.MatchString(photoID) {
		http.NotFound(w, r)
		return
	}
	var rel string
	err := h.db.Read(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, "SELECT thumb_path FROM cat_photos WHERE photo_id=?", photoID).Scan(&rel)
	})
	if err != nil || rel == "" {
		http.NotFound(w, r)
		return
	}
	abs, ok := h.media.AbsUnder(rel)
	if !ok {
		http.NotFound(w, r)
		return
	}
	raw, err := readFileLimited(abs, 2*1024*1024)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "private, no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.WriteHeader(200)
	_, _ = w.Write(raw)
}

// ---------------------------------------------------------------------------
// Small HTML helpers
// ---------------------------------------------------------------------------

func esc(s string) string { return html.EscapeString(s) }

func shortTime(s string) string {
	if s == "" {
		return "—"
	}
	if len(s) > 19 {
		s = s[:19]
	}
	return strings.Replace(s, "T", " ", 1)
}

func first(form map[string][]string, key string) string {
	if v, ok := form[key]; ok && len(v) > 0 {
		return v[0]
	}
	return ""
}

// tableEsc renders a table with every cell escaped.
func tableEsc(headers []string, rows [][]string, label string, empty string) string {
	rawRows := make([][]string, len(rows))
	for i, row := range rows {
		cells := make([]string, len(row))
		for j, c := range row {
			cells[j] = esc(c)
		}
		rawRows[i] = cells
	}
	return tableRaw(headers, rawRows, label, empty)
}

// tableRaw renders a table whose cells are already-safe HTML fragments.
func tableRaw(headers []string, rows [][]string, label string, empty string) string {
	if len(rows) == 0 {
		return `<p class="empty">` + esc(empty) + `</p>`
	}
	var b strings.Builder
	b.WriteString(`<div class="table-scroll" tabindex="0" role="region" aria-label="` + esc(label) + `"><table><thead><tr>`)
	for _, hd := range headers {
		b.WriteString(`<th scope="col">` + esc(hd) + `</th>`)
	}
	b.WriteString(`</tr></thead><tbody>`)
	for _, row := range rows {
		b.WriteString(`<tr>`)
		for _, c := range row {
			b.WriteString(`<td>` + c + `</td>`)
		}
		b.WriteString(`</tr>`)
	}
	b.WriteString(`</tbody></table></div>`)
	return b.String()
}

type chip struct {
	Label  string
	Href   string
	Active bool
}

func renderChips(chips []chip) string {
	var b strings.Builder
	b.WriteString(`<div class="chips">`)
	for _, c := range chips {
		cls := "chip"
		if c.Active {
			cls += " active"
		}
		b.WriteString(`<a class="` + cls + `" href="` + esc(c.Href) + `">` + esc(c.Label) + `</a>`)
	}
	b.WriteString(`</div>`)
	return b.String()
}

func card(inner string, wide bool) string {
	cls := "card"
	if wide {
		cls += " wide"
	}
	return `<section class="` + cls + `">` + inner + `</section>`
}
