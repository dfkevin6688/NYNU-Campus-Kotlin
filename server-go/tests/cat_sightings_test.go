package tests_test

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"mime/multipart"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"nynu-campus/server-go/internal/database"
)

func bjMidnight(offsetDays int) time.Time {
	loc := time.FixedZone("CST", 8*3600)
	now := time.Now().In(loc)
	return time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, loc).AddDate(0, 0, offsetDays)
}

func bjNoonRFC3339(offsetDays int) (string, string) {
	day := bjMidnight(offsetDays)
	t := day.Add(12 * time.Hour)
	return t.Format(time.RFC3339), day.Format("2006-01-02")
}

func (e *testEnv) uploadKeyed(key string, fields map[string]string, catIDs []string, fileName string, image []byte) response {
	e.t.Helper()
	var buf bytes.Buffer
	mw := multipart.NewWriter(&buf)
	for k, v := range fields {
		if err := mw.WriteField(k, v); err != nil {
			e.t.Fatal(err)
		}
	}
	for _, cid := range catIDs {
		if err := mw.WriteField("cat_ids", cid); err != nil {
			e.t.Fatal(err)
		}
	}
	fw, err := mw.CreateFormFile("image", fileName)
	if err != nil {
		e.t.Fatal(err)
	}
	if _, err := fw.Write(image); err != nil {
		e.t.Fatal(err)
	}
	if err := mw.Close(); err != nil {
		e.t.Fatal(err)
	}
	h := map[string]string{
		"Authorization": e.basicAuthHeader()["Authorization"],
		"Origin":        "https://mimi.invalid",
		"X-NYNU-CSRF":   e.csrfToken(),
		"Content-Type":  mw.FormDataContentType(),
	}
	if key != "" {
		h["Idempotency-Key"] = key
	}
	return e.do("POST", "/admin/api/photos/upload", buf.Bytes(), h)
}

func TestPublicSightingsDelayAndCursor(t *testing.T) {
	e := newEnv(t)
	catID := e.cat("目击分页猫")
	beijing := time.FixedZone("CST", 8*60*60)
	today := time.Now().In(beijing)
	first := e.photo(catID, true, adminToken)["photo_id"].(string)
	second := e.photo(catID, true, adminToken)["photo_id"].(string)
	third := e.photo(catID, true, adminToken)["photo_id"].(string)
	e.exec(`INSERT INTO cat_photo_sightings(photo_id,area,captured_at) VALUES (?,?,?),(?,?,?),(?,?,?)`,
		first, "east", today.Add(-48*time.Hour).Format(time.RFC3339),
		second, "west", today.Add(-72*time.Hour).Format(time.RFC3339),
		third, "central", today.Format(time.RFC3339))

	response := e.v2Raw("sightings", userToken, map[string]any{"cat_id": catID, "limit": 1})
	if response.status != 200 {
		t.Fatalf("sightings first page: %d %s", response.status, response.body)
	}
	data := response.json(t)["data"].(map[string]any)
	items := data["items"].([]any)
	if len(items) != 1 {
		t.Fatalf("expected one public sighting, got %s", response.body)
	}
	item := items[0].(map[string]any)
	if len(item) != 2 || item["area"] != "east" || item["date"] != today.Add(-48*time.Hour).Format("2006-01-02") {
		t.Fatalf("same-day or unknown sighting leaked: %s", response.body)
	}
	if _, exists := item["latitude"]; exists {
		t.Fatalf("public sighting returned a coordinate: %s", response.body)
	}
	cursor := data["next_cursor"].(string)
	version := data["sightings_version"].(string)
	secondPage := e.v2Raw("sightings", userToken, map[string]any{
		"cat_id": catID, "limit": 1, "cursor": cursor, "sightings_version": version,
	})
	secondData := secondPage.json(t)["data"].(map[string]any)
	secondItems := secondData["items"].([]any)
	if secondPage.status != 200 || len(secondItems) != 1 || secondItems[0].(map[string]any)["area"] != "west" {
		t.Fatalf("cursor should return the remaining public item: %d %s", secondPage.status, secondPage.body)
	}
	if fmt.Sprint(data["reset"]) != "false" {
		t.Fatalf("first page unexpectedly reset: %v", data["reset"])
	}
}

func TestSightingStructuredValidationAndVisibility(t *testing.T) {
	e := newEnv(t)
	catID := e.cat("结构化目击猫")

	reg := e.v2("device", "device-capability-0001", 200)
	if reg["photo_upload_idempotency"] != true {
		t.Fatalf("device response missing photo_upload_idempotency: %v", reg)
	}
	caps := e.adminAPI("GET", "/admin/api/capabilities", nil, false)
	if caps.status != 200 || caps.json(t)["photo_upload_idempotency"] != true {
		t.Fatalf("admin capabilities missing photo_upload_idempotency: %d %s", caps.status, caps.body)
	}

	captured, date := bjNoonRFC3339(-1)
	up := e.v2("photos", adminToken, 202, map[string]any{
		"cat_id": catID, "image": e.image, "direct": true,
		"sighting": map[string]any{
			"batch_area": "east", "area": "west", "captured_at": captured,
			"latitude": 32.12345, "longitude": 118.12345, "accuracy_m": 12.5,
			"location_source": "exif", "location_consent": true,
		},
	})
	pid := up["photo_id"].(string)
	if got := e.queryString("SELECT area FROM cat_photo_sightings WHERE photo_id=?", pid); got != "west" {
		t.Fatalf("area override not stored: %q", got)
	}
	if got := e.queryString("SELECT area_source FROM cat_photo_sightings WHERE photo_id=?", pid); got != "photo" {
		t.Fatalf("area_source = %q", got)
	}
	if got := e.queryString("SELECT captured_at FROM cat_photo_sightings WHERE photo_id=?", pid); got != "2026-12-24T04:00:00Z" &&
		!strings.HasSuffix(got, "Z") {
		t.Fatalf("captured_at not UTC normalized: %q", got)
	}
	if got := e.queryFloat("SELECT accuracy_m FROM cat_photo_sightings WHERE photo_id=?", pid); got != 12.5 {
		t.Fatalf("accuracy_m = %v", got)
	}
	if got := e.queryInt("SELECT location_consent FROM cat_photo_sightings WHERE photo_id=?", pid); got != 1 {
		t.Fatalf("consent = %d", got)
	}
	detail := e.v2("detail", userToken, 200, map[string]any{"cat_id": catID})
	if detail["latest_photo_area"] != "west" {
		t.Fatalf("latest_photo_area = %v (%s)", detail["latest_photo_area"], detail)
	}
	ls := detail["latest_sighting"].(map[string]any)
	if ls["date"] != date || ls["area"] != "west" || len(ls) != 2 {
		t.Fatalf("latest_sighting = %v", ls)
	}
	if strings.Contains(fmt.Sprint(detail), "32.12345") || strings.Contains(fmt.Sprint(detail), captured) {
		t.Fatalf("detail leaked precise evidence: %v", detail)
	}
	page := e.v2("sightings", userToken, 200, map[string]any{"cat_id": catID, "limit": 20})
	items := page["items"].([]any)
	if len(items) != 1 {
		t.Fatalf("public sightings = %v", page)
	}
	item := items[0].(map[string]any)
	if len(item) != 2 || item["date"] != date || item["area"] != "west" {
		t.Fatalf("public item leaked fields: %v", item)
	}

	// batch_area inherited without area -> source batch; explicit area:null clears it.
	up2 := e.v2("photos", adminToken, 202, map[string]any{
		"cat_id": catID, "image": e.image2, "direct": true,
		"sighting": map[string]any{"batch_area": "east", "captured_at": captured},
	})
	pid2 := up2["photo_id"].(string)
	if got := e.queryString("SELECT area||'|'||area_source FROM cat_photo_sightings WHERE photo_id=?", pid2); got != "east|batch" {
		t.Fatalf("batch inheritance = %q", got)
	}
	cleared := e.v2("photos", adminToken, 202, map[string]any{
		"cat_id": catID, "image": jpegDataURL(t, 150, 150, 20, 30, 40), "direct": true,
		"sighting": map[string]any{"batch_area": "east", "area": nil, "captured_at": captured},
	})
	pid3 := cleared["photo_id"].(string)
	if got := e.queryInt("SELECT COUNT(*) FROM cat_photo_sightings WHERE photo_id=? AND area IS NOT NULL", pid3); got != 0 {
		t.Fatalf("explicit area null did not clear: %d", got)
	}

	// Latest photo today is not public, but latest_sighting still comes from an
	// older eligible record. Control reviewed_at ordering explicitly.
	todayCaptured, _ := bjNoonRFC3339(0)
	up4 := e.v2("photos", adminToken, 202, map[string]any{
		"cat_id": catID, "image": jpegDataURL(t, 152, 152, 30, 30, 30), "direct": true,
		"sighting": map[string]any{"batch_area": "central", "captured_at": todayCaptured},
	})
	pid4 := up4["photo_id"].(string)
	e.exec("UPDATE cat_photos SET reviewed_at=? WHERE photo_id=?", "2099-01-01T00:00:04+08:00", pid4)
	e.exec("UPDATE cat_photos SET reviewed_at=? WHERE photo_id=?", "2026-01-01T00:00:01+08:00", pid)
	detail = e.v2("detail", userToken, 200, map[string]any{"cat_id": catID})
	if detail["latest_photo_area"] != nil {
		t.Fatalf("today's latest photo must not expose area: %v", detail["latest_photo_area"])
	}
	if ls := detail["latest_sighting"].(map[string]any); ls["date"] != date || ls["area"] != "east" {
		t.Fatalf("latest_sighting must be selected independently with area ordering: %v", ls)
	}

	// Invalid structured inputs are rejected without creating photos.
	badSightings := []map[string]any{
		{"batch_area": "north"},
		{"area": "west", "latitude": 32.0},
		{"latitude": 32.0, "longitude": 118.0, "location_source": "exif"},
		{"latitude": 32.0, "longitude": 118.0, "location_source": "exif", "location_consent": false},
		{"accuracy_m": 5},
		{"location_source": "exif"},
		{"captured_at": "2026-12-23T11:20:00"},
		{"latitude": "32.0", "longitude": 118.0, "location_source": "exif", "location_consent": true},
		{"unknown": 1},
	}
	for i, s := range badSightings {
		r := e.v2Raw("photos", userToken, map[string]any{
			"cat_id": catID, "image": jpegDataURL(t, 151, 151, 5, uint8(i), 9), "sighting": s,
		})
		if r.status != 400 {
			t.Fatalf("invalid sighting %d accepted: %d %s", i, r.status, r.body)
		}
	}
}

func (e *testEnv) queryFloat(query string, args ...any) float64 {
	e.t.Helper()
	var v float64
	if err := e.db.Read(context.Background(), func(ctx context.Context, tx *sqlTx) error {
		return tx.QueryRowContext(ctx, query, args...).Scan(&v)
	}); err != nil {
		e.t.Fatalf("query %q: %v", query, err)
	}
	return v
}

func TestSightingsPaginationVersionLegacyAndCaption(t *testing.T) {
	e := newEnv(t)
	catA := e.cat("分页猫甲")
	catB := e.cat("分页猫乙")
	insertSightingPhoto := func(cat, pid, area, source, captured string) {
		e.exec(`INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,caption,status,created_at,reviewed_at)
			VALUES (?,?,?,?,?,?,?,?,?)`, pid, cat, "test", "original/"+pid+".jpg", "thumb/"+pid+".jpg", "普通说明", "approved",
			"2026-01-01T00:00:00+08:00", "2026-01-01T00:00:00+08:00")
		e.exec(`INSERT INTO cat_photo_sightings(photo_id,area,area_source,captured_at) VALUES (?,?,?,?)`, pid, area, source, captured)
	}
	iso := func(offset int, hour int) string {
		t := bjMidnight(offset).Add(time.Duration(hour) * time.Hour)
		return t.UTC().Format(time.RFC3339)
	}
	p1 := "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	p2 := "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
	p3 := "cccccccccccccccccccccccccccccccc"
	p4 := "dddddddddddddddddddddddddddddddd"
	p5 := "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"
	insertSightingPhoto(catA, p1, "west", "photo", iso(-1, 10))
	insertSightingPhoto(catA, p2, "central", "photo", iso(-1, 11))
	insertSightingPhoto(catA, p3, "east", "photo", iso(-1, 9))
	insertSightingPhoto(catA, p4, "east", "photo", iso(-1, 8)) // same date/area, deduplicated
	insertSightingPhoto(catA, p5, "west", "photo", iso(-2, 12))
	// Same visible data for catB so cursor scoping can be tested independently.
	insertSightingPhoto(catB, "fffffffffffffffffffffffffffffff1", "west", "photo", iso(-1, 10))
	insertSightingPhoto(catB, "fffffffffffffffffffffffffffffff2", "central", "photo", iso(-1, 11))
	insertSightingPhoto(catB, "fffffffffffffffffffffffffffffff3", "east", "photo", iso(-1, 9))
	insertSightingPhoto(catB, "fffffffffffffffffffffffffffffff4", "west", "photo", iso(-2, 12))

	first := e.v2("sightings", userToken, 200, map[string]any{"cat_id": catA, "limit": 2})
	items := first["items"].([]any)
	if len(items) != 2 {
		t.Fatalf("first page %v", first)
	}
	if items[0].(map[string]any)["area"] != "east" || items[1].(map[string]any)["area"] != "central" {
		t.Fatalf("same-day area order wrong: %v", items)
	}
	version := first["sightings_version"].(string)
	cursor, _ := first["next_cursor"].(string)
	second := e.v2("sightings", userToken, 200, map[string]any{
		"cat_id": catA, "limit": 2, "cursor": cursor, "sightings_version": version,
	})
	if second["reset"] != false {
		t.Fatalf("continuation reset: %v", second)
	}
	secondItems := second["items"].([]any)
	if len(secondItems) != 2 || secondItems[0].(map[string]any)["area"] != "west" ||
		secondItems[1].(map[string]any)["date"] != bjMidnight(-2).Format("2006-01-02") {
		t.Fatalf("second page wrong: %v", secondItems)
	}
	if second["next_cursor"] != nil {
		t.Fatalf("expected null next_cursor: %v", second["next_cursor"])
	}
	if e.queryInt("SELECT COUNT(*) FROM cat_photo_sightings") != 9 {
		t.Fatal("fixture")
	}
	// Cursor from another cat must reset even if version hashes match.
	cross := e.v2("sightings", userToken, 200, map[string]any{
		"cat_id": catB, "limit": 1, "cursor": cursor, "sightings_version": version,
	})
	if cross["reset"] != true || len(cross["items"].([]any)) != 1 {
		t.Fatalf("cross-cat cursor must reset: %v", cross)
	}
	// Update projection: version now mismatches and pagination resets to first page.
	e.exec("UPDATE cat_photo_sightings SET area='west' WHERE photo_id IN (?,?)", p3, p4)
	stale := e.v2("sightings", userToken, 200, map[string]any{
		"cat_id": catA, "limit": 2, "cursor": cursor, "sightings_version": version,
	})
	if stale["reset"] != true || stale["sightings_version"] == version {
		t.Fatalf("stale version must reset with new version: %v", stale)
	}
	if got := e.v2("sightings", userToken, 200, map[string]any{"cat_id": catA, "limit": 100}); len(got["items"].([]any)) != 3 {
		t.Fatalf("expected 3 distinct date/area records, got %v", got["items"])
	}
	if r := e.v2Raw("sightings", userToken, map[string]any{"cat_id": catA, "limit": 101}); r.status != 400 {
		t.Fatalf("limit 101 should be invalid: %d", r.status)
	}
	if r := e.v2Raw("sightings", userToken, map[string]any{"cat_id": catA, "limit": 0}); r.status != 400 {
		t.Fatalf("limit 0 should be invalid: %d", r.status)
	}
	if r := e.v2Raw("sightings", userToken, map[string]any{"cat_id": "missing-cat"}); r.status != 404 {
		t.Fatalf("missing cat should be 404: %d %s", r.status, r.body)
	}
	if r := e.v2Raw("sightings", blockToken, map[string]any{"cat_id": catA}); r.status != 403 {
		t.Fatalf("blocked device should not read sightings: %d %s", r.status, r.body)
	}
	empty := e.v2("sightings", userToken, 200, map[string]any{"cat_id": catB, "limit": 20})
	_ = empty
	emptyCat := e.cat("空历史猫")
	emptyPage := e.v2("sightings", userToken, 200, map[string]any{"cat_id": emptyCat})
	if items, ok := emptyPage["items"].([]any); !ok || len(items) != 0 || emptyPage["next_cursor"] != nil {
		t.Fatalf("empty history shape wrong: %v", emptyPage)
	}

	// /updates carries sightings_version even on a catalog version hit, and null
	// after the cat is deleted.
	detail := e.v2("detail", userToken, 200, map[string]any{"cat_id": catA})
	catVersion := detail["version"].(string)
	upd := e.v2("updates", userToken, 200, map[string]any{
		"known": map[string]any{}, "version": catVersion, "sightings_cat_id": catA,
	})
	if upd["sightings_version"] != detail["sightings_version"] {
		t.Fatalf("updates sightings_version mismatch: %v vs %v", upd["sightings_version"], detail["sightings_version"])
	}
	plain := e.v2("updates", userToken, 200, map[string]any{"known": map[string]any{}, "version": catVersion})
	if _, exists := plain["sightings_version"]; exists {
		t.Fatalf("updates without sightings_cat_id must keep old shape")
	}
	deletedCat := e.cat("待删猫")
	e.exec("DELETE FROM cats WHERE cat_id=?", deletedCat)
	updDel := e.v2("updates", userToken, 200, map[string]any{"known": map[string]any{}, "sightings_cat_id": deletedCat})
	if v, ok := updDel["sightings_version"]; !ok || v != nil {
		t.Fatalf("deleted cat sightings_version must be null: %v", updDel)
	}

	// Legacy exact-format captions obey delay/source rules; other captions stay.
	card := func(pid, caption string) {
		e.exec(`INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,caption,status,created_at,reviewed_at)
			VALUES (?,?,?,?,?,?,?,?,?)`, pid, catB, "test", "original/"+pid+".jpg", "thumb/"+pid+".jpg", caption, "approved",
			"2026-01-02T00:00:00+08:00", "2026-01-02T00:00:00+08:00")
	}
	pLegacy := "11111111111111111111111111111111"
	card(pLegacy, "拍摄区域：东区")
	e.exec(`INSERT INTO cat_photo_sightings(photo_id,area,area_source,captured_at) VALUES (?,?,?,?)`,
		pLegacy, "east", "legacy_caption", iso(-1, 10))
	pToday := "22222222222222222222222222222222"
	card(pToday, "拍摄区域：中区")
	e.exec(`INSERT INTO cat_photo_sightings(photo_id,area,area_source,captured_at) VALUES (?,?,?,?)`,
		pToday, "central", "manual", iso(0, 10))
	pNormal := "33333333333333333333333333333333"
	card(pNormal, "午后照片")
	gallery := e.v2("gallery", userToken, 200, map[string]any{"cat_id": catB, "limit": 24})
	caps := map[string]string{}
	for _, raw := range gallery["photos"].([]any) {
		ph := raw.(map[string]any)
		caps[ph["photo_id"].(string)] = ph["caption"].(string)
	}
	if caps[pLegacy] != "" || caps[pToday] != "" || caps[pNormal] != "午后照片" {
		t.Fatalf("public captions wrong: %v", caps)
	}
	// Admin correction of legacy area source makes the exact-format caption visible.
	patch := e.adminAPI("PATCH", "/admin/api/photos/"+pLegacy+"/sighting", map[string]any{"area": "east"}, true)
	if patch.status != 200 {
		t.Fatalf("patch legacy area: %d %s", patch.status, patch.body)
	}
	if got := e.queryString("SELECT area_source FROM cat_photo_sightings WHERE photo_id=?", pLegacy); got != "manual" {
		t.Fatalf("legacy correction source = %q", got)
	}
	gallery = e.v2("gallery", userToken, 200, map[string]any{"cat_id": catB, "limit": 24})
	caps = map[string]string{}
	for _, raw := range gallery["photos"].([]any) {
		ph := raw.(map[string]any)
		caps[ph["photo_id"].(string)] = ph["caption"].(string)
	}
	if caps[pLegacy] != "拍摄区域：东区" {
		t.Fatalf("corrected legacy caption should show: %v", caps)
	}
}

func TestAdminSightingEvidencePatchAndReprojection(t *testing.T) {
	e := newEnv(t)
	catA := e.cat("目击管理甲")
	catB := e.cat("目击管理乙")
	captured, date := bjNoonRFC3339(-1)
	up := e.v2("photos", userToken, 202, map[string]any{
		"cat_id": catA, "image": e.image,
		"sighting": map[string]any{
			"batch_area": "east", "captured_at": captured,
			"latitude": 32.5, "longitude": 118.5, "accuracy_m": 8.5,
			"location_source": "manual", "location_consent": true,
		},
	})
	pid := up["photo_id"].(string)
	// Detail returns all 7 evidence fields (nulls included) when present.
	get := e.adminAPI("GET", "/admin/api/photos/"+pid, nil, false)
	if get.status != 200 {
		t.Fatalf("admin photo detail: %d %s", get.status, get.body)
	}
	photoObj := get.json(t)["photo"].(map[string]any)
	sg := photoObj["sighting"].(map[string]any)
	if sg["area"] != "east" || sg["area_source"] != "batch" || fmt.Sprint(sg["latitude"]) != "32.5" ||
		fmt.Sprint(sg["longitude"]) != "118.5" || fmt.Sprint(sg["accuracy_m"]) != "8.5" || sg["location_source"] != "manual" {
		t.Fatalf("admin photo sighting = %v", sg)
	}
	if _, hasConsent := sg["location_consent"]; hasConsent {
		t.Fatalf("admin evidence shape unexpectedly exposes consent: %v", sg)
	}
	// Pending submission is not public yet; cat sightings detail includes it.
	detailBefore := e.v2("detail", userToken, 200, map[string]any{"cat_id": catA})
	if detailBefore["latest_sighting"] != nil {
		t.Fatalf("pending sighting leaked: %v", detailBefore)
	}
	catList := e.adminAPI("GET", "/admin/api/cats/"+catA+"/sightings?page=1&page_size=20", nil, false)
	if catList.status != 200 {
		t.Fatalf("admin cat sightings: %d %s", catList.status, catList.body)
	}
	cl := catList.json(t)
	if num(cl["total"]) != 1 || len(cl["items"].([]any)) != 1 {
		t.Fatalf("admin cat sightings payload: %v", cl)
	}
	item := cl["items"].([]any)[0].(map[string]any)
	if item["photo_id"] != pid || item["status"] != "pending" || item["sighting"].(map[string]any)["area"] != "east" {
		t.Fatalf("admin cat sighting item: %v", item)
	}

	// Approve -> public projection appears and version changes.
	approve := e.adminAPI("POST", "/admin/api/photos/"+pid+"/action", map[string]any{"action": "approve"}, true)
	if approve.status != 200 {
		t.Fatalf("approve: %d %s", approve.status, approve.body)
	}
	detailAfter := e.v2("detail", userToken, 200, map[string]any{"cat_id": catA})
	if detailAfter["sightings_version"] == detailBefore["sightings_version"] ||
		detailAfter["latest_photo_area"] != "east" ||
		detailAfter["latest_sighting"].(map[string]any)["date"] != date {
		t.Fatalf("public projection after approve wrong: %v", detailAfter)
	}

	// Area-only PATCH preserves time/coords/accuracy/source/consent.
	areaPatch := e.adminAPI("PATCH", "/admin/api/photos/"+pid+"/sighting", map[string]any{"area": "central"}, true)
	if areaPatch.status != 200 {
		t.Fatalf("area-only patch: %d %s", areaPatch.status, areaPatch.body)
	}
	ps := areaPatch.json(t)["sighting"].(map[string]any)
	if ps["area"] != "central" || ps["area_source"] != "manual" || fmt.Sprint(ps["latitude"]) != "32.5" ||
		fmt.Sprint(ps["longitude"]) != "118.5" || fmt.Sprint(ps["accuracy_m"]) != "8.5" || ps["location_source"] != "manual" ||
		ps["captured_at"] == nil {
		t.Fatalf("area-only patch lost fields: %v", ps)
	}
	if got := e.queryInt("SELECT location_consent FROM cat_photo_sightings WHERE photo_id=?", pid); got != 1 {
		t.Fatal("area-only patch lost consent")
	}
	detailCentral := e.v2("detail", userToken, 200, map[string]any{"cat_id": catA})
	if detailCentral["latest_sighting"].(map[string]any)["area"] != "central" {
		t.Fatalf("public trajectory not reprojected: %v", detailCentral)
	}
	// area:null clears only area, preserving remaining evidence.
	clearArea := e.adminAPI("PATCH", "/admin/api/photos/"+pid+"/sighting", map[string]any{"area": nil}, true)
	if clearArea.status != 200 {
		t.Fatalf("area null: %d %s", clearArea.status, clearArea.body)
	}
	ca := clearArea.json(t)["sighting"].(map[string]any)
	if ca["area"] != nil || ca["area_source"] != nil || fmt.Sprint(ca["latitude"]) != "32.5" || ca["location_source"] != "manual" {
		t.Fatalf("area null patch wrong: %v", ca)
	}
	detailCleared := e.v2("detail", userToken, 200, map[string]any{"cat_id": catA})
	if detailCleared["latest_sighting"] != nil || detailCleared["latest_photo_area"] != nil {
		t.Fatalf("cleared area still public: %v", detailCleared)
	}

	// Full replace clears omitted fields and requires consent for coordinates.
	full := e.adminAPI("PATCH", "/admin/api/photos/"+pid+"/sighting", map[string]any{
		"sighting": map[string]any{"area": "west", "captured_at": "2026-12-23T11:20:00Z"},
	}, true)
	if full.status != 200 {
		t.Fatalf("full replace: %d %s", full.status, full.body)
	}
	fs := full.json(t)["sighting"].(map[string]any)
	if fs["area"] != "west" || fs["captured_at"] != "2026-12-23T11:20:00Z" || fs["latitude"] != nil ||
		fs["location_source"] != nil || fs["accuracy_m"] != nil {
		t.Fatalf("full replace did not clear omitted fields: %v", fs)
	}
	if got := e.queryInt("SELECT location_consent FROM cat_photo_sightings WHERE photo_id=?", pid); got != 0 {
		t.Fatal("full replace should clear old consent")
	}
	badCoord := e.adminAPI("PATCH", "/admin/api/photos/"+pid+"/sighting", map[string]any{
		"sighting": map[string]any{"latitude": 32.0, "longitude": 118.0, "location_source": "manual"},
	}, true)
	if badCoord.status != 400 {
		t.Fatalf("coordinates without consent must fail: %d %s", badCoord.status, badCoord.body)
	}
	withCoord := e.adminAPI("PATCH", "/admin/api/photos/"+pid+"/sighting", map[string]any{
		"sighting": map[string]any{
			"area": "west", "captured_at": "2026-12-23T11:20:00Z",
			"latitude": 32.25, "longitude": 118.75, "accuracy_m": 4,
			"location_source": "manual", "location_consent": true,
		},
	}, true)
	if withCoord.status != 200 {
		t.Fatalf("full replace coords: %d %s", withCoord.status, withCoord.body)
	}
	if got := e.queryInt("SELECT location_consent FROM cat_photo_sightings WHERE photo_id=?", pid); got != 1 {
		t.Fatal("full replace consent not stored")
	}
	// Clearing area only must keep these new coordinates and consent.
	clear2 := e.adminAPI("PATCH", "/admin/api/photos/"+pid+"/sighting", map[string]any{"area": nil}, true)
	if clear2.status != 200 {
		t.Fatalf("clear area2: %d %s", clear2.status, clear2.body)
	}
	if got := e.queryFloat("SELECT latitude FROM cat_photo_sightings WHERE photo_id=?", pid); got != 32.25 {
		t.Fatalf("area clear lost latitude: %v", got)
	}
	if got := e.queryInt("SELECT location_consent FROM cat_photo_sightings WHERE photo_id=?", pid); got != 1 {
		t.Fatal("area clear lost consent2")
	}
	// sighting:null clears the entire row and removes it from admin listings.
	clearAll := e.adminAPI("PATCH", "/admin/api/photos/"+pid+"/sighting", map[string]any{"sighting": nil}, true)
	if clearAll.status != 200 || clearAll.json(t)["sighting"] != nil {
		t.Fatalf("clear all: %d %s", clearAll.status, clearAll.body)
	}
	afterClear := e.adminAPI("GET", "/admin/api/photos/"+pid, nil, false)
	if afterClear.json(t)["photo"].(map[string]any)["sighting"] != nil {
		t.Fatalf("cleared sighting still returned: %s", afterClear.body)
	}
	catList = e.adminAPI("GET", "/admin/api/cats/"+catA+"/sightings", nil, false)
	if num(catList.json(t)["total"]) != 0 {
		t.Fatalf("cleared sighting still listed: %s", catList.body)
	}
	for _, bad := range []map[string]any{
		{},
		{"area": "east", "sighting": nil},
		{"area": "north"},
		{"sighting": map[string]any{"unknown": 1}},
	} {
		r := e.adminAPI("PATCH", "/admin/api/photos/"+pid+"/sighting", bad, true)
		if r.status != 400 {
			t.Fatalf("invalid patch %v accepted: %d %s", bad, r.status, r.body)
		}
	}
	if r := e.adminAPI("PATCH", "/admin/api/photos/ffffffffffffffffffffffffffffffff/sighting", map[string]any{"area": "east"}, true); r.status != 404 {
		t.Fatalf("missing photo patch should be 404: %d %s", r.status, r.body)
	}

	// Re-create public sighting, then move primary ownership via tags: projection
	// disappears from A and appears under B.
	e.adminAPI("PATCH", "/admin/api/photos/"+pid+"/sighting", map[string]any{
		"sighting": map[string]any{"area": "east", "captured_at": captured},
	}, true)
	e.adminAPI("POST", "/admin/api/photos/"+pid+"/action", map[string]any{"action": "approve"}, true)
	move := e.adminAPI("POST", "/admin/api/photos/"+pid+"/tags", map[string]any{
		"cat_ids": []string{catB}, "primary_cat_id": catB,
	}, true)
	if move.status != 200 {
		t.Fatalf("primary move: %d %s", move.status, move.body)
	}
	detailA := e.v2("detail", userToken, 200, map[string]any{"cat_id": catA})
	detailB := e.v2("detail", userToken, 200, map[string]any{"cat_id": catB})
	if detailA["latest_sighting"] != nil || detailB["latest_sighting"].(map[string]any)["area"] != "east" {
		t.Fatalf("primary move did not reproject: A=%v B=%v", detailA, detailB)
	}

	// Delete -> trajectory disappears.
	del := e.adminAPI("POST", "/admin/api/photos/"+pid+"/action", map[string]any{
		"action": "delete", "confirm": "PERMANENT_DELETE",
	}, true)
	if del.status != 200 {
		t.Fatalf("delete photo: %d %s", del.status, del.body)
	}
	detailB = e.v2("detail", userToken, 200, map[string]any{"cat_id": catB})
	if detailB["latest_sighting"] != nil {
		t.Fatalf("deleted photo still public: %v", detailB)
	}
}

func TestSightingRejectCancelRestoreAndAdminListOrdering(t *testing.T) {
	e := newEnv(t)
	catID := e.cat("审核状态猫")
	captured, _ := bjNoonRFC3339(-1)

	// Pending with eligible evidence stays hidden; reject keeps it hidden; restore
	// returns to pending; approve publishes; delete removes.
	pending := e.v2("photos", userToken, 202, map[string]any{
		"cat_id": catID, "image": e.image,
		"sighting": map[string]any{"area": "east", "captured_at": captured},
	})
	pid := pending["photo_id"].(string)
	detail := e.v2("detail", userToken, 200, map[string]any{"cat_id": catID})
	if detail["latest_sighting"] != nil {
		t.Fatal("pending photo visible")
	}
	if r := e.adminAPI("POST", "/admin/api/photos/"+pid+"/action", map[string]any{"action": "reject"}, true); r.status != 200 {
		t.Fatalf("reject: %d %s", r.status, r.body)
	}
	if e.queryString("SELECT status FROM cat_photos WHERE photo_id=?", pid) != "rejected" {
		t.Fatal("reject status wrong")
	}
	if r := e.adminAPI("POST", "/admin/api/photos/"+pid+"/action", map[string]any{"action": "restore"}, true); r.status != 200 {
		t.Fatalf("restore: %d %s", r.status, r.body)
	}
	if e.queryString("SELECT status FROM cat_photos WHERE photo_id=?", pid) != "pending" {
		t.Fatal("restore must return to pending")
	}
	if detail = e.v2("detail", userToken, 200, map[string]any{"cat_id": catID}); detail["latest_sighting"] != nil {
		t.Fatal("restored pending photo visible")
	}
	if r := e.adminAPI("POST", "/admin/api/photos/"+pid+"/action", map[string]any{"action": "approve"}, true); r.status != 200 {
		t.Fatalf("approve: %d %s", r.status, r.body)
	}
	if detail = e.v2("detail", userToken, 200, map[string]any{"cat_id": catID}); detail["latest_sighting"] == nil {
		t.Fatal("approved photo not visible")
	}

	// Cancel pending submission removes it from queue and never publishes.
	pending2 := e.v2("photos", userToken, 202, map[string]any{
		"cat_id": catID, "image": e.image2,
		"sighting": map[string]any{"area": "west", "captured_at": captured},
	})
	pid2 := pending2["photo_id"].(string)
	if r := e.v2("photo/cancel", userToken, 200, map[string]any{"photo_id": pid2}); r["cancelled"] != true {
		t.Fatalf("cancel: %v", r)
	}
	if e.queryString("SELECT status FROM cat_photos WHERE photo_id=?", pid2) != "cancelled" {
		t.Fatal("cancel status wrong")
	}
	if detail = e.v2("detail", userToken, 200, map[string]any{"cat_id": catID}); detail["latest_sighting"].(map[string]any)["area"] != "east" {
		t.Fatalf("cancelled photo affected projection: %v", detail)
	}

	// Admin cat sightings ordering: known captured_at desc, unknown tail, photo_id desc.
	listCat := e.cat("管理列表猫")
	stamp := "2026-01-03T00:00:00+08:00"
	insert := func(pid, status, captured string) {
		e.exec(`INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,caption,status,created_at,reviewed_at)
			VALUES (?,?,?,?,?,?,?,?,?)`, pid, listCat, "test", "original/"+pid+".jpg", "thumb/"+pid+".jpg", "", status, stamp, stamp)
		e.exec(`INSERT INTO cat_photo_sightings(photo_id,area,captured_at) VALUES (?,?,?)`, pid, "east", captured)
	}
	older := "11111111111111111111111111111a"
	newerLo := "11111111111111111111111111111b"
	newerHi := "fffffffffffffffffffffffffffffffe"
	insert(older, "approved", "2026-12-20T10:00:00Z")
	insert(newerLo, "pending", "2026-12-22T10:00:00Z")
	insert(newerHi, "rejected", "2026-12-22T10:00:00Z")
	// unknown captured_at + a tag-associated photo owned by another cat.
	unknownID := "0000000000000000000000000000000a"
	e.exec(`INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,caption,status,created_at,reviewed_at)
		VALUES (?,?,?,?,?,?,?,?,?)`, unknownID, listCat, "test", "o", "t", "", "approved", stamp, stamp)
	e.exec(`INSERT INTO cat_photo_sightings(photo_id,area,captured_at) VALUES (?,?,NULL)`, unknownID, "west")
	tagged := "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaab"
	otherCat := e.cat("他猫归属")
	e.exec(`INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,caption,status,created_at,reviewed_at)
		VALUES (?,?,?,?,?,?,?,?,?)`, tagged, otherCat, "test", "o", "t", "", "approved", stamp, stamp)
	e.exec(`INSERT INTO cat_photo_sightings(photo_id,area,captured_at) VALUES (?,?,?)`, tagged, "central", "2026-12-21T10:00:00Z")
	e.exec(`INSERT INTO cat_photo_tags(tag_id,photo_id,cat_id,device_hash,status) VALUES (?,?,?,?,?)`,
		"tag-assoc-000000000000000000000000", tagged, listCat, "test", "approved")
	page1 := e.adminAPI("GET", "/admin/api/cats/"+listCat+"/sightings?page=1&page_size=3", nil, false)
	if page1.status != 200 {
		t.Fatalf("admin cat sightings order: %d %s", page1.status, page1.body)
	}
	obj := page1.json(t)
	if num(obj["total"]) != 5 || num(obj["page"]) != 1 || num(obj["page_size"]) != 3 {
		t.Fatalf("admin page meta wrong: %v", obj)
	}
	gotIDs := []string{}
	for _, raw := range obj["items"].([]any) {
		it := raw.(map[string]any)
		gotIDs = append(gotIDs, it["photo_id"].(string))
	}
	want := []string{newerHi, newerLo, tagged}
	if strings.Join(gotIDs, ",") != strings.Join(want, ",") {
		t.Fatalf("ordering page1 = %v want %v", gotIDs, want)
	}
	page2 := e.adminAPI("GET", "/admin/api/cats/"+listCat+"/sightings?page=2&page_size=3", nil, false)
	gotIDs = gotIDs[:0]
	for _, raw := range page2.json(t)["items"].([]any) {
		gotIDs = append(gotIDs, raw.(map[string]any)["photo_id"].(string))
	}
	if len(gotIDs) != 2 || gotIDs[0] != older || gotIDs[1] != unknownID {
		t.Fatalf("ordering page2 = %v", gotIDs)
	}
	if r := e.adminAPI("GET", "/admin/api/cats/no-such-cat/sightings", nil, false); r.status != 404 {
		t.Fatalf("unknown cat admin sightings should be 404: %d %s", r.status, r.body)
	}

	// Admin photo list review_cursor and polling.
	pl := e.adminAPI("GET", "/admin/api/photos", nil, false)
	if pl.status != 200 {
		t.Fatalf("photo list: %d %s", pl.status, pl.body)
	}
	cursor := pl.json(t)["review_cursor"].(string)
	newPending := e.v2("photos", userToken, 202, map[string]any{"cat_id": catID, "image": jpegDataURL(t, 160, 160, 9, 9, 9)})
	_ = newPending
	poll := e.adminAPI("GET", "/admin/api/photos?review_since="+cursor, nil, false)
	if poll.status != 200 {
		t.Fatalf("review poll: %d %s", poll.status, poll.body)
	}
	pollObj := poll.json(t)
	if num(pollObj["new_pending"]) < 1 || pollObj["review_cursor"] == cursor {
		t.Fatalf("review poll did not detect new pending: %v", pollObj)
	}
	if r := e.adminAPI("GET", "/admin/api/photos?review_since=bad", nil, false); r.status != 400 {
		t.Fatalf("bad review cursor should be 400: %d %s", r.status, r.body)
	}
}

func TestUploadIdempotencyV2AndAdmin(t *testing.T) {
	e := newEnv(t)
	catA := e.cat("幂等猫甲")
	catB := e.cat("幂等猫乙")
	key := "upload-key-0000000000000001"
	body := map[string]any{
		"cat_id": catA, "image": e.image, "caption": "第一张",
		"sighting": map[string]any{"batch_area": "east", "area": "central"},
	}
	first := e.v2Raw("photos", userToken, body, map[string]string{"Idempotency-Key": key})
	if first.status != 202 {
		t.Fatalf("keyed upload: %d %s", first.status, first.body)
	}
	pid := first.json(t)["data"].(map[string]any)["photo_id"].(string)
	again := e.v2Raw("photos", userToken, body, map[string]string{"Idempotency-Key": key})
	if again.status != 202 || again.json(t)["data"].(map[string]any)["photo_id"] != pid {
		t.Fatalf("idempotent replay wrong: %d %s", again.status, again.body)
	}
	if e.queryInt("SELECT COUNT(*) FROM cat_photos WHERE caption='第一张'") != 1 {
		t.Fatal("replay created duplicate photo")
	}
	// JSON key order changes do not alter the digest.
	reordered := `{"caption":"第一张","sighting":{"area":"central","batch_area":"east"},"image":` +
		mustJSONString(e.image) + `,"cat_id":"` + catA + `","token":"` + userToken + `"}`
	ro := e.do("POST", "/v2/mimi/photos", []byte(reordered), map[string]string{
		"Content-Type": "application/json", "Idempotency-Key": key,
	})
	if ro.status != 202 || ro.json(t)["data"].(map[string]any)["photo_id"] != pid {
		t.Fatalf("reordered replay wrong: %d %s", ro.status, ro.body)
	}
	changed := map[string]any{
		"cat_id": catA, "image": e.image, "caption": "改文案",
		"sighting": map[string]any{"batch_area": "east", "area": "central"},
	}
	conflict := e.v2Raw("photos", userToken, changed, map[string]string{"Idempotency-Key": key})
	if conflict.status != 409 || conflict.json(t)["error"].(map[string]any)["code"] != "idempotency_conflict" {
		t.Fatalf("changed caption must conflict: %d %s", conflict.status, conflict.body)
	}
	changedArea := map[string]any{
		"cat_id": catA, "image": e.image, "caption": "第一张",
		"sighting": map[string]any{"batch_area": "east", "area": "west"},
	}
	if r := e.v2Raw("photos", userToken, changedArea, map[string]string{"Idempotency-Key": key}); r.status != 409 {
		t.Fatalf("changed sighting must conflict: %d %s", r.status, r.body)
	}
	if r := e.v2Raw("photos", userToken, body, map[string]string{"Idempotency-Key": "short"}); r.status != 400 {
		t.Fatalf("short key should be 400: %d %s", r.status, r.body)
	}
	// Same key from a different principal is an independent scope.
	other := e.v2Raw("photos", otherToken, body, map[string]string{"Idempotency-Key": key})
	if other.status != 202 || other.json(t)["data"].(map[string]any)["photo_id"] == pid {
		t.Fatalf("other principal must not share receipt: %d %s", other.status, other.body)
	}
	// Validation failures never create receipts; the same key can be retried.
	retryKey := "upload-key-0000000000000002"
	bad := e.v2Raw("photos", userToken, map[string]any{
		"cat_id": catA, "image": e.image, "sighting": map[string]any{"area": "north"},
	}, map[string]string{"Idempotency-Key": retryKey})
	if bad.status != 400 {
		t.Fatalf("bad sighting upload: %d", bad.status)
	}
	if e.queryInt("SELECT COUNT(*) FROM cat_upload_idempotency WHERE idempotency_key=?", retryKey) != 0 {
		t.Fatal("validation failure stored a receipt")
	}
	good := e.v2Raw("photos", userToken, map[string]any{
		"cat_id": catA, "image": e.image2, "sighting": map[string]any{"area": "east"},
	}, map[string]string{"Idempotency-Key": retryKey})
	if good.status != 202 {
		t.Fatalf("retry same key after validation failure: %d %s", good.status, good.body)
	}
	// Replay survives permanent deletion of the photo.
	pid2 := good.json(t)["data"].(map[string]any)["photo_id"].(string)
	if r := e.adminAPI("POST", "/admin/api/photos/"+pid2+"/action", map[string]any{
		"action": "delete", "confirm": "PERMANENT_DELETE",
	}, true); r.status != 200 {
		t.Fatalf("delete keyed photo: %d %s", r.status, r.body)
	}
	replayDeleted := e.v2Raw("photos", userToken, map[string]any{
		"cat_id": catA, "image": e.image2, "sighting": map[string]any{"area": "east"},
	}, map[string]string{"Idempotency-Key": retryKey})
	if replayDeleted.status != 202 || replayDeleted.json(t)["data"].(map[string]any)["photo_id"] != pid2 {
		t.Fatalf("replay after delete failed: %d %s", replayDeleted.status, replayDeleted.body)
	}

	// Concurrent same-key submissions only create one photo.
	concKey := "upload-key-0000000000000003"
	concImage := jpegDataURL(t, 170, 170, 77, 12, 34)
	var wg sync.WaitGroup
	ids := make([]string, 4)
	errs := make([]string, 4)
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			r := e.v2Raw("photos", otherToken, map[string]any{"cat_id": catB, "image": concImage}, map[string]string{"Idempotency-Key": concKey})
			if r.status != 202 {
				errs[idx] = fmt.Sprintf("status %d %s", r.status, r.body)
				return
			}
			var parsed map[string]any
			_ = json.Unmarshal(r.body, &parsed)
			if data, ok := parsed["data"].(map[string]any); ok {
				ids[idx], _ = data["photo_id"].(string)
			}
		}(i)
	}
	wg.Wait()
	for i := range ids {
		if errs[i] != "" || ids[i] == "" || ids[i] != ids[0] {
			t.Fatalf("concurrent same-key upload mismatch: ids=%v errs=%v", ids, errs)
		}
	}

	// Admin keyed upload with structured sighting, group tags and receipt.
	raw := decodeTestDataURL(t, jpegDataURL(t, 180, 180, 60, 70, 80))
	adminKey := "admin-upload-key-000000000001"
	captured, _ := bjNoonRFC3339(-1)
	fields := map[string]string{
		"group_photo": "true", "caption": "管理上传",
		"sighting": fmt.Sprintf(`{"batch_area":"east","area":"west","captured_at":%q,"latitude":32.1,"longitude":118.2,"accuracy_m":5,"location_source":"exif","location_consent":true}`, captured),
	}
	up := e.uploadKeyed(adminKey, fields, []string{catA, catB}, "a.jpg", raw)
	if up.status != 201 {
		t.Fatalf("admin keyed upload: %d %s", up.status, up.body)
	}
	upObj := up.json(t)
	adminPid := upObj["photo_id"].(string)
	if upObj["deduplicated"] != false || upObj["status"] != "approved" || len(upObj["cat_ids"].([]any)) != 2 {
		t.Fatalf("admin upload receipt shape: %v", upObj)
	}
	if got := e.queryString("SELECT area||'|'||area_source||'|'||location_source FROM cat_photo_sightings WHERE photo_id=?", adminPid); got != "west|photo|exif" {
		t.Fatalf("admin sighting stored wrong: %q", got)
	}
	if got := e.queryInt("SELECT group_photo FROM cat_photos WHERE photo_id=?", adminPid); got != 1 {
		t.Fatal("admin group flag missing")
	}
	if got := e.queryInt("SELECT COUNT(*) FROM cat_gallery_members WHERE photo_id=?", adminPid); got != 2 {
		t.Fatalf("admin group memberships = %d", got)
	}
	upReply := e.uploadKeyed(adminKey, fields, []string{catA, catB}, "renamed.jpg", raw)
	if upReply.status != 201 || upReply.json(t)["photo_id"] != adminPid {
		t.Fatalf("admin replay wrong (filename ignored): %d %s", upReply.status, upReply.body)
	}
	changedFields := map[string]string{
		"group_photo": "true", "caption": "管理上传改",
		"sighting": fields["sighting"],
	}
	adminConflict := e.uploadKeyed(adminKey, changedFields, []string{catA, catB}, "a.jpg", raw)
	if adminConflict.status != 409 || adminConflict.json(t)["code"] != "idempotency_conflict" {
		t.Fatalf("admin changed caption must conflict: %d %s", adminConflict.status, adminConflict.body)
	}
	raw2 := decodeTestDataURL(t, jpegDataURL(t, 181, 181, 10, 20, 30))
	adminConflict2 := e.uploadKeyed(adminKey, fields, []string{catA, catB}, "b.jpg", raw2)
	if adminConflict2.status != 409 {
		t.Fatalf("admin changed image must conflict: %d %s", adminConflict2.status, adminConflict2.body)
	}
	if r := e.uploadKeyed("bad key", fields, []string{catA, catB}, "a.jpg", raw); r.status != 400 {
		t.Fatalf("admin invalid key must be 400: %d %s", r.status, r.body)
	}
	badSighting := e.uploadKeyed("admin-upload-key-000000000002", map[string]string{"sighting": `{"area":"north"}`}, []string{catA}, "a.jpg", raw)
	if badSighting.status != 400 {
		t.Fatalf("admin bad sighting: %d %s", badSighting.status, badSighting.body)
	}

	// Legacy no-key/no-sighting admin upload still deduplicates by image bytes.
	legacyRaw := decodeTestDataURL(t, jpegDataURL(t, 190, 190, 1, 2, 3))
	legacy1 := e.uploadKeyed("", map[string]string{}, []string{catA}, "legacy.jpg", legacyRaw)
	if legacy1.status != 201 {
		t.Fatalf("legacy admin upload: %d %s", legacy1.status, legacy1.body)
	}
	legacyPid := legacy1.json(t)["photo_id"].(string)
	legacy2 := e.uploadKeyed("", map[string]string{}, []string{catB}, "other.jpg", legacyRaw)
	if legacy2.status != 200 || legacy2.json(t)["deduplicated"] != true || legacy2.json(t)["photo_id"] != legacyPid {
		t.Fatalf("legacy dedup broken: %d %s", legacy2.status, legacy2.body)
	}
}

func mustJSONString(s string) string {
	raw, _ := json.Marshal(s)
	return string(raw)
}

func TestSightingMigrationBackfillAndRollback(t *testing.T) {
	ctx := context.Background()
	dir := t.TempDir()
	db, err := database.Open(ctx, filepath.Join(dir, "migrate.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	list, err := database.LoadMigrations()
	if err != nil {
		t.Fatal(err)
	}
	var upTo3 []database.Migration
	for _, m := range list {
		if m.Version <= 3 {
			upTo3 = append(upTo3, m)
		}
	}
	if _, err := database.MigrateFS(ctx, db, upTo3); err != nil {
		t.Fatalf("migrate to 3: %v", err)
	}
	pidLegacy := "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	pidNormal := "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
	seed := func(q string, args ...any) {
		t.Helper()
		if err := db.Write(ctx, func(ctx context.Context, tx *sqlTx) error {
			_, err := tx.ExecContext(ctx, q, args...)
			return err
		}); err != nil {
			t.Fatalf("seed: %v", err)
		}
	}
	seed(`INSERT INTO cats(cat_id,name,status,created_at) VALUES (?,?,?,?)`, "legacy-cat", "旧猫", "campus", "2026-01-01T00:00:00+08:00")
	seed(`INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,caption,status,created_at,reviewed_at)
		VALUES (?,?,?,?,?,?,?,?,?)`, pidLegacy, "legacy-cat", "d", "original/a.jpg", "thumb/a.jpg", "拍摄区域：东区", "approved",
		"2026-01-01T00:00:00+08:00", "2026-01-01T00:00:00+08:00")
	seed(`INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,caption,status,created_at,reviewed_at)
		VALUES (?,?,?,?,?,?,?,?,?)`, pidNormal, "legacy-cat", "d", "original/b.jpg", "thumb/b.jpg", "普通说明", "approved",
		"2026-01-01T00:00:00+08:00", "2026-01-01T00:00:00+08:00")
	var only4 []database.Migration
	for _, m := range list {
		if m.Version == 4 {
			only4 = append(only4, m)
		}
	}
	applied, err := database.MigrateFS(ctx, db, only4)
	if err != nil || len(applied) != 1 || applied[0] != 4 {
		t.Fatalf("migrate 4: %v applied=%v", err, applied)
	}
	var area, source string
	var captured any
	if err := db.Read(ctx, func(ctx context.Context, tx *sqlTx) error {
		return tx.QueryRowContext(ctx, "SELECT area,area_source,captured_at FROM cat_photo_sightings WHERE photo_id=?", pidLegacy).
			Scan(&area, &source, &captured)
	}); err != nil {
		t.Fatalf("backfill row missing: %v", err)
	}
	if area != "east" || source != "legacy_caption" || captured != nil {
		t.Fatalf("backfill wrong: area=%q source=%q captured=%v", area, source, captured)
	}
	var normalRows int
	_ = db.Read(ctx, func(ctx context.Context, tx *sqlTx) error {
		return tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cat_photo_sightings WHERE photo_id=?", pidNormal).Scan(&normalRows)
	})
	if normalRows != 0 {
		t.Fatal("normal caption must not be backfilled")
	}
	// Model new-format data written after the upgrade so the rollback's data
	// loss surface is explicit: structured sightings and idempotency receipts.
	seed(`INSERT INTO cat_photo_sightings(photo_id,area,area_source,captured_at) VALUES (?,?,?,?)`,
		pidNormal, "west", "manual", "2026-01-02T00:00:00Z")
	seed(`INSERT INTO cat_upload_idempotency(principal,idempotency_key,request_sha256,response_status,response_json,created_at)
		VALUES (?,?,?,?,?,?)`, "v2:test", "migration-key-0001", "digest", 202, `{"photo_id":"x"}`, "2026-01-02T00:00:00Z")
	checkObjects := func(stage string, wantVersion int, wantTriggers int, viewContainsUnionAll bool, wantTables int) {
		t.Helper()
		ver, verr := db.CurrentVersion(ctx)
		if verr != nil || ver != wantVersion {
			t.Fatalf("%s: version=%d err=%v want %d", stage, ver, verr, wantVersion)
		}
		var tables, triggers, unionAll int
		sqlText := ""
		err := db.Read(ctx, func(ctx context.Context, tx *sqlTx) error {
			if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('cat_photo_sightings','cat_upload_idempotency')").Scan(&tables); err != nil {
				return err
			}
			if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND name IN ('sighting_insert_revision','sighting_update_revision','sighting_delete_revision')").Scan(&triggers); err != nil {
				return err
			}
			return tx.QueryRowContext(ctx, "SELECT sql FROM sqlite_master WHERE type='view' AND name='cat_gallery_members'").Scan(&sqlText)
		})
		if err != nil {
			t.Fatalf("%s: inspect schema: %v", stage, err)
		}
		if strings.Contains(sqlText, "UNION ALL") {
			unionAll = 1
		}
		if tables != wantTables || triggers != wantTriggers || (unionAll == 1) != viewContainsUnionAll {
			t.Fatalf("%s: tables=%d/%d triggers=%d/%d unionAll=%v/%v view=%s",
				stage, tables, wantTables, triggers, wantTriggers, unionAll == 1, viewContainsUnionAll, sqlText)
		}
	}
	// Upgraded schema: tables/triggers present, view deduplicates with UNION.
	checkObjects("upgraded", 4, 3, false, 2)
	// Run rollback SQL manually, verify schema version/tables/triggers/view,
	// and verify new-format rows are intentionally discarded.
	rollbackRaw, err := os.ReadFile(filepath.Join("..", "migrations", "rollback", "0004_cat_sightings_down.sql"))
	if err != nil {
		t.Fatalf("read rollback: %v", err)
	}
	if err := db.Write(ctx, func(ctx context.Context, tx *sqlTx) error {
		_, err := tx.ExecContext(ctx, string(rollbackRaw))
		return err
	}); err != nil {
		t.Fatalf("rollback exec: %v", err)
	}
	checkObjects("rolled back", 3, 0, true, 0)
	applied, err = database.MigrateFS(ctx, db, only4)
	if err != nil || len(applied) != 1 || applied[0] != 4 {
		t.Fatalf("re-apply 4: %v applied=%v", err, applied)
	}
	checkObjects("re-applied", 4, 3, false, 2)
	_ = db.Read(ctx, func(ctx context.Context, tx *sqlTx) error {
		return tx.QueryRowContext(ctx, "SELECT area FROM cat_photo_sightings WHERE photo_id=?", pidLegacy).Scan(&area)
	})
	if area != "east" {
		t.Fatalf("re-applied backfill wrong: %q", area)
	}
	var reStructured, reReceipts int
	_ = db.Read(ctx, func(ctx context.Context, tx *sqlTx) error {
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cat_photo_sightings WHERE photo_id=?", pidNormal).Scan(&reStructured); err != nil {
			return err
		}
		return tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cat_upload_idempotency").Scan(&reReceipts)
	})
	if reStructured != 0 || reReceipts != 0 {
		t.Fatalf("re-applied schema unexpectedly restored rolled-back data: structured=%d receipts=%d", reStructured, reReceipts)
	}
}
