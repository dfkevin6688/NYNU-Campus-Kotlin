package httpapi

import (
	"encoding/json"
	"net/http"
	"strconv"
)

// adminMonitorData serves the authenticated monitoring snapshot consumed by
// the admin dashboard/health page. It is admin-only, no-store and never
// exposes tokens, credentials, request bodies or raw request records.
func (s *Server) adminMonitorData(w http.ResponseWriter, r *http.Request) {
	if !s.cfg.RateLimitDisabled && s.limited(r, 240, "admin_monitor") {
		v1Error(w, 429)
		return
	}
	if !s.requireAdmin(w, r) {
		return
	}
	data := s.admin.MonitorData(r.Context())
	raw, err := json.Marshal(data)
	if err != nil {
		replyJSON(w, 500, map[string]any{"error": "monitor unavailable"})
		return
	}
	h := w.Header()
	h.Set("Content-Type", "application/json; charset=utf-8")
	h.Set("Cache-Control", "no-store")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Content-Security-Policy", "default-src 'none'")
	h.Set("Content-Length", strconv.Itoa(len(raw)))
	w.WriteHeader(200)
	_, _ = w.Write(raw)
}
