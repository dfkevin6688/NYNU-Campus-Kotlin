package cats

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/media"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

const (
	// maxUploadBytes is the decoded raw-byte limit for a normal new Mimi photo
	// submission (Android 0.2.0 compresses to <=1MiB; 1.5MiB keeps headroom for
	// old clients while bounding decode/encode memory).
	maxUploadBytes = 1536 * 1024 // 1.5 MiB
	// maxImportBytes is the independent raw-byte limit for admin bulk import;
	// base64(4MiB) + JSON stays below the 7MiB HTTP body cap and Nginx 10m.
	maxImportBytes = 4 * 1024 * 1024
	minImageBytes  = 200
)

func dataURLTooLarge(value string, maxRaw int) bool {
	// "data:image/<subtype>;base64," prefix is shorter than 64 bytes; bound the
	// encoded payload before allocating/decoding the base64 bytes.
	return len(value) > 64+base64.StdEncoding.EncodedLen(maxRaw)
}

func imageTooLargeErr(reason string, detail map[string]any) error {
	e := apierr.New(400, "invalid_request", reason, "图片超过大小或像素上限")
	for k, v := range detail {
		e = e.WithDetail(k, v)
	}
	return e
}

type selectedMark struct {
	x, y *float64
	raw  map[string]any
}

// asNumber converts a JSON number (json.Number, float64, int) to float64.
// Booleans and strings are rejected, matching Python's type(v) in (int, float).
func asNumber(v any) (float64, bool) {
	switch n := v.(type) {
	case json.Number:
		f, err := n.Float64()
		if err != nil || math.IsNaN(f) || math.IsInf(f, 0) {
			return 0, false
		}
		return f, true
	case float64:
		if math.IsNaN(n) || math.IsInf(n, 0) {
			return 0, false
		}
		return n, true
	case int:
		return float64(n), true
	case int64:
		return float64(n), true
	}
	return 0, false
}

func asInt(v any) (int64, bool) {
	switch n := v.(type) {
	case json.Number:
		if strings.ContainsAny(string(n), ".eE") {
			return 0, false
		}
		i, err := n.Int64()
		if err != nil {
			return 0, false
		}
		return i, true
	case int:
		return int64(n), true
	case int64:
		return n, true
	}
	return 0, false
}

// photoMark mirrors photo_mark: returns (nil,nil) for an empty mark, otherwise
// both coordinates in [0,1].
func photoMark(mark any) (*float64, *float64, error) {
	m, ok := mark.(map[string]any)
	if !ok {
		return nil, nil, invalid("mark")
	}
	xv, xHas := m["x"]
	yv, yHas := m["y"]
	if (!xHas || xv == nil) && (!yHas || yv == nil) {
		return nil, nil, nil
	}
	x, xok := asNumber(xv)
	y, yok := asNumber(yv)
	if !xok || !yok || x < 0 || x > 1 || y < 0 || y > 1 {
		return nil, nil, invalid("mark position")
	}
	return &x, &y, nil
}

func addPhotoTag(ctx context.Context, tx *sql.Tx, photoID, catID, digest string, x, y *float64, approved bool) (string, error) {
	tagID := apputil.RandomHex(16)
	status := "pending"
	if approved {
		status = "approved"
	}
	var xv, yv any
	if x != nil {
		xv = *x
	}
	if y != nil {
		yv = *y
	}
	if _, err := tx.ExecContext(ctx,
		"INSERT INTO cat_photo_tags(tag_id,photo_id,cat_id,device_hash,status,x,y) VALUES (?,?,?,?,?,?,?)",
		tagID, photoID, catID, digest, status, xv, yv); err != nil {
		return "", err
	}
	if !approved {
		if _, err := tx.ExecContext(ctx,
			"INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,quorum,created_at) VALUES (?,?,?,?,?,?,?)",
			tagID, "tag", tagID, catID, "pending", 5, apputil.IsoNow()); err != nil {
			return "", err
		}
	}
	return tagID, nil
}

// photoFileCandidates lists existing candidate files belonging to a photo id.
func (s *Service) photoFileCandidates(photoID string, recorded []string) []string {
	base := filepath.Clean(s.Media.Dir)
	seen := map[string]struct{}{}
	var out []string
	add := func(p string) {
		p = filepath.Clean(p)
		if _, ok := seen[p]; ok {
			return
		}
		rel, err := filepath.Rel(base, p)
		if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
			return
		}
		seen[p] = struct{}{}
		out = append(out, p)
	}
	for _, value := range recorded {
		if value == "" {
			continue
		}
		if filepath.IsAbs(value) {
			add(value)
		} else {
			add(filepath.Join(base, filepath.FromSlash(value)))
		}
	}
	pattern := regexp.MustCompile(`^` + photoID + `(?:\.(?:[a-f0-9]{16}|[a-f0-9]{64}))?\.(?:jpg|jpeg|png|webp|gif)$`)
	folders := []string{"original", "thumb", "preview", "grid", "view", "browse", "pending/view", "pending/browse"}
	for _, name := range folders {
		entries, err := os.ReadDir(filepath.Join(base, filepath.FromSlash(name)))
		if err != nil {
			continue
		}
		for _, e := range entries {
			if !e.IsDir() && pattern.MatchString(e.Name()) {
				add(filepath.Join(base, filepath.FromSlash(name), e.Name()))
			}
		}
	}
	return out
}

// Failed imports can reuse a photo ID whose earlier source is still a cover.
// Limit rollback to the new attempt's explicit paths; never enumerate by ID.
// The write transaction serializes this check with cover publication.
func (s *Service) removePhotoFiles(photoID string, recorded []string) {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_ = s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for _, p := range recorded {
			rel := s.Media.Rel(p)
			if !strings.HasPrefix(filepath.Base(p), photoID+".") || (!strings.HasPrefix(rel, "original/") && !strings.HasPrefix(rel, "thumb/")) {
				continue
			}
			if !safeMediaFile(s.Media.Dir, p) {
				continue
			}
			var live int
			if err := tx.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM cats WHERE cover_path IN (?,?) UNION ALL SELECT 1 FROM cat_photos WHERE original_path IN (?,?) OR thumb_path IN (?,?))", rel, p, rel, p, rel, p).Scan(&live); err != nil {
				return err
			}
			if live == 0 {
				_ = os.Remove(p)
			}
		}
		return nil
	})
}

// SavePhotoInput carries validated raw inputs for SavePhoto.
type SavePhotoInput struct {
	Token                string
	CatID                any
	CatName              any
	Image                any
	Caption              any
	Raw                  bool
	Direct               bool
	Marks                any // nil or []any
	UnknownCats          bool
	StrictDirect         bool
	Sighting             *SightingInput
	IdempotencyPrincipal string
	IdempotencyKey       string
	IdempotencySHA       string
}

// SavePhoto mirrors save_cat_photo (v1 and v2 upload). Image decoding and asset
// generation happen outside the write transaction; the database write is a
// single short transaction that re-checks device permissions under the lock.
func (s *Service) SavePhoto(ctx context.Context, in SavePhotoInput) (map[string]any, error) {
	// --- lightweight input validation (no DB, no image work) ---
	catID := ""
	if v, ok := in.CatID.(string); ok && auth.CatID.MatchString(v) {
		catID = v
	}
	catName := ""
	if v, ok := in.CatName.(string); ok {
		catName = strings.TrimSpace(truncRunesBytes(strings.TrimSpace(v), 60))
	}
	if catID == "" && catName == "" {
		return nil, invalid("cat")
	}
	imageValue, ok := in.Image.(string)
	if !ok || !strings.HasPrefix(imageValue, "data:image/") {
		return nil, invalid("image")
	}
	if dataURLTooLarge(imageValue, maxUploadBytes) {
		return nil, imageTooLargeErr("size", map[string]any{"field": "image", "max_bytes": maxUploadBytes})
	}
	raw, ok := decodeDataURL(imageValue)
	if !ok {
		return nil, invalid("image")
	}
	if len(raw) < minImageBytes || len(raw) > maxUploadBytes {
		return nil, imageTooLargeErr("size", map[string]any{"field": "image", "max_bytes": maxUploadBytes})
	}

	// --- transaction 1: register device and check admission permissions ---
	digest := ""
	direct := false
	var marksList []any
	if in.Marks != nil {
		list, ok := in.Marks.([]any)
		if !ok || len(list) > 8 {
			return nil, invalid("photo marks")
		}
		marksList = list
	}
	selected := map[string]selectedMark{}
	group := false
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, in.Token, "", "", "", "")
		if err != nil {
			return err
		}
		if in.Direct && in.StrictDirect && (dev.Status != "active" || dev.Role != "admin") {
			return apierr.Forbidden("direct forbidden")
		}
		if dev.Status != "active" {
			return apierr.Forbidden("device blocked")
		}
		direct = in.Direct && dev.Role == "admin"
		digest = dev.Hash
		for _, rawMark := range marksList {
			x, y, err := photoMark(rawMark)
			if err != nil {
				return err
			}
			m := rawMark.(map[string]any)
			key, _ := m["cat_id"].(string)
			if key == "" {
				return invalid("marked cat")
			}
			if _, dup := selected[key]; dup {
				return invalid("marked cat")
			}
			if key != catID {
				var one int
				err := tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", key).Scan(&one)
				if errors.Is(err, sql.ErrNoRows) {
					return invalid("marked cat")
				}
				if err != nil {
					return err
				}
			}
			selected[key] = selectedMark{x: x, y: y, raw: m}
		}
		// Distinct cats in this photo: marked cats + the primary cat when it has no mark.
		totalCats := len(selected)
		if catID == "" {
			totalCats++
		} else if _, ok := selected[catID]; !ok {
			totalCats++
		}
		if totalCats > 8 {
			return invalid("photo marks")
		}
		group = len(selected) > 0 || in.UnknownCats
		return nil
	})
	if err != nil {
		return nil, err
	}

	// --- heavy image work outside any transaction ---
	if err := s.Media.Acquire(ctx); err != nil {
		return nil, err
	}
	res, perr := s.Media.ProcessUpload(raw)
	s.Media.Release()
	if perr != nil {
		if errors.Is(perr, media.ErrDimensions) {
			return nil, imageTooLargeErr("image_too_large", map[string]any{"field": "image", "max_pixels": s.Media.MaxDecodePixels()})
		}
		return nil, invalid("image")
	}
	// The resized RGB bitmap is not needed after the thumbnail has been
	// encoded; drop the reference immediately so the GC can reclaim it
	// before the second decode/write phase on the low-memory host.
	res.Image = nil
	photoID := apputil.RandomHex(16)
	relOriginal := "original/" + photoID + "." + res.OriginalExt
	relThumb := "thumb/" + photoID + ".jpg"
	absOriginal := s.Media.Abs(relOriginal)
	absThumb := s.Media.Abs(relThumb)
	for _, dir := range []string{"original", "thumb"} {
		if err := os.MkdirAll(filepath.Join(s.Media.Dir, dir), 0o755); err != nil {
			return nil, err
		}
	}
	originalBytes := res.OriginalRaw
	if err := media.AtomicWriteFile(absOriginal, originalBytes, 0o644); err != nil {
		return nil, err
	}
	if err := media.AtomicWriteFile(absThumb, res.ThumbJPEG, 0o644); err != nil {
		s.removePhotoFiles(photoID, []string{absOriginal, absThumb})
		return nil, err
	}
	sum := sha256.Sum256(originalBytes)
	origSHA := hex.EncodeToString(sum[:])

	viewRev, browseRev, aerr := s.Media.PhotoAssets(ctx, absOriginal, photoID, !direct)
	if aerr != nil {
		s.removePhotoFiles(photoID, []string{absOriginal, absThumb})
		return nil, aerr
	}
	cleanup := func() {
		s.removePhotoFiles(photoID, []string{absOriginal, absThumb})
	}

	// --- transaction 2: authoritative permission re-check and insert ---
	caption := ""
	if v, isStr := in.Caption.(string); isStr {
		caption = truncRunesBytes(v, 120)
	} else if in.Caption != nil {
		caption = truncRunesBytes(fmt.Sprint(in.Caption), 120)
	}
	var result map[string]any
	err = s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := lockWrite(ctx, tx, digest); err != nil {
			return err
		}
		var role, status string
		err := tx.QueryRowContext(ctx, "SELECT role,status FROM devices WHERE device_hash=?", digest).Scan(&role, &status)
		if errors.Is(err, sql.ErrNoRows) {
			return apierr.Forbidden("device blocked")
		}
		if err != nil {
			return err
		}
		if status != "active" || (direct && role != "admin") {
			if direct && in.StrictDirect {
				return apierr.Forbidden("direct forbidden")
			}
			return apierr.Forbidden("device blocked")
		}
		stamp := apputil.IsoNow()
		if catID != "" {
			var one int
			err := tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", catID).Scan(&one)
			if errors.Is(err, sql.ErrNoRows) {
				name := catName
				if name == "" {
					name = catID
				}
				if _, err := tx.ExecContext(ctx,
					"INSERT INTO cats(cat_id,name,status,created_at) VALUES (?,?,?,?)",
					catID, name, "pending", stamp); err != nil {
					return err
				}
			} else if err != nil {
				return err
			}
		} else {
			catID = "new-" + apputil.RandomHex(8)
			if _, err := tx.ExecContext(ctx,
				"INSERT INTO cats(cat_id,name,status,created_at) VALUES (?,?,?,?)",
				catID, catName, "pending", stamp); err != nil {
				return err
			}
		}
		photoStatus := "pending"
		if direct {
			photoStatus = "approved"
		}
		var reviewedAt any
		if direct {
			reviewedAt = stamp
		}
		groupInt := boolToInt(group)
		unknownInt := boolToInt(in.UnknownCats)
		if _, err := tx.ExecContext(ctx,
			`INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,caption,status,created_at,
			   reviewed_at,thumb_revision,browse_revision,group_photo,unknown_cats,original_sha256)
			 VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)`,
			photoID, catID, digest, relOriginal, relThumb, caption, photoStatus, stamp,
			reviewedAt, viewRev, browseRev, groupInt, unknownInt, origSHA); err != nil {
			return err
		}
		if in.Sighting != nil {
			if err := WriteSighting(ctx, tx, photoID, in.Sighting); err != nil {
				return err
			}
		}
		result = map[string]any{
			"photo_id": photoID,
			"status":   photoStatus,
			"cat_id":   catID,
			"thumb":    media.JPEGDataURL(absThumb),
		}
		if group {
			primaryMark, hasPrimary := selected[catID]
			var px, py *float64
			if hasPrimary {
				px, py = primaryMark.x, primaryMark.y
			}
			primaryTag, err := addPhotoTag(ctx, tx, photoID, catID, digest, px, py, direct)
			if err != nil {
				return err
			}
			for key, mk := range selected {
				if key == catID {
					continue
				}
				if _, err := addPhotoTag(ctx, tx, photoID, key, digest, mk.x, mk.y, direct); err != nil {
					return err
				}
			}
			if !direct {
				result["task_id"] = primaryTag
			}
		}
		if direct {
			result["direct"] = true
		} else if !group {
			taskID := apputil.RandomHex(16)
			if _, err := tx.ExecContext(ctx,
				"INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,quorum,created_at) VALUES (?,?,?,?,?,?,?)",
				taskID, "photo", photoID, catID, "pending", 5, stamp); err != nil {
				return err
			}
			result["task_id"] = taskID
		}
		if in.IdempotencyKey != "" {
			if err := SaveIdempotencyReceipt(ctx, tx, in.IdempotencyPrincipal, in.IdempotencyKey,
				in.IdempotencySHA, 202, result); err != nil {
				return err
			}
		}
		return nil
	})
	if err != nil {
		cleanup()
		return nil, err
	}
	return result, nil
}

func boolToInt(b bool) int {
	if b {
		return 1
	}
	return 0
}

// MySubmissions mirrors my_submissions.
