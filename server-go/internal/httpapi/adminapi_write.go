package httpapi

import (
	"net/http"
)

func (s *Server) adminAPIWrite(w http.ResponseWriter, r *http.Request, parts []string) {
	if len(parts) == 0 {
		adminAPIErr(w, 404, "not_found", "route not found")
		return
	}
	switch {
	case parts[0] == "hot" && r.Method == http.MethodPost:
		s.adminHotWrite(w, r, parts)
	case parts[0] == "cats" && len(parts) == 1 && r.Method == http.MethodPost:
		s.adminCreateCat(w, r)
	case parts[0] == "cats" && len(parts) == 2 && r.Method == http.MethodPatch:
		s.adminUpdateCat(w, r, parts[1])
	case parts[0] == "cats" && len(parts) == 3 && parts[2] == "cover" && r.Method == http.MethodPost:
		s.adminSetCatCover(w, r, parts[1])
	case parts[0] == "photos" && len(parts) == 2 && parts[1] == "upload" && r.Method == http.MethodPost:
		s.adminUploadPhoto(w, r)
	case parts[0] == "photos" && len(parts) == 3 && parts[2] == "action" && r.Method == http.MethodPost:
		s.adminPhotoAction(w, r, parts[1])
	case parts[0] == "photos" && len(parts) == 3 && parts[2] == "tags" && r.Method == http.MethodPost:
		s.adminPhotoTags(w, r, parts[1])
	case parts[0] == "photos" && len(parts) == 3 && parts[2] == "sighting" && r.Method == http.MethodPatch:
		s.adminPatchSighting(w, r, parts[1])
	case parts[0] == "devices" && len(parts) == 3 && parts[2] == "action" && r.Method == http.MethodPost:
		s.adminDeviceAction(w, r, parts[1])
	case parts[0] == "feedback" && len(parts) == 3 && parts[2] == "resolve" && r.Method == http.MethodPost:
		s.adminResolveFeedback(w, r, parts[1])
	case parts[0] == "courses" && len(parts) == 3 && parts[2] == "review" && r.Method == http.MethodPost:
		s.adminReviewCourse(w, r, parts[1])
	case parts[0] == "appeals" && len(parts) == 3 && parts[2] == "cancel" && r.Method == http.MethodPost:
		s.adminCancelAppeal(w, r, parts[1])
	case parts[0] == "appeals" && len(parts) == 3 && parts[2] == "reject" && r.Method == http.MethodPost:
		s.adminRejectAppeal(w, r, parts[1])
	case parts[0] == "update" && len(parts) == 2 && r.Method == http.MethodPost:
		switch parts[1] {
		case "stage":
			s.adminOTAStage(w, r)
		case "publish":
			s.adminOTAPublish(w, r)
		case "rollback":
			s.adminOTARollback(w, r)
		default:
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case parts[0] == "map" && len(parts) == 4 && parts[1] == "packs" && r.Method == http.MethodPost:
		switch parts[3] {
		case "stage":
			s.adminMapStage(w, r, parts[2])
		case "publish":
			s.adminMapPublish(w, r, parts[2])
		case "rollback":
			s.adminMapRollback(w, r, parts[2])
		default:
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case parts[0] == "ops" && len(parts) >= 3 && r.Method == http.MethodPost:
		s.adminOpsAction(w, r, parts[1:])
	default:
		adminAPIErr(w, 404, "not_found", "route not found")
	}
}
