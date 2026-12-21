// Command backup performs verified backups, standalone backup verification and
// restore for the 南师一览 Go backend (database + media directory).
package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"nynu-campus/server-go/internal/backup"
)

func printJSON(v any) {
	raw, _ := json.MarshalIndent(v, "", " ")
	fmt.Println(string(raw))
}

// updateStatusFile merges safe operational fields into the small status file
// read by the admin monitor panel (never contains credentials or media data).
func updateStatusFile(path string, fields map[string]any) {
	if path == "" {
		return
	}
	obj := map[string]any{}
	if raw, err := os.ReadFile(path); err == nil {
		_ = json.Unmarshal(raw, &obj)
	}
	if obj == nil {
		obj = map[string]any{}
	}
	for k, v := range fields {
		obj[k] = v
	}
	obj["updated_at"] = time.Now().Format(time.RFC3339)
	raw, err := json.MarshalIndent(obj, "", " ")
	if err != nil {
		return
	}
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o750); err != nil {
		fmt.Fprintln(os.Stderr, "backup status warning:", err)
		return
	}
	tmp, err := os.CreateTemp(dir, ".backup-status-*")
	if err != nil {
		fmt.Fprintln(os.Stderr, "backup status warning:", err)
		return
	}
	name := tmp.Name()
	_, werr := tmp.Write(raw)
	cerr := tmp.Close()
	if werr != nil || cerr != nil {
		_ = os.Remove(name)
		fmt.Fprintln(os.Stderr, "backup status warning:", werr, cerr)
		return
	}
	_ = os.Chmod(name, 0o640)
	if err := os.Rename(name, path); err != nil {
		_ = os.Remove(name)
		fmt.Fprintln(os.Stderr, "backup status warning:", err)
	}
}

func statusPathFromEnv(fallbackDir string) string {
	if p := os.Getenv("NYNU_BACKUP_STATUS_FILE"); p != "" {
		return p
	}
	if fallbackDir == "" {
		return ""
	}
	return filepath.Join(fallbackDir, "backup-status.json")
}

func shortErr(err error) string {
	if err == nil {
		return ""
	}
	s := err.Error()
	if len([]rune(s)) > 200 {
		s = string([]rune(s)[:200])
	}
	return s
}

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "usage: nynu-campus-backup <backup|verify|restore> [flags]")
		os.Exit(2)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Hour)
	defer cancel()
	switch os.Args[1] {
	case "backup":
		fs := flag.NewFlagSet("backup", flag.ExitOnError)
		db := fs.String("db", "", "source SQLite database")
		cats := fs.String("cat-dir", "", "source media directory")
		out := fs.String("out", "", "output directory for backup-<timestamp>")
		_ = fs.Parse(os.Args[2:])
		statusFile := statusPathFromEnv(filepath.Dir(*db))
		now := time.Now().Format(time.RFC3339)
		rep, err := backup.Backup(ctx, backup.Options{DBPath: *db, CatDir: *cats, OutDir: *out})
		if rep != nil {
			printJSON(rep)
		}
		if err != nil {
			updateStatusFile(statusFile, map[string]any{
				"last_operation": "backup", "last_operation_at": now, "backup_at": now,
				"backup_ok": false, "integrity": "failed", "backup_error": shortErr(err),
			})
			fmt.Fprintln(os.Stderr, "backup failed:", err)
			os.Exit(1)
		}
		updateStatusFile(statusFile, map[string]any{
			"last_operation": "backup", "last_operation_at": now, "backup_at": now,
			"backup_ok": rep.OK, "backup_dir": rep.BackupDir, "integrity": map[bool]string{true: "ok", false: "failed"}[rep.OK],
			"photos": rep.Manifest.PhotoCount, "originals_verified": rep.OriginalsOK, "backup_error": "",
		})
	case "verify":
		fs := flag.NewFlagSet("verify", flag.ExitOnError)
		dir := fs.String("dir", "", "backup directory")
		_ = fs.Parse(os.Args[2:])
		rep, err := backup.Verify(ctx, *dir)
		if rep != nil {
			printJSON(rep)
		}
		if err != nil {
			if p := os.Getenv("NYNU_BACKUP_STATUS_FILE"); p != "" {
				now := time.Now().Format(time.RFC3339)
				updateStatusFile(p, map[string]any{
					"last_operation": "verify", "last_operation_at": now, "verify_at": now,
					"verify_ok": false, "verify_error": shortErr(err),
				})
			}
			fmt.Fprintln(os.Stderr, "verify failed:", err)
			os.Exit(1)
		}
		if !rep.OK {
			if p := os.Getenv("NYNU_BACKUP_STATUS_FILE"); p != "" {
				now := time.Now().Format(time.RFC3339)
				updateStatusFile(p, map[string]any{
					"last_operation": "verify", "last_operation_at": now, "verify_at": now,
					"verify_ok": false, "integrity_check": rep.Integrity,
				})
			}
			fmt.Fprintln(os.Stderr, "verify failed: backup has issues")
			os.Exit(1)
		}
		if p := os.Getenv("NYNU_BACKUP_STATUS_FILE"); p != "" {
			now := time.Now().Format(time.RFC3339)
			updateStatusFile(p, map[string]any{
				"last_operation": "verify", "last_operation_at": now, "verify_at": now,
				"verify_ok": true, "integrity_check": rep.Integrity, "verify_error": "",
			})
		}
	case "restore":
		fs := flag.NewFlagSet("restore", flag.ExitOnError)
		dir := fs.String("dir", "", "backup directory")
		db := fs.String("to-db", "", "new database path (must not exist)")
		cats := fs.String("to-cat-dir", "", "new media directory (must not exist)")
		_ = fs.Parse(os.Args[2:])
		statusFile := statusPathFromEnv(filepath.Dir(*db))
		now := time.Now().Format(time.RFC3339)
		rep, err := backup.Restore(ctx, *dir, *db, *cats)
		if rep != nil {
			printJSON(rep)
		}
		if err != nil {
			updateStatusFile(statusFile, map[string]any{
				"last_operation": "restore", "last_operation_at": now, "restore_at": now,
				"restore_ok": false, "integrity": "failed", "restore_error": shortErr(err),
			})
			fmt.Fprintln(os.Stderr, "restore failed:", err)
			os.Exit(1)
		}
		updateStatusFile(statusFile, map[string]any{
			"last_operation": "restore", "last_operation_at": now, "restore_at": now,
			"restore_ok": rep.OK, "integrity": map[bool]string{true: "ok", false: "failed"}[rep.OK], "restore_error": "",
		})
	default:
		fmt.Fprintln(os.Stderr, "unknown subcommand:", os.Args[1])
		os.Exit(2)
	}
}
