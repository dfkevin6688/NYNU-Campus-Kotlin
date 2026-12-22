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

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/campusmap"
)

// openRangeCompatChunkBytes caps open-ended Range requests ("bytes=N-") to one
// 256 KiB segment. Released 0.2.1/0.2.2 Android clients request open-ended
// ranges but treat any response whose Content-Length exceeds 256 KiB as a
// network failure, so capping lets them resume segment by segment without an
// app update. Open-ended range responses are always streamed by Go directly:
// Nginx would re-apply the client's original open-ended Range on
// X-Accel-Redirect and send the whole remainder again.
const openRangeCompatChunkBytes int64 = 256 * 1024

var reDigits10 = regexp.MustCompile(`^[0-9]{1,10}$`)

// packDesc describes one restricted map pack distribution surface (HD or base).
type packDesc struct {
	name        string // "hd" | "base"
	prefix      string
	enabled     bool
	root        string
	accel       string
	realm       string
	fileRe      *regexp.Regexp
	disposition string
	latest      func(root string) (raw []byte, version, file, sha string, bytes int64, etag string, ok bool)
	resolve     func(root, version, name string) (version2, file string, bytes int64, sha, path, etag string, ok bool)
}

func (s *Server) packDescFor(path string) *packDesc {
	switch {
	case strings.HasPrefix(path, campusmap.BasePrefix):
		return s.basePackDesc()
	case strings.HasPrefix(path, campusmap.Prefix):
		return s.hdPackDesc()
	}
	return nil
}

func (s *Server) hdPackDesc() *packDesc {
	return &packDesc{
		name: "hd", prefix: campusmap.Prefix, enabled: s.cfg.HDEnabled, root: s.hdRoot,
		accel: s.cfg.HDAccelPrefix, realm: `Bearer realm="nynu-campus-hd"`, fileRe: campusmap.FilePathRe,
		disposition: `attachment; filename="oblique-hd.zip"`,
		latest: func(root string) (raw []byte, version, file, sha string, bytes int64, etag string, ok bool) {
			raw, m, etag, ok := campusmap.Latest(root)
			if !ok {
				return nil, "", "", "", 0, "", false
			}
			return raw, m.Version, m.File, m.SHA256, m.Bytes, etag, true
		},
		resolve: func(root, version, name string) (v, file string, bytes int64, sha, path, etag string, ok bool) {
			m, p, etag, ok := campusmap.ResolveFile(root, version, name)
			if !ok {
				return "", "", 0, "", "", "", false
			}
			return m.Version, m.File, m.Bytes, m.SHA256, p, etag, true
		},
	}
}

func (s *Server) basePackDesc() *packDesc {
	return &packDesc{
		name: "base", prefix: campusmap.BasePrefix, enabled: s.cfg.MapBaseEnabled, root: s.baseRoot,
		accel: s.cfg.MapBaseAccelPrefix, realm: `Bearer realm="nynu-campus-map"`, fileRe: campusmap.BaseFilePathRe,
		disposition: `attachment; filename="campus-map-base.zip"`,
		latest: func(root string) (raw []byte, version, file, sha string, bytes int64, etag string, ok bool) {
			raw, m, etag, ok := campusmap.BaseLatest(root)
			if !ok {
				return nil, "", "", "", 0, "", false
			}
			return raw, m.Version, m.File, m.SHA256, m.Bytes, etag, true
		},
		resolve: func(root, version, name string) (v, file string, bytes int64, sha, path, etag string, ok bool) {
			m, p, etag, ok := campusmap.BaseResolveFile(root, version, name)
			if !ok {
				return "", "", 0, "", "", "", false
			}
			return m.Version, m.File, m.Bytes, m.SHA256, p, etag, true
		},
	}
}

// packWrite attaches the pack response headers: never shared-cached, vary on
// the Authorization header so shared caches never serve one user's response to another.
func packWrite(w http.ResponseWriter, status int, body []byte, mime string, headers [][2]string, headOnly bool) {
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

func (s *Server) packJSON(w http.ResponseWriter, p *packDesc, status int, payload any, headOnly bool, headers ...[2]string) {
	body, err := marshalJSON(payload)
	if err != nil {
		body = []byte(`{"error":"` + p.name + `_unavailable"}`)
		status = 503
	}
	packWrite(w, status, body, "application/json; charset=utf-8", headers, headOnly)
}

// hdAny is kept for the HD route helper name used by existing tests/comments.
func (s *Server) hdAny(w http.ResponseWriter, r *http.Request) { s.mapPackAny(w, r) }

// mapPackAny dispatches restricted map-pack requests for /v1/campus-map/base/*
// and /v1/campus-map/oblique-hd/*. Authorization always runs before the store
// or any pack file is touched.
func (s *Server) mapPackAny(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		packWrite(w, 405, []byte(`{"error":"method not allowed"}`), "application/json; charset=utf-8", nil, false)
		return
	}
	headOnly := r.Method == http.MethodHead
	p := s.packDescFor(r.URL.Path)
	if p == nil {
		v1Error(w, 404)
		return
	}
	defer func() {
		if rec := recover(); rec != nil {
			s.logger.Error("map pack panic recovered", "request_id", RequestIDFrom(r.Context()), "panic", rec)
			s.packJSON(w, p, 503, map[string]any{"error": p.name + "_unavailable"}, headOnly)
		}
	}()
	// Global per-pack switch: closed by default until distribution rights are cleared.
	if !p.enabled {
		s.packJSON(w, p, 503, map[string]any{"error": p.name + "_download_disabled"}, headOnly)
		return
	}
	path := r.URL.Path
	if path == p.prefix+"latest.json" {
		s.packLatest(w, r, p, headOnly)
		return
	}
	if m := p.fileRe.FindStringSubmatch(path); m != nil {
		s.packFile(w, r, p, m[1], m[2], headOnly)
		return
	}
	// Unknown sub-path under the prefix still requires authorization first so
	// anonymous probing always gets 401 instead of 404.
	if !s.packAuthorize(w, r, p, headOnly) {
		return
	}
	s.packJSON(w, p, 404, map[string]any{"error": "not_found"}, headOnly)
}

func (s *Server) packAuthorize(w http.ResponseWriter, r *http.Request, p *packDesc, headOnly bool) bool {
	if s.cfg.HDIdentityProvider == "device-token" {
		return s.packDeviceAuthorize(w, r, p, headOnly)
	}
	decision := s.ident.Authorize(r.Header.Get("Authorization"))
	switch decision.Status {
	case campusmap.StatusOK:
		return true
	case campusmap.StatusForbidden:
		s.packJSON(w, p, 403, map[string]any{"error": "campus_member_required"}, headOnly)
	case campusmap.StatusUnauthenticated:
		s.packJSON(w, p, 401, map[string]any{"error": "login_required"}, headOnly,
			[2]string{"WWW-Authenticate", p.realm})
	default:
		s.packJSON(w, p, 503, map[string]any{"error": "campus_identity_unconfigured"}, headOnly)
	}
	return false
}

// packDeviceAuthorize authorizes a pack download with the existing device
// credential (Authorization: Bearer <device token>). It is NOT a school
// identity assertion: the Android client checks local campus-account login
// before calling; the server only verifies that the device credential exists,
// is active (not blocked) and is within rate limits. No school password,
// cookie or self-reported student id is ever accepted.
//
// A syntactically valid installation token that is not yet in `devices` is
// registered on first use, exactly like the other device-credential endpoints
// (AuthReadDevice / RegisterDeviceTx). This keeps map downloads working for
// users who never opened the Mimi module (which is the only place the client
// registers a device), while still rejecting missing/malformed tokens (401)
// and blocked or retired devices (403).
func (s *Server) packDeviceAuthorize(w http.ResponseWriter, r *http.Request, p *packDesc, headOnly bool) bool {
	unauthorized := func() bool {
		s.packJSON(w, p, 401, map[string]any{"error": "device_token_required"}, headOnly, [2]string{"WWW-Authenticate", p.realm})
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
	if s.cats != nil {
		pkg, channel := auth.ClientMetadata(r.Header.Get("X-NYNU-Package"), r.Header.Get("X-NYNU-Channel"))
		dev, err := s.cats.AuthReadDevice(r.Context(), token, pkg, channel)
		if err != nil {
			var ae *apierr.Error
			if errors.As(err, &ae) && ae.Status == http.StatusBadRequest {
				return unauthorized()
			}
			s.logger.Error("map pack device auth failed", "request_id", RequestIDFrom(r.Context()), "error", err)
			s.packJSON(w, p, 503, map[string]any{"error": p.name + "_unavailable"}, headOnly)
			return false
		}
		if dev.Status != "active" {
			s.packJSON(w, p, 403, map[string]any{"error": "device_blocked"}, headOnly)
			return false
		}
		return true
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
		s.packJSON(w, p, 503, map[string]any{"error": p.name + "_unavailable"}, headOnly)
		return false
	}
	if status != "active" {
		s.packJSON(w, p, 403, map[string]any{"error": "device_blocked"}, headOnly)
		return false
	}
	return true
}

func (s *Server) packRateLimited(w http.ResponseWriter, r *http.Request, p *packDesc, quota int, scope string, headOnly bool) bool {
	if s.cfg.RateLimitDisabled {
		return false
	}
	if s.limiter.limited(s.clientCaller(r), scope, quota) {
		s.packJSON(w, p, 429, map[string]any{"error": "rate_limited"}, headOnly)
		return true
	}
	return false
}

// packVersionAllowed mirrors app_version_allowed for map pack routes.
func (s *Server) packVersionAllowed(w http.ResponseWriter, r *http.Request, p *packDesc, headOnly bool) bool {
	kotlin := auth.ClientIsKotlin(r.Header.Get("X-NYNU-Package"))
	minimum, err := s.upd.GatingStrict(kotlin)
	if err != nil {
		s.packJSON(w, p, 503, map[string]any{"error": p.name + "_unavailable"}, headOnly)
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
	s.packJSON(w, p, 426, map[string]any{"error": "upgrade_required", "minVersionCode": minimum}, headOnly)
	return false
}

func (s *Server) packLatest(w http.ResponseWriter, r *http.Request, p *packDesc, headOnly bool) {
	if !s.packAuthorize(w, r, p, headOnly) {
		return
	}
	if !s.packVersionAllowed(w, r, p, headOnly) {
		return
	}
	if s.packRateLimited(w, r, p, 240, p.name+"_latest", headOnly) {
		return
	}
	if p.root == "" {
		s.packJSON(w, p, 503, map[string]any{"error": p.name + "_store_unconfigured"}, headOnly)
		return
	}
	raw, _, _, _, _, etag, ok := p.latest(p.root)
	if !ok {
		s.packJSON(w, p, 404, map[string]any{"error": "not_published"}, headOnly)
		return
	}
	if campusmap.ETagMatches(r.Header.Get("If-None-Match"), etag) {
		packWrite(w, 304, nil, "application/json; charset=utf-8", [][2]string{{"ETag", etag}}, true)
		return
	}
	packWrite(w, 200, raw, "application/json; charset=utf-8", [][2]string{{"ETag", etag}}, headOnly)
}

func (s *Server) packFile(w http.ResponseWriter, r *http.Request, p *packDesc, version, name string, headOnly bool) {
	if !s.packAuthorize(w, r, p, headOnly) {
		return
	}
	if !s.packVersionAllowed(w, r, p, headOnly) {
		return
	}
	if s.packRateLimited(w, r, p, 900, p.name+"_file", headOnly) {
		return
	}
	if p.root == "" {
		s.packJSON(w, p, 503, map[string]any{"error": p.name + "_store_unconfigured"}, headOnly)
		return
	}
	_, file, total, _, path, etag, ok := p.resolve(p.root, version, name)
	if !ok {
		s.packJSON(w, p, 404, map[string]any{"error": "not_found"}, headOnly)
		return
	}
	if campusmap.ETagMatches(r.Header.Get("If-None-Match"), etag) {
		packWrite(w, 304, nil, "application/json; charset=utf-8", [][2]string{{"ETag", etag}}, true)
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
		{"Content-Disposition", p.disposition},
	}
	if useRange {
		s0, e0, rerr := campusmap.ParseRange(rangeHeader, total)
		if rerr != nil {
			s.packJSON(w, p, 416, map[string]any{"error": "range_not_satisfiable"}, headOnly,
				[2]string{"Content-Range", fmt.Sprintf("bytes */%d", total)}, [2]string{"ETag", etag})
			return
		}
		if campusmap.RangeIsOpenEnded(rangeHeader) {
			if e0-s0+1 > openRangeCompatChunkBytes {
				e0 = s0 + openRangeCompatChunkBytes - 1
			}
		}
		status = 206
		start = s0
		length = e0 - s0 + 1
		headers = append(headers, [2]string{"Content-Range", fmt.Sprintf("bytes %d-%d/%d", s0, e0, total)})
	}
	// Range/206 responses (all resumable Android chunk downloads, bounded or open-ended)
	// are streamed directly by Go so strong ETag, Content-Range and Content-Disposition
	// always reach the client. Nginx X-Accel-Redirect internal responses do not carry
	// Go's ETag; the internal locations also set etag off, so delegating a 206 would
	// drop the strong ETag and break the client's If-Range resume check.
	// Full non-range GET responses (status 200) may still delegate to X-Accel.
	if status == 200 {
		if accel := p.accel; accel != "" && strings.HasPrefix(accel, "/") && !strings.Contains(accel, "..") && !strings.Contains(accel, "://") {
			headers = append(headers, [2]string{"X-Accel-Redirect", accel + "/versions/" + version + "/" + file})
			packWrite(w, status, nil, "application/zip", headers, true)
			return
		}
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
