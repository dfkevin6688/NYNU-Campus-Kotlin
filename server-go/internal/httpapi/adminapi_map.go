package httpapi

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"

	"nynu-campus/server-go/internal/campusmap"
)

const adminMapMaxPackBytes = 64 * 1024 * 1024

type adminMapStore struct {
	kind    string // canonical: base | oblique-hd
	root    string
	enabled bool
	store   string // env hint for errors
}

func (s *Server) adminMapStoreFor(kind string) (*adminMapStore, bool) {
	switch strings.TrimSpace(kind) {
	case "base", "map-base":
		return &adminMapStore{kind: "base", root: s.cfg.MapBaseDir, enabled: s.cfg.MapBaseEnabled, store: "NYNU_MAP_BASE_DIR"}, true
	case "oblique-hd", "hd":
		return &adminMapStore{kind: "oblique-hd", root: s.cfg.HDDir, enabled: s.cfg.HDEnabled, store: "NYNU_HD_DIR"}, true
	}
	return nil, false
}

func adminMapPackJSON(kind string, pack any) map[string]any {
	out := map[string]any{}
	raw, err := json.Marshal(pack)
	if err == nil {
		_ = json.Unmarshal(raw, &out)
	}
	// Normalize to the contract used by MapPackInfo (case-insensitive on the
	// Windows side, but keep deterministic lower-camel keys).
	norm := map[string]any{
		"kind":              out["kind"],
		"version":           out["version"],
		"schemaVersion":     out["schemaVersion"],
		"requires":          out["requires"],
		"baseVersion":       out["baseVersion"],
		"minAppVersionCode": out["minAppVersionCode"],
		"file":              out["file"],
		"bytes":             out["bytes"],
		"sha256":            out["sha256"],
		"builtAt":           out["builtAt"],
		"publishedAt":       out["publishedAt"],
		"notes":             out["notes"],
		"distribution":      out["distribution"],
		"downloadUrl":       out["downloadUrl"],
		"live":              true,
		"source":            "server",
	}
	if norm["schemaVersion"] == nil {
		norm["schemaVersion"] = "1"
	} else {
		norm["schemaVersion"] = fmt.Sprint(norm["schemaVersion"])
	}
	if norm["requires"] == nil && kind == "base" {
		norm["requires"] = "none"
	}
	if norm["notes"] == nil {
		norm["notes"] = ""
	}
	if kind == "oblique-hd" {
		norm["minZoom"] = out["minZoom"]
		norm["maxZoom"] = out["maxZoom"]
		norm["tileCount"] = out["tileCount"]
	}
	return norm
}

func (m *adminMapStore) manifestInfo(version string) (map[string]any, bool) {
	if m == nil || m.root == "" {
		return nil, false
	}
	if m.kind == "base" {
		pack, ok := campusmap.BaseManifestForVersion(m.root, version)
		if !ok {
			return nil, false
		}
		return adminMapPackJSON("base", pack), true
	}
	pack, ok := campusmap.ManifestForVersion(m.root, version)
	if !ok {
		return nil, false
	}
	return adminMapPackJSON("oblique-hd", pack), true
}

func (m *adminMapStore) currentInfo() (map[string]any, bool) {
	if m == nil || m.root == "" {
		return nil, false
	}
	if m.kind == "base" {
		_, pack, _, ok := campusmap.BaseLatest(m.root)
		if !ok || pack == nil {
			return nil, false
		}
		return adminMapPackJSON("base", pack), true
	}
	_, pack, _, ok := campusmap.Latest(m.root)
	if !ok || pack == nil {
		return nil, false
	}
	return adminMapPackJSON("oblique-hd", pack), true
}

func (m *adminMapStore) history() []map[string]any {
	out := []map[string]any{}
	if m == nil || m.root == "" {
		return out
	}
	cur, hasCur := m.currentInfo()
	seen := map[string]bool{}
	versionsDir := filepath.Join(m.root, "versions")
	names := []string{}
	if entries, err := os.ReadDir(versionsDir); err == nil {
		for _, e := range entries {
			if e.IsDir() && campusMapVersionOK(e.Name()) {
				names = append(names, e.Name())
			}
		}
	}
	// Also include manifest copies that have no versions dir yet.
	if entries, err := os.ReadDir(filepath.Join(m.root, "manifests")); err == nil {
		for _, e := range entries {
			if e.IsDir() || !strings.HasSuffix(e.Name(), ".json") {
				continue
			}
			v := strings.TrimSuffix(e.Name(), ".json")
			if campusMapVersionOK(v) {
				names = append(names, v)
			}
		}
	}
	if hasCur {
		if v, ok := cur["version"].(string); ok && v != "" {
			names = append(names, v)
		}
	}
	sort.Sort(sort.Reverse(sort.StringSlice(names)))
	for _, v := range names {
		if seen[v] {
			continue
		}
		seen[v] = true
		if info, ok := m.manifestInfo(v); ok {
			out = append(out, info)
		}
	}
	if len(out) == 0 && hasCur {
		out = append(out, cur)
	}
	return out
}

func campusMapVersionOK(v string) bool {
	if v == "" || len(v) > 64 {
		return false
	}
	for i, r := range v {
		ok := (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '.' || r == '_' || r == '-'
		if !ok || (i == 0 && !(r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9')) {
			return false
		}
	}
	return true
}

func (s *Server) adminMapState(m *adminMapStore) map[string]any {
	note := "基础地图受控分发：下载开关由 NYNU_MAP_BASE_ENABLED 控制，客户端需携带设备凭据。"
	if m.kind == "oblique-hd" {
		note = "高清实景受控分发：下载开关由 NYNU_HD_ENABLED 控制，默认关闭；依赖基础地图版本。"
	}
	cur, ok := m.currentInfo()
	var current any
	if ok {
		current = cur
	}
	if m.root == "" {
		note += "（未配置 " + m.store + "，仅展示空状态）"
	}
	return map[string]any{
		"kind":            m.kind,
		"download_switch": m.enabled,
		"current":         current,
		"history":         m.history(),
		"note":            note,
	}
}

func (s *Server) adminGetMapPacks(w http.ResponseWriter, r *http.Request) {
	base, _ := s.adminMapStoreFor("base")
	hd, _ := s.adminMapStoreFor("oblique-hd")
	adminAPIJSON(w, 200, map[string]any{
		"generated_at":  adminNow(),
		"packs":         []map[string]any{s.adminMapState(base), s.adminMapState(hd)},
		"write_enabled": s.adminReleaseWriteEnabled(),
	})
}

func (s *Server) adminGetMapPack(w http.ResponseWriter, r *http.Request, kind string) {
	m, ok := s.adminMapStoreFor(kind)
	if !ok {
		adminAPIErr(w, 404, "not_found", "unknown map pack kind (base|oblique-hd)")
		return
	}
	adminAPIJSON(w, 200, s.adminMapState(m))
}

func (s *Server) adminGetMapHistory(w http.ResponseWriter, r *http.Request, kind string) {
	m, ok := s.adminMapStoreFor(kind)
	if !ok {
		adminAPIErr(w, 404, "not_found", "unknown map pack kind (base|oblique-hd)")
		return
	}
	adminAPIJSON(w, 200, map[string]any{"generated_at": adminNow(), "kind": m.kind, "items": m.history()})
}

// adminMapStage stores an uploaded map pack under the admin staging directory
// after streaming it to disk and validating the resulting manifest. It never
// touches the live distribution directory.
func (s *Server) adminMapStage(w http.ResponseWriter, r *http.Request, kind string) {
	m, ok := s.adminMapStoreFor(kind)
	if !ok {
		adminAPIErr(w, 404, "not_found", "unknown map pack kind (base|oblique-hd)")
		return
	}
	mr, err := r.MultipartReader()
	if err != nil {
		adminAPIErr(w, 400, "invalid_multipart", "multipart/form-data required")
		return
	}
	args := map[string]string{}
	stageID := "map-" + adminRandomHex(8)
	stageDir := filepath.Join(s.adminStagingDir(), stageID)
	if err := os.MkdirAll(stageDir, 0o750); err != nil {
		adminAPIErr(w, 503, "staging_unavailable", "cannot create staging directory")
		return
	}
	cleanup := true
	defer func() {
		if cleanup {
			_ = os.RemoveAll(stageDir)
		}
	}()
	var packPath string
	var packBytes int64
	var packSum string
	for {
		part, perr := mr.NextPart()
		if errors.Is(perr, io.EOF) {
			break
		}
		if perr != nil {
			adminAPIErr(w, 400, "invalid_multipart", "invalid multipart body")
			return
		}
		name := strings.TrimSuffix(part.FormName(), "[]")
		switch name {
		case "pack", "file":
			f, ferr := os.Create(filepath.Join(stageDir, "pack.zip"))
			if ferr != nil {
				adminAPIErr(w, 503, "staging_unavailable", "cannot write staging file")
				return
			}
			h := sha256.New()
			n, cerr := io.Copy(io.MultiWriter(f, h), io.LimitReader(part, adminMapMaxPackBytes+1))
			closeErr := f.Close()
			if cerr != nil || closeErr != nil {
				adminAPIErr(w, 503, "staging_unavailable", "upload failed")
				return
			}
			if n > adminMapMaxPackBytes {
				adminAPIErr(w, 413, "payload_too_large", "map pack exceeds 64MiB")
				return
			}
			packPath = filepath.Join(stageDir, "pack.zip")
			packBytes = n
			packSum = hex.EncodeToString(h.Sum(nil))
		default:
			b, _ := io.ReadAll(io.LimitReader(part, 4096))
			args[name] = strings.TrimSpace(string(b))
		}
	}
	if packPath == "" || packBytes == 0 {
		adminAPIErr(w, 400, "invalid_pack", "pack file required")
		return
	}
	version := args["version"]
	if !campusMapVersionOK(version) {
		adminAPIErr(w, 400, "invalid_version", "valid version required")
		return
	}
	file := args["file"]
	if file == "" {
		file = "campus-map-" + m.kind + "-" + version + ".zip"
	}
	if strings.ContainsAny(file, "/\\") || len(file) > 96 {
		adminAPIErr(w, 400, "invalid_file", "invalid file name")
		return
	}
	if want := strings.ToLower(args["sha256"]); want != "" && want != packSum {
		adminAPIErr(w, 400, "sha256_mismatch", "uploaded pack sha256 does not match")
		return
	}
	publishedAt := args["published_at"]
	if publishedAt == "" {
		publishedAt = adminNow()
	}
	builtAt := args["built_at"]
	if builtAt == "" {
		builtAt = publishedAt
	}
	minApp := 0
	if v, err := strconv.Atoi(args["min_app_version_code"]); err == nil && v >= 0 {
		minApp = v
	}
	notes := args["notes"]
	downloadURL := "/v1/campus-map/" + m.kind + "/" + version + "/" + file
	var manifestObj any
	var manifestRaw []byte
	var verr error
	if m.kind == "base" {
		requires := args["requires"]
		if requires == "" {
			requires = "none"
		}
		bm := campusmap.BaseManifest{
			Schema: 1, Kind: campusmap.BaseKind, Version: version, SchemaVersion: 1,
			Requires: requires, MinAppVersionCode: int64(minApp), File: file, Bytes: packBytes,
			SHA256: packSum, BuiltAt: builtAt, PublishedAt: publishedAt, Notes: notes,
			Distribution: "restricted", DownloadURL: downloadURL,
		}
		verr = bm.Validate()
		if verr == nil {
			manifestRaw, _ = json.Marshal(bm)
			manifestObj = bm
		}
	} else {
		baseVersion := args["base_version"]
		if baseVersion == "" {
			adminAPIErr(w, 400, "invalid_manifest", "base_version required for oblique-hd pack")
			return
		}
		minZoom, _ := strconv.Atoi(args["min_zoom"])
		maxZoom, _ := strconv.Atoi(args["max_zoom"])
		tileCount, _ := strconv.Atoi(args["tile_count"])
		hm := campusmap.Manifest{
			Schema: 1, Kind: campusmap.HDKind, Version: version, SchemaVersion: 1,
			BaseVersion: baseVersion, MinAppVersionCode: int64(minApp), File: file, Bytes: packBytes,
			SHA256: packSum, MinZoom: minZoom, MaxZoom: maxZoom, TileCount: int64(tileCount),
			BuiltAt: builtAt, PublishedAt: publishedAt, Notes: notes,
			Distribution: "restricted", DownloadURL: downloadURL,
		}
		verr = hm.Validate()
		if verr == nil {
			manifestRaw, _ = json.Marshal(hm)
			manifestObj = hm
		}
	}
	if verr != nil {
		adminAPIErr(w, 400, "invalid_manifest", "manifest validation failed: "+verr.Error())
		return
	}
	meta := map[string]any{
		"staged_id": stageID, "kind": m.kind, "version": version, "file": file,
		"bytes": packBytes, "sha256": packSum, "created_at": adminNow(),
		"manifest": json.RawMessage(manifestRaw), "validated": true,
	}
	raw, _ := json.MarshalIndent(meta, "", "  ")
	if err := os.WriteFile(filepath.Join(stageDir, "staged.json"), raw, 0o640); err != nil {
		adminAPIErr(w, 503, "staging_unavailable", "cannot persist staged metadata")
		return
	}
	cleanup = false
	s.adminAudit(r, "map.stage", map[string]any{"kind": m.kind, "version": version, "bytes": packBytes, "sha256": packSum})
	adminAPIJSON(w, 201, map[string]any{
		"ok": true, "staged": true, "publish_locked": !s.adminReleaseWriteEnabled(),
		"staged_id": stageID, "kind": m.kind, "version": version, "file": file,
		"bytes": packBytes, "sha256": packSum, "manifest": manifestObj,
		"message": "已暂存并通过清单校验；发布功能默认锁定，需服务器启用 NYNU_ADMIN_RELEASE_WRITE=1",
	})
}

// adminMapPublish installs a previously staged pack into the live store. It is
// locked unless NYNU_ADMIN_RELEASE_WRITE=1 and the pinned sha256 matches.
func (s *Server) adminMapPublish(w http.ResponseWriter, r *http.Request, kind string) {
	m, ok := s.adminMapStoreFor(kind)
	if !ok {
		adminAPIErr(w, 404, "not_found", "unknown map pack kind (base|oblique-hd)")
		return
	}
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	if !s.adminReleaseWriteEnabled() {
		adminAPIErr(w, 403, "feature_disabled", "地图发布默认锁定：需在服务器启用 NYNU_ADMIN_RELEASE_WRITE=1 并配置签名/存储权限")
		return
	}
	if m.root == "" {
		adminAPIErr(w, 503, "map_store_unavailable", "地图存储目录未配置（"+m.store+"）")
		return
	}
	stageID := adminStr(args, "staged_id")
	if stageID == "" || strings.ContainsAny(stageID, "/\\.") {
		adminAPIErr(w, 400, "invalid_staged_id", "staged_id required")
		return
	}
	stageDir := filepath.Join(s.adminStagingDir(), stageID)
	metaRaw, okMeta := adminReadSmallFile(filepath.Join(stageDir, "staged.json"), 256*1024)
	if !okMeta {
		adminAPIErr(w, 404, "not_found", "staged map pack not found")
		return
	}
	var meta struct {
		Kind     string          `json:"kind"`
		Version  string          `json:"version"`
		File     string          `json:"file"`
		Bytes    int64           `json:"bytes"`
		SHA256   string          `json:"sha256"`
		Manifest json.RawMessage `json:"manifest"`
	}
	if json.Unmarshal(metaRaw, &meta) != nil || meta.Kind != m.kind || !campusMapVersionOK(meta.Version) {
		adminAPIErr(w, 400, "invalid_staged_pack", "staged metadata invalid")
		return
	}
	if confirm := adminStr(args, "confirm"); confirm != "PUBLISH MAP "+m.kind+" "+meta.Version {
		adminAPIErr(w, 400, "confirm_required", "confirm must be \"PUBLISH MAP "+m.kind+" "+meta.Version+"\"")
		return
	}
	// Re-validate the staged pack bytes against the recorded digest.
	src, err := os.Open(filepath.Join(stageDir, "pack.zip"))
	if err != nil {
		adminAPIErr(w, 404, "not_found", "staged pack file missing")
		return
	}
	h := sha256.New()
	n, cerr := io.Copy(h, io.LimitReader(src, adminMapMaxPackBytes+1))
	_ = src.Close()
	if cerr != nil || n != meta.Bytes || hex.EncodeToString(h.Sum(nil)) != meta.SHA256 {
		adminAPIErr(w, 409, "staged_pack_changed", "staged pack failed re-validation")
		return
	}
	// Validate manifest again before installing.
	switch m.kind {
	case "base":
		if _, err := campusmap.ParseBaseManifest(meta.Manifest); err != nil {
			adminAPIErr(w, 400, "invalid_manifest", "manifest invalid")
			return
		}
	default:
		if _, err := campusmap.ParseManifest(meta.Manifest); err != nil {
			adminAPIErr(w, 400, "invalid_manifest", "manifest invalid")
			return
		}
	}
	if err := adminInstallMapPack(m.root, meta.Version, meta.File, meta.Manifest, filepath.Join(stageDir, "pack.zip")); err != nil {
		adminAPIErr(w, 503, "map_store_unwritable", "无法写入地图存储目录（请检查 "+m.store+" 权限）")
		return
	}
	s.adminAudit(r, "map.publish", map[string]any{"kind": m.kind, "version": meta.Version, "sha256": meta.SHA256})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "kind": m.kind, "version": meta.Version, "message": "地图包已发布，latest.json 已原子切换"})
}

func adminInstallMapPack(root, version, file string, manifest []byte, srcPath string) error {
	if root == "" || !campusMapVersionOK(version) || file == "" || strings.ContainsAny(file, "/\\") {
		return errors.New("invalid input")
	}
	verDir := filepath.Join(root, "versions", version)
	if err := os.MkdirAll(verDir, 0o755); err != nil {
		return err
	}
	dst := filepath.Join(verDir, file)
	tmp := dst + ".tmp-" + adminRandomHex(4)
	in, err := os.Open(srcPath)
	if err != nil {
		return err
	}
	out, err := os.OpenFile(tmp, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o644)
	if err != nil {
		_ = in.Close()
		return err
	}
	_, cpErr := io.Copy(out, in)
	syncErr := out.Sync()
	closeErr := out.Close()
	_ = in.Close()
	if cpErr != nil || syncErr != nil || closeErr != nil {
		_ = os.Remove(tmp)
		return errors.New("copy failed")
	}
	if err := os.Rename(tmp, dst); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	mDir := filepath.Join(root, "manifests")
	if err := os.MkdirAll(mDir, 0o755); err != nil {
		return err
	}
	mTmp := filepath.Join(mDir, "."+version+".json.tmp-"+adminRandomHex(4))
	if err := os.WriteFile(mTmp, manifest, 0o644); err != nil {
		return err
	}
	if err := os.Rename(mTmp, filepath.Join(mDir, version+".json")); err != nil {
		_ = os.Remove(mTmp)
		return err
	}
	return campusmap.RepointLatest(root, manifest)
}

// ---- GET /admin/api/map/packs/{kind}/rollback (POST) ---------------------------

func (s *Server) adminMapRollback(w http.ResponseWriter, r *http.Request, kind string) {
	m, ok := s.adminMapStoreFor(kind)
	if !ok {
		adminAPIErr(w, 404, "not_found", "unknown map pack kind (base|oblique-hd)")
		return
	}
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	if !s.adminReleaseWriteEnabled() {
		adminAPIErr(w, 403, "feature_disabled", "地图回滚默认锁定：需在服务器启用 NYNU_ADMIN_RELEASE_WRITE=1")
		return
	}
	if m.root == "" {
		adminAPIErr(w, 503, "map_store_unavailable", "地图存储目录未配置（"+m.store+"）")
		return
	}
	version := adminStr(args, "version")
	if !campusMapVersionOK(version) {
		adminAPIErr(w, 400, "invalid_version", "valid version required")
		return
	}
	if confirm := adminStr(args, "confirm"); confirm != "ROLLBACK MAP "+m.kind+" "+version {
		adminAPIErr(w, 400, "confirm_required", "confirm must be \"ROLLBACK MAP "+m.kind+" "+version+"\"")
		return
	}
	raw, okRaw := adminReadSmallFile(filepath.Join(m.root, "manifests", version+".json"), 64*1024)
	if !okRaw {
		// Fall back to current latest only when it already points at this version.
		if lraw, okL := adminReadSmallFile(filepath.Join(m.root, "latest.json"), 64*1024); okL {
			var probe struct {
				Version string `json:"version"`
			}
			if json.Unmarshal(lraw, &probe) == nil && probe.Version == version {
				raw = lraw
				okRaw = true
			}
		}
	}
	if !okRaw {
		adminAPIErr(w, 404, "version_not_found", "目标版本清单不存在")
		return
	}
	if m.kind == "base" {
		bm, perr := campusmap.ParseBaseManifest(raw)
		if perr != nil || bm.Version != version {
			adminAPIErr(w, 409, "invalid_manifest", "目标版本清单校验失败")
			return
		}
		if _, _, _, okF := campusmap.BaseResolveFile(m.root, version, bm.File); !okF {
			adminAPIErr(w, 409, "pack_file_invalid", "目标版本资源文件缺失或校验失败")
			return
		}
	} else {
		hm, perr := campusmap.ParseManifest(raw)
		if perr != nil || hm.Version != version {
			adminAPIErr(w, 409, "invalid_manifest", "目标版本清单校验失败")
			return
		}
		if _, _, _, okF := campusmap.ResolveFile(m.root, version, hm.File); !okF {
			adminAPIErr(w, 409, "pack_file_invalid", "目标版本资源文件缺失或校验失败")
			return
		}
	}
	if err := campusmap.RepointLatest(m.root, raw); err != nil {
		adminAPIErr(w, 503, "map_store_unwritable", "无法原子切换 latest.json")
		return
	}
	s.adminAudit(r, "map.rollback", map[string]any{"kind": m.kind, "version": version})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "kind": m.kind, "version": version, "message": "latest.json 已回滚到 " + version})
}
