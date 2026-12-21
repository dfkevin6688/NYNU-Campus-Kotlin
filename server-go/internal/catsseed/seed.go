// Package catsseed imports the private 65-cat production seed into a fresh
// database. It is transactional and strictly idempotent: the one-row
// seed_state marker records the applied seed, and once present every later run
// is a no-op so administrator edits are never overwritten.
package catsseed

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"regexp"
	"strings"
	"unicode/utf8"

	"nynu-campus/server-go/internal/database"
)

const FormatV1 = "nynu-cats-seed-v1"

var (
	catIDRe       = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	validStatuses = map[string]bool{"campus": true, "adopted": true, "missing": true, "pending": true, "deceased": true}
)

// Cat is one seeded cat. No cover or photo fields exist on purpose: the
// production reset stores zero historical photos and no cover references.
type Cat struct {
	CatID           string `json:"cat_id"`
	Name            string `json:"name"`
	Status          string `json:"status"`
	Description     string `json:"description"`
	Aliases         string `json:"aliases"`
	GalleryRevision int64  `json:"gallery_revision"`
}

// Seed is the private seed document.
type Seed struct {
	Format              string         `json:"format"`
	SeedVersion         string         `json:"seed_version"`
	GeneratedAt         string         `json:"generated_at"`
	Source              string         `json:"source"`
	Count               int            `json:"count"`
	CatalogRevision     int64          `json:"catalog_revision"`
	StatusCounts        map[string]int `json:"status_counts,omitempty"`
	DescriptionNonEmpty int            `json:"description_non_empty"`
	AliasNonEmpty       int            `json:"alias_non_empty"`
	Cats                []Cat          `json:"cats"`
	ContentSHA256       string         `json:"content_sha256"`
}

// ParseFile reads and validates a seed file, including its content checksum.
func ParseFile(path string) (*Seed, string, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, "", err
	}
	sum := sha256.Sum256(raw)
	var s Seed
	dec := json.NewDecoder(strings.NewReader(string(raw)))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&s); err != nil {
		return nil, "", fmt.Errorf("seed JSON invalid: %w", err)
	}
	if err := s.Validate(); err != nil {
		return nil, "", err
	}
	return &s, hex.EncodeToString(sum[:]), nil
}

// ContentSHA256 returns the canonical checksum over the ordered cat list.
func (s *Seed) ComputeContentSHA256() (string, error) {
	raw, err := json.Marshal(s.Cats)
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(raw)
	return hex.EncodeToString(sum[:]), nil
}

// Validate checks every invariant of the seed file.
func (s *Seed) Validate() error {
	if s.Format != FormatV1 {
		return fmt.Errorf("unsupported seed format %q", s.Format)
	}
	if strings.TrimSpace(s.SeedVersion) == "" {
		return errors.New("seed_version is required")
	}
	if s.Count <= 0 || s.Count != len(s.Cats) {
		return fmt.Errorf("count %d does not match cats length %d", s.Count, len(s.Cats))
	}
	if s.CatalogRevision <= 0 {
		return errors.New("catalog_revision must be positive")
	}
	seen := map[string]bool{}
	revs := map[int64]bool{}
	statusCounts := map[string]int{}
	descNonEmpty, aliasNonEmpty := 0, 0
	for i, c := range s.Cats {
		if !catIDRe.MatchString(c.CatID) {
			return fmt.Errorf("cat[%d]: invalid cat_id %q", i, c.CatID)
		}
		if seen[c.CatID] {
			return fmt.Errorf("duplicate cat_id %q", c.CatID)
		}
		seen[c.CatID] = true
		name := strings.TrimSpace(c.Name)
		if name == "" || utf8.RuneCountInString(name) > 60 {
			return fmt.Errorf("%s: name must be 1..60 characters", c.CatID)
		}
		if name != c.Name {
			return fmt.Errorf("%s: name has leading/trailing whitespace", c.CatID)
		}
		if !validStatuses[c.Status] {
			return fmt.Errorf("%s: invalid status %q", c.CatID, c.Status)
		}
		if utf8.RuneCountInString(c.Description) > 1200 {
			return fmt.Errorf("%s: description exceeds 1200 characters", c.CatID)
		}
		if utf8.RuneCountInString(c.Aliases) > 200 {
			return fmt.Errorf("%s: aliases exceed 200 characters", c.CatID)
		}
		if hasControl(c.Name) || hasControl(c.Description) || hasControl(c.Aliases) {
			return fmt.Errorf("%s: control characters are not allowed", c.CatID)
		}
		if c.GalleryRevision < 1 {
			return fmt.Errorf("%s: gallery_revision must be >= 1", c.CatID)
		}
		if revs[c.GalleryRevision] {
			return fmt.Errorf("%s: duplicate gallery_revision %d", c.CatID, c.GalleryRevision)
		}
		revs[c.GalleryRevision] = true
		statusCounts[c.Status]++
		if strings.TrimSpace(c.Description) != "" {
			descNonEmpty++
		}
		if strings.TrimSpace(c.Aliases) != "" {
			aliasNonEmpty++
		}
	}
	if s.DescriptionNonEmpty != descNonEmpty {
		return fmt.Errorf("description_non_empty %d != actual %d", s.DescriptionNonEmpty, descNonEmpty)
	}
	if s.AliasNonEmpty != aliasNonEmpty {
		return fmt.Errorf("alias_non_empty %d != actual %d", s.AliasNonEmpty, aliasNonEmpty)
	}
	if s.StatusCounts != nil {
		for k, v := range s.StatusCounts {
			if !validStatuses[k] {
				return fmt.Errorf("status_counts has invalid status %q", k)
			}
			if statusCounts[k] != v {
				return fmt.Errorf("status_counts[%s]=%d != actual %d", k, v, statusCounts[k])
			}
		}
		for k, v := range statusCounts {
			if _, ok := s.StatusCounts[k]; !ok && v > 0 {
				return fmt.Errorf("status_counts missing %s=%d", k, v)
			}
		}
	}
	want, err := s.ComputeContentSHA256()
	if err != nil {
		return err
	}
	if !strings.EqualFold(s.ContentSHA256, want) {
		return errors.New("content_sha256 does not match the cat data")
	}
	return nil
}

func hasControl(s string) bool {
	for _, r := range s {
		if (r < 0x20 && r != '\n' && r != '\r' && r != '\t') || r == 0x7f {
			return true
		}
	}
	return false
}

// ImportOptions controls Import.
type ImportOptions struct {
	ExpectedCount int    // when >0, seed.Count must equal it (production: 65)
	Now           string // ISO timestamp; defaults to current time formatting
}

// Report is both the import result and the status output.
type Report struct {
	OK              bool           `json:"ok"`
	AlreadyApplied  bool           `json:"already_applied"`
	SeedVersion     string         `json:"seed_version,omitempty"`
	SeedSHA256      string         `json:"seed_sha256,omitempty"`
	FileSHA256      string         `json:"file_sha256,omitempty"`
	AppliedAt       string         `json:"applied_at,omitempty"`
	Cats            int            `json:"cats"`
	Photos          int            `json:"photos"`
	Devices         int            `json:"devices"`
	StatusCounts    map[string]int `json:"status_counts"`
	Descriptions    int            `json:"descriptions_non_empty"`
	Aliases         int            `json:"aliases_non_empty"`
	Covers          int            `json:"cover_references"`
	CatalogRevision int64          `json:"catalog_revision"`
	GalleryRevMin   int64          `json:"gallery_revision_min"`
	GalleryRevMax   int64          `json:"gallery_revision_max"`
}

// Import applies the seed inside one IMMEDIATE transaction. If seed_state
// already exists it returns a no-op report without touching any row.
func Import(ctx context.Context, db *database.DB, seed *Seed, fileSHA string, opts ImportOptions) (*Report, error) {
	if err := seed.Validate(); err != nil {
		return nil, err
	}
	if opts.ExpectedCount > 0 && seed.Count != opts.ExpectedCount {
		return nil, fmt.Errorf("seed contains %d cats, expected %d", seed.Count, opts.ExpectedCount)
	}
	now := opts.Now
	if now == "" {
		now = "2026-12-22T00:00:00+08:00"
	}
	rep := &Report{OK: false, SeedVersion: seed.SeedVersion, FileSHA256: fileSHA, StatusCounts: map[string]int{}}
	var already bool
	err := db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		// Schema guard: seed_state exists only after migration 0002.
		var tableCount int
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='seed_state'").Scan(&tableCount); err != nil {
			return err
		}
		if tableCount != 1 {
			return errors.New("database schema is not migrated (seed_state missing); run nynu-campus-migrate first")
		}
		var sv, sha, appliedAt string
		var prevCount int
		var prevRev int64
		err := tx.QueryRowContext(ctx, "SELECT seed_version,seed_sha256,applied_at,cat_count,catalog_revision FROM seed_state WHERE id=1").
			Scan(&sv, &sha, &appliedAt, &prevCount, &prevRev)
		if err == nil {
			already = true
			rep.AlreadyApplied = true
			rep.SeedVersion = sv
			rep.SeedSHA256 = sha
			rep.AppliedAt = appliedAt
			rep.CatalogRevision = prevRev
			return fillCounts(ctx, tx, rep)
		}
		if !errors.Is(err, sql.ErrNoRows) {
			return err
		}

		// Refuse on any pre-existing business data: this importer is for a
		// freshly migrated database only and never overwrites existing rows.
		for _, table := range []string{"cats", "cat_notes", "cat_photos", "cat_photo_tags", "devices"} {
			var n int
			if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM "+table).Scan(&n); err != nil {
				return err
			}
			if n != 0 {
				return fmt.Errorf("refusing to seed non-empty database: table %s has %d rows", table, n)
			}
		}

		for i, c := range seed.Cats {
			rev := c.GalleryRevision
			if rev == 0 {
				rev = int64(1000000 + i + 1)
			}
			if _, err := tx.ExecContext(ctx,
				"INSERT INTO cats(cat_id,name,status,created_at,cover_path,cover_revision,gallery_revision,aliases) VALUES (?,?,?,?,NULL,'',?,?)",
				c.CatID, c.Name, c.Status, now, rev, c.Aliases); err != nil {
				return fmt.Errorf("insert cat %s: %w", c.CatID, err)
			}
			if strings.TrimSpace(c.Description) != "" {
				if _, err := tx.ExecContext(ctx,
					"INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES (?,?,?,?)",
					c.CatID, c.Description, now, "seed-import"); err != nil {
					return fmt.Errorf("insert note %s: %w", c.CatID, err)
				}
			}
		}
		// Force a fresh, deterministic catalog revision well above the old
		// production counter (observed at 2028) so every old client performs a
		// full catalog refresh instead of trusting cached photo counts/covers.
		if _, err := tx.ExecContext(ctx, "UPDATE catalog_state SET revision=? WHERE id=1", seed.CatalogRevision); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx,
			"INSERT INTO seed_state(id,seed_version,seed_sha256,applied_at,cat_count,catalog_revision) VALUES (1,?,?,?,?,?)",
			seed.SeedVersion, seed.ContentSHA256, now, seed.Count, seed.CatalogRevision); err != nil {
			return err
		}
		// Validate inside the same transaction; any mismatch rolls everything back.
		if err := fillCounts(ctx, tx, rep); err != nil {
			return err
		}
		if rep.Cats != seed.Count {
			return fmt.Errorf("post-insert cat count %d != seed count %d", rep.Cats, seed.Count)
		}
		if rep.Photos != 0 || rep.Devices != 0 || rep.Covers != 0 {
			return fmt.Errorf("post-insert reset invariant violated: photos=%d devices=%d covers=%d", rep.Photos, rep.Devices, rep.Covers)
		}
		for st, want := range seed.StatusCounts {
			if rep.StatusCounts[st] != want {
				return fmt.Errorf("post-insert status %s=%d != expected %d", st, rep.StatusCounts[st], want)
			}
		}
		if rep.Descriptions != seed.DescriptionNonEmpty {
			return fmt.Errorf("post-insert descriptions %d != expected %d", rep.Descriptions, seed.DescriptionNonEmpty)
		}
		if rep.Aliases != seed.AliasNonEmpty {
			return fmt.Errorf("post-insert aliases %d != expected %d", rep.Aliases, seed.AliasNonEmpty)
		}
		if rep.CatalogRevision != seed.CatalogRevision {
			return fmt.Errorf("post-insert catalog revision %d != expected %d", rep.CatalogRevision, seed.CatalogRevision)
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	rep.OK = true
	if already {
		rep.SeedSHA256 = seed.ContentSHA256
	}
	return rep, nil
}

func fillCounts(ctx context.Context, tx *sql.Tx, rep *Report) error {
	rep.StatusCounts = map[string]int{}
	one := func(q string, dst any) error { return tx.QueryRowContext(ctx, q).Scan(dst) }
	if err := one("SELECT COUNT(*) FROM cats", &rep.Cats); err != nil {
		return err
	}
	if err := one("SELECT COUNT(*) FROM cat_photos", &rep.Photos); err != nil {
		return err
	}
	if err := one("SELECT COUNT(*) FROM devices", &rep.Devices); err != nil {
		return err
	}
	if err := one("SELECT COUNT(*) FROM cat_notes WHERE TRIM(text) <> ''", &rep.Descriptions); err != nil {
		return err
	}
	if err := one("SELECT COUNT(*) FROM cats WHERE TRIM(aliases) <> ''", &rep.Aliases); err != nil {
		return err
	}
	if err := one("SELECT COUNT(*) FROM cats WHERE cover_path IS NOT NULL OR cover_revision <> ''", &rep.Covers); err != nil {
		return err
	}
	if err := one("SELECT revision FROM catalog_state WHERE id=1", &rep.CatalogRevision); err != nil {
		return err
	}
	if err := one("SELECT COALESCE(MIN(gallery_revision),0) FROM cats", &rep.GalleryRevMin); err != nil {
		return err
	}
	if err := one("SELECT COALESCE(MAX(gallery_revision),0) FROM cats", &rep.GalleryRevMax); err != nil {
		return err
	}
	rows, err := tx.QueryContext(ctx, "SELECT status,COUNT(*) FROM cats GROUP BY status")
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var st string
		var n int
		if err := rows.Scan(&st, &n); err != nil {
			return err
		}
		rep.StatusCounts[st] = n
	}
	return rows.Err()
}

// Status reads the current DB state for doctor/status commands.
func Status(ctx context.Context, db *database.DB) (*Report, error) {
	rep := &Report{OK: true}
	err := db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var tableCount int
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='seed_state'").Scan(&tableCount); err != nil {
			return err
		}
		if tableCount == 1 {
			var sv, sha, appliedAt string
			var cnt int
			var rev int64
			err := tx.QueryRowContext(ctx, "SELECT seed_version,seed_sha256,applied_at,cat_count,catalog_revision FROM seed_state WHERE id=1").
				Scan(&sv, &sha, &appliedAt, &cnt, &rev)
			if err == nil {
				rep.AlreadyApplied = true
				rep.SeedVersion = sv
				rep.SeedSHA256 = sha
				rep.AppliedAt = appliedAt
			} else if !errors.Is(err, sql.ErrNoRows) {
				return err
			}
		}
		return fillCounts(ctx, tx, rep)
	})
	if err != nil {
		return nil, err
	}
	return rep, nil
}
