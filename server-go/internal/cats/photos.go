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
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/media"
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
func (s *Service) MySubmissions(ctx context.Context, token string) (map[string]any, error) {
	dev, err := s.AuthReadDevice(ctx, token, "", "")
	if err != nil {
		return nil, err
	}
	if dev.Status != "active" {
		return nil, apierr.Forbidden("device blocked")
	}
	photos := make([]any, 0)
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, `
			SELECT p.photo_id,p.cat_id,COALESCE(c.name,p.cat_id),p.caption,p.status,
			       p.created_at,p.reviewed_at,p.thumb_path
			FROM cat_photos p LEFT JOIN cats c ON c.cat_id=p.cat_id
			WHERE p.device_hash=? AND p.status IN ('pending','approved','rejected','cancelled')
			ORDER BY p.created_at DESC,p.photo_id DESC LIMIT 30`, dev.Hash)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var photoID, catID, catName, caption, status, createdAt string
			var reviewedAt, thumbPath sql.NullString
			if err := rows.Scan(&photoID, &catID, &catName, &caption, &status, &createdAt, &reviewedAt, &thumbPath); err != nil {
				return err
			}
			thumb := ""
			if thumbPath.Valid && thumbPath.String != "" {
				thumb = media.JPEGDataURL(s.Media.Abs(thumbPath.String))
			}
			photos = append(photos, map[string]any{
				"photo_id": photoID, "cat_id": catID, "cat_name": catName, "caption": caption,
				"status": status, "created_at": createdAt, "reviewed_at": reviewedAt.String, "thumb": thumb,
			})
		}
		return rows.Err()
	})
	if err != nil {
		return nil, err
	}
	return map[string]any{"photos": photos}, nil
}

func deletePhotoReviewTasks(ctx context.Context, tx *sql.Tx, photoID string) error {
	const target = "((target_type='photo' AND target_id=?) OR (target_type='tag' AND target_id IN (SELECT tag_id FROM cat_photo_tags WHERE photo_id=?)))"
	if _, err := tx.ExecContext(ctx,
		"DELETE FROM review_votes WHERE task_id IN (SELECT task_id FROM review_tasks WHERE "+target+")",
		photoID, photoID); err != nil {
		return err
	}
	_, err := tx.ExecContext(ctx, "DELETE FROM review_tasks WHERE "+target, photoID, photoID)
	return err
}

// CancelSubmission mirrors cancel_submission.
func (s *Service) CancelSubmission(ctx context.Context, token, photoID string) (map[string]any, error) {
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" {
			return apierr.Forbidden("device blocked")
		}
		if !idRe.MatchString(photoID) {
			return invalid("photo")
		}
		var owner, status string
		err = tx.QueryRowContext(ctx, "SELECT device_hash,status FROM cat_photos WHERE photo_id=?", photoID).Scan(&owner, &status)
		if errors.Is(err, sql.ErrNoRows) || (err == nil && owner != dev.Hash) {
			return apierr.ResourceNotFound("not owner")
		}
		if err != nil {
			return err
		}
		if status != "pending" {
			return apierr.StateConflict("not pending")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		var one int
		err = tx.QueryRowContext(ctx,
			"SELECT 1 FROM cat_photos WHERE photo_id=? AND device_hash=? AND status='pending'", photoID, dev.Hash).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return apierr.StateConflict("not pending")
		}
		if err != nil {
			return err
		}
		if err := deletePhotoReviewTasks(ctx, tx, photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_tags WHERE photo_id=?", photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET status='cancelled',reviewed_at=? WHERE photo_id=?",
			apputil.IsoNow(), photoID); err != nil {
			return err
		}
		out = map[string]any{"accepted": true, "cancelled": true}
		return nil
	})
	return out, err
}

// ---------------------------------------------------------------------------
// Photo identity management / deletion
// ---------------------------------------------------------------------------

func photoIdentityRevision(catIDs []string, unknownCats bool) string {
	sorted := append([]string(nil), catIDs...)
	for i := 1; i < len(sorted); i++ {
		for j := i; j > 0 && sorted[j] < sorted[j-1]; j-- {
			sorted[j], sorted[j-1] = sorted[j-1], sorted[j]
		}
	}
	items := make([]string, len(sorted))
	for i, id := range sorted {
		items[i] = apputil.PyJSONString(id, true)
	}
	content := apputil.PyCompactList([]string{apputil.PyCompactList(items, true), apputil.PyBool(unknownCats)}, true)
	sum := sha256.Sum256([]byte(content))
	return hex.EncodeToString(sum[:])[:24]
}

// ManagePhotoIdentities mirrors manage_photo_identities. When catIDs is nil it
// reads the current identities; otherwise it writes with optimistic concurrency.
func (s *Service) ManagePhotoIdentities(ctx context.Context, token, photoID string, catIDs []string, unknownCats bool, version *string) (map[string]any, error) {
	readCurrent := func(ctx context.Context, tx *sql.Tx) ([]string, bool, string, error) {
		var unk int64
		err := tx.QueryRowContext(ctx,
			"SELECT unknown_cats FROM cat_photos WHERE photo_id=? AND status='approved'", photoID).Scan(&unk)
		if errors.Is(err, sql.ErrNoRows) {
			return nil, false, "", invalid("photo")
		}
		if err != nil {
			return nil, false, "", err
		}
		rows, err := tx.QueryContext(ctx,
			"SELECT cat_id FROM cat_gallery_members WHERE photo_id=? ORDER BY cat_id", photoID)
		if err != nil {
			return nil, false, "", err
		}
		defer rows.Close()
		var ids []string
		for rows.Next() {
			var id string
			if err := rows.Scan(&id); err != nil {
				return nil, false, "", err
			}
			ids = append(ids, id)
		}
		if err := rows.Err(); err != nil {
			return nil, false, "", err
		}
		cur := unk != 0
		return ids, cur, photoIdentityRevision(ids, cur), nil
	}
	toAny := func(ids []string) []any {
		out := make([]any, len(ids))
		for i, v := range ids {
			out[i] = v
		}
		return out
	}

	if catIDs == nil {
		// read-only path: no write transaction needed
		dev, err := s.AuthReadDevice(ctx, token, "", "")
		if err != nil {
			return nil, err
		}
		if dev.Status != "active" || dev.Role != "admin" {
			return nil, apierr.Forbidden("admin")
		}
		if !idRe.MatchString(photoID) {
			return nil, invalid("photo")
		}
		var out map[string]any
		err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
			ids, cur, rev, err := readCurrent(ctx, tx)
			if err != nil {
				return err
			}
			out = map[string]any{"cat_ids": toAny(ids), "unknown_cats": cur, "version": rev}
			return nil
		})
		return out, err
	}

	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" || dev.Role != "admin" {
			return apierr.Forbidden("admin")
		}
		if !idRe.MatchString(photoID) {
			return invalid("photo")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		originalIDs, currentUnknown, currentVersion, err := readCurrent(ctx, tx)
		if err != nil {
			return err
		}
		if version == nil || *version != currentVersion {
			out = map[string]any{"conflict": true}
			return nil
		}
		if len(catIDs) < 1 || len(catIDs) > 8 {
			return invalid("photo cats")
		}
		seen := map[string]struct{}{}
		for _, id := range catIDs {
			if strings.HasPrefix(id, "cat-multi") {
				return invalid("photo cats")
			}
			if _, dup := seen[id]; dup {
				return invalid("photo cats")
			}
			seen[id] = struct{}{}
			var one int
			err := tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", id).Scan(&one)
			if errors.Is(err, sql.ErrNoRows) {
				return invalid("cat")
			}
			if err != nil {
				return err
			}
		}
		a := map[string]struct{}{}
		b := map[string]struct{}{}
		for _, id := range catIDs {
			a[id] = struct{}{}
		}
		for _, id := range originalIDs {
			b[id] = struct{}{}
		}
		var currentPrimary string
		if err := tx.QueryRowContext(ctx, "SELECT cat_id FROM cat_photos WHERE photo_id=?", photoID).Scan(&currentPrimary); err != nil {
			return err
		}
		if _, keep := a[currentPrimary]; !keep {
			if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET cat_id=? WHERE photo_id=?", catIDs[0], photoID); err != nil {
				return err
			}
		}
		sameSet := len(a) == len(b)
		if sameSet {
			for id := range a {
				if _, ok := b[id]; !ok {
					sameSet = false
					break
				}
			}
		}
		if !sameSet || currentUnknown != unknownCats {
			for _, id := range catIDs {
				var tagID, status string
				err := tx.QueryRowContext(ctx,
					"SELECT tag_id,status FROM cat_photo_tags WHERE photo_id=? AND cat_id=?", photoID, id).
					Scan(&tagID, &status)
				if errors.Is(err, sql.ErrNoRows) {
					if _, err := addPhotoTag(ctx, tx, photoID, id, dev.Hash, nil, nil, true); err != nil {
						return err
					}
				} else if err != nil {
					return err
				} else if status != "approved" {
					if _, err := tx.ExecContext(ctx, "UPDATE cat_photo_tags SET status='approved' WHERE tag_id=?", tagID); err != nil {
						return err
					}
					if _, err := tx.ExecContext(ctx,
						"UPDATE review_tasks SET status='approved',decided_at=? WHERE target_type='tag' AND target_id=? AND status='pending'",
						apputil.IsoNow(), tagID); err != nil {
						return err
					}
				}
			}
			for _, id := range originalIDs {
				if _, keep := a[id]; keep {
					continue
				}
				if _, err := tx.ExecContext(ctx,
					"UPDATE cat_photo_tags SET status='removed' WHERE photo_id=? AND cat_id=? AND status='approved'",
					photoID, id); err != nil {
					return err
				}
			}
			if _, err := tx.ExecContext(ctx,
				"UPDATE cat_photos SET group_photo=1,unknown_cats=? WHERE photo_id=?",
				boolToInt(unknownCats), photoID); err != nil {
				return err
			}
		}
		out = map[string]any{
			"cat_ids": toAny(catIDs), "unknown_cats": unknownCats,
			"version": photoIdentityRevision(catIDs, unknownCats),
		}
		return nil
	})
	return out, err
}

func removeGalleryPhoto(ctx context.Context, tx *sql.Tx, photoID, catID string) (bool, error) {
	var one int
	err := tx.QueryRowContext(ctx,
		"SELECT 1 FROM cat_gallery_members WHERE photo_id=? AND cat_id=?", photoID, catID).Scan(&one)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	var primaryCat string
	var groupPhoto int
	if err := tx.QueryRowContext(ctx, "SELECT cat_id,group_photo FROM cat_photos WHERE photo_id=?", photoID).
		Scan(&primaryCat, &groupPhoto); err != nil {
		return false, err
	}
	removePrimary := primaryCat == catID && groupPhoto == 0
	// review_votes are deleted by the task foreign key. Decided tasks keep their history.
	if _, err := tx.ExecContext(ctx, `DELETE FROM review_tasks
		WHERE target_type='tag' AND status='pending' AND target_id IN (
			SELECT tag_id FROM cat_photo_tags WHERE photo_id=? AND cat_id=?
		)`, photoID, catID); err != nil {
		return false, err
	}
	if _, err := tx.ExecContext(ctx,
		"UPDATE cat_photo_tags SET status='removed' WHERE photo_id=? AND cat_id=? AND status IN ('approved','pending')", photoID, catID); err != nil {
		return false, err
	}
	if removePrimary {
		if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET group_photo=1 WHERE photo_id=?", photoID); err != nil {
			return false, err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE cats SET gallery_revision=gallery_revision+1 WHERE cat_id=?", catID); err != nil {
			return false, err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE catalog_state SET revision=revision+1 WHERE id=1"); err != nil {
			return false, err
		}
	} else if primaryCat == catID {
		// The removed cat was the stored primary of a multi-cat photo. Point
		// cat_photos.cat_id at a remaining approved member so admin lists and
		// detail responses never advertise a removed association.
		var next string
		qerr := tx.QueryRowContext(ctx,
			"SELECT cat_id FROM cat_photo_tags WHERE photo_id=? AND status='approved' ORDER BY cat_id LIMIT 1", photoID).Scan(&next)
		if qerr == nil {
			if _, err := tx.ExecContext(ctx, "UPDATE cat_photos SET cat_id=? WHERE photo_id=?", next, photoID); err != nil {
				return false, err
			}
		} else if !errors.Is(qerr, sql.ErrNoRows) {
			return false, qerr
		}
	}
	return true, nil
}

// DeletePhoto mirrors delete_cat_photo (v1 & v2 admin delete / remove from album).
func (s *Service) DeletePhoto(ctx context.Context, token, photoID string, hasCatID bool, catID any, privileged bool) (map[string]any, error) {
	if hasCatID && catID == nil {
		hasCatID = false
	}
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		digest := ""
		if !privileged {
			if !auth.ValidToken(token) {
				return invalid("device")
			}
			dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
			if err != nil {
				return err
			}
			if dev.Status != "active" || dev.Role != "admin" {
				return apierr.Forbidden("admin")
			}
			digest = dev.Hash
		}
		if !idRe.MatchString(photoID) {
			return invalid("photo")
		}
		if !privileged {
			if err := lockWrite(ctx, tx, digest); err != nil {
				return err
			}
		}
		if hasCatID {
			cid, ok := catID.(string)
			if !ok {
				return invalid("photo association")
			}
			removed, err := removeGalleryPhoto(ctx, tx, photoID, cid)
			if err != nil {
				return err
			}
			if !removed {
				return invalid("photo association")
			}
			out = map[string]any{"removed": true, "photo_id": photoID}
			return nil
		}
		var orig, thumb string
		err := tx.QueryRowContext(ctx, "SELECT original_path,thumb_path FROM cat_photos WHERE photo_id=?", photoID).
			Scan(&orig, &thumb)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		if err != nil {
			return err
		}
		if err := deletePhotoReviewTasks(ctx, tx, photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_tags WHERE photo_id=?", photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photos WHERE photo_id=?", photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_likes WHERE photo_id=?", photoID); err != nil {
			return err
		}
		if err := s.enqueueMediaTx(ctx, tx, photoID, []string{orig, thumb}); err != nil {
			return err
		}
		out = map[string]any{"deleted": true, "photo_id": photoID}
		return nil
	})
	if err == nil {
		s.ScheduleMediaCleanup(time.Minute)
	}
	return out, err
}

// ---------------------------------------------------------------------------
// Cover
// ---------------------------------------------------------------------------

// SaveCover mirrors save_cat_cover.
func (s *Service) SaveCover(ctx context.Context, token, catID string, image any) (map[string]any, error) {
	if !auth.CatID.MatchString(catID) {
		return nil, invalid("cat")
	}
	// transaction 1: register + admin check + cat existence
	var digest string
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" || dev.Role != "admin" {
			return apierr.Forbidden("admin")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		digest = dev.Hash
		var one int
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", catID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("cat")
		}
		return err
	})
	if err != nil {
		return nil, err
	}
	imageValue, ok := image.(string)
	if !ok || !strings.HasPrefix(imageValue, "data:image/jpeg") {
		return nil, invalid("image")
	}
	raw, ok := decodeDataURL(imageValue)
	if !ok {
		return nil, invalid("image")
	}
	if err := s.Media.Acquire(ctx); err != nil {
		return nil, err
	}
	original, perr := s.Media.ProcessCoverSource(raw)
	s.Media.Release()
	if perr != nil {
		return nil, invalid("image")
	}
	sum := sha256.Sum256(original)
	relPath := "cover-sources/" + catID + "." + hex.EncodeToString(sum[:]) + ".jpg"
	absPath := s.Media.Abs(relPath)
	if err := os.MkdirAll(filepath.Dir(absPath), 0o755); err != nil {
		return nil, err
	}
	if err := media.AtomicWriteFile(absPath, original, 0o644); err != nil {
		return nil, err
	}
	coverRev, perr := s.Media.VersionedAsset(ctx, absPath, "covers", catID, false)
	if perr != nil {
		return nil, perr
	}
	var out map[string]any
	err = s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := lockWrite(ctx, tx, digest); err != nil {
			return err
		}
		var role, status string
		err := tx.QueryRowContext(ctx, "SELECT role,status FROM devices WHERE device_hash=?", digest).Scan(&role, &status)
		if err != nil {
			return err
		}
		if status != "active" || role != "admin" {
			return apierr.Forbidden("admin")
		}
		var oldCover sql.NullString
		if err := tx.QueryRowContext(ctx, "SELECT cover_path FROM cats WHERE cat_id=?", catID).Scan(&oldCover); err != nil {
			if errors.Is(err, sql.ErrNoRows) {
				return invalid("cat")
			}
			return err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE cats SET cover_path=?,cover_revision=? WHERE cat_id=?",
			relPath, coverRev, catID); err != nil {
			return err
		}
		if err := logCatChange(ctx, tx, catID, "cover", oldCover.String, relPath, "admin", digest); err != nil {
			return err
		}
		out = map[string]any{"cat_id": catID, "cover": media.JPEGDataURL(absPath)}
		return nil
	})
	return out, err
}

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
