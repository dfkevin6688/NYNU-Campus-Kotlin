package quiz

import (
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"strings"
)

// Pack file format (schemaVersion 1) produced by scripts/quiz/import_quiz_bank.py:
//
//	manifest.json    catalog: schemaVersion, version, courses[] with per-book sha256
//	<courseId>.json  one course: schemaVersion, courseId, questions[]
//
// Only fields the distributor must validate are modelled; unknown fields are
// preserved in the served bytes and ignored here.
const (
	manifestFileName = "manifest.json"
	schemaV1         = 1

	// Packs are small (catalog a few KB, largest course pack < 1 MB).
	// Bounds keep a misconfigured directory from exhausting server memory.
	maxCatalogBytes = 1 << 20
	maxBookBytes    = 16 << 20
)

var (
	courseIDPattern = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	versionPattern  = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$`)
	questionTypes   = []string{"single", "multiple", "judgment", "fill"}
)

type manifest struct {
	SchemaVersion int     `json:"schemaVersion"`
	Version       string  `json:"version"`
	Courses       []entry `json:"courses"`
	Totals        *totals `json:"totals,omitempty"`
}

type totals struct {
	Total    int `json:"total"`
	Single   int `json:"single"`
	Multiple int `json:"multiple"`
	Judgment int `json:"judgment"`
	Fill     int `json:"fill"`
}

type entry struct {
	ID        string         `json:"id"`
	Title     string         `json:"title"`
	ShortName string         `json:"shortName"`
	Order     int            `json:"order"`
	Counts    map[string]int `json:"counts"`
	Questions int            `json:"questions"`
	File      string         `json:"file"`
	SHA256    string         `json:"sha256"`
	Bytes     int            `json:"bytes"`
}

type book struct {
	SchemaVersion int        `json:"schemaVersion"`
	CourseID      string     `json:"courseId"`
	Questions     []question `json:"questions"`
}

type question struct {
	ID          string     `json:"id"`
	Type        string     `json:"type"`
	Chapter     string     `json:"chapter"`
	No          int        `json:"no"`
	Stem        string     `json:"stem"`
	Explanation string     `json:"explanation"`
	Note        string     `json:"note"`
	Options     [][]string `json:"options"`
	Answer      string     `json:"answer"`
	Blanks      [][]string `json:"blanks"`
}

// parseManifest validates catalog structure, course identity rules and the
// optional totals block. It does not read course packs.
func parseManifest(body []byte) (*manifest, error) {
	var m manifest
	if err := json.Unmarshal(body, &m); err != nil {
		return nil, fmt.Errorf("manifest is not valid JSON: %w", err)
	}
	if m.SchemaVersion != schemaV1 {
		return nil, fmt.Errorf("unsupported manifest schemaVersion %d", m.SchemaVersion)
	}
	if !versionPattern.MatchString(m.Version) {
		return nil, fmt.Errorf("manifest version %q is not a valid release name", m.Version)
	}
	if len(m.Courses) == 0 {
		return nil, errors.New("manifest has no courses")
	}
	seen := make(map[string]bool, len(m.Courses))
	counts := map[string]int{}
	total := 0
	for i, e := range m.Courses {
		if !courseIDPattern.MatchString(e.ID) {
			return nil, fmt.Errorf("course #%d: invalid id %q", i+1, e.ID)
		}
		if seen[e.ID] {
			return nil, fmt.Errorf("duplicate course id %q", e.ID)
		}
		seen[e.ID] = true
		if strings.TrimSpace(e.Title) == "" {
			return nil, fmt.Errorf("course %s: title is empty", e.ID)
		}
		if e.File != "" && e.File != e.ID+".json" {
			return nil, fmt.Errorf("course %s: file must be %s.json", e.ID, e.ID)
		}
		if e.SHA256 != "" && !isHexSHA256(e.SHA256) {
			return nil, fmt.Errorf("course %s: sha256 is malformed", e.ID)
		}
		if e.Questions <= 0 {
			return nil, fmt.Errorf("course %s: questions must be positive", e.ID)
		}
		if e.Bytes < 0 {
			return nil, fmt.Errorf("course %s: bytes must not be negative", e.ID)
		}
		for typ, n := range e.Counts {
			if !isQuestionType(typ) {
				return nil, fmt.Errorf("course %s: unknown count type %q", e.ID, typ)
			}
			if n < 0 {
				return nil, fmt.Errorf("course %s: negative count for %s", e.ID, typ)
			}
			counts[typ] += n
		}
		if sum := sumTypeCounts(e.Counts); sum != e.Questions {
			return nil, fmt.Errorf("course %s: counts sum to %d, questions is %d", e.ID, sum, e.Questions)
		}
		total += e.Questions
	}
	if m.Totals != nil {
		want := map[string]int{
			"total": total, "single": counts["single"], "multiple": counts["multiple"],
			"judgment": counts["judgment"], "fill": counts["fill"],
		}
		got := map[string]int{
			"total": m.Totals.Total, "single": m.Totals.Single, "multiple": m.Totals.Multiple,
			"judgment": m.Totals.Judgment, "fill": m.Totals.Fill,
		}
		for _, key := range []string{"total", "single", "multiple", "judgment", "fill"} {
			if got[key] != want[key] {
				return nil, fmt.Errorf("manifest totals.%s = %d, courses declare %d", key, got[key], want[key])
			}
		}
	}
	return &m, nil
}

// bookStats summarizes a validated course pack.
type bookStats struct {
	Questions       int
	ByType          map[string]int
	WithExplanation int
}

// validateBook checks one course pack against its catalog entry: size, digest,
// schema, course identity, per-type counts and every question's answer shape.
func validateBook(courseID string, e entry, body []byte, sumHex string) (bookStats, error) {
	stats := bookStats{ByType: map[string]int{}}
	if e.SHA256 != "" && !strings.EqualFold(sumHex, e.SHA256) {
		return stats, errors.New("content does not match catalog sha256")
	}
	if e.Bytes > 0 && len(body) != e.Bytes {
		return stats, fmt.Errorf("content is %d bytes, catalog declares %d", len(body), e.Bytes)
	}
	var b book
	if err := json.Unmarshal(body, &b); err != nil {
		return stats, fmt.Errorf("book is not valid JSON: %w", err)
	}
	if b.SchemaVersion != schemaV1 {
		return stats, fmt.Errorf("unsupported book schemaVersion %d", b.SchemaVersion)
	}
	if b.CourseID != courseID {
		return stats, fmt.Errorf("book courseId %q does not match course %s", b.CourseID, courseID)
	}
	if len(b.Questions) == 0 {
		return stats, errors.New("book has no questions")
	}
	if len(b.Questions) != e.Questions {
		return stats, fmt.Errorf("book has %d questions, catalog declares %d", len(b.Questions), e.Questions)
	}
	seen := make(map[string]bool, len(b.Questions))
	for i, q := range b.Questions {
		if err := validateQuestion(q, seen); err != nil {
			return stats, fmt.Errorf("question #%d (%s): %w", i+1, q.ID, err)
		}
		stats.ByType[q.Type]++
		if strings.TrimSpace(q.Explanation) != "" {
			stats.WithExplanation++
		}
	}
	for typ, n := range stats.ByType {
		if e.Counts[typ] != n {
			return stats, fmt.Errorf("book has %d %s questions, catalog declares %d", n, typ, e.Counts[typ])
		}
	}
	for _, typ := range questionTypes {
		if n := stats.ByType[typ]; n != e.Counts[typ] {
			return stats, fmt.Errorf("book has %d %s questions, catalog declares %d", n, typ, e.Counts[typ])
		}
	}
	stats.Questions = len(b.Questions)
	return stats, nil
}

func validateQuestion(q question, seen map[string]bool) error {
	if strings.TrimSpace(q.ID) == "" {
		return errors.New("id is empty")
	}
	if seen[q.ID] {
		return errors.New("duplicate question id")
	}
	seen[q.ID] = true
	if strings.TrimSpace(q.Stem) == "" {
		return errors.New("stem is empty")
	}
	if strings.TrimSpace(q.Chapter) == "" {
		return errors.New("chapter is empty")
	}
	if q.No <= 0 {
		return errors.New("numberInType must be positive")
	}
	switch q.Type {
	case "single", "multiple":
		keys, err := validateOptions(q.Options, 2)
		if err != nil {
			return err
		}
		return validateChoiceAnswer(q.Type, q.Answer, keys)
	case "judgment":
		if _, err := validateOptions(q.Options, 2); err != nil {
			return err
		}
		if q.Answer != "对" && q.Answer != "错" {
			return fmt.Errorf("judgment answer %q must be 对 or 错", q.Answer)
		}
		return nil
	case "fill":
		if len(q.Options) != 0 {
			return errors.New("fill question must not have options")
		}
		if strings.TrimSpace(q.Answer) == "" {
			return errors.New("fill answer is empty")
		}
		if len(q.Blanks) == 0 {
			return errors.New("fill question has no blanks")
		}
		for i, gap := range q.Blanks {
			if len(gap) == 0 {
				return fmt.Errorf("blank %d has no accepted answers", i+1)
			}
			for _, accepted := range gap {
				if strings.TrimSpace(accepted) == "" {
					return fmt.Errorf("blank %d has an empty accepted answer", i+1)
				}
			}
		}
		return nil
	default:
		return fmt.Errorf("unknown type %q", q.Type)
	}
}

// validateOptions requires at least minCount [key, text] pairs with unique
// non-empty keys and non-empty text.
func validateOptions(options [][]string, minCount int) (map[string]bool, error) {
	if len(options) < minCount {
		return nil, fmt.Errorf("needs at least %d options, got %d", minCount, len(options))
	}
	keys := make(map[string]bool, len(options))
	for _, opt := range options {
		if len(opt) != 2 || strings.TrimSpace(opt[0]) == "" || strings.TrimSpace(opt[1]) == "" {
			return nil, errors.New("option must be a [key, text] pair with non-empty values")
		}
		if keys[opt[0]] {
			return nil, fmt.Errorf("duplicate option key %q", opt[0])
		}
		keys[opt[0]] = true
	}
	return keys, nil
}

func validateChoiceAnswer(typ, answer string, keys map[string]bool) error {
	if answer == "" {
		return errors.New("answer is empty")
	}
	seen := map[rune]bool{}
	for _, r := range answer {
		if !keys[string(r)] {
			return fmt.Errorf("answer %q references unknown option %q", answer, string(r))
		}
		if seen[r] {
			return fmt.Errorf("answer %q repeats option %q", answer, string(r))
		}
		seen[r] = true
	}
	if typ == "single" && len([]rune(answer)) != 1 {
		return fmt.Errorf("single choice answer %q must be one option", answer)
	}
	return nil
}

func isQuestionType(typ string) bool {
	for _, known := range questionTypes {
		if known == typ {
			return true
		}
	}
	return false
}

func sumTypeCounts(counts map[string]int) int {
	total := 0
	for _, n := range counts {
		total += n
	}
	return total
}
