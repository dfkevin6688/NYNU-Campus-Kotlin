// Package backup implements consistent, verified backups of the Go service
// database + media directory, standalone backup verification, and restore.
//
// Consistency model: media files are copied first, then the SQLite snapshot is
// taken with VACUUM INTO. Media files are immutable (originals are never
// overwritten, derived assets are content-addressed, deletions go through a
// deferred cleanup queue), so any file referenced by the later database
// snapshot was already present when the media copy ran. The backup is a
// superset at worst (extra unreferenced files), and every referenced file is
// verified after the snapshot; a missing/changed file fails the backup.
package backup

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

// Options configures a backup run. FailAfterFiles and QuotaBytes are test
// hooks used to simulate interrupted runs and exhausted disk space.
type Options struct {
	DBPath string
	CatDir string
	OutDir string

	FailAfterFiles int
	QuotaBytes     int64
}

// FileEntry describes one media file stored in a backup.
type FileEntry struct {
	Path   string `json:"path"`
	Size   int64  `json:"size"`
	SHA256 string `json:"sha256"`
}

// Manifest is written into every completed backup directory.
type Manifest struct {
	FormatVersion  int         `json:"format_version"`
	CreatedAt      string      `json:"created_at"`
	SourceDB       string      `json:"source_db"`
	SourceCatDir   string      `json:"source_cat_dir"`
	DBSHA256       string      `json:"db_sha256"`
	DBBytes        int64       `json:"db_bytes"`
	Files          []FileEntry `json:"files"`
	FileCount      int         `json:"file_count"`
	TotalBytes     int64       `json:"total_bytes"`
	PhotoCount     int         `json:"photo_count"`
	OriginalCount  int         `json:"original_count"`
	OriginalBytes  int64       `json:"original_bytes"`
	CatCount       int         `json:"cat_count"`
	DeviceCount    int         `json:"device_count"`
	Warnings       []string    `json:"warnings"`
	OriginalsFile  string      `json:"originals_manifest"`
	SchemaVersion  int         `json:"schema_version"`
	MigrationState string      `json:"migration_state,omitempty"`
}

// Report is the result of a backup run.
type Report struct {
	OK          bool     `json:"ok"`
	BackupDir   string   `json:"backup_dir"`
	DBFile      string   `json:"db_file"`
	CatDir      string   `json:"cat_dir"`
	DurationMS  int64    `json:"duration_ms"`
	Manifest    Manifest `json:"manifest"`
	OriginalsOK int      `json:"originals_verified"`
}

// VerifyReport is the result of verifying a backup or restored pair.
type VerifyReport struct {
	OK            bool     `json:"ok"`
	Dir           string   `json:"dir,omitempty"`
	DBFile        string   `json:"db_file"`
	CatDir        string   `json:"cat_dir"`
	Integrity     string   `json:"integrity_check"`
	SchemaVersion int      `json:"schema_version"`
	PhotoCount    int      `json:"photo_count"`
	OriginalCount int      `json:"originals_verified"`
	OriginalBytes int64    `json:"original_bytes"`
	Referenced    int      `json:"referenced_files"`
	FileCount     int      `json:"files_in_backup"`
	Warnings      []string `json:"warnings"`
	Issues        []string `json:"issues"`
	DurationMS    int64    `json:"duration_ms"`
}

const manifestName = "backup-manifest.json"
const originalsName = "originals.sha256"

// requiredTables are the tables that must exist in a valid backup database.
var requiredTables = []string{
	"schema_migrations", "devices", "cats", "cat_notes", "cat_photos", "cat_photo_tags",
	"cat_photo_likes", "cat_votes", "review_tasks", "review_votes", "appeals", "suggestions",
	"feedback", "rules", "error_reports", "catalog_state",
}

func dsnRO(path string) string {
	p := filepath.ToSlash(path)
	r := strings.NewReplacer("%", "%25", " ", "%20", "?", "%3F", "#", "%23", "'", "%27")
	return "file:" + r.Replace(p) + "?mode=ro&_pragma=busy_timeout(5000)"
}

func sqlQuote(s string) string { return "'" + strings.ReplaceAll(s, "'", "''") + "'" }

func sha256File(path string) (string, int64, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", 0, err
	}
	defer f.Close()
	h := sha256.New()
	n, err := io.Copy(h, f)
	if err != nil {
		return "", 0, err
	}
	return hex.EncodeToString(h.Sum(nil)), n, nil
}

func copyFileSync(src, dst string) (string, int64, error) {
	in, err := os.Open(src)
	if err != nil {
		return "", 0, err
	}
	defer in.Close()
	if err := os.MkdirAll(filepath.Dir(dst), 0o750); err != nil {
		return "", 0, err
	}
	// Never overwrite an existing path: every destination is a fresh staging
	// file. O_EXCL also closes the race between checking and creating it.
	out, err := os.OpenFile(dst, os.O_CREATE|os.O_WRONLY|os.O_EXCL, 0o640)
	if err != nil {
		return "", 0, err
	}
	h := sha256.New()
	n, err := io.Copy(io.MultiWriter(out, h), in)
	if err == nil {
		err = out.Sync()
	}
	if cerr := out.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		_ = os.Remove(dst)
		return "", 0, err
	}
	return hex.EncodeToString(h.Sum(nil)), n, nil
}

// removeOwnedStage removes only a uniquely named staging directory created by
// this package via os.MkdirTemp. It refuses roots, symlinks, ordinary paths,
// and directories outside the expected parent, so cleanup can never turn into
// an arbitrary recursive delete.
func removeOwnedStage(dir, parent, prefix string) {
	if dir == "" || parent == "" || len(prefix) < 8 {
		return
	}
	cleanDir := filepath.Clean(dir)
	cleanParent := filepath.Clean(parent)
	base := filepath.Base(cleanDir)
	if filepath.Dir(cleanDir) != cleanParent || !validStageName(base, prefix) {
		return
	}
	info, err := os.Lstat(cleanDir)
	if err != nil || !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
		return
	}
	for i := 0; i < 6; i++ {
		if err := os.RemoveAll(cleanDir); err == nil {
			if _, statErr := os.Lstat(cleanDir); os.IsNotExist(statErr) {
				return
			}
		}
		time.Sleep(time.Duration(30*(i+1)) * time.Millisecond)
	}
}

// validStageName accepts only the names emitted by os.MkdirTemp for this
// package's staging patterns: prefix + decimal random component, optionally
// followed by the backup partial suffix.
func validStageName(base, prefix string) bool {
	if !strings.HasPrefix(base, prefix) {
		return false
	}
	tail := strings.TrimPrefix(base, prefix)
	if strings.HasSuffix(tail, ".partial-") {
		tail = strings.TrimSuffix(tail, ".partial-")
	}
	if tail == "" {
		return false
	}
	for _, r := range tail {
		if r < '0' || r > '9' {
			return false
		}
	}
	return true
}

// Backup creates a verified backup under OutDir/backup-<timestamp>.
func Backup(ctx context.Context, opts Options) (*Report, error) {
	started := time.Now()
	if opts.DBPath == "" || opts.CatDir == "" || opts.OutDir == "" {
		return nil, errors.New("db, cat-dir and out are required")
	}
	dbInfo, err := os.Stat(opts.DBPath)
	if err != nil || !dbInfo.Mode().IsRegular() {
		return nil, fmt.Errorf("source database not readable: %s", opts.DBPath)
	}
	catInfo, err := os.Stat(opts.CatDir)
	if err != nil || !catInfo.IsDir() {
		return nil, fmt.Errorf("source cat dir not readable: %s", opts.CatDir)
	}
	if err := os.MkdirAll(opts.OutDir, 0o750); err != nil {
		return nil, err
	}
	stamp := time.Now().Format("20060102-150405")
	finalDir := filepath.Join(opts.OutDir, "backup-"+stamp)
	for i := 1; ; i++ {
		if _, err := os.Lstat(finalDir); os.IsNotExist(err) {
			break
		}
		finalDir = filepath.Join(opts.OutDir, fmt.Sprintf("backup-%s-%d", stamp, i))
	}
	const backupStagePrefix = ".nynu-backup-"
	partial, err := os.MkdirTemp(opts.OutDir, backupStagePrefix+"*.partial-")
	if err != nil {
		return nil, fmt.Errorf("create backup staging directory: %w", err)
	}
	if err := os.Chmod(partial, 0o750); err != nil {
		removeOwnedStage(partial, opts.OutDir, backupStagePrefix)
		return nil, fmt.Errorf("secure backup staging directory: %w", err)
	}
	success := false
	defer func() {
		if !success {
			removeOwnedStage(partial, opts.OutDir, backupStagePrefix)
		}
	}()

	// Phase 1: copy media files (immutable, so files-first + DB snapshot later
	// yields a consistent superset).
	backupCats := filepath.Join(partial, "cats")
	if err := os.MkdirAll(backupCats, 0o750); err != nil {
		return nil, err
	}
	var files []FileEntry
	var totalBytes int64
	copied := 0
	walkErr := filepath.WalkDir(opts.CatDir, func(path string, d os.DirEntry, werr error) error {
		if werr != nil {
			return werr
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		rel, err := filepath.Rel(opts.CatDir, path)
		if err != nil {
			return err
		}
		if rel == "." {
			return nil
		}
		relSlash := filepath.ToSlash(rel)
		if d.Type()&os.ModeSymlink != 0 {
			return fmt.Errorf("refusing symlink in media directory: %s", relSlash)
		}
		if d.IsDir() {
			return os.MkdirAll(filepath.Join(backupCats, filepath.FromSlash(relSlash)), 0o750)
		}
		// Atomic writes use short-lived .tmp-* files in the media directory.
		// They are not published assets and may disappear mid-copy, so skip them.
		if strings.HasPrefix(d.Name(), ".tmp-") {
			return nil
		}
		if !d.Type().IsRegular() {
			return fmt.Errorf("unexpected non-regular file in media directory: %s", relSlash)
		}
		if opts.FailAfterFiles > 0 && copied >= opts.FailAfterFiles {
			return fmt.Errorf("simulated interruption after %d files", copied)
		}
		info, err := d.Info()
		if err != nil {
			return err
		}
		if opts.QuotaBytes > 0 && totalBytes+info.Size() > opts.QuotaBytes {
			return fmt.Errorf("insufficient space: backup needs more than quota of %d bytes", opts.QuotaBytes)
		}
		sum, n, err := copyFileSync(path, filepath.Join(backupCats, filepath.FromSlash(relSlash)))
		if err != nil {
			return fmt.Errorf("copy %s: %w", relSlash, err)
		}
		files = append(files, FileEntry{Path: relSlash, Size: n, SHA256: sum})
		totalBytes += n
		copied++
		return nil
	})
	if walkErr != nil {
		return nil, walkErr
	}
	sort.Slice(files, func(i, j int) bool { return files[i].Path < files[j].Path })

	// Phase 2: consistent SQLite snapshot via VACUUM INTO (reads WAL safely).
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	backupDB := filepath.Join(partial, "service.sqlite3")
	if err := vacuumInto(ctx, opts.DBPath, backupDB); err != nil {
		return nil, fmt.Errorf("database snapshot: %w", err)
	}
	dbSum, dbBytes, err := sha256File(backupDB)
	if err != nil {
		return nil, err
	}

	// Phase 3: verify snapshot against copied media before publishing.
	vr, err := verifyPair(ctx, backupDB, backupCats)
	if err != nil {
		return nil, err
	}
	if !vr.OK {
		return nil, fmt.Errorf("backup verification failed: %s", strings.Join(vr.Issues, "; "))
	}

	// Phase 4: originals manifest (must succeed; no silent ignore).
	originals := make([]FileEntry, 0, vr.OriginalCount)
	for _, f := range files {
		if strings.HasPrefix(f.Path, "original/") {
			originals = append(originals, f)
		}
	}
	var om strings.Builder
	for _, f := range originals {
		fmt.Fprintf(&om, "%s  %s\n", f.SHA256, strings.TrimPrefix(f.Path, "original/"))
	}
	if err := os.WriteFile(filepath.Join(partial, originalsName), []byte(om.String()), 0o640); err != nil {
		return nil, fmt.Errorf("write originals manifest: %w", err)
	}

	man := Manifest{
		FormatVersion: 1, CreatedAt: time.Now().Format(time.RFC3339), SourceDB: opts.DBPath,
		SourceCatDir: opts.CatDir, DBSHA256: dbSum, DBBytes: dbBytes, Files: files, FileCount: len(files),
		TotalBytes: totalBytes + dbBytes, PhotoCount: vr.PhotoCount, OriginalCount: vr.OriginalCount,
		OriginalBytes: vr.OriginalBytes, CatCount: countRows(ctx, backupDB, "cats"),
		DeviceCount: countRows(ctx, backupDB, "devices"), Warnings: vr.Warnings, OriginalsFile: originalsName,
		SchemaVersion: vr.SchemaVersion,
	}
	man.MigrationState = migrationState(ctx, backupDB)
	raw, _ := json.MarshalIndent(man, "", " ")
	if err := os.WriteFile(filepath.Join(partial, manifestName), raw, 0o640); err != nil {
		return nil, fmt.Errorf("write manifest: %w", err)
	}

	// Phase 5: publish atomically (partial -> final).
	if err := os.Rename(partial, finalDir); err != nil {
		return nil, fmt.Errorf("publish backup: %w", err)
	}
	success = true
	return &Report{OK: true, BackupDir: finalDir, DBFile: filepath.Join(finalDir, "service.sqlite3"),
		CatDir: filepath.Join(finalDir, "cats"), DurationMS: time.Since(started).Milliseconds(),
		Manifest: man, OriginalsOK: vr.OriginalCount}, nil
}

func vacuumInto(ctx context.Context, srcDB, dstDB string) error {
	db, err := sql.Open("sqlite", dsnRO(srcDB))
	if err != nil {
		return err
	}
	defer db.Close()
	if err := db.PingContext(ctx); err != nil {
		return err
	}
	if _, err := db.ExecContext(ctx, "VACUUM INTO "+sqlQuote(dstDB)); err != nil {
		return err
	}
	// Fsync the snapshot file.
	f, err := os.OpenFile(dstDB, os.O_RDWR, 0)
	if err != nil {
		return err
	}
	defer f.Close()
	return f.Sync()
}

func countRows(ctx context.Context, dbPath, table string) int {
	db, err := sql.Open("sqlite", dsnRO(dbPath))
	if err != nil {
		return 0
	}
	defer db.Close()
	var n int
	if err := db.QueryRowContext(ctx, "SELECT COUNT(*) FROM "+table).Scan(&n); err != nil {
		return 0
	}
	return n
}

func migrationState(ctx context.Context, dbPath string) string {
	db, err := sql.Open("sqlite", dsnRO(dbPath))
	if err != nil {
		return ""
	}
	defer db.Close()
	var state string
	err = db.QueryRowContext(ctx,
		"SELECT COALESCE((SELECT state FROM migration_meta WHERE id=1),'')").Scan(&state)
	if err != nil {
		return ""
	}
	return state
}

// Verify validates a completed backup directory (manifest + DB + media).
func Verify(ctx context.Context, dir string) (*VerifyReport, error) {
	started := time.Now()
	dbPath := filepath.Join(dir, "service.sqlite3")
	catDir := filepath.Join(dir, "cats")
	raw, err := os.ReadFile(filepath.Join(dir, manifestName))
	if err != nil {
		return nil, fmt.Errorf("backup manifest missing or unreadable: %w", err)
	}
	var man Manifest
	if err := json.Unmarshal(raw, &man); err != nil {
		return nil, fmt.Errorf("backup manifest invalid: %w", err)
	}
	rep, err := verifyPair(ctx, dbPath, catDir)
	if err != nil {
		return nil, err
	}
	rep.Dir = dir
	rep.DurationMS = time.Since(started).Milliseconds()
	// Manifest cross-checks.
	dbSum, dbBytes, serr := sha256File(dbPath)
	if serr != nil {
		rep.Issues = append(rep.Issues, "database file unreadable: "+serr.Error())
	} else {
		if man.DBSHA256 != "" && man.DBSHA256 != dbSum {
			rep.Issues = append(rep.Issues, "database sha256 differs from manifest")
		}
		if man.DBBytes != 0 && man.DBBytes != dbBytes {
			rep.Issues = append(rep.Issues, fmt.Sprintf("database size %d differs from manifest %d", dbBytes, man.DBBytes))
		}
	}
	if man.FileCount != rep.FileCount {
		rep.Issues = append(rep.Issues, fmt.Sprintf("media file count %d differs from manifest %d", rep.FileCount, man.FileCount))
	}
	if man.PhotoCount != rep.PhotoCount {
		rep.Issues = append(rep.Issues, fmt.Sprintf("photo count %d differs from manifest %d", rep.PhotoCount, man.PhotoCount))
	}
	if man.OriginalCount != rep.OriginalCount {
		rep.Issues = append(rep.Issues, fmt.Sprintf("original count %d differs from manifest %d", rep.OriginalCount, man.OriginalCount))
	}
	if man.OriginalBytes != rep.OriginalBytes {
		rep.Issues = append(rep.Issues, fmt.Sprintf("original bytes %d differs from manifest %d", rep.OriginalBytes, man.OriginalBytes))
	}
	// Files listed in manifest must exist with the recorded size and hash.
	seen := map[string]bool{}
	for _, f := range man.Files {
		seen[f.Path] = true
		p := filepath.Join(catDir, filepath.FromSlash(f.Path))
		sum, n, ferr := sha256File(p)
		if ferr != nil {
			rep.Issues = append(rep.Issues, "manifest file missing: "+f.Path)
			continue
		}
		if n != f.Size {
			rep.Issues = append(rep.Issues, fmt.Sprintf("manifest size mismatch: %s", f.Path))
		}
		if sum != f.SHA256 {
			rep.Issues = append(rep.Issues, fmt.Sprintf("manifest sha256 mismatch: %s", f.Path))
		}
	}
	// Every media file on disk must be listed in the manifest.
	_ = filepath.WalkDir(catDir, func(path string, d os.DirEntry, werr error) error {
		if werr != nil || d.IsDir() {
			return nil
		}
		rel, rerr := filepath.Rel(catDir, path)
		if rerr != nil {
			return nil
		}
		relSlash := filepath.ToSlash(rel)
		if !seen[relSlash] {
			rep.Issues = append(rep.Issues, "unlisted file in backup media dir: "+relSlash)
		}
		return nil
	})
	// originals.sha256 must match actual originals.
	omRaw, oerr := os.ReadFile(filepath.Join(dir, originalsName))
	if oerr != nil {
		rep.Issues = append(rep.Issues, "originals manifest missing: "+originalsName)
	} else {
		listed := map[string]string{}
		for _, line := range strings.Split(strings.TrimSpace(string(omRaw)), "\n") {
			line = strings.TrimSpace(line)
			if line == "" {
				continue
			}
			parts := strings.Fields(line)
			if len(parts) != 2 {
				rep.Issues = append(rep.Issues, "originals manifest malformed line")
				continue
			}
			listed[parts[1]] = parts[0]
		}
		for name, want := range listed {
			sum, _, herr := sha256File(filepath.Join(catDir, "original", name))
			if herr != nil {
				rep.Issues = append(rep.Issues, "originals manifest file missing: "+name)
			} else if sum != want {
				rep.Issues = append(rep.Issues, "originals manifest sha256 mismatch: "+name)
			}
		}
		for _, f := range man.Files {
			if strings.HasPrefix(f.Path, "original/") {
				name := strings.TrimPrefix(f.Path, "original/")
				if _, ok := listed[name]; !ok {
					rep.Issues = append(rep.Issues, "original missing from originals manifest: "+name)
				}
			}
		}
	}
	rep.OK = len(rep.Issues) == 0
	return rep, nil
}

// verifyPair checks a database file against its media directory.
func verifyPair(ctx context.Context, dbPath, catDir string) (*VerifyReport, error) {
	started := time.Now()
	rep := &VerifyReport{DBFile: dbPath, CatDir: catDir, Warnings: []string{}, Issues: []string{}}
	absDB, err := filepath.Abs(dbPath)
	if err != nil {
		return nil, err
	}
	absCats, err := filepath.Abs(catDir)
	if err != nil {
		return nil, err
	}
	db, err := sql.Open("sqlite", dsnRO(absDB))
	if err != nil {
		return nil, err
	}
	defer db.Close()
	// 1. integrity_check must return exactly "ok".
	rows, err := db.QueryContext(ctx, "PRAGMA integrity_check")
	if err != nil {
		return nil, err
	}
	var results []string
	for rows.Next() {
		var s string
		if err := rows.Scan(&s); err != nil {
			rows.Close()
			return nil, err
		}
		results = append(results, s)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	rep.Integrity = strings.Join(results, "; ")
	if len(results) != 1 || results[0] != "ok" {
		rep.Issues = append(rep.Issues, "PRAGMA integrity_check = "+rep.Integrity)
	}
	// 2. required tables + schema version.
	have := map[string]bool{}
	trows, err := db.QueryContext(ctx, "SELECT name FROM sqlite_master WHERE type='table'")
	if err != nil {
		return nil, err
	}
	for trows.Next() {
		var n string
		if err := trows.Scan(&n); err != nil {
			trows.Close()
			return nil, err
		}
		have[n] = true
	}
	trows.Close()
	for _, t := range requiredTables {
		if !have[t] {
			rep.Issues = append(rep.Issues, "required table missing: "+t)
		}
	}
	if have["schema_migrations"] {
		_ = db.QueryRowContext(ctx, "SELECT COALESCE(MAX(version),0) FROM schema_migrations").Scan(&rep.SchemaVersion)
	}
	if len(rep.Issues) > 0 {
		rep.OK = false
		rep.DurationMS = time.Since(started).Milliseconds()
		return rep, nil
	}

	// 3. association consistency (orphans).
	orphans := []struct{ name, sql string }{
		{"cat_photos.cat_id", "SELECT COUNT(*) FROM cat_photos p LEFT JOIN cats c ON c.cat_id=p.cat_id WHERE c.cat_id IS NULL"},
		{"cat_photo_tags.photo_id", "SELECT COUNT(*) FROM cat_photo_tags t LEFT JOIN cat_photos p ON p.photo_id=t.photo_id WHERE p.photo_id IS NULL"},
		{"cat_photo_tags.cat_id", "SELECT COUNT(*) FROM cat_photo_tags t LEFT JOIN cats c ON c.cat_id=t.cat_id WHERE c.cat_id IS NULL"},
		{"cat_photo_likes.photo_id", "SELECT COUNT(*) FROM cat_photo_likes l LEFT JOIN cat_photos p ON p.photo_id=l.photo_id WHERE p.photo_id IS NULL"},
		{"cat_votes.cat_id", "SELECT COUNT(*) FROM cat_votes v LEFT JOIN cats c ON c.cat_id=v.cat_id WHERE c.cat_id IS NULL"},
		{"cat_notes.cat_id", "SELECT COUNT(*) FROM cat_notes n LEFT JOIN cats c ON c.cat_id=n.cat_id WHERE c.cat_id IS NULL"},
		{"review_votes.task_id", "SELECT COUNT(*) FROM review_votes v LEFT JOIN review_tasks t ON t.task_id=v.task_id WHERE t.task_id IS NULL"},
		{"review_tasks.claimed_cat_id", "SELECT COUNT(*) FROM review_tasks t LEFT JOIN cats c ON c.cat_id=t.claimed_cat_id WHERE c.cat_id IS NULL"},
	}
	for _, o := range orphans {
		var n int
		if err := db.QueryRowContext(ctx, o.sql).Scan(&n); err != nil {
			rep.Issues = append(rep.Issues, "association check failed "+o.name+": "+err.Error())
		} else if n != 0 {
			rep.Issues = append(rep.Issues, fmt.Sprintf("orphan rows in %s: %d", o.name, n))
		}
	}

	// 4. media file checks.
	inCats := func(rel string) (string, bool) {
		if rel == "" {
			return "", false
		}
		clean := filepath.Clean(filepath.FromSlash(rel))
		if filepath.IsAbs(clean) {
			// legacy absolute path: map by folder + basename inside backup cat dir
			base := filepath.Base(clean)
			parent := filepath.Base(filepath.Dir(clean))
			if parent == "pending" || parent == "original" || parent == "thumb" || parent == "view" || parent == "browse" || parent == "covers" || parent == "cover-sources" {
				clean = filepath.Join(parent, base)
			} else {
				clean = base
			}
		}
		full := filepath.Join(absCats, clean)
		relCheck, err := filepath.Rel(absCats, full)
		if err != nil || relCheck == ".." || strings.HasPrefix(relCheck, ".."+string(filepath.Separator)) {
			return "", false
		}
		return full, true
	}
	checkFile := func(what, rel string, wantSHA string) (int64, bool) {
		full, ok := inCats(rel)
		if !ok {
			rep.Issues = append(rep.Issues, "unsafe media path for "+what+": "+rel)
			return 0, false
		}
		sum, n, err := sha256File(full)
		if err != nil {
			rep.Issues = append(rep.Issues, "missing media file for "+what+": "+rel)
			return 0, false
		}
		if wantSHA != "" && sum != wantSHA {
			rep.Issues = append(rep.Issues, "sha256 mismatch for "+what+": "+rel)
			return n, false
		}
		return n, true
	}

	// photos
	prows, err := db.QueryContext(ctx,
		"SELECT photo_id, cat_id, original_path, thumb_path, original_sha256, status, thumb_revision, browse_revision FROM cat_photos ORDER BY photo_id")
	if err != nil {
		return nil, fmt.Errorf("database is not a Go-service schema (legacy Python database must be backed up separately): %w", err)
	}
	refOriginals := map[string]bool{}
	referenced := 0
	for prows.Next() {
		var pid, catID, orig, thumb, origSHA, status, viewRev, browseRev string
		if err := prows.Scan(&pid, &catID, &orig, &thumb, &origSHA, &status, &viewRev, &browseRev); err != nil {
			prows.Close()
			return nil, err
		}
		rep.PhotoCount++
		if origSHA == "" {
			rep.Issues = append(rep.Issues, "photo "+pid+" has no recorded original_sha256")
		} else {
			n, ok := checkFile("original "+pid, orig, origSHA)
			if ok {
				rep.OriginalCount++
				rep.OriginalBytes += n
				refOriginals[filepath.Base(orig)] = true
			}
		}
		if thumb != "" {
			if _, ok := checkFile("thumb "+pid, thumb, ""); ok {
				referenced++
			}
		} else {
			rep.Issues = append(rep.Issues, "photo "+pid+" has empty thumb_path")
		}
		derived := func(kind, rev string) {
			if rev == "" {
				return
			}
			rel := kind + "/" + pid + "." + rev + ".webp"
			if status != "approved" {
				rel = "pending/" + kind + "/" + pid + "." + rev + ".webp"
			}
			if _, ok := checkFile(kind+" "+pid, rel, ""); ok {
				referenced++
			}
		}
		derived("view", viewRev)
		derived("browse", browseRev)
	}
	prows.Close()
	if err := prows.Err(); err != nil {
		return nil, err
	}
	// covers
	crows, err := db.QueryContext(ctx, "SELECT cat_id, COALESCE(cover_path,''), COALESCE(cover_revision,'') FROM cats WHERE cover_path IS NOT NULL AND cover_path <> ''")
	if err != nil {
		return nil, err
	}
	for crows.Next() {
		var cid, cp, crev string
		if err := crows.Scan(&cid, &cp, &crev); err != nil {
			crows.Close()
			return nil, err
		}
		if _, ok := checkFile("cover "+cid, cp, ""); ok {
			referenced++
		}
		if crev != "" {
			if _, ok := checkFile("cover webp "+cid, "covers/"+cid+"."+crev+".webp", ""); ok {
				referenced++
			}
		}
	}
	crows.Close()
	if err := crows.Err(); err != nil {
		return nil, err
	}
	// count files on disk and report unreferenced originals as warnings
	fileCount := 0
	_ = filepath.WalkDir(absCats, func(path string, d os.DirEntry, werr error) error {
		if werr != nil || d.IsDir() {
			return nil
		}
		fileCount++
		rel, rerr := filepath.Rel(absCats, path)
		if rerr != nil {
			return nil
		}
		relSlash := filepath.ToSlash(rel)
		if strings.HasPrefix(relSlash, "original/") && !refOriginals[filepath.Base(relSlash)] {
			rep.Warnings = append(rep.Warnings, "unreferenced original file: "+relSlash)
		}
		return nil
	})
	rep.FileCount = fileCount
	rep.Referenced = referenced
	rep.OK = len(rep.Issues) == 0
	rep.DurationMS = time.Since(started).Milliseconds()
	return rep, nil
}

// Restore copies a verified backup into a new database path and media dir.
// Targets must not exist; on failure nothing is left behind.
func Restore(ctx context.Context, backupDir, toDB, toCatDir string) (*VerifyReport, error) {
	if toDB == "" || toCatDir == "" {
		return nil, errors.New("target db and cat dir are required")
	}
	vr, err := Verify(ctx, backupDir)
	if err != nil {
		return nil, err
	}
	if !vr.OK {
		return nil, fmt.Errorf("backup verification failed: %s", strings.Join(vr.Issues, "; "))
	}
	if _, err := os.Lstat(toDB); err == nil {
		return nil, fmt.Errorf("restore target database already exists: %s", toDB)
	}
	if _, err := os.Lstat(toCatDir); err == nil {
		return nil, fmt.Errorf("restore target cat dir already exists: %s", toCatDir)
	}
	if err := os.MkdirAll(filepath.Dir(toDB), 0o750); err != nil {
		return nil, err
	}
	if err := os.MkdirAll(filepath.Dir(toCatDir), 0o750); err != nil {
		return nil, err
	}
	const restoreDBPrefix = ".nynu-restore-db-"
	const restoreCatsPrefix = ".nynu-restore-cats-"
	dbParent := filepath.Dir(toDB)
	catsParent := filepath.Dir(toCatDir)
	stageDBDir, err := os.MkdirTemp(dbParent, restoreDBPrefix+"*")
	if err != nil {
		return nil, fmt.Errorf("create database restore staging directory: %w", err)
	}
	stageDBOwned := true
	defer func() {
		if stageDBOwned {
			removeOwnedStage(stageDBDir, dbParent, restoreDBPrefix)
		}
	}()
	stageDB := filepath.Join(stageDBDir, "service.sqlite3")
	stageCats, err := os.MkdirTemp(catsParent, restoreCatsPrefix+"*")
	if err != nil {
		return nil, fmt.Errorf("create media restore staging directory: %w", err)
	}
	if err := os.Chmod(stageCats, 0o750); err != nil {
		removeOwnedStage(stageCats, catsParent, restoreCatsPrefix)
		return nil, fmt.Errorf("secure media restore staging directory: %w", err)
	}
	stageCatsOwned := true
	defer func() {
		if stageCatsOwned {
			removeOwnedStage(stageCats, catsParent, restoreCatsPrefix)
		}
	}()
	// copy cats tree
	srcCats := filepath.Join(backupDir, "cats")
	err = filepath.WalkDir(srcCats, func(path string, d os.DirEntry, werr error) error {
		if werr != nil {
			return werr
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		rel, rerr := filepath.Rel(srcCats, path)
		if rerr != nil {
			return rerr
		}
		if rel == "." {
			return nil
		}
		dst := filepath.Join(stageCats, rel)
		if d.IsDir() {
			return os.MkdirAll(dst, 0o750)
		}
		_, _, cerr := copyFileSync(path, dst)
		return cerr
	})
	if err != nil {
		return nil, err
	}
	if _, _, err := copyFileSync(filepath.Join(backupDir, "service.sqlite3"), stageDB); err != nil {
		return nil, err
	}
	// Verify staged pair before publishing.
	staged, err := verifyPair(ctx, stageDB, stageCats)
	if err != nil {
		return nil, err
	}
	if !staged.OK {
		return nil, fmt.Errorf("restored data verification failed: %s", strings.Join(staged.Issues, "; "))
	}
	// Publish: cats dir first, DB last (commit marker).
	if err := os.Rename(stageCats, toCatDir); err != nil {
		return nil, fmt.Errorf("publish cats dir: %w", err)
	}
	stageCatsOwned = false
	if err := os.Rename(stageDB, toDB); err != nil {
		if rerr := os.Rename(toCatDir, stageCats); rerr == nil {
			stageCatsOwned = true
		}
		return nil, fmt.Errorf("publish database: %w", err)
	}
	stageDBOwned = true // the staging directory is now empty; defer removes only that owned directory
	staged.OK = true
	staged.DBFile = toDB
	staged.CatDir = toCatDir
	return staged, nil
}
