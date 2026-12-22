package httpapi

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"io"
	"net/http"
	"strings"
)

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
	var cats []string
	group := false
	caption := ""
	var image []byte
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
					cats = append(cats, v)
				}
			}
		case "group_photo":
			b, _ := io.ReadAll(io.LimitReader(part, 64))
			v := strings.ToLower(strings.TrimSpace(string(b)))
			group = v == "1" || v == "true"
		case "caption":
			b, _ := io.ReadAll(io.LimitReader(part, 1024))
			caption = strings.TrimSpace(string(b))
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
	if len(cats) < 1 || len(cats) > 8 {
		adminAPIErr(w, 400, "invalid_cat_ids", "cat_ids must contain 1..8 ids")
		return
	}
	seen := map[string]bool{}
	for _, id := range cats {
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
	ctx := r.Context()
	rows, err := adminRows(ctx, s, "SELECT cat_id, name FROM cats WHERE cat_id IN ("+strings.TrimRight(strings.Repeat("?,", len(cats)), ",")+")", stringSliceToAny(cats)...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "cat lookup failed")
		return
	}
	if len(rows) != len(cats) {
		adminAPIErr(w, 400, "unknown_cat", "cat not found")
		return
	}
	names := map[string]string{}
	for _, row := range rows {
		names[adminStr(row, "cat_id")] = adminStr(row, "name")
	}
	sum := sha256.Sum256(image)
	digest := hex.EncodeToString(sum[:])
	existing, _ := adminRows(ctx, s, "SELECT photo_id FROM cat_photos WHERE original_sha256=? AND status!='cancelled' LIMIT 1", digest)
	if len(existing) > 0 {
		pid := adminStr(existing[0], "photo_id")
		adminAPIJSON(w, 200, map[string]any{"photo_id": pid, "status": "approved", "deduplicated": true})
		return
	}
	dataURL := "data:image/jpeg;base64," + base64.StdEncoding.EncodeToString(image)
	res, err := s.cats.SaveImportPhoto(ctx, map[string]any{
		"cat_id": cats[0], "cat_name": names[cats[0]], "image": dataURL, "status": "campus",
	})
	if err != nil {
		adminAPIErr(w, 400, "upload_failed", err.Error())
		return
	}
	pid := adminStr(res, "photo_id")
	if caption != "" && len([]rune(caption)) <= 120 {
		_ = s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			_, err := tx.ExecContext(ctx, "UPDATE cat_photos SET caption=? WHERE photo_id=?", caption, pid)
			return err
		})
	}
	if len(cats) > 1 || group {
		_ = s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET group_photo=1 WHERE photo_id=?", pid); err != nil {
				return err
			}
			for _, cid := range cats {
				if cid == cats[0] {
					continue
				}
				if _, err := tx.ExecContext(ctx,
					"INSERT OR IGNORE INTO cat_photo_tags(tag_id,photo_id,cat_id,device_hash,status) VALUES (?,?,?,?,?)",
					adminRandomHex(16), pid, cid, "windows-admin", "approved"); err != nil {
					return err
				}
			}
			_, err := tx.ExecContext(ctx, "UPDATE catalog_state SET revision=revision+1 WHERE id=1")
			return err
		})
	}
	s.adminAudit(r, "photos.upload", map[string]any{"photo_id": pid, "sha256": digest})
	adminAPIJSON(w, 201, map[string]any{"photo_id": pid, "status": "approved", "deduplicated": false, "cat_ids": cats})
}

func stringSliceToAny(in []string) []any {
	out := make([]any, 0, len(in))
	for _, v := range in {
		out = append(out, v)
	}
	return out

}
