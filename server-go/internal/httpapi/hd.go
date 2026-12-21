package httpapi

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"regexp"
	"strconv"
	"strings"

	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/campusmap"
)

var reDigits10 = regexp.MustCompile(`^[0-9]{1,10}$`)

// hdHeaders are always attached to HD responses: never shared-cached, vary on
// the Authorization header so shared caches never serve one user's response to another.
func hdWrite(w http.ResponseWriter, status int, body []byte, mime string, headers [][2]string, headOnly bool) {
	h := w.Header()
	h.Set("Content-Type", mime)
	h.Set("Content-Length", strconv.Itoa(len(body)))
	h.Set("Cache-Control", "private, no-store")
	h.Set("Pragma", "no-cache")
	h.Set("Vary", "Authorization")
	h.Set("X-Content-Type-Options", "nosniff")
	for _, kv := range headers {
		h.Add(kv[0], kv[1])
	}
	w.WriteHeader(status)
	if !headOnly && len(body) > 0 {
		_, _ = w.Write(body)
	}
}

func hdJSON(w http.ResponseWriter, status int, payload any, headOnly bool, headers ...[2]string) {
	body, err := marshalJSON(payload)
	if err != nil {
		body = []byte(`{"error":"hd_unavailable"}`)
		status = 503
	}
	hdWrite(w, status, body, "application/json; charset=utf-8", headers, headOnly)
}

func (s *Server) hdAny(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		// Keep the documented HD response headers on 405 as well.
		hdJSON(w, 405, map[string]any{"error": "method not allowed"}, false)
		return
	}
	headOnly := r.Method == http.MethodHead
	if !strings.HasPrefix(r.URL.Path, campusmap.Prefix) {
		v1Error(w, 404)
		return
	}
	defer func() {
		if p := recover(); p != nil {
			s.logger.Error("hd panic recovered", "request_id", RequestIDFrom(r.Context()), "panic", p)
			hdJSON(w, 503, map[string]any{"error": "hd_unavailable"}, headOnly)
		}
	}()
	// Global download switch: closed by default until distribution rights are cleared.
	if !s.cfg.HDEnabled {
		hdJSON(w, 503, map[string]any{"error": "hd_download_disabled"}, headOnly)
		return
	}
	path := r.URL.Path
	if path == campusmap.Prefix+"latest.json" {
		s.hdLatest(w, r, headOnly)
		return
	}
	if m := campusmap.FilePathRe.FindStringSubmatch(path); m != nil {
		s.hdFile(w, r, m[1], m[2], headOnly)
		return
	}
	if !s.hdAuthorize(w, r, headOnly) {
		return
	}
	hdJSON(w, 404, map[string]any{"error": "not_found"}, headOnly)
}

func (s *Server) hdAuthorize(w http.ResponseWriter, r *http.Request, headOnly bool) bool {
	if s.cfg.HDIdentityProvider == "device-token" {
		return s.hdDeviceAuthorize(w, r, headOnly)
	}
	decision := s.ident.Authorize(r.Header.Get("Authorization"))
	switch decision.Status {
	case campusmap.StatusOK:
		return true
	case campusmap.StatusForbidden:
		hdJSON(w, 403, map[string]any{"error": "campus_member_required"}, headOnly)
	case campusmap.StatusUnauthenticated:
		hdJSON(w, 401, map[string]any{"error": "login_required"}, headOnly,
			[2]string{"WWW-Authenticate", `Bearer realm="nynu-campus-hd"`})
	default:
		hdJSON(w, 503, map[string]any{"error": "campus_identity_unconfigured"}, headOnly)
	}
	return false
}

// hdDeviceAuthorize authorizes an HD download with the existing device
// credential (Authorization: Bearer <device token>). It is NOT a school
// identity assertion: the Android client checks local campus-account login
// before calling; the server only verifies that the device credential exists,
// is active (not blocked) and is within rate limits. No school password,
// cookie or self-reported student id is ever accepted.
func (s *Server) hdDeviceAuthorize(w http.ResponseWriter, r *http.Request, headOnly bool) bool {
	unauthorized := func() bool {
		hdJSON(w, 401, map[string]any{"error": "device_token_required"}, headOnly,
			[2]string{"WWW-Authenticate", `Bearer realm="nynu-campus-hd"`})
		return false
	}
	hdr := strings.TrimSpace(r.Header.Get("Authorization"))
	if len(hdr) < 7 || !strings.EqualFold(hdr[:7], "bearer ") {
		return unauthorized()
	}
	token := strings.TrimSpace(hdr[7:])
	if !auth.ValidToken(token) {
		return unauthorized()
	}
	digest := auth.DeviceHash(token)
	var status string
	err := s.db.Read(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, "SELECT status FROM devices WHERE device_hash=?", digest).Scan(&status)
	})
	if errors.Is(err, sql.ErrNoRows) {
		return unauthorized()
	}
	if err != nil {
		hdJSON(w, 503, map[string]any{"error": "hd_unavailable"}, headOnly)
		return false
	}
	if status != "active" {
		hdJSON(w, 403, map[string]any{"error": "device_blocked"}, headOnly)
		return false
	}
	return true
}

func (s *Server) hdRateLimited(w http.ResponseWriter, r *http.Request, quota int, scope string, headOnly bool) bool {
	if s.cfg.RateLimitDisabled {
		return false
	}
	if s.limiter.limited(s.clientCaller(r), scope, quota) {
		hdJSON(w, 429, map[string]any{"error": "rate_limited"}, headOnly)
		return true
	}
	return false
}

// hdVersionAllowed mirrors app_version_allowed for HD routes. Manifest errors
// surface as hd_unavailable (503) because hd_dispatch catches every exception.
func (s *Server) hdVersionAllowed(w http.ResponseWriter, r *http.Request, headOnly bool) bool {
	kotlin := auth.ClientIsKotlin(r.Header.Get("X-NYNU-Package"))
	minimum, err := s.upd.GatingStrict(kotlin)
	if err != nil {
		hdJSON(w, 503, map[string]any{"error": "hd_unavailable"}, headOnly)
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
	hdJSON(w, 426, map[string]any{"error": "upgrade_required", "minVersionCode": minimum}, headOnly)
	return false
}

func (s *Server) hdLatest(w http.ResponseWriter, r *http.Request, headOnly bool) {
	if !s.hdAuthorize(w, r, headOnly) {
		return
	}
	if !s.hdVersionAllowed(w, r, headOnly) {
		return
	}
	if s.hdRateLimited(w, r, 240, "hd_latest", headOnly) {
		return
	}
	if s.hdRoot == "" {
		hdJSON(w, 503, map[string]any{"error": "hd_store_unconfigured"}, headOnly)
		return
	}
	raw, _, etag, ok := campusmap.Latest(s.hdRoot)
	if !ok {
		hdJSON(w, 404, map[string]any{"error": "not_published"}, headOnly)
		return
	}
	if campusmap.ETagMatches(r.Header.Get("If-None-Match"), etag) {
		hdWrite(w, 304, nil, "application/json; charset=utf-8", [][2]string{{"ETag", etag}}, true)
		return
	}
	hdWrite(w, 200, raw, "application/json; charset=utf-8", [][2]string{{"ETag", etag}}, headOnly)
}

func (s *Server) hdFile(w http.ResponseWriter, r *http.Request, version, name string, headOnly bool) {
	if !s.hdAuthorize(w, r, headOnly) {
		return
	}
	if !s.hdVersionAllowed(w, r, headOnly) {
		return
	}
	if s.hdRateLimited(w, r, 900, "hd_file", headOnly) {
		return
	}
	if s.hdRoot == "" {
		hdJSON(w, 503, map[string]any{"error": "hd_store_unconfigured"}, headOnly)
		return
	}
	meta, path, etag, ok := campusmap.ResolveFile(s.hdRoot, version, name)
	if !ok {
		hdJSON(w, 404, map[string]any{"error": "not_found"}, headOnly)
		return
	}
	total := meta.Bytes
	if campusmap.ETagMatches(r.Header.Get("If-None-Match"), etag) {
		hdWrite(w, 304, nil, "application/json; charset=utf-8", [][2]string{{"ETag", etag}}, true)
		return
	}
	rangeHeader := r.Header.Get("Range")
	ifRangeVals := r.Header.Values("If-Range")
	ifRange := ""
	if len(ifRangeVals) > 0 {
		ifRange = ifRangeVals[0]
	}
	useRange := rangeHeader != "" && (len(ifRangeVals) == 0 || campusmap.IfRangeMatches(ifRange, etag))
	status := 200
	start := int64(0)
	length := total
	headers := [][2]string{
		{"ETag", etag},
		{"Accept-Ranges", "bytes"},
		{"Content-Disposition", `attachment; filename="oblique-hd.zip"`},
	}
	if useRange {
		s0, e0, rerr := campusmap.ParseRange(rangeHeader, total)
		if rerr != nil {
			hdJSON(w, 416, map[string]any{"error": "range_not_satisfiable"}, headOnly,
				[2]string{"Content-Range", fmt.Sprintf("bytes */%d", total)}, [2]string{"ETag", etag})
			return
		}
		status = 206
		start = s0
		length = e0 - s0 + 1
		headers = append(headers, [2]string{"Content-Range", fmt.Sprintf("bytes %d-%d/%d", s0, e0, total)})
	}
	if accel := s.cfg.HDAccelPrefix; accel != "" && strings.HasPrefix(accel, "/") && !strings.Contains(accel, "..") && !strings.Contains(accel, "://") {
		headers = append(headers, [2]string{"X-Accel-Redirect", accel + "/versions/" + version + "/" + name})
		hdWrite(w, status, nil, "application/zip", headers, true)
		return
	}
	h := w.Header()
	h.Set("Content-Type", "application/zip")
	h.Set("Content-Length", strconv.FormatInt(length, 10))
	h.Set("Cache-Control", "private, no-store")
	h.Set("Pragma", "no-cache")
	h.Set("Vary", "Authorization")
	h.Set("X-Content-Type-Options", "nosniff")
	for _, kv := range headers {
		h.Add(kv[0], kv[1])
	}
	w.WriteHeader(status)
	if headOnly {
		return
	}
	f, err := os.Open(path)
	if err != nil {
		return
	}
	defer f.Close()
	if _, err := f.Seek(start, io.SeekStart); err != nil {
		return
	}
	_, _ = io.CopyN(w, f, length)
}
