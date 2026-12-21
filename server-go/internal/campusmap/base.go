package campusmap

import (
	"encoding/json"
	"errors"
	"regexp"
	"strings"
)

// Base pack distribution constants. The base pack carries the complete offline
// campus map (45° z14–z19 base tiles, 2.5D vector data, outdoor buildings,
// indoor plans, points, navigation network, georef/anchors, entrances).
const (
	// BaseKind is the only accepted base pack kind.
	BaseKind = "nynu-campus-base-pack"
	// MaxBasePackBytes bounds a single base pack.
	MaxBasePackBytes = 64 * 1024 * 1024
	// BasePrefix is the URL prefix of the base pack endpoints.
	BasePrefix = "/v1/campus-map/base/"
)

var (
	// BaseFilePathRe matches /v1/campus-map/base/{version}/{file}.
	BaseFilePathRe = regexp.MustCompile(`^/v1/campus-map/base/([A-Za-z0-9][A-Za-z0-9._-]{0,63})/([A-Za-z0-9._-]{1,96})$`)
	requiresRe     = regexp.MustCompile(`^(none|[A-Za-z0-9][A-Za-z0-9._-]{0,63})$`)
)

// BaseManifest is the validated metadata of a published base map pack.
type BaseManifest struct {
	Schema            int    `json:"schema"`
	Kind              string `json:"kind"`
	Version           string `json:"version"`       // data version, independent of the app version
	SchemaVersion     int    `json:"schemaVersion"` // map data schema version (currently 1)
	Requires          string `json:"requires"`      // resource dependency version; "none" for the base pack
	MinAppVersionCode int64  `json:"minAppVersionCode"`
	File              string `json:"file"`
	Bytes             int64  `json:"bytes"`
	SHA256            string `json:"sha256"`
	BuiltAt           string `json:"builtAt"`
	PublishedAt       string `json:"publishedAt"`
	Notes             string `json:"notes"`
	Distribution      string `json:"distribution"`
	DownloadURL       string `json:"downloadUrl"`
}

func (m *BaseManifest) metaVersion() string { return m.Version }
func (m *BaseManifest) metaFile() string    { return m.File }
func (m *BaseManifest) metaBytes() int64    { return m.Bytes }
func (m *BaseManifest) metaSHA() string     { return m.SHA256 }

// Validate rejects base manifests that violate the public metadata contract.
func (m *BaseManifest) Validate() error {
	if m.Schema != 1 {
		return errors.New("unsupported schema")
	}
	if m.Kind != BaseKind {
		return errors.New("unsupported kind")
	}
	if !versionRe.MatchString(m.Version) {
		return errors.New("invalid version")
	}
	if m.SchemaVersion < 1 || m.SchemaVersion > 100 {
		return errors.New("invalid schemaVersion")
	}
	if !requiresRe.MatchString(m.Requires) {
		return errors.New("invalid requires")
	}
	if m.MinAppVersionCode < 0 || m.MinAppVersionCode > 10_000_000 {
		return errors.New("invalid minAppVersionCode")
	}
	if !fileRe.MatchString(m.File) {
		return errors.New("invalid file")
	}
	if m.Bytes < 1 || m.Bytes > MaxBasePackBytes {
		return errors.New("invalid bytes")
	}
	if !shaRe.MatchString(m.SHA256) {
		return errors.New("invalid sha256")
	}
	if strings.TrimSpace(m.BuiltAt) == "" || len([]rune(m.BuiltAt)) > 64 {
		return errors.New("invalid builtAt")
	}
	if strings.TrimSpace(m.PublishedAt) == "" || len([]rune(m.PublishedAt)) > 64 {
		return errors.New("invalid publishedAt")
	}
	if len([]rune(m.Notes)) > 500 {
		return errors.New("notes too long")
	}
	if m.Distribution != "restricted" {
		return errors.New("distribution must stay restricted")
	}
	if m.DownloadURL != "/v1/campus-map/base/"+m.Version+"/"+m.File {
		return errors.New("downloadUrl must be the controlled same-origin path")
	}
	return nil
}

func parseBaseManifest(raw []byte) (*BaseManifest, error) {
	var m BaseManifest
	if err := json.Unmarshal(raw, &m); err != nil {
		return nil, err
	}
	if err := m.Validate(); err != nil {
		return nil, err
	}
	return &m, nil
}

// BaseLatest reads and validates the base latest.json plus the referenced pack.
func BaseLatest(root string) (raw []byte, m *BaseManifest, etag string, ok bool) {
	return latestOf(root, parseBaseManifest)
}

// BaseManifestForVersion returns the manifest of a specific base version.
func BaseManifestForVersion(root, version string) (*BaseManifest, bool) {
	return manifestForVersionOf(root, version, parseBaseManifest, BaseLatest)
}

// BaseResolveFile returns the manifest, resolved path and strong ETag for a base file.
func BaseResolveFile(root, version, name string) (*BaseManifest, string, string, bool) {
	return resolveFileOf(root, version, name, parseBaseManifest, BaseLatest)
}

// ParseBaseManifest parses and validates raw manifest bytes (used by tests/tools).
func ParseBaseManifest(raw []byte) (*BaseManifest, error) {
	return parseBaseManifest(raw)
}
