package quiz

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// On-disk layout of NYNU_QUIZ_DIR:
//
//	<root>/current                version name of the active release (atomic pointer)
//	<root>/previous               version that was active before the last switch (for rollback)
//	<root>/releases/<version>/    immutable release: manifest.json + <courseId>.json per course
//
// Publishing writes a complete release directory first and only then replaces
// current, so readers always see one consistent catalog + pack set.
const (
	releasesDirName = "releases"
	currentPointer  = "current"
	previousPointer = "previous"
	stagingPrefix   = ".staging-"
)

// releaseDir returns the directory of a published version. version must already
// be validated by versionPattern.
func releaseDir(root, version string) string {
	return filepath.Join(root, releasesDirName, version)
}

// readPointer reads and validates a version-name pointer file. A missing file
// fails immediately; other open errors are retried briefly because on Windows
// a concurrent replacement can momentarily lock the file.
func readPointer(root, name string) (string, error) {
	path := filepath.Join(root, name)
	var err error
	for attempt := 0; attempt < 20; attempt++ {
		var raw []byte
		raw, err = os.ReadFile(path)
		if err == nil {
			if len(raw) > 128 {
				return "", fmt.Errorf("%s is not a version pointer", name)
			}
			version := strings.TrimSpace(string(raw))
			if !versionPattern.MatchString(version) {
				return "", fmt.Errorf("%s contains invalid version %q", name, version)
			}
			return version, nil
		}
		if errors.Is(err, os.ErrNotExist) {
			return "", err
		}
		time.Sleep(2 * time.Millisecond)
	}
	return "", err
}

// writePointer replaces a pointer file atomically: write a temp file in the
// same directory, fsync it, then rename over the target.
func writePointer(root, name, version string) error {
	if !versionPattern.MatchString(version) {
		return fmt.Errorf("invalid version %q", version)
	}
	if err := os.MkdirAll(root, 0o755); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(root, "."+name+"-*.tmp")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	committed := false
	defer func() {
		if !committed {
			_ = os.Remove(tmpName)
		}
	}()
	if _, err := tmp.WriteString(version + "\n"); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	if err := os.Chmod(tmpName, 0o644); err != nil {
		return err
	}
	if err := renameReplace(tmpName, filepath.Join(root, name)); err != nil {
		return err
	}
	committed = true
	return nil
}

// renameReplace renames src over dst, retrying briefly. On Linux the rename is
// atomic on first attempt; on Windows a concurrent reader can temporarily block
// replacement, which clears within milliseconds.
func renameReplace(src, dst string) error {
	var err error
	for attempt := 0; attempt < 20; attempt++ {
		if err = os.Rename(src, dst); err == nil {
			return nil
		}
		time.Sleep(5 * time.Millisecond)
	}
	return err
}

// errNotExist reports whether err is a missing-file condition.
func errNotExist(err error) bool { return errors.Is(err, os.ErrNotExist) }
