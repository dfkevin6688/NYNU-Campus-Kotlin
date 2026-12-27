package httpapi

import (
	"net/http"

	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/cats"
)

func (s *Server) v1RegisterDevice(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, map[string]any{"code": dev.Code, "role": dev.Role, "status": dev.Status})
}

func (s *Server) v1Gallery(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

func (s *Server) v1Catalog(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

func (s *Server) v1Ranking(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	res, err := s.cats.Ranking(ctx, v1StrLoose(data, "token", ""))
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, res)
}

func (s *Server) v1CatVote(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

func (s *Server) v1CatalogUpdates(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

func (s *Server) v1CatNote(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 202, res)
}
