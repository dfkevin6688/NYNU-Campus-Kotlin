package httpapi

import (
	"encoding/json"
	"regexp"
	"strconv"
	"strings"
	"unicode/utf8"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/cats"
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
