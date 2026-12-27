package httpapi

import (
	"net/http"

	"nynu-campus/server-go/internal/cats"
)

func (s *Server) v1ReviewReferences(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

func (s *Server) v1SaveAppeal(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 202, res)
}

func (s *Server) v1CancelAppeal(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
	if data == nil {
		v1Error(w, 400)
		return
	}
	res, err := s.cats.CancelAppeal(ctx, v1StrLoose(data, "token", ""), v1StrLoose(data, "ticket", ""))
	if err != nil {
		s.v1Failure(w, r, route, err)
		return
	}
	replyJSON(w, 200, res)
}

func (s *Server) v1NextReview(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}

func (s *Server) v1ReviewVote(w http.ResponseWriter, r *http.Request, route string, data map[string]any) {
	ctx := r.Context()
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
	replyJSON(w, 200, res)
}
