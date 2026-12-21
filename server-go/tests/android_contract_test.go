package tests_test

import (
	"regexp"
	"strings"
	"testing"
	"time"
)

// TestAndroidBindingTokenAndLegacyV1Flow mirrors the constraints enforced by
// Android 0.1.2/0.2.0 MimiNativeHttp (LegacyV1 is the default protocol unless
// the staging origin is selected): binding token format, device response,
// catalog revision (24 hex), gallery cursor/append/photo_revision contract,
// media URL naming, and v1 like toggle semantics.
func TestAndroidBindingTokenAndLegacyV1Flow(t *testing.T) {
	e := newEnv(t)
	v1h := map[string]string{"X-NYNU-Version": "4", "X-NYNU-Package": "cn.nynu.campus", "X-NYNU-Channel": "release"}
	bind := "bind-" + strings.Repeat("a", 64)
	reCode := regexp.MustCompile(`^[A-Z2-9]{3}-[A-Z2-9]{3}$`)
	reRev24 := regexp.MustCompile(`^(?:[a-f0-9]{24})?$`)
	reMediaView := regexp.MustCompile(`/nynu/media/view/[a-f0-9]{32}\.[a-f0-9]{64}\.webp$`)
	reMediaBrowse := regexp.MustCompile(`/nynu/media/browse/[a-f0-9]{32}\.[a-f0-9]{64}\.webp$`)
	reMediaCover := regexp.MustCompile(`/nynu/media/covers/[A-Za-z0-9_-]{1,64}\.[a-f0-9]{64}\.webp$`)

	// 1. v1 device registration with a bind-<64hex> token.
	r := e.v1Post("/v1/device", map[string]any{"token": bind}, v1h)
	if r.status != 200 {
		t.Fatalf("v1 device: %d %s", r.status, r.body)
	}
	dev := r.json(t)
	code := str(dev["code"])
	if !reCode.MatchString(code) || str(dev["role"]) != "user" || str(dev["status"]) != "active" {
		t.Fatalf("device reply incompatible with MimiNativeDevice.read: %v (code=%q)", dev, code)
	}

	// 2. admin creates a cat and uploads photos through v1 routes.
	admin := e.v1Post("/v1/admin/cat", map[string]any{"token": adminToken, "action": "create", "name": "安卓猫"}, v1h)
	if admin.status != 200 {
		t.Fatalf("v1 admin/cat: %d %s", admin.status, admin.body)
	}
	cat := str(admin.json(t)["cat_id"])
	var photoIDs []string
	for i := 0; i < 5; i++ {
		up := e.v1Post("/v1/cats/photos", map[string]any{"token": adminToken, "cat_id": cat, "image": e.image, "direct": true}, v1h)
		if up.status != 202 {
			t.Fatalf("v1 upload %d: %d %s", i, up.status, up.body)
		}
		photoIDs = append(photoIDs, str(up.json(t)["photo_id"]))
	}
	e.v1Post("/v1/admin/cover", map[string]any{"token": adminToken, "cat_id": cat, "image": e.image}, v1h)

	// 3. catalog (Android Detail LegacyV1 uses cover_ids=[id] and reads cats[0]).
	cat1 := e.v1Post("/v1/cats/catalog", map[string]any{"token": bind, "cover_ids": []string{cat}}, v1h)
	if cat1.status != 200 {
		t.Fatalf("v1 catalog: %d %s", cat1.status, cat1.body)
	}
	cj := cat1.json(t)
	if _, ok := cj["version"].(string); !ok {
		t.Fatalf("catalog version must be a string for MimiCatalogueBasis.readVersion: %T", cj["version"])
	}
	cats := cj["cats"].([]any)
	if len(cats) != 1 {
		t.Fatalf("cover_ids detail should return 1 cat, got %d", len(cats))
	}
	item := cats[0].(map[string]any)
	rev := str(item["revision"])
	if !reRev24.MatchString(rev) || rev == "" {
		t.Fatalf("catalog item revision must be 24-hex: %q", rev)
	}
	if !reMediaCover.MatchString(str(item["cover"])) {
		t.Fatalf("cover URL incompatible with Android media policy: %q", item["cover"])
	}
	if num(item["photo_count"]) != 5 {
		t.Fatalf("photo_count = %v", item["photo_count"])
	}

	// 4. updates: unchanged version -> empty delta; changed cat -> photo_delta; no "reset" key.
	ver := str(cj["version"])
	known := map[string]any{cat: []any{rev, 5}}
	upd := e.v1Post("/v1/cats/updates", map[string]any{"token": bind, "version": ver, "known": known}, v1h)
	if upd.status != 200 {
		t.Fatalf("v1 updates: %d %s", upd.status, upd.body)
	}
	uj := upd.json(t)
	if _, hasReset := uj["reset"]; hasReset {
		t.Fatalf("updates must not include reset key")
	}
	if len(uj["cats"].([]any)) != 0 || len(uj["removed"].([]any)) != 0 {
		t.Fatalf("unchanged version should return empty delta: %v", uj)
	}
	// add a photo -> cat revision changes and delta contains photo_delta
	up := e.v1Post("/v1/cats/photos", map[string]any{"token": adminToken, "cat_id": cat, "image": e.image2, "direct": true}, v1h)
	if up.status != 202 {
		t.Fatalf("extra upload: %d", up.status)
	}
	upd = e.v1Post("/v1/cats/updates", map[string]any{"token": bind, "version": ver, "known": known}, v1h)
	uj = upd.json(t)
	changed := uj["cats"].([]any)
	if len(changed) != 1 {
		t.Fatalf("changed cat missing from delta: %v", uj)
	}
	ch := changed[0].(map[string]any)
	if str(ch["cat_id"]) != cat || num(ch["photo_delta"]) != 1 || !reRev24.MatchString(str(ch["revision"])) {
		t.Fatalf("delta row wrong: %v", ch)
	}
	if !strings.HasPrefix(str(uj["version"]), "") || str(uj["version"]) == ver {
		t.Fatalf("version should advance after change: %v vs %v", uj["version"], ver)
	}
	// removed cat detection
	upd = e.v1Post("/v1/cats/updates", map[string]any{"token": bind, "version": ver,
		"known": map[string]any{"ghost-cat": []any{"", 0}}}, v1h)
	uj = upd.json(t)
	removed := uj["removed"].([]any)
	if len(removed) != 1 || removed[0] != "ghost-cat" {
		t.Fatalf("removed list wrong: %v", uj)
	}

	// 5. gallery pagination contract (limit 12 like Android): 6 photos -> limit 2 pages.
	g1 := e.v1Post("/v1/cats/gallery", map[string]any{"token": bind, "cat_id": cat, "limit": 2}, v1h)
	if g1.status != 200 {
		t.Fatalf("gallery page1: %d %s", g1.status, g1.body)
	}
	gj := g1.json(t)
	prev := str(gj["photo_revision"])
	if prev == "" || gj["append"] != false {
		t.Fatalf("first page append/photo_revision wrong: %v", gj)
	}
	next, ok := gj["next_cursor"].(string)
	if !ok || next == "" {
		t.Fatalf("first page must carry next_cursor: %v", gj["next_cursor"])
	}
	seen := map[string]bool{}
	for _, p := range gj["photos"].([]any) {
		pm := p.(map[string]any)
		pid := str(pm["photo_id"])
		seen[pid] = true
		if !reMediaView.MatchString(str(pm["thumb"])) || !reMediaBrowse.MatchString(str(pm["browse"])) {
			t.Fatalf("media URL naming incompatible: thumb=%q browse=%q", pm["thumb"], pm["browse"])
		}
		if _, ok := pm["liked"].(bool); !ok {
			t.Fatalf("liked must be boolean: %v", pm["liked"])
		}
		ids := pm["identities"].([]any)
		if len(ids) != 1 {
			t.Fatalf("identities missing: %v", pm["identities"])
		}
		idm := ids[0].(map[string]any)
		if str(idm["cat_id"]) != cat || str(idm["name"]) != "安卓猫" {
			t.Fatalf("identity row incompatible with parseIdentities: %v", idm)
		}
	}
	// page 2 with cursor + revision
	g2 := e.v1Post("/v1/cats/gallery", map[string]any{"token": bind, "cat_id": cat, "limit": 2, "before": next, "revision": prev}, v1h)
	gj2 := g2.json(t)
	if gj2["append"] != true || str(gj2["photo_revision"]) != prev {
		t.Fatalf("continuation page must append with same photo_revision: %v", gj2)
	}
	for _, p := range gj2["photos"].([]any) {
		pid := str(p.(map[string]any)["photo_id"])
		if seen[pid] {
			t.Fatalf("duplicate photo across pages: %s", pid)
		}
		seen[pid] = true
	}
	// stale revision resets to first page (append=false)
	g3 := e.v1Post("/v1/cats/gallery", map[string]any{"token": bind, "cat_id": cat, "limit": 2, "before": next, "revision": "0"}, v1h)
	if g3.json(t)["append"] != false {
		t.Fatalf("stale revision must reset to first page")
	}
	// walk to the end: next_cursor must become JSON null
	cursor := next
	for i := 0; i < 5; i++ {
		gp := e.v1Post("/v1/cats/gallery", map[string]any{"token": bind, "cat_id": cat, "limit": 2, "before": cursor, "revision": prev}, v1h)
		jp := gp.json(t)
		nc, has := jp["next_cursor"]
		if !has {
			t.Fatalf("next_cursor key must always be present (null at end)")
		}
		if nc == nil {
			break
		}
		cursor = nc.(string)
		if i == 4 {
			t.Fatalf("pagination did not terminate")
		}
	}
	// removed album on v1: explicit empty terminal page (photo_revision "", append false, null cursor)
	gone := e.v1Post("/v1/cats/gallery", map[string]any{"token": bind, "cat_id": "ghost-cat", "limit": 12}, v1h)
	if gone.status != 200 {
		t.Fatalf("v1 gallery missing cat should return empty terminal page: %d %s", gone.status, gone.body)
	}
	gj0 := gone.json(t)
	if str(gj0["photo_revision"]) != "" || gj0["append"] != false || gj0["next_cursor"] != nil || len(gj0["photos"].([]any)) != 0 || num(gj0["total"]) != 0 {
		t.Fatalf("removed album reset contract broken: %v", gj0)
	}

	// 6. v1 like is a toggle (Android LegacyV1 removes `liked` and relies on previous state).
	l1 := e.v1Post("/v1/cats/like", map[string]any{"token": bind, "photo_id": photoIDs[0]}, v1h)
	if l1.status != 200 || l1.json(t)["liked"] != true {
		t.Fatalf("v1 like toggle on: %d %v", l1.status, l1.body)
	}
	l2 := e.v1Post("/v1/cats/like", map[string]any{"token": bind, "photo_id": photoIDs[0]}, v1h)
	if l2.status != 200 || l2.json(t)["liked"] != false {
		t.Fatalf("v1 like toggle off: %d %v", l2.status, l2.body)
	}

	// 7. ranking payload consumed by catVotePlan (cats[].id/votes, voted, remaining).
	rk := e.v1Post("/v1/cats/ranking", map[string]any{"token": bind}, v1h)
	if rk.status != 200 {
		t.Fatalf("ranking: %d %s", rk.status, rk.body)
	}
	rj := rk.json(t)
	if _, ok := rj["remaining"]; !ok {
		t.Fatalf("ranking.remaining missing: %v", rj)
	}
	if _, ok := rj["voted"].([]any); !ok {
		t.Fatalf("ranking.voted missing: %v", rj)
	}
	rc := rj["cats"].([]any)
	if len(rc) == 0 {
		t.Fatalf("ranking cats empty")
	}
	rcm := rc[0].(map[string]any)
	if _, ok := rcm["id"].(string); !ok {
		t.Fatalf("ranking cats[].id missing: %v", rcm)
	}
	if _, ok := rcm["votes"]; !ok {
		t.Fatalf("ranking cats[].votes missing: %v", rcm)
	}
}

// TestAndroidStagedV2IdentityMigrationContract checks the StagedV2 identity
// migration handshake used when the Android staging origin equals the service
// origin: identity_migration=preserve_history_v1 and identity_migrated=true.
func TestAndroidStagedV2IdentityMigrationContract(t *testing.T) {
	e := newEnv(t)
	v2h := map[string]string{"X-NYNU-Version": "4"}
	// legacy device registered in advance via v2
	legacy := "bind-" + strings.Repeat("b", 64)
	if r := e.v2Raw("device", legacy, nil); r.status != 200 {
		t.Fatalf("legacy device: %d %s", r.status, r.body)
	}
	// Migration gate: paused by default (503 identity_migration_paused), open when accepted.
	paused := e.v2Raw("device", "bind-"+strings.Repeat("e", 64), map[string]any{"legacy_token": legacy, "identity_migration": "preserve_history_v1"}, v2h)
	if paused.status != 503 || !strings.Contains(string(paused.body), "identity_migration_paused") {
		t.Fatalf("paused gate must answer 503 identity_migration_paused: %d %s", paused.status, paused.body)
	}
	e.exec("UPDATE identity_policy SET accept_new=1 WHERE id=1")
	canonical := "bind-" + strings.Repeat("c", 64)
	e.exec("INSERT OR REPLACE INTO identity_canary(id,legacy_hash,canonical_hash,expires_epoch) VALUES (1,?,?,?)",
		hashToken(legacy), hashToken(canonical), time.Now().Unix()+120)
	// protocol mismatch is rejected
	bad := e.v2Raw("device", canonical, map[string]any{"legacy_token": legacy, "identity_migration": "wrong"}, v2h)
	if bad.status != 400 {
		t.Fatalf("wrong identity_migration protocol must be 400: %d %s", bad.status, bad.body)
	}
	ok := e.v2Raw("device", canonical, map[string]any{"legacy_token": legacy, "identity_migration": "preserve_history_v1"}, v2h)
	if ok.status != 200 {
		t.Fatalf("migration handshake failed: %d %s", ok.status, ok.body)
	}
	data := ok.json(t)["data"].(map[string]any)
	if data["identity_migrated"] != true {
		t.Fatalf("identity_migrated must be true: %v", data)
	}
	if !regexp.MustCompile(`^[A-Z2-9]{3}-[A-Z2-9]{3}$`).MatchString(str(data["code"])) {
		t.Fatalf("migrated device code incompatible: %v", data)
	}
	// replay with the consumed legacy token must not succeed silently
	replay := e.v2Raw("device", "bind-"+strings.Repeat("d", 64), map[string]any{"legacy_token": legacy, "identity_migration": "preserve_history_v1"}, v2h)
	if replay.status == 200 {
		t.Fatalf("replayed legacy token must be rejected: %s", replay.body)
	}
}
