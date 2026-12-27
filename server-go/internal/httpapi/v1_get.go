package httpapi

import (
	"context"
	"database/sql"
	"errors"
	"net/http"

	"nynu-campus/server-go/internal/update"
)

func (s *Server) v1Update(w http.ResponseWriter, r *http.Request, kotlin bool) {
	if s.limited(r, 60, r.URL.Path) {
		v1Error(w, 429)
		return
	}
	m, err := s.upd.Manifest(kotlin)
	if errors.Is(err, update.ErrNotPublished) {
		v1Error(w, 404)
		return
	}
	if err != nil {
		v1Error(w, 400)
		return
	}
	replyJSON(w, 200, m)
}

func (s *Server) v1Rules(w http.ResponseWriter, r *http.Request) {
	if !s.v1VersionAllowed(w, r, "/v1/rules") {
		return
	}
	if s.limited(r, 60, r.URL.Path) {
		v1Error(w, 429)
		return
	}
	term := r.URL.Query().Get("term")
	if !reTerm.MatchString(term) {
		v1Error(w, 400)
		return
	}
	rules := make([]any, 0)
	err := s.db.Read(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, "SELECT course, method FROM rules WHERE term = ? ORDER BY course", term)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var course, method string
			if err := rows.Scan(&course, &method); err != nil {
				return err
			}
			rules = append(rules, map[string]any{"course": course, "method": method})
		}
		return rows.Err()
	})
	if err != nil {
		s.v1Failure(w, r, "/v1/rules", err)
		return
	}
	replyJSON(w, 200, map[string]any{"term": term, "rules": rules})
}
