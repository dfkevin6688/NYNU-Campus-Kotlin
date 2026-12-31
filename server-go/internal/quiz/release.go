package quiz

import (
	"bytes"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

var (
	// ErrInvalidPack means a source pack or release directory failed validation.
	ErrInvalidPack = errors.New("invalid quiz pack")
	// ErrReleaseConflict means the version name already exists with different content.
	ErrReleaseConflict = errors.New("quiz release already exists with different content")
	// ErrReleaseNotFound means the named release directory does not exist.
	ErrReleaseNotFound = errors.New("quiz release not found")
	// ErrNoRollbackTarget means there is no previous version to roll back to.
	ErrNoRollbackTarget = errors.New("no rollback target")
	// ErrAlreadyActive means the requested version is already current.
	ErrAlreadyActive = errors.New("version is already active")
)

// PublishPack validates source end to end, stores it as releases/<version>
// (reusing an identical existing release) and, when activate is true, switches
// current to it. Files are copied into a staging directory inside releases/,
// re-validated there and renamed into place, so a release directory is either
// absent or complete; the switch itself only replaces a small pointer file.
func PublishPack(root, source string, activate bool) (PackSummary, error) {
	summary := PackSummary{}
	root = strings.TrimSpace(root)
	if root == "" {
		return summary, errors.New("quiz root directory is empty")
	}
	summary, err := ValidatePack(source)
	if err != nil {
		return PackSummary{}, fmt.Errorf("%w: %v", ErrInvalidPack, err)
	}
	releasesRoot := filepath.Join(root, releasesDirName)
	if err := os.MkdirAll(releasesRoot, 0o755); err != nil {
		return PackSummary{}, fmt.Errorf("prepare releases directory: %w", err)
	}
	target := releaseDir(root, summary.Version)
	if isReleaseDir(target) {
		if err := sameRelease(target, source); err != nil {
			return PackSummary{}, err
		}
	} else if err := copyRelease(releasesRoot, target, source, summary); err != nil {
		return PackSummary{}, err
	}
	if activate {
		if err := ActivateRelease(root, summary.Version); err != nil {
			return PackSummary{}, err
		}
	}
	return summary, nil
}

// sameRelease accepts an already stored release only when its manifest is
// byte-identical to the validated source and the stored release still passes
// full validation; reusing a version name for different content is refused.
func sameRelease(target, source string) error {
	stored, err := readLimited(filepath.Join(target, manifestFileName), maxCatalogBytes)
	if err != nil {
		return fmt.Errorf("%w: stored release unreadable: %v", ErrReleaseConflict, err)
	}
	incoming, err := readLimited(filepath.Join(source, manifestFileName), maxCatalogBytes)
	if err != nil {
		return fmt.Errorf("%w: %v", ErrInvalidPack, err)
	}
	if !bytes.Equal(stored, incoming) {
		return fmt.Errorf("%w: release %s", ErrReleaseConflict, filepath.Base(target))
	}
	if _, err := ValidatePack(target); err != nil {
		return fmt.Errorf("%w: stored release is corrupt: %v", ErrReleaseConflict, err)
	}
	return nil
}

func copyRelease(releasesRoot, target, source string, summary PackSummary) error {
	staging, err := os.MkdirTemp(releasesRoot, stagingPrefix)
	if err != nil {
		return fmt.Errorf("create staging directory: %w", err)
	}
	keep := false
	defer func() {
		if !keep {
			_ = os.RemoveAll(staging)
		}
	}()
	names := make([]string, 0, len(summary.Courses)+1)
	names = append(names, manifestFileName)
	for _, c := range summary.Courses {
		names = append(names, c.ID+".json")
	}
	for _, name := range names {
		if err := copyFileSynced(filepath.Join(source, name), filepath.Join(staging, name)); err != nil {
			return fmt.Errorf("stage %s: %w", name, err)
		}
	}
	// Validate the staged copy itself: guards against the source changing
	// between validation and copy, and proves the stored release is complete.
	copied, err := ValidatePack(staging)
	if err != nil {
		return fmt.Errorf("%w: staged copy failed validation: %v", ErrInvalidPack, err)
	}
	if copied.Version != summary.Version || copied.Total != summary.Total {
		return fmt.Errorf("%w: staged copy differs from validated source", ErrInvalidPack)
	}
	if err := os.Chmod(staging, 0o755); err != nil {
		return err
	}
	if err := os.Rename(staging, target); err != nil {
		return fmt.Errorf("publish release directory: %w", err)
	}
	keep = true
	return nil
}

func copyFileSynced(src, dst string) error {
	body, err := os.ReadFile(src)
	if err != nil {
		return err
	}
	f, err := os.OpenFile(dst, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o644)
	if err != nil {
		return err
	}
	if _, err := f.Write(body); err != nil {
		_ = f.Close()
		return err
	}
	if err := f.Sync(); err != nil {
		_ = f.Close()
		return err
	}
	return f.Close()
}

// ActivateRelease points current at an already published, fully valid release.
// The version active before the switch is recorded in previous first, so a
// later Rollback can return to it.
func ActivateRelease(root, version string) error {
	if !versionPattern.MatchString(version) {
		return fmt.Errorf("%w: %q", ErrReleaseNotFound, version)
	}
	target := releaseDir(root, version)
	if !isReleaseDir(target) {
		return fmt.Errorf("%w: %s", ErrReleaseNotFound, version)
	}
	if _, err := ValidatePack(target); err != nil {
		return fmt.Errorf("%w: release %s: %v", ErrInvalidPack, version, err)
	}
	current, _ := readPointer(root, currentPointer)
	if current == version {
		return nil
	}
	if current != "" {
		if err := writePointer(root, previousPointer, current); err != nil {
			return fmt.Errorf("record previous version: %w", err)
		}
	}
	if err := writePointer(root, currentPointer, version); err != nil {
		return fmt.Errorf("switch current version: %w", err)
	}
	return nil
}

// Rollback switches current back to toVersion, or to the recorded previous
// version when toVersion is empty. The replaced version becomes previous, so
// rolling back again returns to it. Nothing changes if the target is missing
// or fails validation.
func Rollback(root, toVersion string) (string, error) {
	current, err := readPointer(root, currentPointer)
	if err != nil {
		return "", fmt.Errorf("%w: %v", ErrCatalogUnavailable, err)
	}
	target := strings.TrimSpace(toVersion)
	if target == "" {
		target, err = readPointer(root, previousPointer)
		if err != nil || target == "" {
			return "", ErrNoRollbackTarget
		}
	}
	if !versionPattern.MatchString(target) {
		return "", fmt.Errorf("%w: %q", ErrReleaseNotFound, target)
	}
	if target == current {
		return "", ErrAlreadyActive
	}
	dir := releaseDir(root, target)
	if !isReleaseDir(dir) {
		return "", fmt.Errorf("%w: %s", ErrReleaseNotFound, target)
	}
	if _, err := ValidatePack(dir); err != nil {
		return "", fmt.Errorf("%w: release %s: %v", ErrInvalidPack, target, err)
	}
	if err := writePointer(root, previousPointer, current); err != nil {
		return "", fmt.Errorf("record previous version: %w", err)
	}
	if err := writePointer(root, currentPointer, target); err != nil {
		return "", fmt.Errorf("switch current version: %w", err)
	}
	return target, nil
}
