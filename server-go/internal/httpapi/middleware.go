package httpapi

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"log/slog"
	"net"
	"net/http"
	"runtime/debug"
	"strings"
	"time"

	"github.com/go-chi/chi/v5"

	"nynu-campus/server-go/internal/monitor"
)

type ctxKey int

const ctxKeyRequestID ctxKey = iota

// RequestIDFrom returns the request correlation id stored in ctx.
func RequestIDFrom(ctx context.Context) string {
	if v, ok := ctx.Value(ctxKeyRequestID).(string); ok {
		return v
	}
	return ""
}

func newRequestID() string {
	b := make([]byte, 8)
	if _, err := rand.Read(b); err != nil {
		return "req-unknown"
	}
	return hex.EncodeToString(b)
}

type statusWriter struct {
	http.ResponseWriter
	status int
	bytes  int64
	wrote  bool
}

func (w *statusWriter) WriteHeader(code int) {
	if !w.wrote {
		w.status = code
		w.wrote = true
	}
	w.ResponseWriter.WriteHeader(code)
}

func (w *statusWriter) Write(p []byte) (int, error) {
	if !w.wrote {
		w.status = http.StatusOK
		w.wrote = true
	}
	n, err := w.ResponseWriter.Write(p)
	w.bytes += int64(n)
	return n, err
}

// Unwrap lets http.ResponseController reach the underlying writer.
func (w *statusWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }

func (s *Server) middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		started := time.Now()
		rid := strings.TrimSpace(r.Header.Get("X-Request-ID"))
		if rid == "" || len(rid) > 64 {
			rid = newRequestID()
		}
		ctx := context.WithValue(r.Context(), ctxKeyRequestID, rid)
		ctx, cancel := context.WithTimeout(ctx, s.cfg.RequestTimeout)
		defer cancel()
		r = r.WithContext(ctx)
		w.Header().Set("X-Request-ID", rid)

		sw := &statusWriter{ResponseWriter: w, status: 200}
		defer func() {
			monRoute := ""
			if s.monitor != nil && s.monitor.Enabled() {
				monRoute = monitor.NormalizeRoute(r.Method, r.URL.Path)
			}
			if p := recover(); p != nil {
				s.logger.Error("panic recovered", "request_id", rid, "panic", p, "stack", string(debug.Stack()))
				if s.monitor != nil {
					s.monitor.RecordPanic(monRoute)
				}
				if !sw.wrote {
					writeRaw(sw, http.StatusInternalServerError, "application/json; charset=utf-8",
						[]byte(`{"error":"internal error"}`), nil, DefaultCSP)
				}
			}
			route := ""
			if rctx := chi.RouteContext(r.Context()); rctx != nil {
				route = rctx.RoutePattern()
			}
			level := slog.LevelInfo
			if sw.status >= 500 {
				level = slog.LevelError
			}
			if route == "" {
				route = "unmatched"
			}
			dur := time.Since(started)
			s.logger.Log(ctx, level, "http_request",
				"request_id", rid,
				"method", r.Method,
				"route", route,
				"status", sw.status,
				"bytes", sw.bytes,
				"duration_ms", float64(dur.Microseconds())/1000.0,
			)
			if s.monitor != nil && s.monitor.Enabled() {
				s.monitor.RecordHTTP(monRoute, sw.status, dur, sw.bytes)
				if monitor.IsImageUploadRoute(monRoute) {
					s.monitor.RecordImageUpload(monRoute, sw.status, dur)
				}
				if monRoute == monitor.RouteHDLatest || monRoute == monitor.RouteHDFile {
					kind := "manifest"
					if monRoute == monitor.RouteHDFile {
						kind = "file"
					}
					s.monitor.RecordHD(kind, sw.status, sw.Header().Get("X-Accel-Redirect") != "", sw.bytes)
				}
				if monRoute == monitor.RouteBaseLatest || monRoute == monitor.RouteBaseFile {
					kind := "manifest"
					if monRoute == monitor.RouteBaseFile {
						kind = "file"
					}
					s.monitor.RecordBase(kind, sw.status, sw.Header().Get("X-Accel-Redirect") != "", sw.bytes)
				}
			}
		}()
		next.ServeHTTP(sw, r)
	})
}

// isTrustedProxy reports whether the direct peer is one of the configured proxies.
func (s *Server) isTrustedProxy(remoteAddr string) bool {
	host, _, err := net.SplitHostPort(remoteAddr)
	if err != nil {
		host = remoteAddr
	}
	ip := net.ParseIP(host)
	if ip == nil {
		return false
	}
	for _, n := range s.cfg.TrustedProxies {
		if n.Contains(ip) {
			return true
		}
	}
	return false
}

// clientCaller returns the rate-limit/business caller address: X-Real-IP is
// honoured only when the request comes from a trusted reverse proxy.
func (s *Server) clientCaller(r *http.Request) string {
	peer, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		peer = r.RemoteAddr
	}
	if s.isTrustedProxy(r.RemoteAddr) {
		if real := strings.TrimSpace(r.Header.Get("X-Real-IP")); real != "" {
			if len(real) > 64 {
				real = real[:64]
			}
			return real
		}
	}
	return peer
}

// limited checks the rate limit for the caller and scope; disabled via config.
func (s *Server) limited(r *http.Request, quota int, scope string) bool {
	if s.cfg.RateLimitDisabled {
		return false
	}
	return s.limiter.limited(s.clientCaller(r), scope, quota)
}
