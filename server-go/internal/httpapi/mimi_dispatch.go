package httpapi

import (
	"context"
	"database/sql"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/cats"
)

// ---------------------------------------------------------------------------
// v2 dispatch
// ---------------------------------------------------------------------------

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
