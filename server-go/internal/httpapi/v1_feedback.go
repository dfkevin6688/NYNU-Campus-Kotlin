package httpapi

import (
	"context"
	"database/sql"
	"net/http"

	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/statistics"
)

func (s *Server) v1Stats(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	client := ""
	if auth.ClientIsKotlin(r.Header.Get("X-NYNU-Package")) {
		client = "kotlin"
	}
	var out map[string]any
	err := s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		out, err = statistics.Ingest(ctx, tx, data, client)
		return err
	})
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, out)
}

func (s *Server) v1CourseFeedback(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	if err := s.fb.SaveCourseFeedback(ctx, data); err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 202, map[string]any{"accepted": true})
}

func (s *Server) v1Suggestion(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	if err := s.fb.SaveSuggestion(ctx, data); err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 202, map[string]any{"accepted": true})
}

func (s *Server) v1CancelSuggestion(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	res, err := s.fb.CancelSuggestion(ctx, data)
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, res)
}

func (s *Server) v1MySuggestions(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	res, err := s.fb.ListSuggestions(ctx, data)
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, res)
}

func (s *Server) v1ErrorReport(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	res, err := s.fb.SaveErrorReport(ctx, data)
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, res)
}
