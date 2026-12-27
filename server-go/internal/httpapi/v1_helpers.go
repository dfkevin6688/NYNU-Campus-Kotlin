package httpapi

import (
	"context"
	"errors"
	"net/http"
	"strconv"
	"strings"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/media"
)

const invalidSentinel = "\x00invalid"

// v1VersionAllowed mirrors Handler.app_version_allowed.
func (s *Server) v1VersionAllowed(w http.ResponseWriter, r *http.Request, route string) bool {
	if !strings.HasPrefix(route, "/v1/") || route == "/v1/update" || route == "/v1/kotlin/update" ||
		route == "/v1/admin/import" || route == "/v1/admin/preview" {
		return true
	}
	kotlin := auth.ClientIsKotlin(r.Header.Get("X-NYNU-Package"))
	minimum, err := s.upd.GatingStrict(kotlin)
	if err != nil {
		v1Error(w, 400) // broken manifest: legacy handler maps ValueError to 400
		return false
	}
	if minimum == 0 {
		return true
	}
	supplied := r.Header.Get("X-NYNU-Version")
	if reDigits10.MatchString(supplied) {
		if n, perr := strconv.ParseInt(supplied, 10, 64); perr == nil && n >= minimum {
			return true
		}
	}
	drainBody(r, maxBodyDrain)
	replyJSON(w, 426, map[string]any{"error": "upgrade_required", "minVersionCode": minimum})
	return false
}

func (s *Server) v1Failure(w http.ResponseWriter, r *http.Request, route string, err error) {
	if err == nil {
		return
	}
	if database.IsBusy(err) || errors.Is(err, media.ErrBusy) {
		v1Error(w, 503)
		return
	}
	var ae *apierr.Error
	if errors.As(err, &ae) {
		v1Error(w, 400)
		return
	}
	if errors.Is(err, context.DeadlineExceeded) {
		v1Error(w, 503)
		return
	}
	s.logger.Error("v1 handler error", "request_id", RequestIDFrom(r.Context()), "route", route, "error", err)
	v1Error(w, 500)
}

// v1StrLoose returns the string value, or def when absent/null/non-string.
func v1StrLoose(m map[string]any, key, def string) string {
	v, ok := m[key]
	if !ok || v == nil {
		return def
	}
	if s, ok := v.(string); ok {
		return s
	}
	return def
}

// v1StrStrict returns the string value, a sentinel for non-string values, or def when absent.
func v1StrStrict(m map[string]any, key, def string) string {
	v, ok := m[key]
	if !ok {
		return def
	}
	if v == nil {
		return invalidSentinel
	}
	if s, ok := v.(string); ok {
		return s
	}
	return invalidSentinel
}

// pyStrOrEmpty mirrors str(value or "").
func pyStrOrEmpty(v any) string {
	switch t := v.(type) {
	case nil:
		return ""
	case string:
		return t
	case bool:
		if t {
			return "True"
		}
		return ""
	case float64:
		if t == 0 {
			return ""
		}
		return strconv.FormatFloat(t, 'f', -1, 64)
	default:
		if n, ok := strictInt(v); ok {
			if n == 0 {
				return ""
			}
			return strconv.FormatInt(n, 10)
		}
		// json.Number with fraction
		if f, ok := numValue(v); ok {
			if f == 0 {
				return ""
			}
			return strconv.FormatFloat(f, 'f', -1, 64)
		}
		return ""
	}
}

func headerWritten(w http.ResponseWriter) bool {
	if sw, ok := w.(*statusWriter); ok {
		return sw.wrote
	}
	return false
}
