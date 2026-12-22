package httpapi

import (
	"net/http"
	"strings"
)

func (s *Server) adminAPIDispatch(w http.ResponseWriter, r *http.Request, path string) {
	parts := strings.Split(path, "/")
	if len(parts) > 0 && parts[len(parts)-1] == "" {
		parts = parts[:len(parts)-1]
	}
	switch r.Method {
	case http.MethodGet, http.MethodHead:
		s.adminAPIGet(w, r, parts)
	case http.MethodPost, http.MethodPatch:
		s.adminAPIWrite(w, r, parts)
	default:
		adminAPIErr(w, http.StatusMethodNotAllowed, "method_not_allowed", "method not allowed")
	}
}
