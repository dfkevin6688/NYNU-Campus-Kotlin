package httpapi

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
	"net/http"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/cats"
)

type idempotencyLock struct {
	mu   sync.Mutex
	refs int
}

func (s *Server) lockIdempotency(scope string) func() {
	s.idemMu.Lock()
	lock := s.idemLocks[scope]
	if lock == nil {
		lock = &idempotencyLock{}
		s.idemLocks[scope] = lock
	}
	lock.refs++
	s.idemMu.Unlock()
	lock.mu.Lock()
	return func() {
		lock.mu.Unlock()
		s.idemMu.Lock()
		lock.refs--
		if lock.refs == 0 {
			delete(s.idemLocks, scope)
		}
		s.idemMu.Unlock()
	}
}

func uploadKey(raw string) bool {
	if len(raw) < 16 || len(raw) > 128 {
		return false
	}
	for _, c := range raw {
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '.' || c == '_' || c == '-') {
			return false
		}
	}
	return true
}

func requestDigest(value any) (string, error) {
	raw, err := json.Marshal(value)
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(raw)
	return hex.EncodeToString(sum[:]), nil
}

func sightingArea(s string) bool { return s == "east" || s == "central" || s == "west" }

func numberFloat(value any) (float64, bool) {
	switch v := value.(type) {
	case json.Number:
		n, err := v.Float64()
		return n, err == nil && !math.IsNaN(n) && !math.IsInf(n, 0)
	case float64:
		return v, !math.IsNaN(v) && !math.IsInf(v, 0)
	case int:
		return float64(v), true
	case int64:
		return float64(v), true
	default:
		return 0, false
	}
}

func parseSighting(value any, inheritedArea *string) (*cats.SightingInput, bool) {
	if value == nil {
		return nil, true
	}
	obj, ok := value.(map[string]any)
	if !ok {
		return nil, false
	}
	for key := range obj {
		switch key {
		case "batch_area", "area", "captured_at", "latitude", "longitude", "accuracy_m", "location_source", "location_consent":
		default:
			return nil, false
		}
	}
	area := inheritedArea
	areaSource := "batch"
	if raw, exists := obj["batch_area"]; exists {
		if raw == nil {
			area = nil
		} else if s, ok := raw.(string); ok && sightingArea(s) {
			area = &s
		} else {
			return nil, false
		}
	}
	if raw, exists := obj["area"]; exists {
		if raw == nil {
			area = nil
		} else if s, ok := raw.(string); ok && sightingArea(s) {
			area = &s
		} else {
			return nil, false
		}
		areaSource = "photo"
	}
	input := &cats.SightingInput{}
	if area != nil {
		input.Area = area
		input.AreaSource = &areaSource
	}
	if raw, exists := obj["captured_at"]; exists && raw != nil {
		s, ok := raw.(string)
		if !ok {
			return nil, false
		}
		parsed, err := cats.NormalizeSightingTime(s)
		if err != nil {
			return nil, false
		}
		input.CapturedAt = &parsed
	}
	for key, target := range map[string]**float64{"latitude": &input.Latitude, "longitude": &input.Longitude, "accuracy_m": &input.AccuracyM} {
		raw, exists := obj[key]
		if !exists || raw == nil {
			continue
		}
		n, ok := numberFloat(raw)
		if !ok {
			return nil, false
		}
		*target = &n
	}
	if raw, exists := obj["location_source"]; exists && raw != nil {
		s, ok := raw.(string)
		if !ok || (s != "exif" && s != "manual") {
			return nil, false
		}
		input.LocationSource = &s
	}
	if raw, exists := obj["location_consent"]; exists && raw != nil {
		consent, ok := raw.(bool)
		if !ok {
			return nil, false
		}
		input.LocationConsent = consent
	}
	if err := cats.ValidateSightingInput(input); err != nil {
		return nil, false
	}
	return input, true
}

var sightingCursorPattern = regexp.MustCompile(`^[a-f0-9]{64}:[0-9]{1,9}:[A-Za-z0-9_-]{1,64}$`)
var sightingVersionPattern = regexp.MustCompile(`^[a-f0-9]{64}$`)

func (s *Server) readIdempotency(ctx context.Context, principal, key, digest string) (map[string]any, int, bool, error) {
	var result map[string]any
	var status int
	var found bool
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		result, status, found, err = cats.IdempotencyReceipt(ctx, tx, principal, key, digest)
		return err
	})
	return result, status, found, err
}

func parseAdminTimestamp(raw any) (*time.Time, error) {
	if raw == nil {
		return nil, nil
	}
	s, ok := raw.(string)
	if !ok {
		return nil, apierr.InvalidRequest("captured_at")
	}
	t, err := cats.NormalizeSightingTime(s)
	if err != nil {
		return nil, err
	}
	return &t, nil
}

func parseAdminCoordinate(raw any) (*float64, error) {
	if raw == nil {
		return nil, nil
	}
	n, ok := numberFloat(raw)
	if !ok {
		return nil, apierr.InvalidRequest("coordinate")
	}
	return &n, nil
}

func parseAdminArea(raw any) (*string, error) {
	if raw == nil {
		return nil, nil
	}
	s, ok := raw.(string)
	if !ok || !sightingArea(s) {
		return nil, apierr.InvalidRequest("area")
	}
	return &s, nil
}

func parseAdminLocationSource(raw any) (*string, error) {
	if raw == nil {
		return nil, nil
	}
	s, ok := raw.(string)
	if !ok || (s != "manual" && s != "exif") {
		return nil, apierr.InvalidRequest("location_source")
	}
	return &s, nil
}

func parseAdminSightingObject(raw any) (*cats.SightingInput, error) {
	obj, ok := raw.(map[string]any)
	if !ok {
		return nil, apierr.InvalidRequest("sighting")
	}
	for key := range obj {
		switch key {
		case "area", "captured_at", "latitude", "longitude", "accuracy_m", "location_source", "location_consent":
		default:
			return nil, apierr.InvalidRequest("sighting")
		}
	}
	input := &cats.SightingInput{}
	var err error
	if input.Area, err = parseAdminArea(obj["area"]); err != nil {
		return nil, err
	}
	if input.CapturedAt, err = parseAdminTimestamp(obj["captured_at"]); err != nil {
		return nil, err
	}
	if input.Latitude, err = parseAdminCoordinate(obj["latitude"]); err != nil {
		return nil, err
	}
	if input.Longitude, err = parseAdminCoordinate(obj["longitude"]); err != nil {
		return nil, err
	}
	if input.AccuracyM, err = parseAdminCoordinate(obj["accuracy_m"]); err != nil {
		return nil, err
	}
	if input.LocationSource, err = parseAdminLocationSource(obj["location_source"]); err != nil {
		return nil, err
	}
	if rawConsent, exists := obj["location_consent"]; exists && rawConsent != nil {
		consent, ok := rawConsent.(bool)
		if !ok {
			return nil, apierr.InvalidRequest("location_consent")
		}
		input.LocationConsent = consent
	}
	if input.Area != nil {
		source := "manual"
		input.AreaSource = &source
	}
	if err := cats.ValidateSightingInput(input); err != nil {
		return nil, err
	}
	return input, nil
}

func (s *Server) adminPatchSighting(w http.ResponseWriter, r *http.Request, id string) {
	if !reMimiID.MatchString(id) {
		adminAPIErr(w, 400, "invalid_photo_id", "invalid photo_id")
		return
	}
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	areaValue, hasArea := args["area"]
	sightingValue, hasSighting := args["sighting"]
	if hasArea == hasSighting || len(args) != 1 {
		adminAPIErr(w, 400, "invalid_sighting_patch", "submit either area or sighting")
		return
	}
	var responseSighting *cats.Sighting
	if hasArea {
		area, err := parseAdminArea(areaValue)
		if err != nil {
			adminAPIErr(w, 400, "invalid_area", "invalid area")
			return
		}
		responseSighting, err = s.cats.PatchSightingAreaForAdmin(r.Context(), id, area)
		if err != nil {
			adminSightingErr(w, err)
			return
		}
	} else {
		var value *cats.SightingInput
		if sightingValue != nil {
			var err error
			value, err = parseAdminSightingObject(sightingValue)
			if err != nil {
				adminAPIErr(w, 400, "invalid_sighting", "invalid sighting")
				return
			}
		}
		var err error
		responseSighting, err = s.cats.PutSightingForAdmin(r.Context(), id, value)
		if err != nil {
			adminSightingErr(w, err)
			return
		}
	}
	s.adminAudit(r, "photos.sighting", map[string]any{"photo_id": id})
	adminAPIJSON(w, 200, map[string]any{"photo_id": id, "sighting": responseSighting})
}

func adminSightingErr(w http.ResponseWriter, err error) {
	var ae *apierr.Error
	if errors.As(err, &ae) {
		if ae.Status == 404 {
			adminAPIErr(w, 404, "not_found", "photo not found")
			return
		}
		if ae.Status == 400 {
			adminAPIErr(w, 400, "invalid_sighting", ae.Message)
			return
		}
	}
	adminAPIErr(w, 400, "sighting_update_failed", "sighting update failed")
}

func (s *Server) adminLoadSighting(ctx context.Context, id string) (*cats.Sighting, error) {
	var result *cats.Sighting
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		result, err = cats.GetSighting(ctx, tx, id)
		return err
	})
	return result, err
}

func (s *Server) adminGetCatSightings(w http.ResponseWriter, r *http.Request, catID string) {
	if !adminValidCatID(catID) {
		adminAPIErr(w, 400, "invalid_cat_id", "invalid cat_id")
		return
	}
	ctx := r.Context()
	if n, err := adminScalar(ctx, s, "SELECT COUNT(*) FROM cats WHERE cat_id=?", catID); err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	} else if n == 0 {
		adminAPIErr(w, 404, "not_found", "cat not found")
		return
	}
	page, size := adminPage(r)
	where := "((p.group_photo=0 AND p.cat_id=?) OR EXISTS(SELECT 1 FROM cat_photo_tags t WHERE t.photo_id=p.photo_id AND t.cat_id=? AND t.status<>'removed'))"
	args := []any{catID, catID}
	total, err := adminScalar(ctx, s, "SELECT COUNT(*) FROM cat_photos p JOIN cat_photo_sightings s ON s.photo_id=p.photo_id WHERE "+where, args...)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	rows, err := adminRows(ctx, s, `SELECT p.photo_id,p.status,COALESCE(s.captured_at,'') AS captured_at
		FROM cat_photos p JOIN cat_photo_sightings s ON s.photo_id=p.photo_id WHERE `+where, catID, catID)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "query failed")
		return
	}
	type sightingListRow struct {
		photoID  string
		status   any
		captured time.Time
		hasTime  bool
	}
	list := make([]sightingListRow, 0, len(rows))
	for _, row := range rows {
		id := fmt.Sprint(row["photo_id"])
		entry := sightingListRow{photoID: id, status: row["status"]}
		if raw := fmt.Sprint(row["captured_at"]); raw != "" && raw != "<nil>" {
			if t, perr := time.Parse(time.RFC3339Nano, raw); perr == nil {
				entry.captured = t
				entry.hasTime = true
			}
		}
		list = append(list, entry)
	}
	sort.SliceStable(list, func(i, j int) bool {
		if list[i].hasTime != list[j].hasTime {
			return list[i].hasTime
		}
		if list[i].hasTime && !list[i].captured.Equal(list[j].captured) {
			return list[i].captured.After(list[j].captured)
		}
		return list[i].photoID > list[j].photoID
	})
	start := (page - 1) * size
	if start < 0 {
		start = 0
	}
	if start > len(list) {
		start = len(list)
	}
	end := start + size
	if end > len(list) {
		end = len(list)
	}
	items := make([]map[string]any, 0, end-start)
	for _, row := range list[start:end] {
		sighting, _ := s.adminLoadSighting(ctx, row.photoID)
		items = append(items, map[string]any{"photo_id": row.photoID, "status": row.status, "sighting": sighting})
	}
	adminAPIJSON(w, 200, map[string]any{"cat_id": catID, "items": items, "page": page, "page_size": size, "total": total})
}

func canonicalSightingDigest(value *cats.SightingInput) any {
	if value == nil {
		return nil
	}
	empty := value.Area == nil && value.CapturedAt == nil && value.Latitude == nil &&
		value.Longitude == nil && value.AccuracyM == nil && value.LocationSource == nil
	if empty {
		return nil
	}
	var area, areaSource, captured, locationSource any
	if value.Area != nil {
		area = *value.Area
	}
	if value.AreaSource != nil && value.Area != nil {
		areaSource = *value.AreaSource
	}
	if value.CapturedAt != nil {
		captured = value.CapturedAt.UTC().Format(time.RFC3339Nano)
	}
	if value.LocationSource != nil && value.Latitude != nil {
		locationSource = *value.LocationSource
	}
	return map[string]any{
		"area": area, "area_source": areaSource, "captured_at": captured,
		"latitude": value.Latitude, "longitude": value.Longitude, "accuracy_m": value.AccuracyM,
		"location_source": locationSource, "location_consent": value.Latitude != nil && value.LocationConsent,
	}
}

func decodeImageDataURLForDigest(value string) ([]byte, bool) {
	if !strings.HasPrefix(value, "data:image/") {
		return nil, false
	}
	idx := strings.Index(value, ",")
	if idx < 0 {
		return nil, false
	}
	raw, err := base64.StdEncoding.DecodeString(value[idx+1:])
	if err != nil {
		return nil, false
	}
	return raw, true
}

func v2UploadRequestDigest(args map[string]any) (string, error) {
	imageDigest := ""
	if image, ok := args["image"].(string); ok {
		if raw, ok := decodeImageDataURLForDigest(image); ok {
			sum := sha256.Sum256(raw)
			imageDigest = "sha256:" + hex.EncodeToString(sum[:])
		} else {
			imageDigest = "invalid:" + image
		}
	} else {
		imageDigest = "invalid:" + fmt.Sprint(args["image"])
	}
	stringArg := func(key string) string {
		v, _ := args[key].(string)
		return v
	}
	boolArg := func(key string) bool {
		v, _ := args[key].(bool)
		return v
	}
	sighting, _ := args["parsed_sighting"].(*cats.SightingInput)
	payload := map[string]any{
		"cat_id": stringArg("cat_id"), "cat_name": stringArg("cat_name"),
		"caption": stringArg("caption"), "image": imageDigest,
		"raw": boolArg("raw"), "direct": boolArg("direct"), "unknown_cats": boolArg("unknown_cats"),
		"marks": args["marks"], "sighting": canonicalSightingDigest(sighting),
	}
	return requestDigest(payload)
}
