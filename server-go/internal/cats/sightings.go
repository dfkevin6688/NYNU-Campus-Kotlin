package cats

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"sort"
	"strconv"
	"strings"
	"time"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
)

// SightingInput contains location and capture evidence supplied for one photo.
type SightingInput struct {
	Area            *string
	AreaSource      *string
	CapturedAt      *time.Time
	Latitude        *float64
	Longitude       *float64
	AccuracyM       *float64
	LocationSource  *string
	LocationConsent bool
}

// Sighting is the permission-controlled admin representation of photo evidence.
// location_consent is kept internally so area-only edits preserve it, but the
// admin JSON shape exposes only the documented evidence fields.
type Sighting struct {
	Area            *string  `json:"area"`
	AreaSource      *string  `json:"area_source"`
	CapturedAt      *string  `json:"captured_at"`
	Latitude        *float64 `json:"latitude"`
	Longitude       *float64 `json:"longitude"`
	AccuracyM       *float64 `json:"accuracy_m"`
	LocationSource  *string  `json:"location_source"`
	LocationConsent bool     `json:"-"`
}

func areaAllowed(area string) bool {
	return area == "east" || area == "central" || area == "west"
}

func areaSourceAllowed(source string) bool {
	switch source {
	case "batch", "photo", "legacy_caption", "manual":
		return true
	}
	return false
}

func finite(v float64) bool { return !math.IsNaN(v) && !math.IsInf(v, 0) }

// ValidateSightingInput enforces the per-photo evidence contract shared by
// uploads and admin corrections.
func ValidateSightingInput(value *SightingInput) error {
	if value == nil {
		return nil
	}
	if value.Area != nil && !areaAllowed(*value.Area) {
		return apierr.InvalidRequest("sighting area")
	}
	if value.AreaSource != nil && !areaSourceAllowed(*value.AreaSource) {
		return apierr.InvalidRequest("sighting area source")
	}
	if (value.Latitude == nil) != (value.Longitude == nil) {
		return apierr.InvalidRequest("sighting coordinates")
	}
	if value.Latitude != nil {
		if !finite(*value.Latitude) || !finite(*value.Longitude) ||
			*value.Latitude < -90 || *value.Latitude > 90 ||
			*value.Longitude < -180 || *value.Longitude > 180 {
			return apierr.InvalidRequest("sighting coordinates")
		}
		if !value.LocationConsent {
			return apierr.InvalidRequest("sighting location consent")
		}
		if value.LocationSource == nil || (*value.LocationSource != "exif" && *value.LocationSource != "manual") {
			return apierr.InvalidRequest("sighting location source")
		}
	} else {
		if value.LocationSource != nil {
			return apierr.InvalidRequest("sighting location source")
		}
		if value.AccuracyM != nil {
			return apierr.InvalidRequest("sighting accuracy")
		}
	}
	if value.AccuracyM != nil && (!finite(*value.AccuracyM) || *value.AccuracyM <= 0) {
		return apierr.InvalidRequest("sighting accuracy")
	}
	if value.CapturedAt != nil && value.CapturedAt.IsZero() {
		return apierr.InvalidRequest("sighting captured_at")
	}
	return nil
}

func sightingInputEmpty(value *SightingInput) bool {
	return value == nil || (value.Area == nil && value.CapturedAt == nil &&
		value.Latitude == nil && value.Longitude == nil && value.AccuracyM == nil &&
		value.LocationSource == nil)
}

// WriteSighting replaces structured evidence in the caller's transaction.
func WriteSighting(ctx context.Context, tx *sql.Tx, photoID string, value *SightingInput) error {
	if err := ValidateSightingInput(value); err != nil {
		return err
	}
	if sightingInputEmpty(value) {
		_, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_sightings WHERE photo_id=?", photoID)
		return err
	}
	var areaSource any
	if value.Area != nil && value.AreaSource != nil {
		areaSource = *value.AreaSource
	}
	var captured any
	if value.CapturedAt != nil {
		captured = value.CapturedAt.UTC().Format(time.RFC3339Nano)
	}
	var source any
	if value.Latitude != nil && value.LocationSource != nil {
		source = *value.LocationSource
	}
	consent := 0
	if value.Latitude != nil && value.LocationConsent {
		consent = 1
	}
	_, err := tx.ExecContext(ctx, `INSERT INTO cat_photo_sightings
		(photo_id,area,area_source,captured_at,latitude,longitude,accuracy_m,location_source,location_consent)
		VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT(photo_id) DO UPDATE SET
		area=excluded.area,area_source=excluded.area_source,captured_at=excluded.captured_at,
		latitude=excluded.latitude,longitude=excluded.longitude,accuracy_m=excluded.accuracy_m,
		location_source=excluded.location_source,location_consent=excluded.location_consent`,
		photoID, value.Area, areaSource, captured, value.Latitude, value.Longitude, value.AccuracyM, source, consent)
	return err
}

// GetSighting returns stored evidence for a photo, or nil when absent.
func GetSighting(ctx context.Context, tx *sql.Tx, photoID string) (*Sighting, error) {
	var area, areaSource, captured, locationSource sql.NullString
	var latitude, longitude, accuracy sql.NullFloat64
	var consent int
	err := tx.QueryRowContext(ctx, `SELECT area,area_source,captured_at,latitude,longitude,accuracy_m,location_source,location_consent
		FROM cat_photo_sightings WHERE photo_id=?`, photoID).
		Scan(&area, &areaSource, &captured, &latitude, &longitude, &accuracy, &locationSource, &consent)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	result := &Sighting{LocationConsent: consent != 0}
	if area.Valid {
		result.Area = &area.String
	}
	if areaSource.Valid {
		result.AreaSource = &areaSource.String
	}
	if captured.Valid {
		result.CapturedAt = &captured.String
	}
	if latitude.Valid {
		result.Latitude = &latitude.Float64
	}
	if longitude.Valid {
		result.Longitude = &longitude.Float64
	}
	if accuracy.Valid {
		result.AccuracyM = &accuracy.Float64
	}
	if locationSource.Valid {
		result.LocationSource = &locationSource.String
	}
	return result, nil
}

func sightingEmpty(value *Sighting) bool {
	return value == nil || (value.Area == nil && value.CapturedAt == nil &&
		value.Latitude == nil && value.Longitude == nil && value.AccuracyM == nil &&
		value.LocationSource == nil)
}

func writeSightingRow(ctx context.Context, tx *sql.Tx, photoID string, value *Sighting) error {
	if sightingEmpty(value) {
		_, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_sightings WHERE photo_id=?", photoID)
		return err
	}
	var area, areaSource, captured, latitude, longitude, accuracy, locationSource any
	if value.Area != nil {
		area = *value.Area
	}
	if value.AreaSource != nil {
		areaSource = *value.AreaSource
	}
	if value.CapturedAt != nil {
		captured = *value.CapturedAt
	}
	if value.Latitude != nil {
		latitude = *value.Latitude
	}
	if value.Longitude != nil {
		longitude = *value.Longitude
	}
	if value.AccuracyM != nil {
		accuracy = *value.AccuracyM
	}
	if value.LocationSource != nil {
		locationSource = *value.LocationSource
	}
	consent := 0
	if value.LocationConsent {
		consent = 1
	}
	_, err := tx.ExecContext(ctx, `INSERT INTO cat_photo_sightings(photo_id,area,area_source,captured_at,latitude,longitude,accuracy_m,location_source,location_consent) VALUES (?,?,?,?,?,?,?,?,?)
		ON CONFLICT(photo_id) DO UPDATE SET area=excluded.area,area_source=excluded.area_source,captured_at=excluded.captured_at,latitude=excluded.latitude,longitude=excluded.longitude,accuracy_m=excluded.accuracy_m,location_source=excluded.location_source,location_consent=excluded.location_consent`,
		photoID, area, areaSource, captured, latitude, longitude, accuracy, locationSource, consent)
	return err
}

type publicSighting struct {
	Date string `json:"date"`
	Area string `json:"area"`
}

type publicSightingPhoto struct {
	PhotoID    string
	Area       string
	AreaSource string
	Captured   string
}

// PublicSightingSnapshot is the coarse, permission-filtered public projection.
type PublicSightingSnapshot struct {
	Version         string
	LatestPhotoArea *string
	LatestSighting  *publicSighting
	Items           []publicSighting
}

type sightingCacheEntry struct {
	revision int64
	day      string
	snapshot *PublicSightingSnapshot
}

// PublicSightingSnapshot computes the current approved, delayed, coarse view.
// The date check uses the service clock in Beijing so midnight is deterministic.
// Results are memoized per cat for the current catalog revision and Beijing day,
// so detail + first sightings page (and repeated pages) share one projection.
func (s *Service) PublicSightingSnapshot(ctx context.Context, catID string) (*PublicSightingSnapshot, error) {
	today := s.now().In(apputil.Beijing).Format("2006-01-02")
	var result *PublicSightingSnapshot
	err := s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var revision int64
		if err := tx.QueryRowContext(ctx, "SELECT revision FROM catalog_state WHERE id=1").Scan(&revision); err != nil {
			return err
		}
		s.sightMu.Lock()
		if cached, ok := s.sightCache[catID]; ok && cached.revision == revision && cached.day == today {
			s.sightMu.Unlock()
			result = cached.snapshot
			return nil
		}
		s.sightMu.Unlock()

		var exists int
		if err := tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", catID).Scan(&exists); errors.Is(err, sql.ErrNoRows) {
			return apierr.ResourceNotFound("cat")
		} else if err != nil {
			return err
		}
		// Push cat_id into both UNION branches so each side can use its partial index
		// instead of scanning all approved photos and tag rows.
		rows, err := tx.QueryContext(ctx, `
			SELECT photo_id, area, area_source, captured_at FROM (
				SELECT p.photo_id AS photo_id,
				       COALESCE(s.area,'') AS area,
				       COALESCE(s.area_source,'') AS area_source,
				       COALESCE(s.captured_at,'') AS captured_at,
				       COALESCE(p.reviewed_at,'') AS reviewed
				FROM cat_photos p
				LEFT JOIN cat_photo_sightings s ON s.photo_id=p.photo_id
				WHERE p.status='approved' AND p.group_photo=0 AND p.cat_id=?
				UNION
				SELECT p.photo_id,
				       COALESCE(s.area,''),
				       COALESCE(s.area_source,''),
				       COALESCE(s.captured_at,''),
				       COALESCE(p.reviewed_at,'')
				FROM cat_photo_tags t
				JOIN cat_photos p ON p.photo_id=t.photo_id
				LEFT JOIN cat_photo_sightings s ON s.photo_id=p.photo_id
				WHERE t.cat_id=? AND t.status='approved' AND p.status='approved'
			) ORDER BY reviewed DESC, photo_id DESC`, catID, catID)
		if err != nil {
			return err
		}
		var records []publicSightingPhoto
		for rows.Next() {
			var row publicSightingPhoto
			if err := rows.Scan(&row.PhotoID, &row.Area, &row.AreaSource, &row.Captured); err != nil {
				rows.Close()
				return err
			}
			records = append(records, row)
		}
		if err := rows.Err(); err != nil {
			rows.Close()
			return err
		}
		rows.Close()

		var latestPhotoArea *string
		itemsByKey := map[string]publicSighting{}
		for index, row := range records {
			date, validTime := beijingCaptureDate(row.Captured)
			explicitArea := row.Area != "" && row.AreaSource != "legacy_caption" && areaOrder(row.Area) < 3
			eligible := explicitArea && validTime && date < today
			if index == 0 && eligible {
				area := row.Area
				latestPhotoArea = &area
			}
			if !eligible {
				continue
			}
			itemsByKey[date+"/"+row.Area] = publicSighting{Date: date, Area: row.Area}
		}
		items := make([]publicSighting, 0, len(itemsByKey))
		for _, item := range itemsByKey {
			items = append(items, item)
		}
		sort.Slice(items, func(i, j int) bool {
			if items[i].Date != items[j].Date {
				return items[i].Date > items[j].Date
			}
			return areaOrder(items[i].Area) < areaOrder(items[j].Area)
		})
		var latestSighting *publicSighting
		if len(items) > 0 {
			item := items[0]
			latestSighting = &item
		}
		hash := sha256.New()
		for _, item := range items {
			_, _ = fmt.Fprintf(hash, "%s\x00%s\n", item.Date, item.Area)
		}
		latest := ""
		if latestPhotoArea != nil {
			latest = *latestPhotoArea
		}
		_, _ = fmt.Fprintf(hash, "latest_photo_area=%s\n", latest)
		snapshot := &PublicSightingSnapshot{
			Version:         hex.EncodeToString(hash.Sum(nil)),
			LatestPhotoArea: latestPhotoArea,
			LatestSighting:  latestSighting,
			Items:           items,
		}
		s.sightMu.Lock()
		s.sightCache[catID] = sightingCacheEntry{revision: revision, day: today, snapshot: snapshot}
		s.sightMu.Unlock()
		result = snapshot
		return nil
	})
	if err != nil {
		return nil, err
	}
	return result, nil
}

// PublicCandidateCount is used by tests through snapshots only; keep helpers
// unexported to avoid widening the domain surface.
func beijingCaptureDate(raw string) (string, bool) {
	if raw == "" {
		return "", false
	}
	t, err := time.Parse(time.RFC3339Nano, raw)
	if err != nil {
		return "", false
	}
	return t.In(apputil.Beijing).Format("2006-01-02"), true
}

func areaOrder(area string) int {
	switch area {
	case "east":
		return 0
	case "central":
		return 1
	case "west":
		return 2
	default:
		return 3
	}
}

// PublicSightingsVersion returns the visible trajectory version for a cat, or
// nil when the cat no longer exists.
func (s *Service) PublicSightingsVersion(ctx context.Context, catID string) (any, error) {
	snapshot, err := s.PublicSightingSnapshot(ctx, catID)
	if err != nil {
		var ae *apierr.Error
		if errors.As(err, &ae) && ae.Reason == "cat" {
			return nil, nil
		}
		return nil, err
	}
	return snapshot.Version, nil
}

// PublicSightingsPage returns one version-bound page of public coarse records.
func (s *Service) PublicSightingsPage(ctx context.Context, catID string, limit int, cursor, version string) (map[string]any, error) {
	snapshot, err := s.PublicSightingSnapshot(ctx, catID)
	if err != nil {
		return nil, err
	}
	start, reset := 0, false
	if cursor != "" {
		parts := strings.SplitN(cursor, ":", 3)
		if len(parts) != 3 {
			return nil, apierr.InvalidRequest("cursor")
		}
		cursorVersion := parts[0]
		offset, oerr := strconv.Atoi(parts[1])
		cursorCat := parts[2]
		if oerr != nil || offset < 0 {
			return nil, apierr.InvalidRequest("cursor")
		}
		if version == "" || cursorVersion != snapshot.Version || version != snapshot.Version ||
			cursorCat != catID || offset > len(snapshot.Items) {
			reset = true
		} else {
			start = offset
		}
	} else if version != "" && version != snapshot.Version {
		reset = true
	}
	if limit < 1 {
		limit = 20
	}
	if limit > 100 {
		limit = 100
	}
	if start > len(snapshot.Items) {
		start = len(snapshot.Items)
	}
	end := start + limit
	if end > len(snapshot.Items) {
		end = len(snapshot.Items)
	}
	items := make([]publicSighting, 0, end-start)
	items = append(items, snapshot.Items[start:end]...)
	var next any
	if end < len(snapshot.Items) {
		next = fmt.Sprintf("%s:%d:%s", snapshot.Version, end, catID)
	}
	return map[string]any{
		"cat_id":            catID,
		"sightings_version": snapshot.Version,
		"items":             items,
		"next_cursor":       next,
		"reset":             reset,
	}, nil
}

// PutSightingForAdmin replaces one photo's evidence in its own write.
func (s *Service) PutSightingForAdmin(ctx context.Context, photoID string, value *SightingInput) (*Sighting, error) {
	if err := ValidateSightingInput(value); err != nil {
		return nil, err
	}
	var result *Sighting
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var exists int
		if err := tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photos WHERE photo_id=?", photoID).Scan(&exists); errors.Is(err, sql.ErrNoRows) {
			return apierr.ResourceNotFound("photo")
		} else if err != nil {
			return err
		}
		if err := WriteSighting(ctx, tx, photoID, value); err != nil {
			return err
		}
		var err error
		result, err = GetSighting(ctx, tx, photoID)
		return err
	})
	if err != nil {
		return nil, err
	}
	return result, nil
}

// PatchSightingAreaForAdmin edits only area/area_source and preserves the
// photo's captured_at, GPS, accuracy, location_source and consent.
func (s *Service) PatchSightingAreaForAdmin(ctx context.Context, photoID string, area *string) (*Sighting, error) {
	if area != nil && !areaAllowed(*area) {
		return nil, apierr.InvalidRequest("area")
	}
	var result *Sighting
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var exists int
		if err := tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photos WHERE photo_id=?", photoID).Scan(&exists); errors.Is(err, sql.ErrNoRows) {
			return apierr.ResourceNotFound("photo")
		} else if err != nil {
			return err
		}
		current, err := GetSighting(ctx, tx, photoID)
		if err != nil {
			return err
		}
		if current == nil {
			if area == nil {
				result = nil
				return nil
			}
			current = &Sighting{Area: area}
		} else {
			current.Area = area
		}
		if area == nil {
			current.AreaSource = nil
		} else {
			source := "manual"
			current.AreaSource = &source
		}
		if err := writeSightingRow(ctx, tx, photoID, current); err != nil {
			return err
		}
		result, err = GetSighting(ctx, tx, photoID)
		return err
	})
	if err != nil {
		return nil, err
	}
	return result, nil
}

// IdempotencyReceipt replays an earlier upload result or rejects a changed retry.
func IdempotencyReceipt(ctx context.Context, tx *sql.Tx, principal, key, requestSHA string) (map[string]any, int, bool, error) {
	if key == "" {
		return nil, 0, false, nil
	}
	var oldSHA, raw string
	var status int
	err := tx.QueryRowContext(ctx, "SELECT request_sha256,response_status,response_json FROM cat_upload_idempotency WHERE principal=? AND idempotency_key=?", principal, key).Scan(&oldSHA, &status, &raw)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, 0, false, nil
	}
	if err != nil {
		return nil, 0, false, err
	}
	if oldSHA != requestSHA {
		return nil, 0, true, apierr.Conflict("idempotency_conflict", "idempotency_conflict", "该幂等键已用于不同的照片提交")
	}
	var result map[string]any
	if err := json.Unmarshal([]byte(raw), &result); err != nil {
		return nil, 0, false, err
	}
	return result, status, true, nil
}

func SaveIdempotencyReceipt(ctx context.Context, tx *sql.Tx, principal, key, requestSHA string, status int, result map[string]any) error {
	if key == "" {
		return nil
	}
	raw, err := json.Marshal(result)
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, "INSERT INTO cat_upload_idempotency(principal,idempotency_key,request_sha256,response_status,response_json,created_at) VALUES (?,?,?,?,?,?)", principal, key, requestSHA, status, string(raw), apputil.IsoNow())
	return err
}

// NormalizeSightingTime parses and UTC-normalizes a client capture time.
func NormalizeSightingTime(raw string) (time.Time, error) {
	t, err := time.Parse(time.RFC3339Nano, strings.TrimSpace(raw))
	if err != nil {
		return time.Time{}, apierr.InvalidRequest("captured_at")
	}
	return t.UTC(), nil
}
