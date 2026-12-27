package httpapi

import (
	"net/http"

	"nynu-campus/server-go/internal/cats"
	"nynu-campus/server-go/internal/media"
)

func (s *Server) v1SavePhoto(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 202, res)
}

func (s *Server) v1MyPhotoSubmissions(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	res, err := s.cats.MySubmissions(ctx, v1StrLoose(data, "token", ""))
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, res)
}

func (s *Server) v1CancelPhotoSubmission(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	res, err := s.cats.CancelSubmission(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""))
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, res)
}

func (s *Server) v1OriginalPhoto(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	path, err := s.cats.OriginalMediaPath(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""))
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, map[string]any{"image": media.FileDataURL(path)})
}

func (s *Server) v1PreviewPhoto(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	path, err := s.cats.PreviewMediaPath(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""))
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, map[string]any{"image": media.WebPDataURL(path)})
}

func (s *Server) v1SuggestPhotoTag(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 202, res)
}

func (s *Server) v1DeletePhoto(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

func (s *Server) v1PhotoLike(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	res, err := s.cats.SetLike(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "photo_id", ""), nil)
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, res)
}
