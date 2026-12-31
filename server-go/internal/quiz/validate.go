package quiz

import (
	"fmt"
	"os"
	"path/filepath"
)

// PackSummary is the result of fully validating a pack directory
// (a flat source folder passed to quizpublish, or a published release folder).
type PackSummary struct {
	Version         string
	Total           int
	ByType          map[string]int
	WithExplanation int
	Courses         []CourseSummary
}

// CourseSummary describes one validated course pack.
type CourseSummary struct {
	ID        string
	Title     string
	Questions int
	ByType    map[string]int
	SHA256    string
	Bytes     int
}

// ValidatePack performs the full pre-publish audit of a flat pack directory:
// catalog rules, every course pack listed, sizes and sha256 digests, per-type
// counts, totals and per-question answer shapes. Any problem is reported with
// its course/question location and fails the whole validation.
func ValidatePack(dir string) (PackSummary, error) {
	summary := PackSummary{ByType: map[string]int{}}
	if dir == "" {
		return summary, fmt.Errorf("pack directory is empty")
	}
	manifestPath := filepath.Join(dir, manifestFileName)
	manifestBody, err := readLimited(manifestPath, maxCatalogBytes)
	if err != nil {
		return summary, fmt.Errorf("read %s: %w", manifestFileName, err)
	}
	m, err := parseManifest(manifestBody)
	if err != nil {
		return summary, err
	}
	summary.Version = m.Version
	for _, e := range m.Courses {
		body, err := readLimited(filepath.Join(dir, e.ID+".json"), maxBookBytes)
		if err != nil {
			return summary, fmt.Errorf("course %s: %w", e.ID, err)
		}
		stats, err := validateBook(e.ID, e, body, sha256Hex(body))
		if err != nil {
			return summary, fmt.Errorf("course %s: %w", e.ID, err)
		}
		summary.Courses = append(summary.Courses, CourseSummary{
			ID: e.ID, Title: e.Title, Questions: stats.Questions, ByType: stats.ByType,
			SHA256: sha256Hex(body), Bytes: len(body),
		})
		summary.Total += stats.Questions
		summary.WithExplanation += stats.WithExplanation
		for typ, n := range stats.ByType {
			summary.ByType[typ] += n
		}
	}
	if summary.Total != sumTypeCounts(summary.ByType) {
		return summary, fmt.Errorf("packed questions = %d, typed counts = %d", summary.Total, sumTypeCounts(summary.ByType))
	}
	return summary, nil
}

// isReleaseDir reports whether dir exists as a directory.
func isReleaseDir(dir string) bool {
	info, err := os.Stat(dir)
	return err == nil && info.IsDir()
}

// ValidateDistributionMetadata rejects legacy manifests omitting the digest or
// byte count. Admin publication requires the Android HTTP client's complete
// version binding contract without breaking legacy read-only fixtures.
func ValidateDistributionMetadata(dir string) error {
	body, err := readLimited(filepath.Join(dir, manifestFileName), maxCatalogBytes)
	if err != nil {
		return err
	}
	m, err := parseManifest(body)
	if err != nil {
		return err
	}
	for _, c := range m.Courses {
		if c.File != c.ID+".json" || c.Bytes <= 0 || !isHexSHA256(c.SHA256) {
			return fmt.Errorf("course %s missing required distribution metadata", c.ID)
		}
	}
	return nil
}
