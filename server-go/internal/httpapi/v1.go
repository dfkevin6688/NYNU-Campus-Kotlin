package httpapi

import (
	"io"
	"mime"
	"net/http"
	"strconv"
	"strings"
)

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

func (s *Server) v1Post(w http.ResponseWriter, r *http.Request) {
	if isDesktopAdminToken(r) && strings.HasPrefix(r.URL.Path, "/v1/") &&
		r.URL.Path != "/v1/admin/import" && r.URL.Path != "/v1/admin/preview" {
		adminAPIErr(w, 403, "permission_denied", "Use the desktop admin API")
		return
	}
	route := r.URL.Path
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

	switch route {
	case "/v1/stats":
		s.v1Stats(w, r, route, data)
	case "/v1/feedback":
		s.v1CourseFeedback(w, r, route, data)
	case "/v1/suggestions":
		s.v1Suggestion(w, r, route, data)
	case "/v1/suggestions/cancel":
		s.v1CancelSuggestion(w, r, route, data)
	case "/v1/suggestions/mine":
		s.v1MySuggestions(w, r, route, data)
	case "/v1/error-report":
		s.v1ErrorReport(w, r, route, data)
	case "/v1/device":
		s.v1RegisterDevice(w, r, route, data)
	case "/v1/cats/photos":
		s.v1SavePhoto(w, r, route, data)
	case "/v1/cats/submissions":
		s.v1MyPhotoSubmissions(w, r, route, data)
	case "/v1/cats/photo/cancel":
		s.v1CancelPhotoSubmission(w, r, route, data)
	case "/v1/admin/cat":
		s.v1AdminCat(w, r, route, data)
	case "/v1/reviews/references":
		s.v1ReviewReferences(w, r, route, data)
	case "/v1/admin/import":
		s.v1AdminImportPhoto(w, r, route, data)
	case "/v1/admin/preview":
		s.v1AdminImportPreview(w, r, route, data)
	case "/v1/admin/cover":
		s.v1AdminCover(w, r, route, data)
	case "/v1/cats/gallery":
		s.v1Gallery(w, r, route, data)
	case "/v1/cats/catalog":
		s.v1Catalog(w, r, route, data)
	case "/v1/cats/ranking":
		s.v1Ranking(w, r, route, data)
	case "/v1/cats/vote":
		s.v1CatVote(w, r, route, data)
	case "/v1/cats/updates":
		s.v1CatalogUpdates(w, r, route, data)
	case "/v1/cats/photo":
		s.v1OriginalPhoto(w, r, route, data)
	case "/v1/cats/preview":
		s.v1PreviewPhoto(w, r, route, data)
	case "/v1/admin/photo/identities":
		s.v1AdminPhotoIdentities(w, r, route, data)
	case "/v1/cats/photo/tag":
		s.v1SuggestPhotoTag(w, r, route, data)
	case "/v1/cats/photo/delete":
		s.v1DeletePhoto(w, r, route, data)
	case "/v1/cats/like":
		s.v1PhotoLike(w, r, route, data)
	case "/v1/cats/note":
		s.v1CatNote(w, r, route, data)
	case "/v1/appeals":
		s.v1SaveAppeal(w, r, route, data)
	case "/v1/appeals/cancel":
		s.v1CancelAppeal(w, r, route, data)
	case "/v1/review/next":
		s.v1NextReview(w, r, route, data)
	case "/v1/review/vote":
		s.v1ReviewVote(w, r, route, data)
	default:
		v1Error(w, 404)
	}
}
