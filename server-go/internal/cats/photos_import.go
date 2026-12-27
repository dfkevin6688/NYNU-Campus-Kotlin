package cats

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/media"
	"os"
	"path/filepath"
	"strings"
)

func logCatChange(ctx context.Context, tx *sql.Tx, catID, field, oldValue, newValue, source, actor string) error {
	_, err := tx.ExecContext(ctx,
		"INSERT INTO cat_change_log(cat_id,field,old_value,new_value,source,actor,created_at) VALUES (?,?,?,?,?,?,?)",
		catID, field, oldValue, newValue, source, actor, apputil.IsoNow())
	return err
}

// ---------------------------------------------------------------------------
// Import (Basic-authenticated admin bulk tools)
// ---------------------------------------------------------------------------

func validPhotoStatus(v any) bool {
	s, ok := v.(string)
	if !ok {
		return false
	}
	switch s {
	case "campus", "adopted", "missing", "pending", "deceased":
		return true
	}
	return false
}

// SaveImportPhoto mirrors save_import_photo.
func (s *Service) SaveImportPhoto(ctx context.Context, data map[string]any) (map[string]any, error) {
	catID, _ := data["cat_id"].(string)
	if !auth.CatID.MatchString(catID) {
		return nil, invalid("cat")
	}
	catName, ok := data["cat_name"].(string)
	if !ok || strings.TrimSpace(catName) == "" {
		return nil, invalid("cat")
	}
	catName = trimmedTrunc(catName, 60)
	status := "campus"
	if validPhotoStatus(data["status"]) {
		status = data["status"].(string)
	}
	imageValue, ok := data["image"].(string)
	if !ok || !strings.HasPrefix(imageValue, "data:image/") {
		return nil, invalid("image")
	}
	if dataURLTooLarge(imageValue, maxImportBytes) {
		return nil, imageTooLargeErr("size", map[string]any{"field": "image", "max_bytes": maxImportBytes})
	}
	raw, ok := decodeDataURL(imageValue)
	if !ok {
		return nil, invalid("image")
	}
	if len(raw) < minImageBytes || len(raw) > maxImportBytes {
		return nil, imageTooLargeErr("size", map[string]any{"field": "image", "max_bytes": maxImportBytes})
	}
	photoID, _ := data["photo_id"].(string)
	if !idRe.MatchString(photoID) {
		photoID = apputil.RandomHex(16)
	}
	replace, _ := data["replace"].(bool)

	caption := "单猫确认压缩导入"
	adminUpload, _ := data["admin_upload"].(bool)
	if adminUpload {
		if v, ok := data["caption"].(string); ok {
			caption = truncRunesBytes(strings.TrimSpace(v), 120)
		}
	}
	var sighting *SightingInput
	if v, ok := data["sighting"].(*SightingInput); ok {
		sighting = v
	}
	if err := ValidateSightingInput(sighting); err != nil {
		return nil, err
	}
	var adminCats []string
	groupFlag := 0
	if adminUpload {
		if ids, ok := data["cat_ids"].([]string); ok && len(ids) > 0 {
			adminCats = ids
		} else {
			adminCats = []string{catID}
		}
		groupPhoto, _ := data["group_photo"].(bool)
		if groupPhoto || len(adminCats) > 1 {
			groupFlag = 1
		}
	}
	idemPrincipal, _ := data["idempotency_principal"].(string)
	idemKey, _ := data["idempotency_key"].(string)
	idemSHA, _ := data["idempotency_sha"].(string)

	// Fast pre-check before expensive work: nothing to do when the photo already exists.
	var out map[string]any
	precheckErr := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var one int
		err := tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photos WHERE photo_id=?", photoID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return nil
		}
		if err != nil {
			return err
		}
		if !replace {
			out = map[string]any{"photo_id": photoID, "status": "exists"}
			return nil
		}
		err = tx.QueryRowContext(ctx,
			"SELECT 1 FROM cat_photos p WHERE p.photo_id=? AND (p.group_photo OR EXISTS(SELECT 1 FROM cat_photo_tags t WHERE t.photo_id=p.photo_id))",
			photoID).Scan(&one)
		if err == nil {
			return invalid("photo has identity tags")
		}
		if !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		return nil
	})
	if precheckErr != nil {
		return nil, precheckErr
	}
	if out != nil {
		return out, nil
	}

	originalRaw, originalExt, thumbJPEG, perr := s.Media.ProcessImport(raw)
	if perr != nil {
		if errors.Is(perr, media.ErrDimensions) {
			return nil, imageTooLargeErr("image_too_large", map[string]any{"field": "image", "max_pixels": s.Media.MaxDecodePixels()})
		}
		return nil, invalid("image")
	}
	sourceID := photoID + "." + apputil.RandomHex(8)
	relOriginal := "original/" + sourceID + "." + originalExt
	relThumb := "thumb/" + sourceID + ".jpg"
	absOriginal := s.Media.Abs(relOriginal)
	absThumb := s.Media.Abs(relThumb)
	if err := os.MkdirAll(filepath.Dir(absOriginal), 0o755); err != nil {
		return nil, err
	}
	if err := os.MkdirAll(filepath.Dir(absThumb), 0o755); err != nil {
		return nil, err
	}
	origBytes := originalRaw
	if err := media.AtomicWriteFile(absOriginal, origBytes, 0o644); err != nil {
		return nil, err
	}
	thumbBytes := thumbJPEG
	if tv, ok := data["thumb"].(string); ok && strings.HasPrefix(tv, "data:image/jpeg") {
		if tr, ok := decodeDataURL(tv); ok && media.ValidateJPEG(tr, minImageBytes, 2*1024*1024) {
			thumbBytes = tr
		}
	}
	if err := media.AtomicWriteFile(absThumb, thumbBytes, 0o644); err != nil {
		s.removePhotoFiles(photoID, []string{absOriginal, absThumb})
		return nil, err
	}
	sum := sha256.Sum256(origBytes)
	origSHA := hex.EncodeToString(sum[:])
	viewRev, browseRev, aerr := s.Media.PhotoAssets(ctx, absOriginal, photoID, false)
	if aerr != nil {
		// View/browse are derived data; keep going with empty revisions like a cache miss would.
		viewRev, browseRev = "", ""
	}
	stamp := apputil.IsoNowMicro()
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var exists int
		err := tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photos WHERE photo_id=?", photoID).Scan(&exists)
		existsFlag := err == nil
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if existsFlag && !replace {
			out = map[string]any{"photo_id": photoID, "status": "exists"}
			return nil
		}
		if existsFlag {
			var one int
			err := tx.QueryRowContext(ctx,
				"SELECT 1 FROM cat_photos p WHERE p.photo_id=? AND (p.group_photo OR EXISTS(SELECT 1 FROM cat_photo_tags t WHERE t.photo_id=p.photo_id))",
				photoID).Scan(&one)
			if err == nil {
				return invalid("photo has identity tags")
			}
			if !errors.Is(err, sql.ErrNoRows) {
				return err
			}
		}
		if _, err := tx.ExecContext(ctx,
			"INSERT OR IGNORE INTO cats(cat_id,name,status,created_at) VALUES (?,?,?,?)",
			catID, catName, status, stamp); err != nil {
			return err
		}
		if existsFlag {
			if _, err := tx.ExecContext(ctx,
				`UPDATE cat_photos SET cat_id=?,original_path=?,thumb_path=?,caption=?,status='approved',reviewed_at=?,
				   thumb_revision=?,browse_revision=?,original_sha256=? WHERE photo_id=?`,
				catID, relOriginal, relThumb, caption, stamp, viewRev, browseRev, origSHA, photoID); err != nil {
				return err
			}
			out = map[string]any{"photo_id": photoID, "status": "replaced"}
			return nil
		}
		if adminUpload {
			for _, cid := range adminCats {
				var one int
				err := tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", cid).Scan(&one)
				if errors.Is(err, sql.ErrNoRows) {
					return invalid("cat")
				}
				if err != nil {
					return err
				}
			}
		}
		if _, err := tx.ExecContext(ctx,
			`INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,caption,status,created_at,
			   reviewed_at,thumb_revision,browse_revision,group_photo,original_sha256) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)`,
			photoID, catID, "bulk-import", relOriginal, relThumb, caption, "approved", stamp, stamp,
			viewRev, browseRev, groupFlag, origSHA); err != nil {
			return err
		}
		if sighting != nil {
			if err := WriteSighting(ctx, tx, photoID, sighting); err != nil {
				return err
			}
		}
		if adminUpload {
			if groupFlag == 1 {
				for _, cid := range adminCats {
					if _, err := tx.ExecContext(ctx,
						"INSERT INTO cat_photo_tags(tag_id,photo_id,cat_id,device_hash,status) VALUES (?,?,?,?,?)",
						apputil.RandomHex(16), photoID, cid, "windows-admin", "approved"); err != nil {
						return err
					}
				}
			}
			idsAny := make([]any, len(adminCats))
			for i, cid := range adminCats {
				idsAny[i] = cid
			}
			out = map[string]any{
				"photo_id": photoID, "status": "approved", "deduplicated": false, "cat_ids": idsAny,
			}
			if idemKey != "" {
				if err := SaveIdempotencyReceipt(ctx, tx, idemPrincipal, idemKey, idemSHA, 201, out); err != nil {
					return err
				}
			}
			return nil
		}
		out = map[string]any{"photo_id": photoID, "status": "approved"}
		return nil
	})
	if err != nil {
		s.removePhotoFiles(photoID, []string{absOriginal, absThumb})
		return nil, err
	}
	return out, nil
}

// SaveImportPreview mirrors save_import_preview.
func (s *Service) SaveImportPreview(ctx context.Context, data map[string]any) (map[string]any, error) {
	photoID, _ := data["photo_id"].(string)
	if !idRe.MatchString(photoID) {
		return nil, invalid("photo")
	}
	preview, ok := data["preview"].(string)
	if !ok || !strings.HasPrefix(preview, "data:image/jpeg") {
		return nil, invalid("preview")
	}
	previewRaw, ok := decodeDataURL(preview)
	if !ok || len(previewRaw) < minImageBytes || len(previewRaw) > 4*1024*1024 || !media.ValidateJPEG(previewRaw, minImageBytes, 4*1024*1024) {
		return nil, invalid("preview")
	}
	var thumbRaw []byte
	if tv, ok := data["thumb"].(string); ok && strings.HasPrefix(tv, "data:image/jpeg") {
		if tr, ok := decodeDataURL(tv); ok && media.ValidateJPEG(tr, minImageBytes, 2*1024*1024) {
			thumbRaw = tr
		}
	}
	// Check existence before doing heavy image work.
	err := s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var one int
		err := tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photos WHERE photo_id=? AND status='approved'", photoID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		return err
	})
	if err != nil {
		return nil, err
	}
	relThumb := "thumb/" + photoID + ".jpg"
	absThumb := s.Media.Abs(relThumb)
	writeData := thumbRaw
	if writeData == nil {
		if err := s.Media.Acquire(ctx); err != nil {
			return nil, err
		}
		var terr error
		writeData, terr = s.Media.ThumbFromPreview(previewRaw)
		s.Media.Release()
		if terr != nil {
			return nil, invalid("preview")
		}
	}
	if err := os.MkdirAll(filepath.Dir(absThumb), 0o755); err != nil {
		return nil, err
	}
	if err := media.AtomicWriteFile(absThumb, writeData, 0o644); err != nil {
		return nil, err
	}
	rev, verr := s.Media.VersionedAsset(ctx, absThumb, "view", photoID, false)
	if verr != nil {
		return nil, invalid("preview")
	}
	err = s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var one int
		err := tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photos WHERE photo_id=? AND status='approved'", photoID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		if err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx,
			"UPDATE cat_photos SET thumb_path=?, thumb_revision=? WHERE photo_id=?", relThumb, rev, photoID)
		return err
	})
	if err != nil {
		return nil, err
	}
	return map[string]any{"photo_id": photoID, "status": "preview"}, nil
}
