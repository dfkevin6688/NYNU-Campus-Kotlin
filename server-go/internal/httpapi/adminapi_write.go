package httpapi

import (
	"net/http"
)

func (s *Server) adminAPIWrite(w http.ResponseWriter, r *http.Request, parts []string) {
	s.dispatchAdminRoute(w, r)
}
