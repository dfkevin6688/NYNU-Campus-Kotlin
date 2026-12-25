// Command backup performs verified backups, standalone backup verification and
// restore for the 南师一览 Go backend (database + media directory).
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"nynu-campus/server-go/internal/backup"
	"nynu-campus/server-go/internal/offsite"
	"nynu-campus/server-go/internal/pathsafe"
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
		prev := fs.String("prev", "", "previous completed backup directory for incremental media hard-links")
		_ = fs.Parse(os.Args[2:])
		statusFile := statusPathFromEnv(filepath.Dir(*db))
		now := time.Now().Format(time.RFC3339)
		rep, err := backup.Backup(ctx, backup.Options{DBPath: *db, CatDir: *cats, OutDir: *out, PrevDir: *prev})
		if rep != nil {
			printJSON(rep)
		}
		if err != nil {
			// Keep any previous successful backup_at/backup_dir intact; only
			// record that the latest attempt failed.
			updateStatusFile(statusFile, map[string]any{
				"last_operation": "backup", "last_operation_at": now,
				"backup_ok": false, "integrity": "failed", "backup_error": shortErr(err),
			})
			fmt.Fprintln(os.Stderr, "backup failed:", err)
			os.Exit(1)
		}
		updateStatusFile(statusFile, map[string]any{
			"last_operation": "backup", "last_operation_at": now, "backup_at": now,
			"backup_ok": rep.OK, "backup_dir": rep.BackupDir, "integrity": map[bool]string{true: "ok", false: "failed"}[rep.OK],
			"photos": rep.Manifest.PhotoCount, "originals_verified": rep.OriginalsOK, "original_bytes": rep.Manifest.OriginalBytes, "verify_ok": true, "verify_at": now, "verify_error": "", "backup_error": "",
			"linked_incremental": rep.Linked, "copied_files": rep.Copied,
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
					"verify_ok": false, "integrity_check": rep.Integrity, "verify_error": "backup integrity check failed",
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
	case "prune":
		fs := flag.NewFlagSet("prune", flag.ExitOnError)
		out := fs.String("out", "", "backup root directory")
		keep := fs.Int("keep", 14, "number of newest complete backups to keep")
		_ = fs.Parse(os.Args[2:])
		removed, err := backup.Prune(*out, *keep)
		printJSON(map[string]any{"ok": err == nil, "removed": removed})
		if err != nil {
			fmt.Fprintln(os.Stderr, "prune failed:", err)
			os.Exit(1)
		}
	case "safe-remove":
		fs := flag.NewFlagSet("safe-remove", flag.ExitOnError)
		root := fs.String("root", "", "allow-listed absolute root directory")
		path := fs.String("path", "", "directory strictly below root to remove")
		_ = fs.Parse(os.Args[2:])
		err := pathsafe.SafeRemove(*root, *path)
		if errors.Is(err, pathsafe.ErrMissing) {
			printJSON(map[string]any{"ok": true, "removed": false, "already_absent": true})
			return
		}
		printJSON(map[string]any{"ok": err == nil, "removed": err == nil})
		if err != nil {
			fmt.Fprintln(os.Stderr, "safe-remove refused:", err)
			os.Exit(1)
		}
	case "offsite":
		fs := flag.NewFlagSet("offsite", flag.ExitOnError)
		dir := fs.String("dir", "", "completed backup directory to upload")
		status := fs.String("status-file", os.Getenv("NYNU_BACKUP_STATUS_FILE"), "backup status JSON path")
		disabled := fs.Bool("disabled", false, "record that offsite storage is not configured")
		_ = fs.Parse(os.Args[2:])
		now := time.Now().Format(time.RFC3339)
		if *disabled {
			updateStatusFile(*status, map[string]any{
				"offsite_configured": false, "offsite_ok": false, "offsite_at": now,
				"offsite_target": "", "offsite_error": "", "offsite_objects": 0, "offsite_bytes": 0,
				"offsite_message": "未配置异地存储：当前只有本机备份",
			})
			printJSON(map[string]any{"ok": true, "configured": false, "message": "未配置异地存储：当前只有本机备份"})
			return
		}
		cfg, configured, cfgErr := offsite.FromEnv(os.Getenv)
		if cfgErr != nil {
			updateStatusFile(*status, map[string]any{
				"offsite_configured": true, "offsite_ok": false, "offsite_at": now,
				"offsite_error": shortErr(cfgErr), "offsite_message": "",
			})
			fmt.Fprintln(os.Stderr, "offsite config error:", cfgErr)
			os.Exit(1)
		}
		if !configured {
			updateStatusFile(*status, map[string]any{
				"offsite_configured": false, "offsite_ok": false, "offsite_at": now,
				"offsite_target": "", "offsite_error": "", "offsite_objects": 0, "offsite_bytes": 0,
				"offsite_message": "未配置异地存储：当前只有本机备份",
			})
			printJSON(map[string]any{"ok": true, "configured": false, "message": "未配置异地存储：当前只有本机备份"})
			return
		}
		if *dir == "" {
			fmt.Fprintln(os.Stderr, "offsite requires --dir")
			os.Exit(2)
		}
		target := "oss://" + cfg.Bucket + "/" + cfg.Prefix
		uctx, cancel := context.WithTimeout(ctx, 90*time.Minute)
		defer cancel()
		res, err := offsite.UploadDir(uctx, cfg, *dir)
		if err != nil {
			updateStatusFile(*status, map[string]any{
				"offsite_configured": true, "offsite_ok": false, "offsite_at": now,
				"offsite_target": target, "offsite_error": shortErr(err), "offsite_message": "",
			})
			fmt.Fprintln(os.Stderr, "offsite upload failed:", err)
			os.Exit(1)
		}
		updateStatusFile(*status, map[string]any{
			"offsite_configured": true, "offsite_ok": res.OK, "offsite_at": now,
			"offsite_target": res.Target, "offsite_objects": res.ObjectCount, "offsite_bytes": res.Bytes,
			"offsite_error": "", "offsite_message": "",
		})
		printJSON(res)
	default:
		fmt.Fprintln(os.Stderr, "unknown subcommand:", os.Args[1])
		os.Exit(2)
	}
}
