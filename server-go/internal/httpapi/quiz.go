package httpapi

import (
	"errors"
	"net/http"
	"strconv"
	"strings"

	"github.com/go-chi/chi/v5"

	"nynu-campus/server-go/internal/quiz"
)

// Quiz packs are read-only public JSON. Clients revalidate with ETag; current
// and book URLs share Cache-Control: no-cache so a newly published or rolled
// back release is picked up on the next request (304 while unchanged). Both
// identity and gzip representations are offered with distinct strong ETags.
const quizCacheControl = "no-cache"

func (s *Server) registerQuizRoutes(r chi.Router) {
	r.Get("/v1/quiz/catalog", s.v1QuizCatalog)
	r.Head("/v1/quiz/catalog", s.v1QuizCatalog)
	r.Get("/v1/quiz/books/{courseId}", s.v1QuizBook)
	r.Head("/v1/quiz/books/{courseId}", s.v1QuizBook)
}

func (s *Server) v1QuizCatalog(w http.ResponseWriter, r *http.Request) {
	if s.quiz == nil {
		writeQuizError(w, http.StatusServiceUnavailable, "quiz_catalog_unavailable")
		return
	}
	doc, err := s.quiz.Catalog()
	if err != nil {
		s.logger.Warn("quiz catalog unavailable", "request_id", RequestIDFrom(r.Context()), "error", err)
		writeQuizError(w, http.StatusServiceUnavailable, "quiz_catalog_unavailable")
		return
	}
	writeQuizDocument(w, r, doc)
}

func (s *Server) v1QuizBook(w http.ResponseWriter, r *http.Request) {
	if s.quiz == nil {
		writeQuizError(w, http.StatusServiceUnavailable, "quiz_catalog_unavailable")
		return
	}
	courseID := chi.URLParam(r, "courseId")
	var (
		doc quiz.Document
		err error
	)
	if version := r.URL.Query().Get("version"); version != "" {
		doc, err = s.quiz.BookAt(courseID, version)
	} else {
		doc, err = s.quiz.Book(courseID)
	}
	switch {
	case err == nil:
		writeQuizDocument(w, r, doc)
	case errors.Is(err, quiz.ErrCourseNotFound):
		writeQuizError(w, http.StatusNotFound, "quiz_course_not_found")
	case errors.Is(err, quiz.ErrReleaseNotFound):
		writeQuizError(w, http.StatusNotFound, "quiz_release_not_found")
	case errors.Is(err, quiz.ErrBookUnavailable):
		s.logger.Warn("quiz book unavailable", "request_id", RequestIDFrom(r.Context()), "error", err)
		writeQuizError(w, http.StatusServiceUnavailable, "quiz_book_unavailable")
	default:
		s.logger.Warn("quiz catalog unavailable", "request_id", RequestIDFrom(r.Context()), "error", err)
		writeQuizError(w, http.StatusServiceUnavailable, "quiz_catalog_unavailable")
	}
}

func writeQuizDocument(w http.ResponseWriter, r *http.Request, doc quiz.Document) {
	rep, gzipped := selectQuizRepresentation(r.Header.Get("Accept-Encoding"), doc)
	h := w.Header()
	h.Set("Cache-Control", quizCacheControl)
	h.Set("Vary", "Accept-Encoding")
	h.Set("ETag", rep.ETag)
	if etagMatches(r.Header.Get("If-None-Match"), rep.ETag) {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	h.Set("Content-Type", "application/json; charset=utf-8")
	if gzipped {
		h.Set("Content-Encoding", "gzip")
	}
	h.Set("Content-Length", strconv.Itoa(len(rep.Body)))
	w.WriteHeader(http.StatusOK)
	if r.Method == http.MethodHead {
		return
	}
	_, _ = w.Write(rep.Body)
}

// selectQuizRepresentation picks gzip when the client accepts it and the
// compressed form is available, otherwise the identity bytes.
func selectQuizRepresentation(acceptEncoding string, doc quiz.Document) (quiz.Representation, bool) {
	if len(doc.Gzip.Body) > 0 && acceptsGzip(acceptEncoding) {
		return doc.Gzip, true
	}
	return doc.Identity, false
}

// writeQuizError never lets a transient server failure be cached by proxies.
func writeQuizError(w http.ResponseWriter, status int, code string) {
	replyJSON(w, status, map[string]any{"error": code}, [2]string{"Cache-Control", "no-store"})
}

// acceptsGzip parses Accept-Encoding honouring q-values: "gzip" wins unless its
// q is 0; "*" applies when gzip is not named explicitly.
func acceptsGzip(header string) bool {
	if header == "" {
		return false
	}
	gzipQ, starQ := -1.0, -1.0
	for _, part := range strings.Split(header, ",") {
		fields := strings.Split(strings.TrimSpace(part), ";")
		name := strings.ToLower(strings.TrimSpace(fields[0]))
		q := 1.0
		for _, param := range fields[1:] {
			param = strings.TrimSpace(param)
			if len(param) > 2 && strings.EqualFold(param[:2], "q=") {
				if v, err := strconv.ParseFloat(strings.TrimSpace(param[2:]), 64); err == nil {
					q = v
				}
			}
		}
		switch name {
		case "gzip":
			gzipQ = q
		case "*":
			starQ = q
		}
	}
	if gzipQ >= 0 {
		return gzipQ > 0
	}
	return starQ > 0
}

// etagMatches implements the weak comparison required for If-None-Match.
func etagMatches(ifNoneMatch, etag string) bool {
	if ifNoneMatch == "" || etag == "" {
		return false
	}
	for _, part := range strings.Split(ifNoneMatch, ",") {
		candidate := strings.TrimSpace(part)
		candidate = strings.TrimPrefix(candidate, "W/")
		if candidate == "*" || candidate == etag {
			return true
		}
	}
	return false
}
