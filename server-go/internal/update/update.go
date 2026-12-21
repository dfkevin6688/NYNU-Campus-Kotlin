// Package update serves the OTA manifests for the Kotlin and legacy Java lines.
package update

import (
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"regexp"
	"strconv"
	"strings"
)

var (
	versionNameRe = regexp.MustCompile(`^[A-Za-z0-9.\-]{1,40}$`)
	apkPathRe     = regexp.MustCompile(`^/releases/[A-Za-z0-9._-]{1,100}\.apk$`)
	sha256Re      = regexp.MustCompile(`^[a-fA-F0-9]{64}$`)
)

// ErrNotPublished means the manifest is missing or too large (HTTP 404).
var ErrNotPublished = errors.New("update manifest not published")

// ErrInvalid means the manifest exists but violates the contract (HTTP 400).
var ErrInvalid = errors.New("update manifest invalid")

// Service reads manifests from disk on demand (so operators can update them
// without restarting the service, like the Python implementation).
type Service struct {
	LegacyPath string
	KotlinPath string
}

// NewService builds the update service.
func NewService(legacyPath, kotlinPath string) *Service {
	return &Service{LegacyPath: legacyPath, KotlinPath: kotlinPath}
}

func (s *Service) path(kotlin bool) string {
	if kotlin {
		return s.KotlinPath
	}
	return s.LegacyPath
}

// Manifest returns the validated manifest object (with json.Number values).
func (s *Service) Manifest(kotlin bool) (map[string]any, error) {
	p := s.path(kotlin)
	info, err := os.Stat(p)
	if err != nil || !info.Mode().IsRegular() || info.Size() > 32768 {
		if err != nil && !errors.Is(err, os.ErrNotExist) {
			return nil, ErrNotPublished
		}
		return nil, ErrNotPublished
	}
	raw, err := os.ReadFile(p)
	if err != nil {
		return nil, ErrNotPublished
	}
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var manifest map[string]any
	if err := dec.Decode(&manifest); err != nil || manifest == nil {
		return nil, ErrInvalid
	}
	minimum, hasMin := manifest["minVersionCode"]
	version, hasVer := manifest["versionCode"]
	if !hasMin {
		minimum = json.Number("0")
	}
	if !hasVer {
		version = json.Number("0")
	}
	minInt, okMin := strictInt(minimum)
	verInt, okVer := strictInt(version)
	if !okMin || !okVer || minInt < 0 || minInt > verInt {
		return nil, ErrInvalid
	}
	if minInt > 0 {
		versionName, _ := manifest["versionName"].(string)
		notes, notesOK := manifest["notes"].(string)
		apk, _ := manifest["apk"].(string)
		sha, _ := manifest["sha256"].(string)
		if !versionNameRe.MatchString(versionName) || !notesOK || len([]rune(notes)) > 4000 ||
			!apkPathRe.MatchString(apk) || !sha256Re.MatchString(sha) {
			return nil, ErrInvalid
		}
	}
	return manifest, nil
}

// GatingStrict returns the minimum version like the Python gating_manifest:
// it distinguishes a missing manifest (treated as no minimum) from an invalid
// one (error), because v2 maps a broken manifest to 503.
func (s *Service) GatingStrict(kotlin bool) (int64, error) {
	manifest, err := s.Manifest(kotlin)
	if errors.Is(err, ErrNotPublished) {
		return 0, nil
	}
	if err != nil {
		return 0, err
	}
	if v, ok := strictInt(manifest["minVersionCode"]); ok {
		return v, nil
	}
	return 0, nil
}

func strictInt(v any) (int64, bool) {
	n, ok := v.(json.Number)
	if !ok {
		return 0, false
	}
	s := n.String()
	if strings.ContainsAny(s, ".eE") {
		return 0, false
	}
	i, err := strconv.ParseInt(s, 10, 64)
	if err != nil {
		return 0, false
	}
	return i, true
}
