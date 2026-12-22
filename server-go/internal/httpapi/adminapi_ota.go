package httpapi

import (
	"archive/zip"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

const (
	adminOTAMaxAPKBytes     = 128 << 20
	adminOTAMaxHistoryItems = 20
)

var (
	adminOTAVersionNameRe = regexp.MustCompile(`^[A-Za-z0-9.\-]{1,40}$`)
	adminOTASHARe         = regexp.MustCompile(`^[a-f0-9]{64}$`)
	adminOTAChannelRe     = regexp.MustCompile(`^[A-Za-z0-9._-]{1,100}$`)
	adminOTABodyLimit     = int64(256 * 1024)
)

type adminOTAStored struct {
	VersionCode    int64           `json:"versionCode"`
	VersionName    string          `json:"versionName"`
	MinVersionCode int64           `json:"minVersionCode"`
	Notes          string          `json:"notes"`
	Apk            string          `json:"apk"`
	SHA256         string          `json:"sha256"`
	PublishedAt    string          `json:"published_at"`
	PublishedBy    string          `json:"published_by"`
	Manifest       json.RawMessage `json:"manifest"`
}

type adminOTAStaged struct {
	StagedID          string `json:"staged_id"`
	Channel           string `json:"channel"`
	VersionCode       int64  `json:"versionCode"`
	VersionName       string `json:"versionName"`
	MinVersionCode    int64  `json:"minVersionCode"`
	Notes             string `json:"notes"`
	SHA256            string `json:"sha256"`
	Bytes             int64  `json:"bytes"`
	SigningCertSHA256 string `json:"signing_cert_sha256"`
	SignatureScheme   string `json:"signature_scheme"`
	Validated         bool   `json:"validated"`
	Trusted           bool   `json:"trusted"`
	CreatedAt         string `json:"created_at"`
}

func adminOTAKotlin(channel string) (bool, string, bool) {
	switch strings.ToLower(strings.TrimSpace(channel)) {
	case "", "kotlin":
		return true, "kotlin", true
	case "legacy", "java":
		return false, "legacy", true
	}
	return false, "", false
}

func (s *Server) adminManifestPath(kotlin bool) string {
	if kotlin {
		return s.cfg.KotlinUpdateManifest
	}
	return s.cfg.UpdateManifest
}

func (s *Server) adminOTAHistoryPath(kotlin bool) string {
	return s.adminManifestPath(kotlin) + ".history.json"
}

func adminMapStr(m map[string]any, key string) string {
	if v, ok := m[key].(string); ok {
		return v
	}
	return ""
}

func adminMapInt64(m map[string]any, key string) int64 {
	switch v := m[key].(type) {
	case int64:
		return v
	case int:
		return int64(v)
	case float64:
		return int64(v)
	case json.Number:
		if n, err := v.Int64(); err == nil {
			return n
		}
	case string:
		if n, err := strconv.ParseInt(strings.TrimSpace(v), 10, 64); err == nil {
			return n
		}
	}
	return 0
}

func (s *Server) adminReleaseURL(apk string) string {
	if apk == "" {
		return ""
	}
	if s.cfg.PublicOrigin == nil || s.cfg.PublicOrigin.Scheme == "" || s.cfg.PublicOrigin.Host == "" {
		return apk
	}
	base := strings.TrimRight(s.cfg.PublicOrigin.String(), "/")
	return base + apk
}

func (s *Server) adminOTACurrentItem(kotlin bool, channel string) (map[string]any, []byte, map[string]any) {
	m, err := s.upd.Manifest(kotlin)
	if err != nil || m == nil {
		return nil, nil, nil
	}
	publishedAt := adminMapStr(m, "published_at")
	if publishedAt == "" {
		if info, serr := os.Stat(s.adminManifestPath(kotlin)); serr == nil {
			publishedAt = info.ModTime().UTC().Format(time.RFC3339)
		}
	}
	publishedBy := adminMapStr(m, "published_by")
	if publishedBy == "" {
		publishedBy = "server"
	}
	item := map[string]any{
		"versionCode":    adminMapInt64(m, "versionCode"),
		"versionName":    adminMapStr(m, "versionName"),
		"minVersionCode": adminMapInt64(m, "minVersionCode"),
		"notes":          adminMapStr(m, "notes"),
		"apk":            adminMapStr(m, "apk"),
		"sha256":         adminMapStr(m, "sha256"),
		"published_at":   publishedAt,
		"published_by":   publishedBy,
		"is_current":     true,
		"release_url":    s.adminReleaseURL(adminMapStr(m, "apk")),
		"channel":        channel,
	}
	raw, _ := json.Marshal(m)
	return item, raw, m
}

func (s *Server) adminOTALoadHistory(kotlin bool) []adminOTAStored {
	raw, ok := adminReadSmallFile(s.adminOTAHistoryPath(kotlin), 512*1024)
	if !ok {
		return []adminOTAStored{}
	}
	var out []adminOTAStored
	if json.Unmarshal(raw, &out) != nil {
		return []adminOTAStored{}
	}
	if len(out) > adminOTAMaxHistoryItems {
		out = out[:adminOTAMaxHistoryItems]
	}
	return out
}

func (s *Server) adminOTASaveHistory(kotlin bool, items []adminOTAStored) error {
	if len(items) > adminOTAMaxHistoryItems {
		items = items[:adminOTAMaxHistoryItems]
	}
	raw, err := json.MarshalIndent(items, "", "  ")
	if err != nil {
		return err
	}
	path := s.adminOTAHistoryPath(kotlin)
	dir := filepath.Dir(path)
	tmp, err := os.CreateTemp(dir, ".ota-history-*")
	if err != nil {
		return err
	}
	name := tmp.Name()
	if _, err = tmp.Write(raw); err == nil {
		err = tmp.Sync()
	}
	if cerr := tmp.Close(); err == nil {
		err = cerr
	}
	_ = os.Chmod(name, 0o640)
	if err == nil {
		err = os.Rename(name, path)
	}
	if err != nil {
		_ = os.Remove(name)
	}
	return err
}

func (s *Server) adminOTAArchiveCurrent(kotlin bool, channel string) {
	item, raw, m := s.adminOTACurrentItem(kotlin, channel)
	if item == nil || len(raw) == 0 {
		return
	}
	hist := s.adminOTALoadHistory(kotlin)
	vc := adminMapInt64(m, "versionCode")
	// Avoid duplicate consecutive entries for the same manifest.
	for _, e := range hist {
		if e.VersionCode == vc && e.SHA256 == adminMapStr(m, "sha256") {
			return
		}
	}
	entry := adminOTAStored{
		VersionCode: vc, VersionName: adminMapStr(m, "versionName"),
		MinVersionCode: adminMapInt64(m, "minVersionCode"), Notes: adminMapStr(m, "notes"),
		Apk: adminMapStr(m, "apk"), SHA256: adminMapStr(m, "sha256"),
		PublishedAt: item["published_at"].(string), PublishedBy: item["published_by"].(string),
		Manifest: json.RawMessage(raw),
	}
	hist = append([]adminOTAStored{entry}, hist...)
	if len(hist) > adminOTAMaxHistoryItems {
		hist = hist[:adminOTAMaxHistoryItems]
	}
	_ = s.adminOTASaveHistory(kotlin, hist)
}

func (s *Server) adminGetUpdate(w http.ResponseWriter, r *http.Request, kind string) {
	kotlin, channel, ok := adminOTAKotlin(r.URL.Query().Get("channel"))
	if !ok {
		adminAPIErr(w, 400, "invalid_channel", "channel must be kotlin or legacy")
		return
	}
	current, _, _ := s.adminOTACurrentItem(kotlin, channel)
	if kind == "current" {
		out := map[string]any{"channel": channel, "published": current != nil, "current": current, "manifest": nil}
		if m, err := s.upd.Manifest(kotlin); err == nil {
			out["manifest"] = m
		}
		adminAPIJSON(w, 200, out)
		return
	}
	hist := s.adminOTALoadHistory(kotlin)
	items := make([]map[string]any, 0, len(hist)+1)
	seen := map[int64]bool{}
	if current != nil {
		items = append(items, current)
		seen[adminMapInt64(current, "versionCode")] = true
	}
	for _, e := range hist {
		if seen[e.VersionCode] {
			continue
		}
		seen[e.VersionCode] = true
		items = append(items, map[string]any{
			"versionCode": e.VersionCode, "versionName": e.VersionName,
			"minVersionCode": e.MinVersionCode, "notes": e.Notes, "apk": e.Apk,
			"sha256": e.SHA256, "published_at": e.PublishedAt, "published_by": e.PublishedBy,
			"is_current": false, "release_url": s.adminReleaseURL(e.Apk), "channel": channel,
		})
	}
	adminAPIJSON(w, 200, map[string]any{
		"channel": channel, "current": current, "items": items, "total": len(items),
	})
}

// adminOTAStage handles multipart POST /admin/api/update/stage. The APK is
// streamed to the admin staging directory (never buffered in memory), then
// validated with server-side signature and manifest checks.
func (s *Server) adminOTAStage(w http.ResponseWriter, r *http.Request) {
	mr, err := r.MultipartReader()
	if err != nil {
		adminAPIErr(w, 400, "invalid_multipart", "multipart/form-data required (APK must be streamed, not base64 JSON)")
		return
	}
	stageID := "ota-" + adminRandomHex(8)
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
	fields := map[string]string{}
	apkPath := ""
	apkBytes := int64(0)
	apkSum := ""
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
		if name == "apk" || name == "file" {
			f, ferr := os.Create(filepath.Join(stageDir, "app.apk"))
			if ferr != nil {
				adminAPIErr(w, 503, "staging_unavailable", "cannot create staged APK")
				return
			}
			h := sha256.New()
			n, cerr := io.Copy(io.MultiWriter(f, h), io.LimitReader(part, adminOTAMaxAPKBytes+1))
			closeErr := f.Close()
			if cerr != nil || closeErr != nil {
				adminAPIErr(w, 503, "staging_unavailable", "APK upload failed")
				return
			}
			if n > adminOTAMaxAPKBytes {
				adminAPIErr(w, 413, "payload_too_large", "APK exceeds 128MiB")
				return
			}
			apkPath = filepath.Join(stageDir, "app.apk")
			apkBytes = n
			apkSum = hex.EncodeToString(h.Sum(nil))
			continue
		}
		b, _ := io.ReadAll(io.LimitReader(part, 8192))
		fields[name] = strings.TrimSpace(string(b))
	}
	if apkPath == "" || apkBytes == 0 {
		adminAPIErr(w, 400, "apk_required", "apk file required")
		return
	}
	kotlin, channel, ok := adminOTAKotlin(fields["channel"])
	if !ok {
		adminAPIErr(w, 400, "invalid_channel", "channel must be kotlin or legacy")
		return
	}
	var versionCode, minVersionCode int64
	if _, err := fmt.Sscan(fields["versionCode"], &versionCode); err != nil || versionCode < 1 || versionCode > 10_000_000 {
		adminAPIErr(w, 400, "invalid_version_code", "versionCode must be a positive integer")
		return
	}
	if _, err := fmt.Sscan(fields["minVersionCode"], &minVersionCode); err != nil {
		minVersionCode = 0
	}
	if minVersionCode < 0 || minVersionCode > versionCode {
		adminAPIErr(w, 400, "invalid_min_version_code", "minVersionCode must be between 0 and versionCode")
		return
	}
	versionName := fields["versionName"]
	if !adminOTAVersionNameRe.MatchString(versionName) {
		adminAPIErr(w, 400, "invalid_version_name", "versionName must match ^[A-Za-z0-9.\\-]{1,40}$")
		return
	}
	notes := fields["notes"]
	if utf8.RuneCountInString(notes) > 4000 {
		adminAPIErr(w, 400, "notes_too_long", "notes must be <= 4000 characters")
		return
	}
	if provided := strings.ToLower(fields["sha256"]); provided != "" {
		if !adminOTASHARe.MatchString(provided) {
			adminAPIErr(w, 400, "invalid_sha256", "sha256 must be 64 hex characters")
			return
		}
		if provided != apkSum {
			adminAPIErr(w, 400, "sha256_mismatch", "computed APK sha256 does not match request")
			return
		}
	}
	// Basic ZIP sanity before signature verification for a clearer error.
	if zr, zerr := zip.OpenReader(apkPath); zerr != nil {
		adminAPIErr(w, 400, "invalid_apk", "not a valid APK/ZIP archive")
		return
	} else {
		_ = zr.Close()
	}
	ver, verr := adminVerifyAPK(apkPath)
	if verr != nil {
		adminAPIErr(w, 400, "apk_verification_failed", verr.Error())
		return
	}
	if ver.SHA256 != apkSum {
		adminAPIErr(w, 400, "sha256_mismatch", "computed APK sha256 mismatch")
		return
	}
	if ver.VersionParsed && ver.VersionCode != versionCode {
		adminAPIErr(w, 400, "apk_version_mismatch", fmt.Sprintf("APK manifest versionCode %d does not match requested %d", ver.VersionCode, versionCode))
		return
	}
	if ver.VersionName != "" && ver.VersionName != versionName {
		adminAPIErr(w, 400, "apk_version_mismatch", fmt.Sprintf("APK manifest versionName %q does not match requested %q", ver.VersionName, versionName))
		return
	}
	expected := strings.ToLower(fields["expected_signing_cert_sha256"])
	if expected != "" && !adminOTASHARe.MatchString(expected) {
		adminAPIErr(w, 400, "invalid_expected_cert", "expected_signing_cert_sha256 must be 64 hex characters")
		return
	}
	if expected != "" && expected != ver.CertSHA256 {
		adminAPIErr(w, 400, "cert_mismatch", "APK signing certificate does not match expected_signing_cert_sha256")
		return
	}
	pinned := strings.ToLower(strings.TrimSpace(s.cfg.SigningCertSHA256))
	trusted := false
	if pinned != "" {
		if pinned != ver.CertSHA256 {
			adminAPIErr(w, 400, "cert_not_trusted", "APK signing certificate is not the server pinned certificate")
			return
		}
		trusted = true
	}
	// Must be newer than the published version on the same channel.
	if cur, _, _ := s.adminOTACurrentItem(kotlin, channel); cur != nil {
		if curVC := adminMapInt64(cur, "versionCode"); versionCode <= curVC {
			adminAPIErr(w, 409, "version_not_newer", fmt.Sprintf("versionCode %d must be greater than current %d", versionCode, curVC))
			return
		}
	}
	staged := adminOTAStaged{
		StagedID: stageID, Channel: channel, VersionCode: versionCode, VersionName: versionName,
		MinVersionCode: minVersionCode, Notes: notes, SHA256: apkSum, Bytes: apkBytes,
		SigningCertSHA256: ver.CertSHA256, SignatureScheme: ver.SignatureScheme,
		Validated: true, Trusted: trusted, CreatedAt: adminNow(),
	}
	metaRaw, _ := json.MarshalIndent(staged, "", "  ")
	if err := os.WriteFile(filepath.Join(stageDir, "staged.json"), metaRaw, 0o640); err != nil {
		adminAPIErr(w, 503, "staging_unavailable", "cannot persist staged metadata")
		return
	}
	cleanup = false
	s.adminAudit(r, "update.stage", map[string]any{
		"channel": channel, "versionCode": versionCode, "sha256": apkSum, "cert_sha256": ver.CertSHA256,
	})
	msg := "已暂存并通过服务端 ZIP/签名/清单校验；发布功能默认锁定（需 NYNU_ADMIN_RELEASE_WRITE=1 且配置 NYNU_ADMIN_SIGNING_CERT_SHA256）"
	if !s.adminReleaseWriteEnabled() {
		msg += "。当前仅暂存，未发布"
	}
	adminAPIJSON(w, 201, map[string]any{
		"ok": true, "staged": true, "publish_locked": !s.adminReleaseWriteEnabled(),
		"staged_id": stageID, "channel": channel, "versionCode": versionCode,
		"versionName": versionName, "minVersionCode": minVersionCode, "bytes": apkBytes,
		"sha256": apkSum, "signing_cert_sha256": ver.CertSHA256, "trusted": trusted,
		"signature_scheme": ver.SignatureScheme, "validated": true, "message": msg,
	})
}

// adminOTAPublish publishes a staged APK. Disabled by default; requires
// NYNU_ADMIN_RELEASE_WRITE=1 and a pinned trusted signing certificate.
func (s *Server) adminOTAPublish(w http.ResponseWriter, r *http.Request) {
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	if v, hasB64 := args["apk_base64"]; hasB64 && v != nil {
		if str, ok := v.(string); !ok || strings.TrimSpace(str) != "" {
			adminAPIErr(w, 413, "apk_base64_not_allowed", "APK must be streamed via multipart /admin/api/update/stage; base64 uploads are not accepted")
			return
		}
	}
	if !s.adminReleaseWriteEnabled() {
		s.adminAudit(r, "update.publish.denied", map[string]any{"reason": "feature_disabled"})
		adminAPIErr(w, 403, "feature_disabled", "OTA 正式发布默认锁定：需在服务器启用 NYNU_ADMIN_RELEASE_WRITE=1 并配置 NYNU_ADMIN_SIGNING_CERT_SHA256，且具备发布目录写权限")
		return
	}
	pinned := strings.ToLower(strings.TrimSpace(s.cfg.SigningCertSHA256))
	if !adminOTASHARe.MatchString(pinned) {
		adminAPIErr(w, 403, "publish_misconfigured", "未配置可信签名证书指纹 NYNU_ADMIN_SIGNING_CERT_SHA256，拒绝发布")
		return
	}
	kotlin, channel, okChan := adminOTAKotlin(adminStr(args, "channel"))
	if !okChan {
		adminAPIErr(w, 400, "invalid_channel", "channel must be kotlin or legacy")
		return
	}
	stageID := adminStr(args, "staged_id")
	if !adminOTAChannelRe.MatchString(stageID) || strings.Contains(stageID, "..") {
		adminAPIErr(w, 400, "invalid_staged_id", "staged_id required (stage the APK first)")
		return
	}
	stageDir := filepath.Join(s.adminStagingDir(), stageID)
	metaRaw, okMeta := adminReadSmallFile(filepath.Join(stageDir, "staged.json"), 64*1024)
	if !okMeta {
		adminAPIErr(w, 404, "staged_not_found", "staged APK not found")
		return
	}
	var staged adminOTAStaged
	if json.Unmarshal(metaRaw, &staged) != nil || !staged.Validated {
		adminAPIErr(w, 400, "invalid_staged", "staged metadata invalid")
		return
	}
	if staged.Channel != channel {
		adminAPIErr(w, 400, "channel_mismatch", "staged APK belongs to another channel")
		return
	}
	if vc := adminMapInt64(args, "versionCode"); vc != 0 && vc != staged.VersionCode {
		adminAPIErr(w, 400, "version_mismatch", "versionCode does not match staged APK")
		return
	}
	if confirm := adminStr(args, "confirm"); confirm != fmt.Sprintf("PUBLISH OTA %s %d", channel, staged.VersionCode) {
		adminAPIErr(w, 400, "confirm_required", fmt.Sprintf("confirm must be \"PUBLISH OTA %s %d\"", channel, staged.VersionCode))
		return
	}
	apkPath := filepath.Join(stageDir, "app.apk")
	ver, verr := adminVerifyAPK(apkPath)
	if verr != nil {
		adminAPIErr(w, 409, "apk_verification_failed", "发布前复验失败: "+verr.Error())
		return
	}
	if ver.SHA256 != staged.SHA256 || ver.CertSHA256 != pinned {
		adminAPIErr(w, 409, "cert_not_trusted", "暂存 APK 的服务端签名校验未通过可信证书指纹")
		return
	}
	currentVC := int64(0)
	if cur, _, _ := s.adminOTACurrentItem(kotlin, channel); cur != nil {
		currentVC = adminMapInt64(cur, "versionCode")
		if staged.VersionCode <= currentVC {
			adminAPIErr(w, 409, "version_not_newer", fmt.Sprintf("versionCode %d must be greater than current %d", staged.VersionCode, currentVC))
			return
		}
	}
	releaseDir := strings.TrimSpace(s.cfg.ReleaseAPKDir)
	if releaseDir == "" {
		adminAPIErr(w, 503, "release_dir_unavailable", "未配置发布目录 NYNU_RELEASE_APK_DIR")
		return
	}
	fileName := fmt.Sprintf("nynu-campus-%s-%d.apk", staged.VersionName, staged.VersionCode)
	if !regexp.MustCompile(`^nynu-campus-[A-Za-z0-9.\-]{1,40}-[0-9]{1,10}\.apk$`).MatchString(fileName) {
		adminAPIErr(w, 400, "invalid_version_name", "invalid release file name")
		return
	}
	if err := os.MkdirAll(releaseDir, 0o755); err != nil {
		adminAPIErr(w, 503, "release_dir_unavailable", "发布目录不可写")
		return
	}
	target := filepath.Join(releaseDir, fileName)
	if info, err := os.Stat(target); err == nil && info.Mode().IsRegular() {
		if sum, serr := adminFileSHA256(target); serr != nil || sum != staged.SHA256 {
			adminAPIErr(w, 409, "release_exists", "同名发布文件已存在且内容不同，拒绝覆盖")
			return
		}
	} else {
		if err := adminCopyFileAtomic(apkPath, target, 0o644); err != nil {
			adminAPIErr(w, 503, "release_dir_unavailable", "无法写入发布 APK: "+err.Error())
			return
		}
	}
	manifest := map[string]any{
		"versionCode": staged.VersionCode, "minVersionCode": staged.MinVersionCode,
		"versionName": staged.VersionName, "notes": staged.Notes,
		"apk": "/releases/" + fileName, "sha256": staged.SHA256,
		"published_at": adminNow(), "published_by": "admin-api",
	}
	manifestRaw, _ := json.Marshal(manifest)
	// Verify our generated manifest satisfies the public update contract.
	if !adminManifestLooksValid(manifest) {
		adminAPIErr(w, 500, "invalid_manifest", "generated manifest failed validation")
		return
	}
	mpath := s.adminManifestPath(kotlin)
	s.adminOTAArchiveCurrent(kotlin, channel)
	if err := adminWriteFileAtomic(mpath, manifestRaw, 0o640); err != nil {
		adminAPIErr(w, 503, "manifest_unwritable", "无法原子写入更新清单: "+err.Error())
		return
	}
	// Record the newly published manifest in history too (for rollback).
	hist := s.adminOTALoadHistory(kotlin)
	entry := adminOTAStored{
		VersionCode: staged.VersionCode, VersionName: staged.VersionName,
		MinVersionCode: staged.MinVersionCode, Notes: staged.Notes,
		Apk: "/releases/" + fileName, SHA256: staged.SHA256,
		PublishedAt: manifest["published_at"].(string), PublishedBy: "admin-api",
		Manifest: json.RawMessage(manifestRaw),
	}
	hist = append([]adminOTAStored{entry}, hist...)
	if len(hist) > adminOTAMaxHistoryItems {
		hist = hist[:adminOTAMaxHistoryItems]
	}
	_ = s.adminOTASaveHistory(kotlin, hist)
	msum := sha256.Sum256(manifestRaw)
	var prev any
	if currentVC > 0 {
		prev = currentVC
	}
	s.adminAudit(r, "update.publish", map[string]any{
		"channel": channel, "versionCode": staged.VersionCode, "sha256": staged.SHA256, "cert_sha256": ver.CertSHA256,
	})
	adminAPIJSON(w, 200, map[string]any{
		"ok": true, "channel": channel, "versionCode": staged.VersionCode,
		"manifest_sha256":  hex.EncodeToString(msum[:]),
		"release_url":      s.adminReleaseURL("/releases/" + fileName),
		"previous_version": prev,
		"message":          "发布成功；更新清单已原子切换",
	})
}

func adminManifestLooksValid(m map[string]any) bool {
	ver, ok1 := m["versionCode"].(int64)
	minV, ok2 := m["minVersionCode"].(int64)
	vn, ok3 := m["versionName"].(string)
	notes, ok4 := m["notes"].(string)
	apk, ok5 := m["apk"].(string)
	sha, ok6 := m["sha256"].(string)
	return ok1 && ok2 && ok3 && ok4 && ok5 && ok6 && ver > 0 && minV >= 0 && minV <= ver &&
		adminOTAVersionNameRe.MatchString(vn) && utf8.RuneCountInString(notes) <= 4000 &&
		regexp.MustCompile(`^/releases/[A-Za-z0-9._-]{1,100}\.apk$`).MatchString(apk) &&
		adminOTASHARe.MatchString(sha)
}

func adminFileSHA256(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

func adminCopyFileAtomic(src, dst string, mode os.FileMode) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	dir := filepath.Dir(dst)
	tmp, err := os.CreateTemp(dir, ".apk-*")
	if err != nil {
		return err
	}
	name := tmp.Name()
	_, cpErr := io.Copy(tmp, in)
	syncErr := tmp.Sync()
	closeErr := tmp.Close()
	if cpErr != nil || syncErr != nil || closeErr != nil {
		_ = os.Remove(name)
		return errors.New("copy failed")
	}
	_ = os.Chmod(name, mode)
	if err := os.Rename(name, dst); err != nil {
		_ = os.Remove(name)
		return err
	}
	return nil
}

func adminWriteFileAtomic(path string, raw []byte, mode os.FileMode) error {
	dir := filepath.Dir(path)
	tmp, err := os.CreateTemp(dir, ".tmp-*")
	if err != nil {
		return err
	}
	name := tmp.Name()
	_, werr := tmp.Write(raw)
	serr := tmp.Sync()
	cerr := tmp.Close()
	if werr != nil || serr != nil || cerr != nil {
		_ = os.Remove(name)
		return errors.New("write failed")
	}
	_ = os.Chmod(name, mode)
	if err := os.Rename(name, path); err != nil {
		_ = os.Remove(name)
		return err
	}
	return nil
}

// adminOTARollback switches the manifest back to a previously published
// version recorded in the history file. Locked by default like publish.
func (s *Server) adminOTARollback(w http.ResponseWriter, r *http.Request) {
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	if !s.adminReleaseWriteEnabled() {
		adminAPIErr(w, 403, "feature_disabled", "OTA 清单回滚默认锁定：需在服务器启用 NYNU_ADMIN_RELEASE_WRITE=1")
		return
	}
	kotlin, channel, okChan := adminOTAKotlin(adminStr(args, "channel"))
	if !okChan {
		adminAPIErr(w, 400, "invalid_channel", "channel must be kotlin or legacy")
		return
	}
	toVC := adminMapInt64(args, "to_versionCode")
	if toVC < 1 || toVC > 10_000_000 {
		adminAPIErr(w, 400, "invalid_version_code", "to_versionCode must be a positive integer")
		return
	}
	if confirm := adminStr(args, "confirm"); confirm != fmt.Sprintf("ROLLBACK OTA %s %d", channel, toVC) {
		adminAPIErr(w, 400, "confirm_required", fmt.Sprintf("confirm must be \"ROLLBACK OTA %s %d\"", channel, toVC))
		return
	}
	hist := s.adminOTALoadHistory(kotlin)
	var target *adminOTAStored
	for i := range hist {
		if hist[i].VersionCode == toVC && len(hist[i].Manifest) > 0 {
			target = &hist[i]
			break
		}
	}
	if target == nil {
		adminAPIErr(w, 404, "version_not_found", "目标版本不在发布历史中，无法回滚")
		return
	}
	var m map[string]any
	dec := json.NewDecoder(strings.NewReader(string(target.Manifest)))
	dec.UseNumber()
	if err := dec.Decode(&m); err != nil || adminMapInt64(m, "versionCode") != toVC {
		adminAPIErr(w, 409, "invalid_history", "历史清单损坏，拒绝回滚")
		return
	}
	// Ensure the APK referenced by the historical manifest still exists.
	apkName := filepath.Base(adminMapStr(m, "apk"))
	if apkName == "" || !strings.HasSuffix(apkName, ".apk") {
		adminAPIErr(w, 409, "invalid_history", "历史清单 APK 字段无效")
		return
	}
	if info, err := os.Stat(filepath.Join(strings.TrimSpace(s.cfg.ReleaseAPKDir), apkName)); err != nil || !info.Mode().IsRegular() {
		adminAPIErr(w, 409, "release_missing", "目标版本 APK 已不在发布目录，拒绝回滚")
		return
	}
	s.adminOTAArchiveCurrent(kotlin, channel)
	if err := adminWriteFileAtomic(s.adminManifestPath(kotlin), target.Manifest, 0o640); err != nil {
		adminAPIErr(w, 503, "manifest_unwritable", "无法原子写入更新清单: "+err.Error())
		return
	}
	s.adminAudit(r, "update.rollback", map[string]any{"channel": channel, "to_versionCode": toVC})
	adminAPIJSON(w, 200, map[string]any{
		"ok": true, "channel": channel, "versionCode": toVC,
		"message": fmt.Sprintf("更新清单已回滚到 versionCode %d；旧 APK 保留", toVC),
	})
}
