package httpapi

import (
	"net/http"
	"strings"
)

// adminRoute is one declarative admin API route. The table is the single source
// of truth for method/path dispatch (GET/HEAD and POST/PATCH); session,
// accounts and limited-role routes are authenticated before dispatch and are
// listed in adminSpecialRoutes instead.
//
// scripts/check_api_contract.py parses the literal {Method, "/admin/api/..."}
// entries below and compares them with the OpenAPI contract.
type adminRoute struct {
	Method  string
	Pattern string
	Handle  func(s *Server, w http.ResponseWriter, r *http.Request, params map[string]string)
}

var adminRoutes = []adminRoute{
	// GET / HEAD
	{http.MethodGet, "/admin/api/capabilities", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminGetCapabilities(w, r)
	}},
	{http.MethodGet, "/admin/api/summary", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetSummary(w, r) }},
	{http.MethodGet, "/admin/api/cats", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetCats(w, r) }},
	{http.MethodGet, "/admin/api/cats/{id}", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminGetCat(w, r, p["id"])
	}},
	{http.MethodGet, "/admin/api/cats/{id}/sightings", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminGetCatSightings(w, r, p["id"])
	}},
	{http.MethodGet, "/admin/api/photos", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetPhotos(w, r) }},
	{http.MethodGet, "/admin/api/photos/{id}", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminGetPhoto(w, r, p["id"])
	}},
	{http.MethodGet, "/admin/api/export/cats", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminExportCats(w, r) }},
	{http.MethodGet, "/admin/api/feedback", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminGetFeedbackList(w, r)
	}},
	{http.MethodGet, "/admin/api/feedback/{id}", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminGetFeedback(w, r, p["id"])
	}},
	{http.MethodGet, "/admin/api/devices", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetDevices(w, r) }},
	{http.MethodGet, "/admin/api/errors", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetErrors(w, r) }},
	{http.MethodGet, "/admin/api/reviews", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetReviews(w, r) }},
	{http.MethodGet, "/admin/api/appeals", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminGetList(w, r, "appeals")
	}},
	{http.MethodGet, "/admin/api/changes", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminGetList(w, r, "changes")
	}},
	{http.MethodGet, "/admin/api/courses", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetCourses(w, r) }},
	{http.MethodGet, "/admin/api/update/current", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminGetUpdate(w, r, "current")
	}},
	{http.MethodGet, "/admin/api/update/history", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminGetUpdate(w, r, "history")
	}},
	{http.MethodGet, "/admin/api/map/packs", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetMapPacks(w, r) }},
	{http.MethodGet, "/admin/api/map/packs/{kind}", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminGetMapPack(w, r, p["kind"])
	}},
	{http.MethodGet, "/admin/api/map/packs/{kind}/history", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminGetMapHistory(w, r, p["kind"])
	}},
	{http.MethodGet, "/admin/api/backups", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetBackups(w, r) }},
	{http.MethodGet, "/admin/api/hot/status", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminHotGet(w, r, []string{"hot", "status"})
	}},
	{http.MethodGet, "/admin/api/hot/hidden", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminHotGet(w, r, []string{"hot", "hidden"})
	}},
	{http.MethodGet, "/admin/api/ops/deployment", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminGetDeployment(w, r)
	}},
	{http.MethodGet, "/admin/api/ops/cert", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminGetCert(w, r) }},
	{http.MethodGet, "/admin/api/ops/health", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminGetOpsHealth(w, r)
	}},

	{http.MethodGet, "/admin/api/quiz/status", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminQuizStatus(w, r) }},
	// POST / PATCH
	{http.MethodPost, "/admin/api/quiz/stage", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminQuizStage(w, r) }},
	{http.MethodPost, "/admin/api/quiz/publish", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminQuizSwitch(w, r, false)
	}},
	{http.MethodPost, "/admin/api/quiz/rollback", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminQuizSwitch(w, r, true)
	}},
	{http.MethodPost, "/admin/api/hot/refresh", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminHotWrite(w, r, []string{"hot", "refresh"})
	}},
	{http.MethodPost, "/admin/api/hot/token", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminHotWrite(w, r, []string{"hot", "token"})
	}},
	{http.MethodPost, "/admin/api/hot/enabled", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminHotWrite(w, r, []string{"hot", "enabled"})
	}},
	{http.MethodPost, "/admin/api/hot/scope", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminHotWrite(w, r, []string{"hot", "scope"})
	}},
	{http.MethodPost, "/admin/api/hot/hidden", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminHotWrite(w, r, []string{"hot", "hidden"})
	}},
	{http.MethodPost, "/admin/api/cats", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminCreateCat(w, r) }},
	{http.MethodPatch, "/admin/api/cats/{id}", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminUpdateCat(w, r, p["id"])
	}},
	{http.MethodPost, "/admin/api/cats/{id}/cover", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminSetCatCover(w, r, p["id"])
	}},
	{http.MethodPost, "/admin/api/photos/upload", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminUploadPhoto(w, r) }},
	{http.MethodPost, "/admin/api/photos/{id}/action", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminPhotoAction(w, r, p["id"])
	}},
	{http.MethodPost, "/admin/api/photos/{id}/tags", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminPhotoTags(w, r, p["id"])
	}},
	{http.MethodPatch, "/admin/api/photos/{id}/sighting", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminPatchSighting(w, r, p["id"])
	}},
	{http.MethodPost, "/admin/api/devices/{code}/action", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminDeviceAction(w, r, p["code"])
	}},
	{http.MethodPost, "/admin/api/feedback/{id}/resolve", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminResolveFeedback(w, r, p["id"])
	}},
	{http.MethodPost, "/admin/api/courses/{id}/review", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminReviewCourse(w, r, p["id"])
	}},
	{http.MethodPost, "/admin/api/appeals/{id}/cancel", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminCancelAppeal(w, r, p["id"])
	}},
	{http.MethodPost, "/admin/api/appeals/{id}/reject", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminRejectAppeal(w, r, p["id"])
	}},
	{http.MethodPost, "/admin/api/update/stage", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminOTAStage(w, r) }},
	{http.MethodPost, "/admin/api/update/publish", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminOTAPublish(w, r) }},
	{http.MethodPost, "/admin/api/update/rollback", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) { s.adminOTARollback(w, r) }},
	{http.MethodPost, "/admin/api/map/packs/{kind}/stage", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminMapStage(w, r, p["kind"])
	}},
	{http.MethodPost, "/admin/api/map/packs/{kind}/publish", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminMapPublish(w, r, p["kind"])
	}},
	{http.MethodPost, "/admin/api/map/packs/{kind}/rollback", func(s *Server, w http.ResponseWriter, r *http.Request, p map[string]string) {
		s.adminMapRollback(w, r, p["kind"])
	}},
	{http.MethodPost, "/admin/api/ops/service/restart", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminOpsAction(w, r, []string{"service", "restart"})
	}},
	{http.MethodPost, "/admin/api/ops/nginx/reload", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminOpsAction(w, r, []string{"nginx", "reload"})
	}},
	{http.MethodPost, "/admin/api/ops/nginx/check", func(s *Server, w http.ResponseWriter, r *http.Request, _ map[string]string) {
		s.adminOpsAction(w, r, []string{"nginx", "check"})
	}},
}

// adminSpecialRoutes are handled in adminAPI before the generic table because
// they participate in login, session revocation or the limited-role branch.
var adminSpecialRoutes = []struct {
	Method  string
	Pattern string
}{
	{http.MethodPost, "/admin/api/session/login"},
	{http.MethodGet, "/admin/api/session"},
	{http.MethodPost, "/admin/api/session/logout"},
	{http.MethodGet, "/admin/api/accounts"},
	{http.MethodPost, "/admin/api/accounts"},
	{http.MethodPatch, "/admin/api/accounts/{username}"},
}

func matchAdminRoute(method, fullPath string) (adminRoute, map[string]string, bool) {
	if method == http.MethodHead {
		method = http.MethodGet
	}
	rest := strings.TrimPrefix(fullPath, "/admin/api/")
	rest = strings.TrimSuffix(rest, "/")
	if rest == "" || strings.HasPrefix(fullPath, "/admin/api/") == false {
		return adminRoute{}, nil, false
	}
	parts := strings.Split(rest, "/")
	for _, route := range adminRoutes {
		if route.Method != method {
			continue
		}
		patternParts := strings.Split(strings.TrimPrefix(route.Pattern, "/admin/api/"), "/")
		if len(patternParts) != len(parts) {
			continue
		}
		params := map[string]string{}
		ok := true
		for i, pp := range patternParts {
			if strings.HasPrefix(pp, "{") && strings.HasSuffix(pp, "}") {
				params[pp[1:len(pp)-1]] = parts[i]
				continue
			}
			if pp != parts[i] {
				ok = false
				break
			}
		}
		if ok {
			return route, params, true
		}
	}
	return adminRoute{}, nil, false
}

// adminPathKnown reports whether any method table entry matches the path, so
// the dispatcher can answer 405 instead of 404 for a wrong method.
func adminPathKnown(fullPath string) bool {
	rest := strings.TrimPrefix(fullPath, "/admin/api/")
	rest = strings.TrimSuffix(rest, "/")
	if rest == "" || !strings.HasPrefix(fullPath, "/admin/api/") {
		return false
	}
	parts := strings.Split(rest, "/")
	for _, route := range adminRoutes {
		patternParts := strings.Split(strings.TrimPrefix(route.Pattern, "/admin/api/"), "/")
		if len(patternParts) != len(parts) {
			continue
		}
		ok := true
		for i, pp := range patternParts {
			if strings.HasPrefix(pp, "{") && strings.HasSuffix(pp, "}") {
				continue
			}
			if pp != parts[i] {
				ok = false
				break
			}
		}
		if ok {
			return true
		}
	}
	return false
}

func (s *Server) dispatchAdminRoute(w http.ResponseWriter, r *http.Request) {
	route, params, ok := matchAdminRoute(r.Method, r.URL.Path)
	if !ok {
		if adminPathKnown(r.URL.Path) {
			adminAPIErr(w, http.StatusMethodNotAllowed, "method_not_allowed", "method not allowed")
			return
		}
		adminAPIErr(w, http.StatusNotFound, "not_found", "route not found")
		return
	}
	route.Handle(s, w, r, params)
}
