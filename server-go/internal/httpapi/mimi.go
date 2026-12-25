package httpapi

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"os"
	"regexp"
	"strconv"
	"strings"
	"unicode/utf8"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/cats"
	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/media"
)

const (
	mimiPrefix         = "/v2/mimi/"
	mimiJSONMax        = 24_000
	mimiUploadMax      = 7 * 1024 * 1024
	mimiPhotoUploadMax = 2560 * 1024 // base64(1.5MiB raw) + JSON envelope
)

var (
	reMimiDevice  = regexp.MustCompile(`^[A-Za-z0-9_-]{16,128}$`)
	reMimiCat     = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	reMimiID      = regexp.MustCompile(`^[a-f0-9]{32}$`)
	reMimiTicket  = regexp.MustCompile(`^[A-F0-9]{16}$`)
	reMimiRev     = regexp.MustCompile(`^[0-9]{1,20}$`)
	reMimiItemRev = regexp.MustCompile(`^[a-f0-9]{24}$`)
	reMimiCursor  = regexp.MustCompile(`^[0-9T:+.Z-]{0,40}\|[a-f0-9]{32}$`)
	reMimiCode    = regexp.MustCompile(`^[A-Z2-9]{3}-[A-Z2-9]{3}$`)
	reMimiImage   = regexp.MustCompile(`^data:image/[a-zA-Z0-9.+-]+;base64,`)
	reMimiDigits  = regexp.MustCompile(`^[0-9]{1,10}$`)
)

type v2Arg struct {
	Key      string
	Def      any
	Required bool
}

type v2Route struct {
	Op     string
	Legacy string
	Quota  int
	Fn     string
	Args   []v2Arg
	Status int
	Large  bool
}

func opt(key string, def any) v2Arg { return v2Arg{Key: key, Def: def} }
func req(key string) v2Arg          { return v2Arg{Key: key, Required: true} }

var v2Routes = map[string]*v2Route{
	"device": {Op: "device", Legacy: "/v1/device", Quota: 40, Fn: "register_device", Status: 200, Args: []v2Arg{
		opt("code", ""), opt("legacy_token", ""), opt("identity_migration", nil)}},
	"catalog": {Op: "catalog", Legacy: "/v1/cats/catalog", Quota: 120, Fn: "@catalog", Status: 200, Args: []v2Arg{
		opt("cover_ids", nil)}},
	"updates": {Op: "updates", Legacy: "/v1/cats/updates", Quota: 120, Fn: "cat_updates", Status: 200, Args: []v2Arg{
		opt("known", nil), opt("version", nil), opt("sightings_cat_id", nil)}},
	"detail": {Op: "detail", Legacy: "/v1/cats/catalog", Quota: 120, Fn: "@detail", Status: 200, Args: []v2Arg{
		req("cat_id")}},
	"gallery": {Op: "gallery", Legacy: "/v1/cats/gallery", Quota: 60, Fn: "@gallery", Status: 200, Args: []v2Arg{
		req("cat_id"), opt("before", nil), opt("limit", int64(6)), opt("revision", nil)}},
	"ranking":   {Op: "ranking", Legacy: "/v1/cats/ranking", Quota: 120, Fn: "cat_ranking", Status: 200},
	"sightings": {Op: "sightings", Legacy: "/v1/cats/sightings", Quota: 60, Fn: "@sightings", Status: 200, Args: []v2Arg{req("cat_id"), opt("limit", int64(20)), opt("cursor", nil), opt("sightings_version", nil)}},
	"vote": {Op: "vote", Legacy: "/v1/cats/vote", Quota: 60, Fn: "cat_vote", Status: 200, Args: []v2Arg{
		req("cat_id"), opt("cat_name", ""), opt("votes", int64(1)), opt("cancel", false)}},
	"photo/original": {Op: "photo/original", Legacy: "/v1/cats/photo", Quota: 240, Fn: "@original", Status: 200, Args: []v2Arg{
		req("photo_id")}},
	"photo/preview": {Op: "photo/preview", Legacy: "/v1/cats/preview", Quota: 240, Fn: "@preview", Status: 200, Args: []v2Arg{
		req("photo_id")}},
	"photo/like": {Op: "photo/like", Legacy: "/v1/cats/like", Quota: 120, Fn: "set_cat_like", Status: 200, Args: []v2Arg{
		req("photo_id"), req("liked")}},
	"photos": {Op: "photos", Legacy: "/v1/cats/photos", Quota: 12, Fn: "save_cat_photo", Status: 202, Large: true, Args: []v2Arg{
		opt("cat_id", ""), opt("cat_name", ""), req("image"), opt("caption", ""), opt("raw", false),
		opt("direct", false), opt("marks", nil), opt("unknown_cats", false), opt("sighting", nil)}},
	"submissions": {Op: "submissions", Legacy: "/v1/cats/submissions", Quota: 60, Fn: "my_submissions", Status: 200},
	"photo/cancel": {Op: "photo/cancel", Legacy: "/v1/cats/photo/cancel", Quota: 24, Fn: "cancel_submission", Status: 200, Args: []v2Arg{
		req("photo_id")}},
	"photo/tag": {Op: "photo/tag", Legacy: "/v1/cats/photo/tag", Quota: 40, Fn: "suggest_photo_tag", Status: 202, Args: []v2Arg{
		req("photo_id"), req("cat_id"), opt("mark", nil)}},
	"note": {Op: "note", Legacy: "/v1/cats/note", Quota: 30, Fn: "save_note_revision", Status: 202, Args: []v2Arg{
		req("cat_id"), opt("cat_name", ""), req("text")}},
	"appeals": {Op: "appeals", Legacy: "/v1/appeals", Quota: 24, Fn: "save_appeal", Status: 202, Args: []v2Arg{
		req("target_type"), req("target_id"), req("reason_type"), opt("detail", ""), opt("contact", ""),
		opt("suggest_name", ""), opt("suggest_status", ""), opt("cat_id", nil)}},
	"appeals/cancel": {Op: "appeals/cancel", Legacy: "/v1/appeals/cancel", Quota: 24, Fn: "cancel_appeal", Status: 200, Args: []v2Arg{
		req("ticket")}},
	"review/next": {Op: "review/next", Legacy: "/v1/review/next", Quota: 40, Fn: "next_review", Status: 200, Args: []v2Arg{
		req("kind"), opt("viewed", nil)}},
	"review/references": {Op: "review/references", Legacy: "/v1/reviews/references", Quota: 60, Fn: "review_references", Status: 200, Args: []v2Arg{
		req("task_id"), opt("offset", int64(0))}},
	"review/vote": {Op: "review/vote", Legacy: "/v1/review/vote", Quota: 120, Fn: "vote_review", Status: 200, Args: []v2Arg{
		req("task_id"), req("vote")}},
	"admin/cat": {Op: "admin/cat", Legacy: "/v1/admin/cat", Quota: 60, Fn: "admin_cat", Status: 200, Args: []v2Arg{
		req("action"), opt("cat_id", ""), opt("name", ""), opt("status", ""), opt("note", nil)}},
	"admin/photo/identities": {Op: "admin/photo/identities", Legacy: "/v1/admin/photo/identities", Quota: 40, Fn: "manage_photo_identities", Status: 200, Args: []v2Arg{
		req("photo_id"), opt("cat_ids", nil), opt("unknown_cats", false), opt("version", nil)}},
	"admin/photo/delete": {Op: "admin/photo/delete", Legacy: "/v1/cats/photo/delete", Quota: 60, Fn: "@delete", Status: 200, Args: []v2Arg{
		req("photo_id"), opt("cat_id", nil)}},
	"admin/cover": {Op: "admin/cover", Legacy: "/v1/admin/cover", Quota: 240, Fn: "save_cat_cover", Status: 200, Large: true, Args: []v2Arg{
		req("cat_id"), req("image")}},
}

func mimiMethodError(w http.ResponseWriter, path string) {
	op := strings.TrimPrefix(path, mimiPrefix)
	if _, ok := v2Routes[op]; ok {
		replyJSON(w, 405, map[string]any{"ok": false, "error": map[string]any{
			"code": "method_not_allowed", "message": "仅支持 POST"}}, [2]string{"Allow", "POST"})
		return
	}
	replyJSON(w, 404, map[string]any{"ok": false, "error": map[string]any{
		"code": "route_not_found", "message": "接口不存在"}})
}

// ---------------------------------------------------------------------------
// Validation
// ---------------------------------------------------------------------------

func matchRe(pattern *regexp.Regexp, v any) bool {
	s, ok := v.(string)
	return ok && pattern.MatchString(s)
}

func isBool(v any) bool { _, ok := v.(bool); return ok }

func strictInt(v any) (int64, bool) {
	n, ok := v.(json.Number)
	if !ok {
		return 0, false
	}
	s := string(n)
	if strings.ContainsAny(s, ".eE") {
		return 0, false
	}
	i, err := strconv.ParseInt(s, 10, 64)
	if err != nil {
		return 0, false
	}
	return i, true
}

func numValue(v any) (float64, bool) {
	n, ok := v.(json.Number)
	if !ok {
		return 0, false
	}
	f, err := n.Float64()
	if err != nil {
		return 0, false
	}
	return f, true
}

func validMark(v any, identity bool) bool {
	m, ok := v.(map[string]any)
	if !ok {
		return false
	}
	for k := range m {
		if k != "x" && k != "y" && !(identity && k == "cat_id") {
			return false
		}
	}
	x, xHas := m["x"]
	y, yHas := m["y"]
	xNil := !xHas || x == nil
	yNil := !yHas || y == nil
	if xNil && yNil {
		// pass
	} else if !xNil && !yNil {
		fx, okx := numValue(x)
		fy, oky := numValue(y)
		if !okx || !oky || fx < 0 || fx > 1 || fy < 0 || fy > 1 {
			return false
		}
	} else {
		return false
	}
	if identity && !matchRe(reMimiCat, m["cat_id"]) {
		return false
	}
	return true
}

func validKnown(v any) bool {
	m, ok := v.(map[string]any)
	if !ok {
		return false
	}
	for cat, itemRaw := range m {
		if !reMimiCat.MatchString(cat) {
			return false
		}
		item, ok := itemRaw.([]any)
		if !ok || len(item) != 2 {
			return false
		}
		rev, ok := item[0].(string)
		if !ok || !(rev == "" || reMimiItemRev.MatchString(rev)) {
			return false
		}
		n, ok := strictInt(item[1])
		if !ok || n < 0 || n > 2147483647 {
			return false
		}
	}
	return true
}

var (
	v2Kinds        = map[string]bool{"overview": true, "photo": true, "note": true, "appeal": true}
	v2Votes        = map[string]bool{"yes": true, "no": true, "skip": true}
	v2Actions      = map[string]bool{"create": true, "update": true}
	v2TargetTypes  = map[string]bool{"cat": true, "photo": true, "note": true}
	v2ReasonTypes  = map[string]bool{"name": true, "photo": true, "status": true, "duplicate": true, "copyright": true, "other": true}
	v2States       = map[string]bool{"": true, "campus": true, "adopted": true, "missing": true, "pending": true, "deceased": true}
	v2StringLimits = map[string]int{"cat_name": 60, "name": 60, "text": 1200, "note": 1200, "caption": 120,
		"detail": 800, "contact": 120, "suggest_name": 60, "code": 7}
)

// validateV2 ports mimi_native_api.validate. It returns token + argument map
// with defaults applied.
func validateV2(op string, spec *v2Route, data map[string]any) (string, map[string]any, error) {
	if data == nil {
		return "", nil, apierr.Invalid("body")
	}
	token, ok := data["token"].(string)
	if !ok || !reMimiDevice.MatchString(token) {
		return "", nil, apierr.New(401, "device_token_required", "device_token_required", "需要有效的设备凭据")
	}
	allowed := map[string]bool{"token": true}
	args := map[string]any{}
	for _, a := range spec.Args {
		allowed[a.Key] = true
		if a.Required {
			if _, present := data[a.Key]; !present {
				return "", nil, apierr.Invalid("body")
			}
		} else {
			args[a.Key] = a.Def
		}
	}
	for k := range data {
		if !allowed[k] {
			return "", nil, apierr.Invalid("body")
		}
	}
	for k, v := range data {
		if k == "token" {
			continue
		}
		args[k] = v
		switch {
		case k == "cat_id" || k == "target_id":
			emptyAllowed := k == "cat_id" && (op == "photos" || op == "admin/cat") && v == ""
			nullAllowed := k == "cat_id" && (op == "appeals" || op == "admin/photo/delete") && v == nil
			if !emptyAllowed && !nullAllowed && !matchRe(reMimiCat, v) {
				return "", nil, apierr.Invalid(k)
			}
		case k == "sightings_cat_id":
			if v != nil && !matchRe(reMimiCat, v) {
				return "", nil, apierr.Invalid(k)
			}
		case k == "photo_id" || k == "task_id" || k == "ticket" || k == "legacy_token" || k == "before" || k == "cursor" || k == "revision" || k == "version" || k == "sightings_version":
			if (k == "before" || k == "cursor" || k == "revision" || k == "version" || k == "sightings_version") && v == nil {
				continue
			}
			if (k == "revision" || k == "version") && v == "" && op != "admin/photo/identities" {
				continue
			}
			if k == "legacy_token" && v == "" {
				continue
			}
			var pattern *regexp.Regexp
			switch k {
			case "before":
				pattern = reMimiCursor
			case "cursor":
				s, ok := v.(string)
				if !ok || !sightingCursorPattern.MatchString(s) {
					return "", nil, apierr.Invalid(k)
				}
				continue
			case "sightings_version":
				s, ok := v.(string)
				if !ok || !sightingVersionPattern.MatchString(s) {
					return "", nil, apierr.Invalid(k)
				}
				continue
			case "revision":
				pattern = reMimiRev
			case "ticket":
				pattern = reMimiTicket
			case "legacy_token":
				pattern = reMimiDevice
			case "version":
				if op == "admin/photo/identities" {
					pattern = reMimiItemRev
				} else {
					pattern = reMimiRev
				}
			default:
				pattern = reMimiID
			}
			if !matchRe(pattern, v) {
				return "", nil, apierr.Invalid(k)
			}
		case k == "raw" || k == "direct" || k == "unknown_cats" || k == "cancel" || k == "liked":
			if !isBool(v) {
				return "", nil, apierr.Invalid(k)
			}
		case k == "limit" || k == "offset" || k == "votes":
			n, ok := strictInt(v)
			lo, hi := int64(0), int64(0)
			switch k {
			case "limit":
				lo, hi = 1, 100
			case "offset":
				lo, hi = 0, 2147483647
			case "votes":
				lo, hi = 1, 1
			}
			if !ok || n < lo || n > hi {
				return "", nil, apierr.Invalid(k)
			}
		case (k == "cover_ids" || k == "cat_ids" || k == "viewed") && v != nil:
			list, ok := v.([]any)
			if !ok {
				return "", nil, apierr.Invalid(k)
			}
			var pattern *regexp.Regexp
			lo, hi := 0, 0
			switch k {
			case "cover_ids":
				pattern, lo, hi = reMimiCat, 1, 24
			case "cat_ids":
				pattern, lo, hi = reMimiCat, 1, 8
			case "viewed":
				pattern, lo, hi = reMimiID, 0, 100
			}
			if len(list) < lo || len(list) > hi {
				return "", nil, apierr.Invalid(k)
			}
			seen := map[string]struct{}{}
			for _, item := range list {
				if !matchRe(pattern, item) {
					return "", nil, apierr.Invalid(k)
				}
				s := item.(string)
				if _, dup := seen[s]; dup {
					return "", nil, apierr.Invalid(k)
				}
				seen[s] = struct{}{}
			}
		case (k == "mark" || k == "marks") && (v != nil || k == "mark"):
			if k == "mark" {
				if !validMark(v, false) {
					return "", nil, apierr.Invalid(k)
				}
			} else {
				list, ok := v.([]any)
				if !ok || len(list) > 8 {
					return "", nil, apierr.Invalid(k)
				}
				for _, item := range list {
					if !validMark(item, true) {
						return "", nil, apierr.Invalid(k)
					}
				}
			}
		case k == "known":
			if !validKnown(v) {
				return "", nil, apierr.Invalid(k)
			}
		case k == "sighting":
			if v != nil {
				parsed, ok := parseSighting(v, nil)
				if !ok {
					return "", nil, apierr.Invalid(k)
				}
				args["parsed_sighting"] = parsed
			}
		case k == "note" && v == nil:
			continue
		case hasStringLimit(k):
			s, ok := v.(string)
			if !ok || utf8.RuneCountInString(s) > v2StringLimits[k] {
				return "", nil, apierr.Invalid(k)
			}
			if k == "code" && s != "" && !reMimiCode.MatchString(s) {
				return "", nil, apierr.Invalid(k)
			}
		case k == "kind" || k == "vote" || k == "action" || k == "target_type" || k == "reason_type" || k == "status" || k == "suggest_status":
			s, ok := v.(string)
			var choices map[string]bool
			switch k {
			case "kind":
				choices = v2Kinds
			case "vote":
				choices = v2Votes
			case "action":
				choices = v2Actions
			case "target_type":
				choices = v2TargetTypes
			case "reason_type":
				choices = v2ReasonTypes
			default:
				choices = v2States
			}
			if !ok || !choices[s] {
				return "", nil, apierr.Invalid(k)
			}
		case k == "image":
			if !matchRe(reMimiImage, v) {
				return "", nil, apierr.Invalid(k)
			}
		}
	}

	if op == "device" {
		legacy, _ := args["legacy_token"].(string)
		if legacy != "" {
			if legacy == token || args["identity_migration"] != cats.IdentityMigrationProtocol {
				return "", nil, apierr.Invalid("identity_migration")
			}
		} else if _, has := data["identity_migration"]; has {
			return "", nil, apierr.Invalid("legacy_token")
		}
	}
	if op == "gallery" && args["before"] != nil && !matchRe(reMimiRev, args["revision"]) {
		return "", nil, apierr.Invalid("revision")
	}
	if op == "admin/cat" {
		if args["action"] == "update" {
			if s, _ := args["cat_id"].(string); s == "" {
				return "", nil, apierr.Invalid("cat_id")
			}
		}
		if args["action"] == "create" {
			name, _ := args["name"].(string)
			if strings.TrimSpace(name) == "" {
				return "", nil, apierr.Invalid("name")
			}
		}
	}
	if op == "admin/photo/identities" && args["cat_ids"] != nil && !matchRe(reMimiItemRev, args["version"]) {
		return "", nil, apierr.Invalid("version")
	}
	return token, args, nil
}

func hasStringLimit(k string) bool {
	_, ok := v2StringLimits[k]
	return ok
}

// ---------------------------------------------------------------------------
// Response normalization (mimi_native_api.public_values)
// ---------------------------------------------------------------------------

func publicValues(v any) any {
	switch t := v.(type) {
	case []any:
		out := make([]any, len(t))
		for i, item := range t {
			out[i] = publicValues(item)
		}
		return out
	case []map[string]any:
		out := make([]any, len(t))
		for i, item := range t {
			out[i] = publicValues(item)
		}
		return out
	case map[string]any:
		out := make(map[string]any, len(t))
		for k, item := range t {
			if k == "created_at" || k == "reviewed_at" || k == "updated_at" {
				if s, ok := item.(string); ok {
					if norm := apputil.NormalizeTimestamp(s); norm != nil {
						out[k] = *norm
					} else {
						out[k] = nil
					}
				} else {
					out[k] = nil
				}
				continue
			}
			out[k] = publicValues(item)
		}
		return out
	}
	return v
}

// ---------------------------------------------------------------------------
// v2 dispatch
// ---------------------------------------------------------------------------

func mapV2Error(op string, err error) *apierr.Error {
	var ae *apierr.Error
	if errors.As(err, &ae) {
		switch {
		case ae.Reason == "direct forbidden" && op == "photos":
			return apierr.New(403, "forbidden", ae.Reason, "需要有效管理员身份")
		case ae.Reason == "photo" && v2PhotoOps[op]:
			return apierr.New(404, "resource_not_found", ae.Reason, "未找到请求的资源")
		case ae.Reason == "task" && op == "review/references":
			return apierr.New(404, "resource_not_found", ae.Reason, "未找到请求的资源")
		case ae.Reason == "cat" && op == "detail":
			return apierr.New(404, "resource_not_found", ae.Reason, "未找到猫咪档案")
		}
		return ae
	}
	if database.IsBusy(err) {
		return apierr.New(503, "temporarily_unavailable", "busy", "数据库繁忙，请稍后再试")
	}
	if errors.Is(err, media.ErrBusy) {
		return apierr.New(503, "temporarily_unavailable", "media_busy", "图片处理繁忙，请稍后再试")
	}
	if errors.Is(err, context.DeadlineExceeded) {
		return apierr.New(503, "temporarily_unavailable", "timeout", "请求超时，请稍后再试")
	}
	return nil // unexpected: caller logs and returns 500
}

var v2PhotoOps = map[string]bool{
	"photo/original": true, "photo/preview": true, "photo/like": true, "photo/tag": true,
	"admin/photo/identities": true, "admin/photo/delete": true,
}

func (s *Server) handleMimi(w http.ResponseWriter, r *http.Request) {
	op := strings.TrimPrefix(r.URL.Path, mimiPrefix)
	spec, ok := v2Routes[op]
	if !ok {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(404, "route_not_found", "route_not_found", "接口不存在"))
		return
	}
	ctx := r.Context()
	pkg := r.Header.Get("X-NYNU-Package")
	kotlin := auth.ClientIsKotlin(pkg)
	minVer, gerr := s.upd.GatingStrict(kotlin)
	if gerr != nil {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(503, "temporarily_unavailable", "manifest", "服务配置暂不可用"))
		return
	}
	if minVer > 0 {
		verHeader := r.Header.Get("X-NYNU-Version")
		okVersion := reMimiDigits.MatchString(verHeader)
		var vnum int64
		if okVersion {
			vnum, _ = strconv.ParseInt(verHeader, 10, 64)
		}
		if !okVersion || vnum < minVer {
			drainBody(r, maxBodyDrain)
			v2Error(w, apierr.UpgradeRequired(int(minVer)))
			return
		}
	}
	if s.limited(r, spec.Quota, spec.Legacy) {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.RateLimited())
		return
	}
	mt, _, mErr := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if mErr != nil || mt != "application/json" {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(415, "unsupported_media_type", "content_type", "需要 application/json"))
		return
	}
	rawLen := r.Header.Get("Content-Length")
	if !reMimiDigits.MatchString(rawLen) {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(400, "invalid_request", "length", "需要有效的 JSON 请求体"))
		return
	}
	size, _ := strconv.ParseInt(rawLen, 10, 64)
	if size <= 0 || r.ContentLength != size {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(400, "invalid_request", "length", "需要有效的 JSON 请求体"))
		return
	}
	limit := int64(mimiJSONMax)
	if spec.Large {
		limit = mimiUploadMax
		if op == "photos" || op == "admin/cover" {
			limit = mimiPhotoUploadMax
		}
	}
	if size > limit {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(413, "payload_too_large", "size", "请求体超过大小上限"))
		return
	}
	if spec.Large {
		release, ok := s.acquireUpload()
		if !ok {
			drainBody(r, maxBodyDrain)
			v2Error(w, apierr.New(503, "temporarily_unavailable", "media_busy", "图片处理繁忙，请稍后再试"))
			return
		}
		defer release()
	}
	body := make([]byte, size)
	if _, err := io.ReadFull(r.Body, body); err != nil {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(400, "invalid_request", "body", "请求参数或目标无效"))
		return
	}
	val, err := decodeJSONStrict(body)
	if err != nil {
		if errors.Is(err, errDuplicateKey) {
			v2Error(w, apierr.Invalid("body"))
		} else {
			v2Error(w, apierr.New(400, "invalid_request", "json", "请求参数或目标无效"))
		}
		return
	}
	data, ok := asObject(val)
	if !ok {
		v2Error(w, apierr.Invalid("body"))
		return
	}
	token, args, verr := validateV2(op, spec, data)
	if verr != nil {
		var ae *apierr.Error
		if errors.As(verr, &ae) {
			s.logger.Warn("v2 validation rejected", "request_id", RequestIDFrom(ctx), "op", op, "code", ae.Code, "reason", ae.Reason)
			v2Error(w, ae)
		} else {
			v2Error(w, apierr.InvalidBody())
		}
		return
	}
	channel := r.Header.Get("X-NYNU-Channel")
	clientPkg, clientChannel := auth.ClientMetadata(pkg, channel)
	if op == "photos" {
		key := r.Header.Get("Idempotency-Key")
		if key != "" {
			if !uploadKey(key) {
				v2Error(w, apierr.Invalid("idempotency_key"))
				return
			}
			principal := "v2:" + auth.DeviceHash(token)
			digest, derr := v2UploadRequestDigest(args)
			if derr != nil {
				s.logger.Error("idempotency digest failed", "request_id", RequestIDFrom(ctx), "error", derr)
				v2Error(w, apierr.New(500, "internal_error", "internal", "请求暂时无法处理"))
				return
			}
			release := s.lockIdempotency(principal + "\x00" + key)
			defer release()
			res, status, found, rerr := s.readIdempotency(ctx, principal, key, digest)
			if rerr != nil {
				var ae *apierr.Error
				if errors.As(rerr, &ae) {
					v2Error(w, ae)
				} else {
					s.logger.Error("idempotency lookup failed", "request_id", RequestIDFrom(ctx), "error", rerr)
					v2Error(w, apierr.New(500, "internal_error", "internal", "请求暂时无法处理"))
				}
				return
			}
			if found {
				if status < 200 || status > 299 {
					status = 202
				}
				v2OK(w, status, publicValues(res))
				return
			}
			args["idempotency_principal"] = principal
			args["idempotency_key"] = key
			args["idempotency_sha"] = digest
		}
	}
	res, mediaPath, derr := s.dispatchV2(ctx, op, spec, token, args, clientPkg, clientChannel)
	if derr != nil {
		mapped := mapV2Error(op, derr)
		if mapped == nil {
			s.logger.Error("v2 handler error", "request_id", RequestIDFrom(ctx), "op", op, "error", derr)
			v2Error(w, apierr.New(500, "internal_error", "internal", "请求暂时无法处理"))
			return
		}
		s.logger.Warn("v2 handler rejected", "request_id", RequestIDFrom(ctx), "op", op, "code", mapped.Code, "reason", mapped.Reason)
		v2Error(w, mapped)
		return
	}
	if mediaPath != "" {
		s.servePrivateMedia(w, mediaPath)
		return
	}
	if c, ok := res["conflict"].(bool); ok && c {
		v2Error(w, apierr.New(409, "revision_conflict", "revision_conflict", "数据已更新，请重新读取"))
		return
	}
	v2OK(w, spec.Status, publicValues(res))
}

func (s *Server) dispatchV2(ctx context.Context, op string, spec *v2Route, token string, args map[string]any, pkg, channel string) (map[string]any, string, error) {
	str := func(key string) string {
		v, _ := args[key].(string)
		return v
	}
	switch spec.Fn {
	case "@catalog":
		var covers map[string]bool
		if list, ok := args["cover_ids"].([]any); ok && args["cover_ids"] != nil {
			covers = map[string]bool{}
			for _, item := range list {
				covers[item.(string)] = true
			}
		}
		res, err := s.cats.Catalog(ctx, token, nil, false, covers, nil)
		return res, "", err
	case "@detail":
		res, err := s.cats.Detail(ctx, token, str("cat_id"))
		return res, "", err
	case "@gallery":
		var before *string
		if v, ok := args["before"].(string); ok {
			before = &v
		}
		limit := 6
		if v, ok := strictInt(args["limit"]); ok {
			limit = int(v)
		}
		res, err := s.cats.Gallery(ctx, token, str("cat_id"), before, limit, args["revision"], true)
		if err != nil {
			return nil, "", err
		}
		appendFlag, _ := res["append"].(bool)
		res["reset"] = before != nil && !appendFlag
		return res, "", nil
	case "@delete":
		hasCat := args["cat_id"] != nil
		res, err := s.cats.DeletePhoto(ctx, token, str("photo_id"), hasCat, args["cat_id"], false)
		return res, "", err
	case "@original", "@preview":
		var path string
		var err error
		if spec.Fn == "@original" {
			path, err = s.cats.OriginalMediaPath(ctx, token, str("photo_id"))
		} else {
			path, err = s.cats.PreviewMediaPath(ctx, token, str("photo_id"))
		}
		return nil, path, err
	}
	switch op {
	case "device":
		code := str("code")
		legacy := str("legacy_token")
		if legacy != "" {
			var out map[string]any
			err := s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
				dev, err := s.cats.TransferIdentity(ctx, tx, auth.DeviceHash(legacy), auth.DeviceHash(token), code)
				if err != nil {
					return err
				}
				if pkg != "" || channel != "" {
					if _, err := tx.ExecContext(ctx,
						"UPDATE devices SET client_package=CASE WHEN ?<>'' THEN ? ELSE client_package END, "+
							"client_channel=CASE WHEN ?<>'' THEN ? ELSE client_channel END WHERE device_hash=?",
						pkg, pkg, channel, channel, auth.DeviceHash(token)); err != nil {
						return err
					}
				}
				out = map[string]any{"code": dev.Code, "role": dev.Role, "status": dev.Status, "identity_migrated": true, "photo_upload_idempotency": true}
				return nil
			})
			return out, "", err
		}
		dev, err := s.cats.RegisterDevice(ctx, token, code, "", pkg, channel)
		if err != nil {
			return nil, "", err
		}
		return map[string]any{"code": dev.Code, "role": dev.Role, "status": dev.Status, "photo_upload_idempotency": true}, "", nil
	case "photos":
		raw, _ := args["raw"].(bool)
		direct, _ := args["direct"].(bool)
		unknown, _ := args["unknown_cats"].(bool)
		var marks any
		if args["marks"] != nil {
			marks = args["marks"]
		}
		parsedSighting, _ := args["parsed_sighting"].(*cats.SightingInput)
		res, err := s.cats.SavePhoto(ctx, cats.SavePhotoInput{
			Token: token, CatID: str("cat_id"), CatName: str("cat_name"), Image: str("image"),
			Caption: str("caption"), Raw: raw, Direct: direct, Marks: marks, UnknownCats: unknown, StrictDirect: true,
			Sighting:             parsedSighting,
			IdempotencyPrincipal: str("idempotency_principal"), IdempotencyKey: str("idempotency_key"),
			IdempotencySHA: str("idempotency_sha"),
		})
		return res, "", err
	case "sightings":
		dev, err := s.cats.AuthReadDevice(ctx, token, pkg, channel)
		if err != nil {
			return nil, "", err
		}
		if dev.Status != "active" {
			return nil, "", apierr.Forbidden("device blocked")
		}
		limit := 20
		if n, ok := strictInt(args["limit"]); ok {
			limit = int(n)
		}
		cursor, _ := args["cursor"].(string)
		version, _ := args["sightings_version"].(string)
		res, err := s.cats.PublicSightingsPage(ctx, str("cat_id"), limit, cursor, version)
		return res, "", err
	case "updates":
		knownRaw, _ := args["known"].(map[string]any)
		if knownRaw == nil {
			// `known` is optional and defaults to {} (contract); do not panic on omission.
			knownRaw = map[string]any{}
		}
		known := make(map[string]cats.KnownEntry, len(knownRaw))
		for cat, item := range knownRaw {
			list := item.([]any)
			rev, _ := list[0].(string)
			n, _ := strictInt(list[1])
			known[cat] = cats.KnownEntry{Revision: rev, Count: n}
		}
		var versionPtr *string
		if v, ok := args["version"].(string); ok {
			versionPtr = &v
		}
		res, err := s.cats.Catalog(ctx, token, known, true, nil, versionPtr)
		if err != nil {
			return nil, "", err
		}
		if cid, ok := args["sightings_cat_id"]; ok && cid != nil {
			catID, _ := cid.(string)
			version, verr := s.cats.PublicSightingsVersion(ctx, catID)
			if verr != nil {
				return nil, "", verr
			}
			res["sightings_version"] = version
		}
		return res, "", nil
	case "ranking":
		res, err := s.cats.Ranking(ctx, token)
		return res, "", err
	case "vote":
		cancel, _ := args["cancel"].(bool)
		res, err := s.cats.Vote(ctx, token, str("cat_id"), str("cat_name"), cancel)
		return res, "", err
	case "photo/like":
		liked := args["liked"].(bool)
		res, err := s.cats.SetLike(ctx, token, str("photo_id"), &liked)
		return res, "", err
	case "submissions":
		res, err := s.cats.MySubmissions(ctx, token)
		return res, "", err
	case "photo/cancel":
		res, err := s.cats.CancelSubmission(ctx, token, str("photo_id"))
		return res, "", err
	case "photo/tag":
		mark := args["mark"]
		if mark == nil {
			mark = map[string]any{}
		}
		res, err := s.cats.SuggestPhotoTag(ctx, token, str("photo_id"), str("cat_id"), mark)
		return res, "", err
	case "note":
		res, err := s.cats.SaveNoteRevision(ctx, token, str("cat_id"), str("cat_name"), args["text"])
		return res, "", err
	case "appeals":
		res, err := s.cats.SaveAppeal(ctx, cats.AppealInput{
			Token: token, TargetType: str("target_type"), TargetID: str("target_id"),
			ReasonType: str("reason_type"), Detail: str("detail"), Contact: str("contact"),
			SuggestName: str("suggest_name"), SuggestStatus: str("suggest_status"), CatID: args["cat_id"],
		})
		return res, "", err
	case "appeals/cancel":
		res, err := s.cats.CancelAppeal(ctx, token, str("ticket"))
		return res, "", err
	case "review/next":
		res, err := s.cats.NextReview(ctx, cats.ReviewInput{Token: token, Kind: args["kind"], Viewed: args["viewed"]})
		return res, "", err
	case "review/references":
		res, err := s.cats.ReviewReferences(ctx, token, str("task_id"), args["offset"])
		return res, "", err
	case "review/vote":
		res, err := s.cats.VoteReview(ctx, token, str("task_id"), str("vote"))
		return res, "", err
	case "admin/cat":
		res, err := s.cats.AdminCat(ctx, token, str("action"), str("cat_id"), str("name"), str("status"), args["note"])
		return res, "", err
	case "admin/photo/identities":
		var catIDs []string
		if list, ok := args["cat_ids"].([]any); ok && args["cat_ids"] != nil {
			catIDs = make([]string, 0, len(list))
			for _, item := range list {
				catIDs = append(catIDs, item.(string))
			}
		}
		var version *string
		if v, ok := args["version"].(string); ok {
			version = &v
		}
		unknown, _ := args["unknown_cats"].(bool)
		res, err := s.cats.ManagePhotoIdentities(ctx, token, str("photo_id"), catIDs, unknown, version)
		return res, "", err
	case "admin/cover":
		res, err := s.cats.SaveCover(ctx, token, str("cat_id"), str("image"))
		return res, "", err
	}
	return nil, "", apierr.New(500, "internal_error", "unrouted", "请求暂时无法处理")
}

// servePrivateMedia streams a private original/preview file the way
// mimi_native_api.PrivateMedia + asset_reply do.
func (s *Server) servePrivateMedia(w http.ResponseWriter, path string) {
	f, err := openPrivateMedia(path)
	if err != nil {
		v2Error(w, apierr.New(404, "resource_not_found", "photo", "未找到请求的资源"))
		return
	}
	defer f.Close()
	h := w.Header()
	h.Set("Content-Type", f.mime)
	h.Set("Content-Length", strconv.FormatInt(f.size, 10))
	h.Set("Cache-Control", "private, no-store")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Content-Security-Policy", "default-src 'none'")
	w.WriteHeader(200)
	_, _ = io.CopyN(w, f.file, f.size)
}

type privateMedia struct {
	file *os.File
	size int64
	mime string
}

func (p *privateMedia) Close() error { return p.file.Close() }

func openPrivateMedia(path string) (*privateMedia, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	info, err := f.Stat()
	if err != nil || !info.Mode().IsRegular() || info.Size() <= 0 || info.Size() > 8*1024*1024 {
		f.Close()
		return nil, media.ErrInvalidImage
	}
	head := make([]byte, 12)
	n, _ := f.Read(head)
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		f.Close()
		return nil, err
	}
	return &privateMedia{file: f, size: info.Size(), mime: media.SniffMime(head[:n])}, nil
}
