// Package database opens the SQLite database with separate read and write pools
// and applies versioned SQL migrations.
package database

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	sqlite "modernc.org/sqlite"
	sqlite3 "modernc.org/sqlite/lib"

	"nynu-campus/server-go/migrations"
)

// DB wraps two connection pools over the same SQLite file:
//
//   - write: a single connection whose transactions start with BEGIN IMMEDIATE.
//     SQLite allows one writer at a time, so serialising writers in-process
//     removes lock contention between our own requests instead of retrying.
//   - read: a small pool of connections that run deferred (snapshot) transactions
//     under WAL, so reads never wait for each other or for the writer.
type DB struct {
	write *sql.DB
	read  *sql.DB
	path  string

	busyCount   atomic.Int64
	lockedCount atomic.Int64
}

// Options tunes SQLite memory usage. Zero values use the historical defaults
// (4 read connections, 2000 KiB page cache per connection).
type Options struct {
	ReadPoolMax int
	CacheKB     int
}

// Open opens the database with default memory settings.
func Open(ctx context.Context, path string) (*DB, error) {
	return OpenOptions(ctx, path, Options{})
}

// OpenOptions opens (creating if needed) the SQLite database at path and configures WAL.
func OpenOptions(ctx context.Context, path string, opts Options) (*DB, error) {
	if path == "" {
		return nil, errors.New("database path is empty")
	}
	cacheKB := opts.CacheKB
	if cacheKB <= 0 {
		cacheKB = 2000
	}
	readMax := opts.ReadPoolMax
	if readMax <= 0 {
		readMax = 4
	}
	if readMax > 16 {
		readMax = 16
	}
	readIdle := 2
	if readMax < readIdle {
		readIdle = readMax
	}
	cachePragma := fmt.Sprintf("PRAGMA cache_size=-%d", cacheKB)
	if path != ":memory:" && !strings.HasPrefix(path, "file:") {
		dir := filepath.Dir(path)
		if err := os.MkdirAll(dir, 0o750); err != nil {
			return nil, fmt.Errorf("create database directory: %w", err)
		}
	}
	writeDB, err := sql.Open("sqlite", dsn(path, "immediate", cacheKB))
	if err != nil {
		return nil, err
	}
	writeDB.SetMaxOpenConns(1)
	writeDB.SetMaxIdleConns(1)
	writeDB.SetConnMaxLifetime(0)
	if err := writeDB.PingContext(ctx); err != nil {
		writeDB.Close()
		return nil, fmt.Errorf("open database: %w", err)
	}
	// WAL is persistent in the file; running it once keeps the mode explicit.
	for _, pragma := range []string{
		"PRAGMA journal_mode=WAL",
		"PRAGMA busy_timeout=5000",
		"PRAGMA synchronous=NORMAL",
		"PRAGMA foreign_keys=ON",
		cachePragma,
		"PRAGMA temp_store=FILE",
	} {
		if _, err := writeDB.ExecContext(ctx, pragma); err != nil {
			writeDB.Close()
			return nil, fmt.Errorf("%s: %w", pragma, err)
		}
	}

	readDB, err := sql.Open("sqlite", dsn(path, "deferred", cacheKB))
	if err != nil {
		writeDB.Close()
		return nil, err
	}
	readDB.SetMaxOpenConns(readMax)
	readDB.SetMaxIdleConns(readIdle)
	readDB.SetConnMaxLifetime(0)
	if err := readDB.PingContext(ctx); err != nil {
		readDB.Close()
		writeDB.Close()
		return nil, fmt.Errorf("open read pool: %w", err)
	}
	return &DB{write: writeDB, read: readDB, path: path}, nil
}

func dsn(path, txlock string, cacheKB int) string {
	base := path
	if !strings.HasPrefix(base, "file:") {
		base = "file:" + escapeDSNPath(base)
	}
	sep := "?"
	if strings.Contains(base, "?") {
		sep = "&"
	}
	params := []string{
		"_pragma=busy_timeout(5000)",
		"_pragma=journal_mode(WAL)",
		"_pragma=synchronous(NORMAL)",
		"_pragma=foreign_keys(1)",
		fmt.Sprintf("_pragma=cache_size(-%d)", cacheKB),
		"_pragma=temp_store(1)",
		"_txlock=" + txlock,
	}
	return base + sep + strings.Join(params, "&")
}

func escapeDSNPath(p string) string {
	p = filepath.ToSlash(p)
	r := strings.NewReplacer("%", "%25", " ", "%20", "?", "%3F", "#", "%23")
	return r.Replace(p)
}

// Path returns the database file path as configured.
func (d *DB) Path() string { return d.path }

// Close closes both pools.
func (d *DB) Close() error {
	errRead := d.read.Close()
	errWrite := d.write.Close()
	if errWrite != nil {
		return errWrite
	}
	return errRead
}

// Write runs fn inside a write transaction (BEGIN IMMEDIATE). The transaction is
// rolled back on error or panic and committed otherwise.
func (d *DB) Write(ctx context.Context, fn func(ctx context.Context, tx *sql.Tx) error) (err error) {
	tx, err := d.write.BeginTx(ctx, nil)
	if err != nil {
		d.noteErr(err)
		return err
	}
	defer func() {
		if p := recover(); p != nil {
			_ = tx.Rollback()
			panic(p)
		}
		if err != nil {
			_ = tx.Rollback()
		}
	}()
	if err = fn(ctx, tx); err != nil {
		d.noteErr(err)
		return err
	}
	if err = tx.Commit(); err != nil {
		d.noteErr(err)
		return err
	}
	return nil
}

// Read runs fn inside a read-only (deferred) transaction on the read pool so
// every statement sees the same snapshot.
func (d *DB) Read(ctx context.Context, fn func(ctx context.Context, tx *sql.Tx) error) (err error) {
	tx, err := d.read.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		d.noteErr(err)
		return err
	}
	defer func() {
		if p := recover(); p != nil {
			_ = tx.Rollback()
			panic(p)
		}
		if err != nil {
			_ = tx.Rollback()
		}
	}()
	if err = fn(ctx, tx); err != nil {
		d.noteErr(err)
		return err
	}
	return tx.Rollback() // read-only: rollback releases the snapshot
}

// CheckpointAndDetachWAL flushes the WAL and switches the file back to the
// rollback journal so the single database file is self-contained. Used before
// atomically renaming a freshly migrated database file into place.
func (d *DB) CheckpointAndDetachWAL(ctx context.Context) error {
	if _, err := d.write.ExecContext(ctx, "PRAGMA wal_checkpoint(TRUNCATE)"); err != nil {
		return err
	}
	_, err := d.write.ExecContext(ctx, "PRAGMA journal_mode=DELETE")
	return err
}

// IsBusy reports whether err is SQLITE_BUSY or SQLITE_LOCKED.
func IsBusy(err error) bool {
	var se *sqlite.Error
	if errors.As(err, &se) {
		code := se.Code() & 0xff
		return code == sqlite3.SQLITE_BUSY || code == sqlite3.SQLITE_LOCKED
	}
	return false
}

// IsUniqueViolation reports whether err is a UNIQUE / PRIMARY KEY constraint failure.
func IsUniqueViolation(err error) bool {
	var se *sqlite.Error
	if errors.As(err, &se) {
		code := se.Code() & 0xff
		return se.Code() == sqlite3.SQLITE_CONSTRAINT_UNIQUE ||
			se.Code() == sqlite3.SQLITE_CONSTRAINT_PRIMARYKEY ||
			code == sqlite3.SQLITE_CONSTRAINT
	}
	return false
}

// CurrentVersion returns the highest applied migration version (0 when none).
func (d *DB) CurrentVersion(ctx context.Context) (int, error) {
	return CurrentVersion(ctx, d.write)
}

// CurrentVersion returns the highest applied migration version (0 when none).
func CurrentVersion(ctx context.Context, db *sql.DB) (int, error) {
	var exists int
	if err := db.QueryRowContext(ctx,
		"SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='schema_migrations'").Scan(&exists); err != nil {
		return 0, err
	}
	if exists == 0 {
		return 0, nil
	}
	var version sql.NullInt64
	if err := db.QueryRowContext(ctx, "SELECT MAX(version) FROM schema_migrations").Scan(&version); err != nil {
		return 0, err
	}
	return int(version.Int64), nil
}

// Migration is one embedded SQL file.
type Migration struct {
	Version int
	Name    string
	SQL     string
}

// LoadMigrations reads embedded migration files sorted by version.
func LoadMigrations() ([]Migration, error) {
	entries, err := fs.ReadDir(migrations.FS, ".")
	if err != nil {
		return nil, err
	}
	var out []Migration
	seen := map[int]string{}
	for _, e := range entries {
		name := e.Name()
		if e.IsDir() || !strings.HasSuffix(name, ".sql") {
			continue
		}
		parts := strings.SplitN(name, "_", 2)
		v, err := strconv.Atoi(parts[0])
		if err != nil || v <= 0 {
			return nil, fmt.Errorf("migration %s: invalid version prefix", name)
		}
		if prev, dup := seen[v]; dup {
			return nil, fmt.Errorf("migration version %d duplicated: %s and %s", v, prev, name)
		}
		seen[v] = name
		raw, err := migrations.FS.ReadFile(name)
		if err != nil {
			return nil, err
		}
		out = append(out, Migration{Version: v, Name: name, SQL: string(raw)})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Version < out[j].Version })
	return out, nil
}

// LatestVersion returns the highest embedded migration version.
func LatestVersion() (int, error) {
	list, err := LoadMigrations()
	if err != nil {
		return 0, err
	}
	if len(list) == 0 {
		return 0, errors.New("no migrations embedded")
	}
	return list[len(list)-1].Version, nil
}

// Migrate applies pending migrations. It is idempotent: already applied versions
// are skipped and each migration runs in its own IMMEDIATE transaction.
func Migrate(ctx context.Context, d *DB) ([]int, error) {
	list, err := LoadMigrations()
	if err != nil {
		return nil, err
	}
	return MigrateFS(ctx, d, list)
}

// MigrateFS applies an explicit migration list.
func MigrateFS(ctx context.Context, d *DB, list []Migration) ([]int, error) {
	var applied []int
	err := d.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := tx.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS schema_migrations (
			version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL)`); err != nil {
			return err
		}
		var current int
		if err := tx.QueryRowContext(ctx, "SELECT COALESCE(MAX(version),0) FROM schema_migrations").Scan(&current); err != nil {
			return err
		}
		for _, m := range list {
			if m.Version <= current {
				continue
			}
			if _, err := tx.ExecContext(ctx, m.SQL); err != nil {
				return fmt.Errorf("migration %s: %w", m.Name, err)
			}
			if _, err := tx.ExecContext(ctx, "INSERT INTO schema_migrations(version, applied_at) VALUES (?, ?)",
				m.Version, time.Now().UTC().Format(time.RFC3339)); err != nil {
				return err
			}
			applied = append(applied, m.Version)
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	return applied, nil
}

// VerifySchema checks that the database has every expected migration applied.
func VerifySchema(ctx context.Context, d *DB) error {
	latest, err := LatestVersion()
	if err != nil {
		return err
	}
	var version int
	if err := d.write.QueryRowContext(ctx, "SELECT COALESCE(MAX(version),0) FROM schema_migrations").Scan(&version); err != nil {
		return fmt.Errorf("schema_migrations missing (run migrate first): %w", err)
	}
	if version != latest {
		return fmt.Errorf("database schema version %d, need %d (run migrate)", version, latest)
	}
	return nil
}
