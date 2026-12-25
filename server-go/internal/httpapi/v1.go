package httpapi

import (
	"context"
	"database/sql"
	"errors"
	"io"
	"mime"
	"net/http"
	"strconv"
	"strings"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/cats"
	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/media"
	"nynu-campus/server-go/internal/statistics"
	"nynu-campus/server-go/internal/update"
)

const invalidSentinel = "\x00invalid"

type v1RouteMeta struct {
	Quota   int
	MaxSize int64
}

const (
	size24k  = 24000
	size32k  = 32768
	size4m   = 4 * 1024 * 1024
	size2_5m = 2560 * 1024
	size7m   = 7 * 1024 * 1024
)

// v1UploadRoutes are gated by the bounded in-flight upload semaphore before
// the request body is allocated.
var v1UploadRoutes = map[string]bool{
	"/v1/cats/photos": true, "/v1/admin/cover": true,
	"/v1/admin/import": true, "/v1/admin/preview": true, "/v1/suggestions": true,
}

var v1Routes = map[string]v1RouteMeta{
	"/v1/stats":                  {40, size24k},
	"/v1/feedback":               {40, size24k},
	"/v1/suggestions":            {24, size4m},
	"/v1/suggestions/cancel":     {24, size24k},
	"/v1/suggestions/mine":       {60, size24k},
	"/v1/error-report":           {20, size32k},
	"/v1/device":                 {40, size24k},
	"/v1/cats/photos":            {12, size2_5m},
	"/v1/cats/submissions":       {60, size24k},
	"/v1/cats/photo/cancel":      {24, size24k},
	"/v1/cats/note":              {30, size24k},
	"/v1/cats/catalog":           {120, size24k},
	"/v1/cats/updates":           {120, size24k},
	"/v1/cats/photo":             {240, size24k},
	"/v1/cats/preview":           {240, size24k},
	"/v1/cats/photo/delete":      {60, size24k},
	"/v1/cats/like":              {120, size24k},
	"/v1/cats/gallery":           {60, size24k},
	"/v1/appeals":                {24, size24k},
	"/v1/appeals/cancel":         {24, size24k},
	"/v1/review/next":            {40, size24k},
	"/v1/review/vote":            {120, size24k},
	"/v1/cats/photo/tag":         {40, size24k},
	"/v1/admin/photo/identities": {40, size24k},
	"/v1/admin/import":           {2000, size7m},
	"/v1/admin/preview":          {2000, size7m},
	"/v1/admin/cover":            {240, size2_5m},
	"/v1/cats/ranking":           {120, size24k},
	"/v1/cats/vote":              {60, size24k},
	"/v1/admin/cat":              {60, size24k},
	"/v1/reviews/references":     {60, size24k},
}

var adminFormRoutes = map[string]v1RouteMeta{
	"/admin/review":         {120, size24k},
	"/admin/device":         {40, size24k},
	"/admin/appeals/cancel": {40, size24k},
	"/admin/appeals/reject": {40, size24k},
	"/admin/cat":            {60, size24k},
	"/admin/photo":          {60, size24k},
	"/admin/map/rollback":   {30, size24k},
}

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

func (s *Server) v1Post(w http.ResponseWriter, r *http.Request) {
	if isDesktopAdminToken(r) && strings.HasPrefix(r.URL.Path, "/v1/") &&
		r.URL.Path != "/v1/admin/import" && r.URL.Path != "/v1/admin/preview" {
		adminAPIErr(w, 403, "permission_denied", "Use the desktop admin API")
		return
	}
	route := r.URL.Path
	ctx := r.Context()
	clHeader := r.Header.Get("Content-Length")
	var size int64
	if clHeader != "" {
		n, err := strconv.ParseInt(strings.TrimSpace(clHeader), 10, 64)
		if err != nil || n < 0 {
			v1Error(w, 400)
			return
		}
		size = n
	}
	meta, known := v1Routes[route]
	if !known {
		if fm, ok := adminFormRoutes[route]; ok {
			meta = fm
		} else {
			drainBody(r, maxBodyDrain)
			v1Error(w, 404)
			return
		}
	}
	if !s.v1VersionAllowed(w, r, route) {
		return
	}
	if !s.cfg.RateLimitDisabled && s.limited(r, meta.Quota, r.URL.Path) {
		drainBody(r, maxBodyDrain)
		v1Error(w, 429)
		return
	}
	if size <= 0 || size > meta.MaxSize {
		drainBody(r, maxBodyDrain)
		v1Error(w, 413)
		return
	}
	if _, isForm := adminFormRoutes[route]; isForm {
		s.v1AdminForm(w, r, route, size)
		return
	}
	if v1UploadRoutes[route] {
		release, ok := s.acquireUpload()
		if !ok {
			drainBody(r, maxBodyDrain)
			v1Error(w, 503)
			return
		}
		defer release()
	}
	mt, _, merr := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if merr != nil || mt != "application/json" {
		drainBody(r, maxBodyDrain)
		v1Error(w, 415)
		return
	}
	body := make([]byte, size)
	if _, err := io.ReadFull(r.Body, body); err != nil {
		drainBody(r, maxBodyDrain)
		v1Error(w, 400)
		return
	}
	val, err := decodeJSONLoose(body)
	if err != nil {
		v1Error(w, 400)
		return
	}
	data, _ := val.(map[string]any)

	reply := func(status int, payload any) { replyJSON(w, status, payload) }

	switch route {
	case "/v1/stats":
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
		reply(200, out)

	case "/v1/feedback":
		if data == nil {
			v1Error(w, 400)
			return
		}
		if err := s.fb.SaveCourseFeedback(ctx, data); err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(202, map[string]any{"accepted": true})

	case "/v1/suggestions":
		if data == nil {
			v1Error(w, 400)
			return
		}
		if err := s.fb.SaveSuggestion(ctx, data); err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(202, map[string]any{"accepted": true})

	case "/v1/suggestions/cancel":
		res, err := s.fb.CancelSuggestion(ctx, data)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/suggestions/mine":
		res, err := s.fb.ListSuggestions(ctx, data)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/error-report":
		res, err := s.fb.SaveErrorReport(ctx, data)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/device":
		if data == nil {
			v1Error(w, 400)
			return
		}
		pkg, channel := auth.ClientMetadata(r.Header.Get("X-NYNU-Package"), r.Header.Get("X-NYNU-Channel"))
		dev, err := s.cats.RegisterDevice(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "code", ""),
			v1StrStrict(data, "legacy_token", ""), pkg, channel)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, map[string]any{"code": dev.Code, "role": dev.Role, "status": dev.Status})

	case "/v1/cats/photos":
		if data == nil {
			v1Error(w, 400)
			return
		}
		rawFlag, _ := data["raw"].(bool)
		directFlag, _ := data["direct"].(bool)
		unknownFlag, _ := data["unknown_cats"].(bool)
		var marks any
		if v, ok := data["marks"]; ok && v != nil {
			marks = v
		}
		res, err := s.cats.SavePhoto(ctx, cats.SavePhotoInput{
			Token: v1StrLoose(data, "token", ""), CatID: v1StrLoose(data, "cat_id", ""),
			CatName: v1StrLoose(data, "cat_name", ""), Image: data["image"],
			Caption: data["caption"], Raw: rawFlag, Direct: directFlag, Marks: marks,
			UnknownCats: unknownFlag,
		})
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(202, res)

	case "/v1/cats/submissions":
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.MySubmissions(ctx, v1StrLoose(data, "token", ""))
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/photo/cancel":
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.CancelSubmission(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""))
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/admin/cat":
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.AdminCat(ctx, v1StrLoose(data, "token", ""), v1StrStrict(data, "action", ""),
			v1StrLoose(data, "cat_id", ""), v1StrLoose(data, "name", ""), v1StrStrict(data, "status", ""), data["note"])
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/reviews/references":
		if data == nil {
			v1Error(w, 400)
			return
		}
		var offset any = int64(0)
		if v, ok := data["offset"]; ok {
			offset = v
		}
		res, err := s.cats.ReviewReferences(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "task_id", ""), offset)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/admin/import":
		if !s.requireAdmin(w, r) {
			return
		}
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.SaveImportPhoto(ctx, data)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(201, res)

	case "/v1/admin/preview":
		if !s.requireAdmin(w, r) {
			return
		}
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.SaveImportPreview(ctx, data)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(201, res)

	case "/v1/admin/cover":
		if data == nil {
			v1Error(w, 400)
			return
		}
		imgAny := any("")
		if v, ok := data["image"]; ok {
			imgAny = v
		}
		res, err := s.cats.SaveCover(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "cat_id", ""), imgAny)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/gallery":
		if data == nil {
			v1Error(w, 400)
			return
		}
		var before *string
		if v, ok := data["before"]; ok && v != nil {
			bs, isStr := v.(string)
			if !isStr {
				v1Error(w, 400)
				return
			}
			before = &bs
		}
		limit := int64(6)
		if v, ok := data["limit"]; ok {
			n, okInt := strictInt(v)
			if !okInt {
				v1Error(w, 400)
				return
			}
			limit = n
		}
		if limit < 1 || limit > 24 {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.Gallery(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "cat_id", ""),
			before, int(limit), data["revision"], false)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/catalog":
		if data == nil {
			v1Error(w, 400)
			return
		}
		var coverSet map[string]bool
		if v, ok := data["cover_ids"]; ok && v != nil {
			list, isList := v.([]any)
			if !isList || len(list) < 1 || len(list) > 24 {
				v1Error(w, 400)
				return
			}
			coverSet = map[string]bool{}
			for _, item := range list {
				s0, isStr := item.(string)
				if !isStr || !reCatID.MatchString(s0) {
					v1Error(w, 400)
					return
				}
				coverSet[s0] = true
			}
		}
		res, err := s.cats.Catalog(ctx, v1StrLoose(data, "token", ""), nil, false, coverSet, nil)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/ranking":
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.Ranking(ctx, v1StrLoose(data, "token", ""))
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/vote":
		if data == nil {
			v1Error(w, 400)
			return
		}
		votes := int64(1)
		if v, ok := data["votes"]; ok {
			n, okInt := strictInt(v)
			if !okInt {
				v1Error(w, 400)
				return
			}
			votes = n
		}
		if votes != 1 {
			v1Error(w, 400)
			return
		}
		cancelFlag, _ := data["cancel"].(bool)
		res, err := s.cats.Vote(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "cat_id", ""),
			v1StrLoose(data, "cat_name", ""), cancelFlag)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/updates":
		if data == nil {
			v1Error(w, 400)
			return
		}
		known := map[string]cats.KnownEntry{}
		if v, ok := data["known"]; ok {
			obj, isObj := v.(map[string]any)
			if !isObj {
				v1Error(w, 400)
				return
			}
			for cat, rawItem := range obj {
				item, isList := rawItem.([]any)
				if !reCatID.MatchString(cat) || !isList || len(item) != 2 {
					v1Error(w, 400)
					return
				}
				rev, isStr := item[0].(string)
				if !isStr || !(rev == "" || reRev24.MatchString(rev)) {
					v1Error(w, 400)
					return
				}
				n, okInt := strictInt(item[1])
				if !okInt || n < 0 {
					v1Error(w, 400)
					return
				}
				known[cat] = cats.KnownEntry{Revision: rev, Count: n}
			}
		}
		var versionPtr *string
		if v, ok := data["version"].(string); ok {
			versionPtr = &v
		}
		res, err := s.cats.Catalog(ctx, v1StrLoose(data, "token", ""), known, true, nil, versionPtr)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/photo":
		if data == nil {
			v1Error(w, 400)
			return
		}
		path, err := s.cats.OriginalMediaPath(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""))
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, map[string]any{"image": media.FileDataURL(path)})

	case "/v1/cats/preview":
		if data == nil {
			v1Error(w, 400)
			return
		}
		path, err := s.cats.PreviewMediaPath(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""))
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, map[string]any{"image": media.WebPDataURL(path)})

	case "/v1/admin/photo/identities":
		if data == nil {
			v1Error(w, 400)
			return
		}
		var catIDs []string
		if v, ok := data["cat_ids"]; ok && v != nil {
			list, isList := v.([]any)
			if !isList {
				v1Error(w, 400)
				return
			}
			catIDs = make([]string, 0, len(list))
			for _, item := range list {
				s0, isStr := item.(string)
				if !isStr {
					v1Error(w, 400)
					return
				}
				catIDs = append(catIDs, s0)
			}
		}
		var version *string
		if v, ok := data["version"].(string); ok {
			version = &v
		}
		unknownFlag, _ := data["unknown_cats"].(bool)
		res, err := s.cats.ManagePhotoIdentities(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""),
			catIDs, unknownFlag, version)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/photo/tag":
		if data == nil {
			v1Error(w, 400)
			return
		}
		var mark any = map[string]any{}
		if v, ok := data["mark"]; ok {
			mark = v
		}
		res, err := s.cats.SuggestPhotoTag(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""),
			v1StrLoose(data, "cat_id", ""), mark)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(202, res)

	case "/v1/cats/photo/delete":
		if data == nil {
			v1Error(w, 400)
			return
		}
		catRaw, hasCat := data["cat_id"]
		if catRaw == nil {
			hasCat = false
		}
		res, err := s.cats.DeletePhoto(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""), hasCat, catRaw, false)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/like":
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.SetLike(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""), nil)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/cats/note":
		if data == nil {
			v1Error(w, 400)
			return
		}
		textAny := any("")
		if v, ok := data["text"]; ok {
			textAny = v
		}
		res, err := s.cats.SaveNoteRevision(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "cat_id", ""),
			v1StrLoose(data, "cat_name", ""), textAny)
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(202, res)

	case "/v1/appeals":
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.SaveAppeal(ctx, cats.AppealInput{
			Token: v1StrLoose(data, "token", ""), TargetType: v1StrStrict(data, "target_type", ""),
			TargetID: v1StrLoose(data, "target_id", ""), ReasonType: v1StrStrict(data, "reason_type", ""),
			Detail: pyStrOrEmpty(data["detail"]), Contact: pyStrOrEmpty(data["contact"]),
			SuggestName: pyStrOrEmpty(data["suggest_name"]), SuggestStatus: pyStrOrEmpty(data["suggest_status"]),
			CatID: data["cat_id"],
		})
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(202, res)

	case "/v1/appeals/cancel":
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.CancelAppeal(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "ticket", ""))
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/review/next":
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.NextReview(ctx, cats.ReviewInput{
			Token: v1StrLoose(data, "token", ""), Kind: data["kind"], Viewed: data["viewed"],
		})
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	case "/v1/review/vote":
		if data == nil {
			v1Error(w, 400)
			return
		}
		res, err := s.cats.VoteReview(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "task_id", ""),
			v1StrStrict(data, "vote", ""))
		if err != nil {
			s.v1Failure(w, r, route, err)
			return
		}
		reply(200, res)

	default:
		v1Error(w, 404)
	}
}

// v1AdminForm handles POST /admin/review, /admin/device, /admin/appeals/cancel, /admin/appeals/reject.
func (s *Server) v1AdminForm(w http.ResponseWriter, r *http.Request, route string, size int64) {
	ctx := r.Context()
	if !s.requireAdmin(w, r) {
		return
	}
	if s.cfg.PublicOrigin.Host == "" {
		v1Error(w, 400)
		return
	}
	if !s.cfg.OriginAllowed(r.Header.Get("Origin")) {
		v1Error(w, 403)
		return
	}
	body := make([]byte, size)
	if _, err := io.ReadFull(r.Body, body); err != nil {
		v1Error(w, 400)
		return
	}
	form := parseForm(body)
	switch route {
	case "/admin/review":
		loc, err := s.admin.HandleReview(ctx, form)
		if err != nil {
			if database.IsBusy(err) {
				v1Error(w, 503)
			} else {
				v1Error(w, 400)
			}
			return
		}
		writeRaw(w, 303, "application/json; charset=utf-8", nil, [][2]string{{"Location", loc}}, DefaultCSP)
	case "/admin/device":
		loc := s.admin.HandleDevice(ctx, form)
		writeRaw(w, 303, "application/json; charset=utf-8", nil, [][2]string{{"Location", loc}}, DefaultCSP)
	case "/admin/appeals/cancel":
		s.admin.HandleAppealCancel(ctx, form)
		writeRaw(w, 303, "application/json; charset=utf-8", nil, [][2]string{{"Location", "../appeals"}}, DefaultCSP)
	case "/admin/appeals/reject":
		s.admin.HandleAppealReject(ctx, form)
		writeRaw(w, 303, "application/json; charset=utf-8", nil, [][2]string{{"Location", "../appeals"}}, DefaultCSP)
	case "/admin/cat":
		loc := s.admin.HandleCatPost(ctx, form)
		writeRaw(w, 303, "application/json; charset=utf-8", nil, [][2]string{{"Location", loc}}, DefaultCSP)
	case "/admin/photo":
		loc := s.admin.HandlePhotoPost(ctx, form)
		writeRaw(w, 303, "application/json; charset=utf-8", nil, [][2]string{{"Location", loc}}, DefaultCSP)
	case "/admin/map/rollback":
		loc := s.admin.HandleMapPackRollback(form)
		writeRaw(w, 303, "application/json; charset=utf-8", nil, [][2]string{{"Location", loc}}, DefaultCSP)
	}
}

func parseForm(body []byte) map[string][]string {
	values, err := parseQueryForm(string(body))
	if err != nil {
		return map[string][]string{}
	}
	return values
}

func headerWritten(w http.ResponseWriter) bool {
	if sw, ok := w.(*statusWriter); ok {
		return sw.wrote
	}
	return false
}
