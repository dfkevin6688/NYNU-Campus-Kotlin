package httpapi

import (
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"io"
	"net/http"
	"strings"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/cats"
)

func adminUploadRequestDigest(catIDs []string, group bool, caption string, sighting *cats.SightingInput, image []byte) (string, error) {
	sum := sha256.Sum256(image)
	ids := append([]string(nil), catIDs...)
	payload := map[string]any{
		"cat_ids":     ids,
		"group_photo": group || len(catIDs) > 1,
		"caption":     caption,
		"image":       "sha256:" + hex.EncodeToString(sum[:]),
		"sighting":    canonicalSightingDigest(sighting),
	}
	return requestDigest(payload)
}

func (s *Server) adminUploadPhoto(w http.ResponseWriter, r *http.Request) {
	release, ok := s.acquireUpload()
	if !ok {
		adminAPIErr(w, 503, "busy", "media queue busy")
		return
	}
	defer release()
	mr, err := r.MultipartReader()
	if err != nil {
		adminAPIErr(w, 400, "invalid_multipart", "multipart/form-data required")
		return
	}
	var catsList []string
	group := false
	caption := ""
	var image []byte
	sightingPresent := false
	sightingRaw := ""
	for {
		part, err := mr.NextPart()
		if errors.Is(err, io.EOF) {
			break
		}
		if err != nil {
			adminAPIErr(w, 400, "invalid_multipart", "invalid multipart body")
			return
		}
		name := strings.TrimSuffix(part.FormName(), "[]")
		switch name {
		case "cat_ids", "cat_id":
			b, _ := io.ReadAll(io.LimitReader(part, 4096))
			for _, v := range strings.Split(string(b), ",") {
				if v = strings.TrimSpace(v); v != "" {
					catsList = append(catsList, v)
				}
			}
		case "group_photo":
			b, _ := io.ReadAll(io.LimitReader(part, 64))
			v := strings.ToLower(strings.TrimSpace(string(b)))
			group = v == "1" || v == "true"
		case "caption":
			b, _ := io.ReadAll(io.LimitReader(part, 4096))
			caption = strings.TrimSpace(string(b))
			if runes := []rune(caption); len(runes) > 120 {
				caption = string(runes[:120])
			}
		case "sighting":
			b, _ := io.ReadAll(io.LimitReader(part, 64*1024))
			sightingPresent = true
			sightingRaw = string(b)
		case "image":
			b, err := io.ReadAll(io.LimitReader(part, 4*1024*1024+1))
			if err != nil || len(b) == 0 {
				adminAPIErr(w, 400, "invalid_image", "image required")
				return
			}
			if len(b) > 4*1024*1024 {
				adminAPIErr(w, 413, "payload_too_large", "image exceeds 4MiB")
				return
			}
			image = b
		}
	}
	if len(catsList) < 1 || len(catsList) > 8 {
		adminAPIErr(w, 400, "invalid_cat_ids", "cat_ids must contain 1..8 ids")
		return
	}
	seen := map[string]bool{}
	for _, id := range catsList {
		if !adminValidCatID(id) || seen[id] {
			adminAPIErr(w, 400, "invalid_cat_ids", "invalid cat_ids")
			return
		}
		seen[id] = true
	}
	if len(image) == 0 {
		adminAPIErr(w, 400, "invalid_image", "image required")
		return
	}
	var sighting *cats.SightingInput
	if sightingPresent {
		val, derr := decodeJSONStrict([]byte(sightingRaw))
		if derr != nil {
			adminAPIErr(w, 400, "invalid_sighting", "invalid sighting JSON")
			return
		}
		parsed, pok := parseSighting(val, nil)
		if !pok {
			adminAPIErr(w, 400, "invalid_sighting", "invalid sighting")
			return
		}
		sighting = parsed
	}
	key := r.Header.Get("Idempotency-Key")
	if key != "" && !uploadKey(key) {
		adminAPIErr(w, 400, "invalid_request", "invalid Idempotency-Key")
		return
	}
	ctx := r.Context()
	rows, err := adminRows(ctx, s, "SELECT cat_id, name FROM cats WHERE cat_id IN ("+strings.TrimRight(strings.Repeat("?,", len(catsList)), ",")+")", stringSliceToAny(catsList)...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "cat lookup failed")
		return
	}
	if len(rows) != len(catsList) {
		adminAPIErr(w, 400, "unknown_cat", "cat not found")
		return
	}
	names := map[string]string{}
	for _, row := range rows {
		names[adminStr(row, "cat_id")] = adminStr(row, "name")
	}
	sum := sha256.Sum256(image)
	digest := hex.EncodeToString(sum[:])

	ident, _ := ctx.Value(adminIdentityKey{}).(adminIdentity)
	principal := "admin:" + ident.Username
	requestSHA := ""
	if key != "" {
		var derr error
		requestSHA, derr = adminUploadRequestDigest(catsList, group, caption, sighting, image)
		if derr != nil {
			adminAPIErr(w, 500, "internal_error", "digest failed")
			return
		}
		unlock := s.lockIdempotency(principal + "\x00" + key)
		defer unlock()
		res, status, found, rerr := s.readIdempotency(ctx, principal, key, requestSHA)
		if rerr != nil {
			var ae *apierr.Error
			if errors.As(rerr, &ae) {
				adminAPIErr(w, ae.Status, ae.Code, ae.Message)
			} else {
				adminAPIErr(w, 500, "internal_error", "idempotency lookup failed")
			}
			return
		}
		if found {
			if status < 200 || status > 299 {
				status = 201
			}
			adminAPIJSON(w, status, res)
			return
		}
	}

	// Legacy requests without a key or structured sighting keep image dedup.
	if key == "" && sighting == nil {
		existing, _ := adminRows(ctx, s, "SELECT photo_id FROM cat_photos WHERE original_sha256=? AND status!='cancelled' LIMIT 1", digest)
		if len(existing) > 0 {
			pid := adminStr(existing[0], "photo_id")
			adminAPIJSON(w, 200, map[string]any{"photo_id": pid, "status": "approved", "deduplicated": true})
			return
		}
	}
	dataURL := "data:image/jpeg;base64," + base64.StdEncoding.EncodeToString(image)
	save := map[string]any{
		"cat_id": catsList[0], "cat_name": names[catsList[0]], "image": dataURL, "status": "campus",
		"admin_upload": true, "cat_ids": catsList, "group_photo": group,
	}
	if caption != "" {
		save["caption"] = caption
	}
	if sighting != nil {
		save["sighting"] = sighting
	}
	if key != "" {
		save["idempotency_principal"] = principal
		save["idempotency_key"] = key
		save["idempotency_sha"] = requestSHA
	}
	res, err := s.cats.SaveImportPhoto(ctx, save)
	if err != nil {
		var ae *apierr.Error
		if errors.As(err, &ae) && ae.Status == 400 {
			adminAPIErr(w, 400, "upload_failed", ae.Message)
		} else {
			adminAPIErr(w, 400, "upload_failed", err.Error())
		}
		return
	}
	pid := adminStr(res, "photo_id")
	s.adminAudit(r, "photos.upload", map[string]any{"photo_id": pid, "sha256": digest})
	adminAPIJSON(w, 201, res)
}

func stringSliceToAny(in []string) []any {
	out := make([]any, 0, len(in))
	for _, v := range in {
		out = append(out, v)
	}
	return out
}
