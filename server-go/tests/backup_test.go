package tests_test

import (
	"context"
	"database/sql"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"nynu-campus/server-go/internal/backup"
	"nynu-campus/server-go/internal/database"
)

func copyTree(t *testing.T, src, dst string) {
	t.Helper()
	err := filepath.WalkDir(src, func(path string, d os.DirEntry, werr error) error {
		if werr != nil {
			return werr
		}
		rel, err := filepath.Rel(src, path)
		if err != nil {
			return err
		}
		target := filepath.Join(dst, rel)
		if d.IsDir() {
			return os.MkdirAll(target, 0o750)
		}
		raw, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		return os.WriteFile(target, raw, 0o640)
	})
	if err != nil {
		t.Fatalf("copy tree: %v", err)
	}
}

func makeBackupFixture(t *testing.T) (*testEnv, *backup.Report, string) {
	t.Helper()
	e := newEnv(t)
	cat := e.cat("备份猫")
	e.photo(cat, true, adminToken)
	e.photo(cat, false, userToken)
	e.v2("admin/cover", adminToken, 200, map[string]any{"cat_id": cat, "image": e.image})
	out := filepath.Join(t.TempDir(), "backups")
	rep, err := backup.Backup(context.Background(), backup.Options{DBPath: e.cfg.DBPath, CatDir: e.cfg.CatDir, OutDir: out})
	if err != nil {
		t.Fatalf("backup: %v", err)
	}
	return e, rep, out
}

func TestBackupVerifyRestoreRoundTrip(t *testing.T) {
	e, rep, out := makeBackupFixture(t)
	if !rep.OK || rep.OriginalsOK < 2 {
		t.Fatalf("backup report unexpected: %+v", rep)
	}
	if !strings.HasPrefix(rep.BackupDir, out) {
		t.Fatalf("backup dir %s not under %s", rep.BackupDir, out)
	}
	vr, err := backup.Verify(context.Background(), rep.BackupDir)
	if err != nil || !vr.OK {
		t.Fatalf("verify backup: %v %+v", err, vr)
	}
	if vr.PhotoCount != 2 || vr.OriginalCount != 2 || vr.Integrity != "ok" {
		t.Fatalf("verify counts wrong: %+v", vr)
	}

	// Restore into a fresh location and check DB + media content.
	restoreRoot := t.TempDir()
	toDB := filepath.Join(restoreRoot, "restored", "service.sqlite3")
	toCats := filepath.Join(restoreRoot, "restored", "cats")
	rr, err := backup.Restore(context.Background(), rep.BackupDir, toDB, toCats)
	if err != nil || !rr.OK {
		t.Fatalf("restore: %v %+v", err, rr)
	}
	db, err := database.Open(context.Background(), toDB)
	if err != nil {
		t.Fatalf("open restored db: %v", err)
	}
	defer db.Close()
	var cats, photos int
	_ = db.Read(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		_ = tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cats").Scan(&cats)
		return tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cat_photos").Scan(&photos)
	})
	if cats != 1 || photos != 2 {
		t.Fatalf("restored counts cats=%d photos=%d", cats, photos)
	}
	// Restored original bytes equal source original bytes.
	srcOrig, _ := filepath.Glob(filepath.Join(e.cfg.CatDir, "original", "*.jpg"))
	if len(srcOrig) != 2 {
		t.Fatalf("expected 2 originals in source, got %d", len(srcOrig))
	}
	for _, p := range srcOrig {
		a, _ := os.ReadFile(p)
		b, err := os.ReadFile(filepath.Join(toCats, "original", filepath.Base(p)))
		if err != nil || string(a) != string(b) {
			t.Fatalf("restored original differs for %s: %v", filepath.Base(p), err)
		}
	}
	// Restoring onto an existing target is refused.
	if _, err := backup.Restore(context.Background(), rep.BackupDir, toDB, toCats); err == nil {
		t.Fatalf("restore onto existing target must fail")
	}
}

func TestBackupDetectsCorruptionAndMissingFiles(t *testing.T) {
	_, rep, _ := makeBackupFixture(t)
	ctx := context.Background()
	origDir := filepath.Join(rep.BackupDir, "cats", "original")
	origs, _ := filepath.Glob(filepath.Join(origDir, "*.jpg"))
	if len(origs) < 2 {
		t.Fatalf("fixture originals missing: %v", origs)
	}

	// 1. corrupted original (bytes changed)
	clone := filepath.Join(t.TempDir(), "b1")
	copyTree(t, rep.BackupDir, clone)
	f, _ := os.OpenFile(filepath.Join(clone, "cats", "original", filepath.Base(origs[0])), os.O_APPEND|os.O_WRONLY, 0)
	_, _ = f.Write([]byte("x"))
	_ = f.Close()
	vr, err := backup.Verify(ctx, clone)
	if err != nil || vr.OK {
		t.Fatalf("corrupted original must fail verify: %v %+v", err, vr)
	}
	if !strings.Contains(strings.Join(vr.Issues, "|"), "sha256 mismatch") {
		t.Fatalf("expected sha256 mismatch issue, got %v", vr.Issues)
	}
	if _, err := backup.Restore(ctx, clone, filepath.Join(t.TempDir(), "x.sqlite3"), filepath.Join(t.TempDir(), "x")); err == nil {
		t.Fatalf("restore of corrupted backup must fail")
	}

	// 2. missing original
	clone2 := filepath.Join(t.TempDir(), "b2")
	copyTree(t, rep.BackupDir, clone2)
	_ = os.Remove(filepath.Join(clone2, "cats", "original", filepath.Base(origs[1])))
	vr, err = backup.Verify(ctx, clone2)
	if err != nil || vr.OK || !strings.Contains(strings.Join(vr.Issues, "|"), "missing media file") {
		t.Fatalf("missing original must fail verify: %v %+v", err, vr)
	}

	// 3. DB hash tampered (original_sha256 changed)
	clone3 := filepath.Join(t.TempDir(), "b3")
	copyTree(t, rep.BackupDir, clone3)
	rawDB, err := sql.Open("sqlite", "file:"+filepath.ToSlash(filepath.Join(clone3, "service.sqlite3")))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := rawDB.Exec("UPDATE cat_photos SET original_sha256=? WHERE photo_id=(SELECT photo_id FROM cat_photos LIMIT 1)",
		strings.Repeat("0", 64)); err != nil {
		t.Fatal(err)
	}
	_ = rawDB.Close()
	vr, err = backup.Verify(ctx, clone3)
	if err != nil || vr.OK || !strings.Contains(strings.Join(vr.Issues, "|"), "sha256 mismatch for original") {
		t.Fatalf("tampered DB hash must fail verify: %v %+v", err, vr)
	}

	// 4. association broken (tag pointing at missing cat)
	clone4 := filepath.Join(t.TempDir(), "b4")
	copyTree(t, rep.BackupDir, clone4)
	rawDB, err = sql.Open("sqlite", "file:"+filepath.ToSlash(filepath.Join(clone4, "service.sqlite3")))
	if err != nil {
		t.Fatal(err)
	}
	var pid string
	_ = rawDB.QueryRow("SELECT photo_id FROM cat_photos LIMIT 1").Scan(&pid)
	if _, err := rawDB.Exec("INSERT INTO cat_photo_tags(tag_id,photo_id,cat_id,device_hash,status) VALUES (?,?,?,?,?)",
		strings.Repeat("a", 32), pid, "ghost-cat", strings.Repeat("b", 64), "approved"); err != nil {
		t.Fatal(err)
	}
	_ = rawDB.Close()
	vr, err = backup.Verify(ctx, clone4)
	if err != nil || vr.OK || !strings.Contains(strings.Join(vr.Issues, "|"), "orphan rows in cat_photo_tags") {
		t.Fatalf("orphan tag must fail verify: %v %+v", err, vr)
	}
}

func TestBackupFailureLeavesNoPartialDirectory(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("失败猫")
	e.photo(cat, true, adminToken)
	ctx := context.Background()

	cases := []struct {
		name string
		opts backup.Options
		ctx  context.Context
	}{
		{"interrupted after 1 file", backup.Options{FailAfterFiles: 1}, ctx},
		{"out of space quota", backup.Options{QuotaBytes: 16}, ctx},
		{"canceled context", backup.Options{}, func() context.Context { c, cancel := context.WithCancel(ctx); cancel(); return c }()},
	}
	for _, tc := range cases {
		out := filepath.Join(t.TempDir(), "out")
		opts := tc.opts
		opts.DBPath, opts.CatDir, opts.OutDir = e.cfg.DBPath, e.cfg.CatDir, out
		rep, err := backup.Backup(tc.ctx, opts)
		if err == nil || rep != nil {
			t.Fatalf("%s: expected failure, got rep=%+v err=%v", tc.name, rep, err)
		}
		entries, _ := os.ReadDir(out)
		if len(entries) != 0 {
			names := make([]string, 0, len(entries))
			for _, en := range entries {
				names = append(names, en.Name())
			}
			t.Fatalf("%s: failed backup left entries behind: %v", tc.name, names)
		}
	}
}

func TestBackupWhileNewUploadsArrive(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("并发猫")
	e.photo(cat, true, adminToken)
	ctx := context.Background()
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		for i := 0; i < 4; i++ {
			// best-effort concurrent uploads; failures would surface as test diff
			_ = e.v2Raw("photos", userToken, map[string]any{"cat_id": cat, "image": e.image, "direct": false})
		}
	}()
	rep, err := backup.Backup(ctx, backup.Options{DBPath: e.cfg.DBPath, CatDir: e.cfg.CatDir, OutDir: filepath.Join(t.TempDir(), "out")})
	wg.Wait()
	if err != nil {
		t.Fatalf("backup during uploads failed: %v", err)
	}
	vr, err := backup.Verify(ctx, rep.BackupDir)
	if err != nil || !vr.OK {
		t.Fatalf("backup during uploads did not verify: %v %+v", err, vr)
	}
}
