package backup

import (
	"os"
	"path/filepath"
	"testing"
)

func TestRemoveOwnedStageRefusesUnownedPaths(t *testing.T) {
	parent := t.TempDir()
	victim := filepath.Join(parent, "keep-me")
	if err := os.Mkdir(victim, 0o750); err != nil {
		t.Fatal(err)
	}
	sentinel := filepath.Join(victim, "sentinel.txt")
	if err := os.WriteFile(sentinel, []byte("keep"), 0o600); err != nil {
		t.Fatal(err)
	}

	// Ordinary directories, even with a misleading name, must be left alone.
	lookalike := filepath.Join(parent, ".nynu-backup-userdata")
	if err := os.Mkdir(lookalike, 0o750); err != nil {
		t.Fatal(err)
	}
	lookalikeFile := filepath.Join(lookalike, "keep.txt")
	if err := os.WriteFile(lookalikeFile, []byte("keep"), 0o600); err != nil {
		t.Fatal(err)
	}
	removeOwnedStage(victim, parent, ".nynu-backup-")
	removeOwnedStage(lookalike, parent, ".nynu-backup-")
	for _, p := range []string{sentinel, lookalikeFile} {
		if _, err := os.Stat(p); err != nil {
			t.Fatalf("unowned path was removed: %s: %v", p, err)
		}
	}

	// A staging-looking directory created under another parent is not owned
	// by a cleanup scoped to parent.
	otherParent := t.TempDir()
	otherStage, err := os.MkdirTemp(otherParent, ".nynu-backup-*.partial-")
	if err != nil {
		t.Fatal(err)
	}
	removeOwnedStage(otherStage, parent, ".nynu-backup-")
	if _, err := os.Lstat(otherStage); err != nil {
		t.Fatalf("cleanup escaped its parent: %v", err)
	}
	if err := os.RemoveAll(otherStage); err != nil {
		t.Fatal(err)
	}

}

func TestRemoveOwnedStageDeletesOnlyCreatedTempDirectory(t *testing.T) {
	parent := t.TempDir()
	stage, err := os.MkdirTemp(parent, ".nynu-backup-*.partial-")
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(stage, "partial.db"), []byte("partial"), 0o600); err != nil {
		t.Fatal(err)
	}
	removeOwnedStage(stage, parent, ".nynu-backup-")
	if _, err := os.Lstat(stage); !os.IsNotExist(err) {
		t.Fatalf("owned staging directory was not removed: %v", err)
	}
}

func TestRemoveOwnedStageNeverFollowsSymlink(t *testing.T) {
	parent := t.TempDir()
	victim := filepath.Join(parent, "keep-me")
	if err := os.Mkdir(victim, 0o750); err != nil {
		t.Fatal(err)
	}
	sentinel := filepath.Join(victim, "sentinel.txt")
	if err := os.WriteFile(sentinel, []byte("keep"), 0o600); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(parent, ".nynu-backup-123.partial-")
	if err := os.Symlink(victim, link); err != nil {
		t.Skipf("symlinks unavailable on this platform: %v", err)
	}
	removeOwnedStage(link, parent, ".nynu-backup-")
	if _, err := os.Lstat(link); err != nil {
		t.Fatalf("symlink should not be removed: %v", err)
	}
	if _, err := os.Stat(sentinel); err != nil {
		t.Fatalf("symlink target was affected: %v", err)
	}
}
