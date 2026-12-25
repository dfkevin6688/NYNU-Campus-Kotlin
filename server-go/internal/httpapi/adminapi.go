package httpapi

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"io"
	"net/http"
	"path/filepath"
	"strconv"
	"strings"

	"nynu-campus/server-go/internal/config"
)

const adminAPIVersion = "1.0"
const adminAPIServiceVersion = "0.1.0-go.20261223a"

func (s *Server) adminStagingDir() string {
	if s.cfg.AdminStagingDir != "" {
		return s.cfg.AdminStagingDir
	}
	return filepath.Join(filepath.Dir(s.cfg.DBPath), "admin-staging")
}

func (s *Server) adminReleaseWriteEnabled() bool {
	return s.cfg.ReleaseWrite && s.cfg.AdminPassword != ""
}

type adminAPIError struct {
	Error string `json:"error"`
	Code  string `json:"code"`
}

func adminAPIJSON(w http.ResponseWriter, status int, payload any) {
	raw, err := json.Marshal(payload)
	if err != nil {
		status = 500
		raw = []byte(`{"error":"encode failed","code":"encode_error"}`)
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.WriteHeader(status)
	_, _ = w.Write(raw)
}

func adminAPIErr(w http.ResponseWriter, status int, code, message string) {
	adminAPIJSON(w, status, adminAPIError{Error: message, Code: code})
}

func adminAPIBody(r *http.Request, w http.ResponseWriter) (map[string]any, bool) {
	r.Body = http.MaxBytesReader(w, r.Body, 2<<20)
	dec := json.NewDecoder(r.Body)
	dec.UseNumber()
	var value any
	if err := dec.Decode(&value); err != nil {
		return nil, false
	}
	var extra any
	if err := dec.Decode(&extra); err != io.EOF {
		return nil, false
	}
	obj, ok := value.(map[string]any)
	return obj, ok
}

func adminPage(r *http.Request) (int, int) {
	page, size := 1, 20
	if n, err := strconv.Atoi(r.URL.Query().Get("page")); err == nil && n > 0 {
		page = n
	}
	if n, err := strconv.Atoi(r.URL.Query().Get("page_size")); err == nil && n > 0 {
		size = n
	}
	if size > 100 {
		size = 100
	}
	return page, size
}

func adminStr(args map[string]any, key string) string {
	s, _ := args[key].(string)
	return strings.TrimSpace(s)
}

func adminInt(args map[string]any, key string, def int) int {
	if n, ok := strictInt(args[key]); ok {
		return int(n)
	}
	return def
}

func (s *Server) adminAudit(r *http.Request, action string, detail map[string]any) {
	fields := []any{"action", action, "method", r.Method, "path", r.URL.Path, "actor", adminActor(r)}
	for k, v := range detail {
		fields = append(fields, k, v)
	}
	s.logger.Info("admin_api_audit", fields...)
}

func (s *Server) adminAPI(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path == "/admin/api/session/login" && r.Method == http.MethodPost {
		s.adminLogin(w, r)
		return
	}
	p, ok := s.adminIdentity(r)
	if !ok {
		w.Header().Set("WWW-Authenticate", `Basic realm="`+config.AdminBasicRealm+`"`)
		adminAPIErr(w, 401, "authentication_required", "请登录管理后台")
		return
	}
	if r.URL.Path == "/admin/api/session/logout" && r.Method == http.MethodPost {
		s.adminSessions.Lock()
		defer s.adminSessions.Unlock()
	} else if p.Role == roleCat {
		s.adminSessions.RLock()
		defer s.adminSessions.RUnlock()
		if _, valid := s.adminIdentity(r); !valid {
			adminAPIErr(w, 401, "authentication_required", "会话已失效")
			return
		}
	}
	r = r.WithContext(context.WithValue(r.Context(), adminIdentityKey{}, p))
	if !strings.HasPrefix(r.URL.Path, "/admin/api/") {
		adminAPIErr(w, 404, "not_found", "route not found")
		return
	}
	rest := strings.TrimPrefix(r.URL.Path, "/admin/api/")
	if rest == "" {
		adminAPIErr(w, 404, "not_found", "route not found")
		return
	}
	if s.limited(r, 600, "admin_api_"+strings.Split(rest, "/")[0]) {
		adminAPIErr(w, 429, "rate_limited", "too many requests")
		return
	}
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		if !s.cfg.OriginAllowed(r.Header.Get("Origin")) {
			adminAPIErr(w, 403, "origin_not_allowed", "Origin rejected")
			return
		}
		got := r.Header.Get("X-NYNU-CSRF")
		want := p.CSRF
		if got == "" || subtle.ConstantTimeCompare([]byte(got), []byte(want)) != 1 {
			adminAPIErr(w, 403, "csrf_invalid", "CSRF token invalid")
			return
		}
	}
	switch {
	case (rest == "session" || rest == "session/") && (r.Method == http.MethodGet || r.Method == http.MethodHead):
		s.adminSessionInfo(w, r)
	case rest == "session/logout" && r.Method == http.MethodPost:
		s.adminLogout(w, r)
	case p.Role == roleCat:
		s.adminCatProfiles(w, r, rest)
	case rest == "accounts" || strings.HasPrefix(rest, "accounts/"):
		s.adminAccounts(w, r, rest)
	default:
		s.adminAPIDispatch(w, r, rest)
	}
}
