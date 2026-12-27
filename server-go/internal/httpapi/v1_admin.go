package httpapi

import (
	"io"
	"net/http"

	"nynu-campus/server-go/internal/database"
)

func (s *Server) v1AdminCat(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

func (s *Server) v1AdminImportPhoto(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 201, res)
}

func (s *Server) v1AdminImportPreview(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 201, res)
}

func (s *Server) v1AdminCover(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

func (s *Server) v1AdminPhotoIdentities(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

// v1AdminForm handles the form endpoints listed in adminFormRoutes.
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
