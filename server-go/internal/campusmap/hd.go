// Package campusmap implements the restricted HD campus-map pack store and the
// campus-identity gate that protects it.
package campusmap

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
)

const (
	// HDKind is the only accepted pack kind.
	HDKind = "nynu-45deg-hd-pack"
	// MaxPackBytes bounds a single pack.
	MaxPackBytes = 64 * 1024 * 1024
	// Prefix is the URL prefix of the HD endpoints.
	Prefix = "/v1/campus-map/oblique-hd/"
)

var (
	versionRe = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$`)
	fileRe    = regexp.MustCompile(`^[A-Za-z0-9._-]{1,96}$`)
	shaRe     = regexp.MustCompile(`^[a-f0-9]{64}$`)
	// FilePathRe matches /v1/campus-map/oblique-hd/{version}/{file}.
	FilePathRe = regexp.MustCompile(`^/v1/campus-map/oblique-hd/([A-Za-z0-9][A-Za-z0-9._-]{0,63})/([A-Za-z0-9._-]{1,96})$`)
)

// Manifest is the validated metadata of a published HD pack.
type Manifest struct {
	Schema            int    `json:"schema"`
	Kind              string `json:"kind"`
	Version           string `json:"version"`
	BaseVersion       string `json:"baseVersion"`
	MinAppVersionCode int64  `json:"minAppVersionCode"`
	File              string `json:"file"`
	Bytes             int64  `json:"bytes"`
	SHA256            string `json:"sha256"`
	MinZoom           int    `json:"minZoom"`
	MaxZoom           int    `json:"maxZoom"`
	TileCount         int64  `json:"tileCount"`
	BuiltAt           string `json:"builtAt"`
	PublishedAt       string `json:"publishedAt"`
	Distribution      string `json:"distribution"`
	DownloadURL       string `json:"downloadUrl"`
}

// Validate rejects manifests that violate the public metadata contract.
func (m *Manifest) Validate() error {
	if m.Schema != 1 {
		return errors.New("unsupported schema")
	}
	if m.Kind != HDKind {
		return errors.New("unsupported kind")
	}
	if !versionRe.MatchString(m.Version) {
		return errors.New("invalid version")
	}
	if !versionRe.MatchString(m.BaseVersion) {
		return errors.New("invalid baseVersion")
	}
	if m.MinAppVersionCode < 0 || m.MinAppVersionCode > 10_000_000 {
		return errors.New("invalid minAppVersionCode")
	}
	if !fileRe.MatchString(m.File) {
		return errors.New("invalid file")
	}
	if m.Bytes < 1 || m.Bytes > MaxPackBytes {
		return errors.New("invalid bytes")
	}
	if !shaRe.MatchString(m.SHA256) {
		return errors.New("invalid sha256")
	}
	if m.MinZoom < 1 || m.MinZoom > 24 || m.MaxZoom < 1 || m.MaxZoom > 24 || m.MaxZoom < m.MinZoom {
		return errors.New("invalid zoom range")
	}
	if m.TileCount < 1 || m.TileCount > 2_000_000 {
		return errors.New("invalid tileCount")
	}
	if strings.TrimSpace(m.BuiltAt) == "" || len([]rune(m.BuiltAt)) > 64 {
		return errors.New("invalid builtAt")
	}
	if strings.TrimSpace(m.PublishedAt) == "" || len([]rune(m.PublishedAt)) > 64 {
		return errors.New("invalid publishedAt")
	}
	if m.Distribution != "restricted" {
		return errors.New("distribution must stay restricted")
	}
	if m.DownloadURL != "/v1/campus-map/oblique-hd/"+m.Version+"/"+m.File {
		return errors.New("downloadUrl must be the controlled same-origin path")
	}
	return nil
}

// StrongETag returns the quoted strong ETag based on the pack SHA-256.
func StrongETag(sha string) string { return `"` + strings.ToLower(sha) + `"` }

func parseManifest(raw []byte) (*Manifest, error) {
	var m Manifest
	if err := json.Unmarshal(raw, &m); err != nil {
		return nil, err
	}
	if err := m.Validate(); err != nil {
		return nil, err
	}
	return &m, nil
}

func within(base, path string) bool {
	rel, err := filepath.Rel(base, path)
	return err == nil && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator))
}

func safeFile(root, version, name string, expectedBytes *int64) (string, bool) {
	if root == "" || !versionRe.MatchString(version) || !fileRe.MatchString(name) {
		return "", false
	}
	base, err := filepath.EvalSymlinks(filepath.Join(root, "versions"))
	if err != nil {
		return "", false
	}
	candidate, err := filepath.EvalSymlinks(filepath.Join(root, "versions", version, name))
	if err != nil {
		return "", false
	}
	if !within(base, candidate) {
		return "", false
	}
	info, err := os.Stat(candidate)
	if err != nil || !info.Mode().IsRegular() {
		return "", false
	}
	if expectedBytes != nil && info.Size() != *expectedBytes {
		return "", false
	}
	return candidate, true
}

// Latest reads and validates latest.json plus the referenced pack file.
func Latest(root string) (raw []byte, m *Manifest, etag string, ok bool) {
	if root == "" {
		return nil, nil, "", false
	}
	p := filepath.Join(root, "latest.json")
	info, err := os.Stat(p)
	if err != nil || !info.Mode().IsRegular() || info.Size() > 64*1024 {
		return nil, nil, "", false
	}
	raw, err = os.ReadFile(p)
	if err != nil {
		return nil, nil, "", false
	}
	m, err = parseManifest(raw)
	if err != nil {
		return nil, nil, "", false
	}
	if _, ok := safeFile(root, m.Version, m.File, &m.Bytes); !ok {
		return nil, nil, "", false
	}
	sum := sha256.Sum256(raw)
	return raw, m, `"` + hex.EncodeToString(sum[:]) + `"`, true
}

// ManifestForVersion returns the manifest of a specific published version.
func ManifestForVersion(root, version string) (*Manifest, bool) {
	if root == "" || !versionRe.MatchString(version) {
		return nil, false
	}
	p := filepath.Join(root, "manifests", version+".json")
	if info, err := os.Stat(p); err == nil && info.Mode().IsRegular() && info.Size() <= 64*1024 {
		if raw, err := os.ReadFile(p); err == nil {
			if m, err := parseManifest(raw); err == nil && m.Version == version {
				return m, true
			}
		}
	}
	if _, m, _, ok := Latest(root); ok && m.Version == version {
		return m, true
	}
	return nil, false
}

// ResolveFile returns the manifest, resolved path and strong ETag for a version file.
func ResolveFile(root, version, name string) (m *Manifest, path, etag string, ok bool) {
	if root == "" {
		return nil, "", "", false
	}
	m, found := ManifestForVersion(root, version)
	if !found || m.File != name {
		return nil, "", "", false
	}
	p, valid := safeFile(root, version, name, &m.Bytes)
	if !valid {
		return nil, "", "", false
	}
	return m, p, StrongETag(m.SHA256), true
}

// ETagMatches implements If-None-Match weak comparison.
func ETagMatches(ifNoneMatch, etag string) bool {
	if ifNoneMatch == "" {
		return false
	}
	for _, part := range strings.Split(ifNoneMatch, ",") {
		candidate := strings.TrimSpace(part)
		if candidate == "*" {
			return true
		}
		if strings.HasPrefix(candidate, "W/") || strings.HasPrefix(candidate, "w/") {
			candidate = candidate[2:]
		}
		if candidate == etag {
			return true
		}
	}
	return false
}

// IfRangeMatches permits a partial response only for an exact strong ETag match.
func IfRangeMatches(header, etag string) bool {
	if header == "" {
		return false
	}
	candidate := strings.TrimSpace(header)
	if strings.HasPrefix(candidate, "W/") || strings.HasPrefix(candidate, "w/") {
		return false
	}
	return candidate == etag
}

func allDigits(s string) bool {
	if s == "" {
		return false
	}
	for _, r := range s {
		if r < '0' || r > '9' {
			return false
		}
	}
	return true
}

// ParseRange parses a single byte range; returns inclusive [start,end].
func ParseRange(header string, total int64) (int64, int64, error) {
	trimmed := strings.TrimSpace(header)
	if len(trimmed) < 6 || !strings.EqualFold(trimmed[:6], "bytes=") {
		return 0, 0, errors.New("unsupported range unit")
	}
	spec := strings.TrimSpace(trimmed[6:])
	if strings.Contains(spec, ",") || spec == "" {
		return 0, 0, errors.New("only a single range is supported")
	}
	idx := strings.Index(spec, "-")
	if idx < 0 {
		return 0, 0, errors.New("invalid range")
	}
	first := strings.TrimSpace(spec[:idx])
	last := strings.TrimSpace(spec[idx+1:])
	if first == "" {
		if !allDigits(last) {
			return 0, 0, errors.New("invalid suffix range")
		}
		suffix, err := strconv.ParseInt(last, 10, 64)
		if err != nil || suffix <= 0 {
			return 0, 0, errors.New("invalid suffix range")
		}
		start := total - suffix
		if start < 0 {
			start = 0
		}
		return start, total - 1, nil
	}
	if !allDigits(first) {
		return 0, 0, errors.New("invalid range start")
	}
	start, err := strconv.ParseInt(first, 10, 64)
	if err != nil {
		return 0, 0, errors.New("invalid range start")
	}
	if start >= total {
		return 0, 0, errors.New("unsatisfiable range")
	}
	if last == "" {
		return start, total - 1, nil
	}
	if !allDigits(last) {
		return 0, 0, errors.New("invalid range end")
	}
	end, err := strconv.ParseInt(last, 10, 64)
	if err != nil {
		return 0, 0, errors.New("invalid range end")
	}
	if end < start {
		return 0, 0, errors.New("invalid range")
	}
	if end > total-1 {
		end = total - 1
	}
	return start, end, nil
}
