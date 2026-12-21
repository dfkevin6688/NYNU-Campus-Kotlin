package backup

import (
	"os"
	"path/filepath"
	"reflect"
	"testing"
)

func TestPruneKeepsNewestAndIgnoresUnrelated(t *testing.T) {
	root := t.TempDir()
	names := []string{
		"backup-20261201-010101", "backup-20261202-010101", "backup-20261203-010101",
		"backup-20261203-010101-1", "backup-20261204-010101",
	}
	for _, n := range names {
		if err := os.MkdirAll(filepath.Join(root, n), 0o750); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(root, n, "x"), []byte("x"), 0o640); err != nil {
			t.Fatal(err)
		}
	}
	// Unrelated entries must never be removed.
	for _, n := range []string{"notes", "backup-20260101-000000.partial", "payment-20260101-000000"} {
		if err := os.MkdirAll(filepath.Join(root, n), 0o750); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.WriteFile(filepath.Join(root, "latest.txt"), []byte("backup-20261204-010101\n"), 0o640); err != nil {
		t.Fatal(err)
	}
	removed, err := Prune(root, 2)
	if err != nil {
		t.Fatalf("prune: %v", err)
	}
	want := []string{"backup-20261203-010101", "backup-20261202-010101", "backup-20261201-010101"}
	if !reflect.DeepEqual(removed, want) {
		t.Fatalf("removed = %v, want %v", removed, want)
	}
	for _, n := range []string{"backup-20261203-010101-1", "backup-20261204-010101", "latest.txt", "notes", "backup-20260101-000000.partial", "payment-20260101-000000"} {
		if _, err := os.Lstat(filepath.Join(root, n)); err != nil {
			t.Fatalf("%s should remain: %v", n, err)
		}
	}
	if _, err := Prune(root, 0); err == nil {
		t.Fatal("keep=0 should be rejected")
	}
	if _, err := Prune("/", 2); err == nil {
		t.Fatal("root dir should be rejected")
	}
}
