package quiz

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func sourcePack(t *testing.T, version, stem string) string {
	t.Helper()
	dir := filepath.Join(t.TempDir(), "src-"+version)
	body := bookBody("c1", singleQuestion("c1-0001", stem), judgmentQuestion("c1-0002", stem+"判断", "对"))
	writePackDir(t, dir, version, testCourse{id: "c1", body: body})
	return dir
}

func TestPublishStagesCompleteReleaseThenActivates(t *testing.T) {
	root := t.TempDir()
	summary, err := PublishPack(root, sourcePack(t, "v1", "第一版"), true)
	if err != nil {
		t.Fatalf("PublishPack: %v", err)
	}
	if summary.Version != "v1" || summary.Total != 2 {
		t.Fatalf("summary = %+v", summary)
	}
	status, err := Inspect(root)
	if err != nil {
		t.Fatalf("Inspect: %v", err)
	}
	if status.Current != "v1" || status.Previous != "" || len(status.Releases) != 1 || status.Releases[0] != "v1" {
		t.Fatalf("status = %+v", status)
	}
	for _, name := range []string{manifestFileName, "c1.json"} {
		if _, err := os.Stat(filepath.Join(releaseDir(root, "v1"), name)); err != nil {
			t.Fatalf("release file %s missing: %v", name, err)
		}
	}
	entries, _ := os.ReadDir(filepath.Join(root, releasesDirName))
	for _, item := range entries {
		if strings.HasPrefix(item.Name(), stagingPrefix) {
			t.Fatalf("staging directory left behind: %s", item.Name())
		}
	}
	active, err := VerifyActive(root)
	if err != nil || active.Version != "v1" || active.Total != 2 {
		t.Fatalf("VerifyActive = %+v, %v", active, err)
	}
}

func TestPublishWithoutActivateKeepsServingOldRelease(t *testing.T) {
	root := t.TempDir()
	if _, err := PublishPack(root, sourcePack(t, "v1", "第一版"), true); err != nil {
		t.Fatal(err)
	}
	if _, err := PublishPack(root, sourcePack(t, "v2", "第二版"), false); err != nil {
		t.Fatalf("stage v2: %v", err)
	}
	store := NewStore(root)
	doc, err := store.Book("c1")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(doc.Identity.Body), "第一版") {
		t.Fatalf("current release changed although activate=false")
	}
	status, _ := Inspect(root)
	if status.Current != "v1" || len(status.Releases) != 2 {
		t.Fatalf("status = %+v", status)
	}
	if err := ActivateRelease(root, "v2"); err != nil {
		t.Fatalf("ActivateRelease: %v", err)
	}
	doc, err = store.Book("c1")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(doc.Identity.Body), "第二版") {
		t.Fatalf("store did not pick up activated v2")
	}
	status, _ = Inspect(root)
	if status.Current != "v2" || status.Previous != "v1" {
		t.Fatalf("status after activate = %+v", status)
	}
}

func TestPublishInvalidSourceLeavesRootUntouched(t *testing.T) {
	root := t.TempDir()
	if _, err := PublishPack(root, sourcePack(t, "v1", "第一版"), true); err != nil {
		t.Fatal(err)
	}
	broken := sourcePack(t, "v2", "第二版")
	if err := os.Remove(filepath.Join(broken, "c1.json")); err != nil {
		t.Fatal(err)
	}
	if _, err := PublishPack(root, broken, true); !errors.Is(err, ErrInvalidPack) {
		t.Fatalf("PublishPack error = %v, want ErrInvalidPack", err)
	}
	status, _ := Inspect(root)
	if status.Current != "v1" || len(status.Releases) != 1 {
		t.Fatalf("root changed by failed publish: %+v", status)
	}
	if _, err := os.Stat(releaseDir(root, "v2")); !errNotExist(err) {
		t.Fatalf("broken release directory was created")
	}

	freshRoot := t.TempDir()
	if _, err := PublishPack(freshRoot, broken, true); !errors.Is(err, ErrInvalidPack) {
		t.Fatalf("fresh PublishPack error = %v, want ErrInvalidPack", err)
	}
	fresh, _ := Inspect(freshRoot)
	if fresh.Current != "" || len(fresh.Releases) != 0 {
		t.Fatalf("fresh root changed by failed publish: %+v", fresh)
	}
}

func TestPublishSameVersionIsIdempotentOnlyForIdenticalContent(t *testing.T) {
	root := t.TempDir()
	src := sourcePack(t, "v1", "第一版")
	if _, err := PublishPack(root, src, true); err != nil {
		t.Fatal(err)
	}
	if _, err := PublishPack(root, src, true); err != nil {
		t.Fatalf("republishing identical pack must succeed: %v", err)
	}
	conflict := sourcePack(t, "v1", "内容不同但版本相同")
	if _, err := PublishPack(root, conflict, true); !errors.Is(err, ErrReleaseConflict) {
		t.Fatalf("conflicting publish error = %v, want ErrReleaseConflict", err)
	}
	doc, err := NewStore(root).Book("c1")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(doc.Identity.Body), "第一版") {
		t.Fatalf("stored release was overwritten by conflicting publish")
	}
}

func TestActivateRejectsMissingOrCorruptRelease(t *testing.T) {
	root := t.TempDir()
	if _, err := PublishPack(root, sourcePack(t, "v1", "第一版"), true); err != nil {
		t.Fatal(err)
	}
	if err := ActivateRelease(root, "missing"); !errors.Is(err, ErrReleaseNotFound) {
		t.Fatalf("missing release error = %v, want ErrReleaseNotFound", err)
	}
	if err := ActivateRelease(root, "../v1"); !errors.Is(err, ErrReleaseNotFound) {
		t.Fatalf("invalid version error = %v, want ErrReleaseNotFound", err)
	}
	corrupt := releaseDir(root, "v2")
	if err := os.MkdirAll(corrupt, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(corrupt, manifestFileName), []byte("{"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := ActivateRelease(root, "v2"); !errors.Is(err, ErrInvalidPack) {
		t.Fatalf("corrupt release error = %v, want ErrInvalidPack", err)
	}
	status, _ := Inspect(root)
	if status.Current != "v1" {
		t.Fatalf("current changed to an invalid release: %+v", status)
	}
}

func TestRollbackTogglesPreviousAndAcceptsExplicitTarget(t *testing.T) {
	root := t.TempDir()
	for _, version := range []string{"v1", "v2"} {
		if _, err := PublishPack(root, sourcePack(t, version, version+"题干"), true); err != nil {
			t.Fatal(err)
		}
	}
	status, _ := Inspect(root)
	if status.Current != "v2" || status.Previous != "v1" {
		t.Fatalf("status = %+v", status)
	}

	got, err := Rollback(root, "")
	if err != nil || got != "v1" {
		t.Fatalf("rollback previous = %q, %v", got, err)
	}
	status, _ = Inspect(root)
	if status.Current != "v1" || status.Previous != "v2" {
		t.Fatalf("status after rollback = %+v", status)
	}
	doc, err := NewStore(root).Book("c1")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(doc.Identity.Body), "v1题干") {
		t.Fatalf("store still serves old release after rollback")
	}

	got, err = Rollback(root, "")
	if err != nil || got != "v2" {
		t.Fatalf("second rollback = %q, %v", got, err)
	}
	got, err = Rollback(root, "v1")
	if err != nil || got != "v1" {
		t.Fatalf("explicit rollback = %q, %v", got, err)
	}
	if _, err := Rollback(root, "v1"); !errors.Is(err, ErrAlreadyActive) {
		t.Fatalf("rollback to current error = %v, want ErrAlreadyActive", err)
	}
}

func TestRollbackWithoutTargetOrValidReleaseChangesNothing(t *testing.T) {
	empty := t.TempDir()
	if _, err := Rollback(empty, ""); !errors.Is(err, ErrCatalogUnavailable) {
		t.Fatalf("rollback without current error = %v, want ErrCatalogUnavailable", err)
	}
	root := t.TempDir()
	if _, err := PublishPack(root, sourcePack(t, "v1", "第一版"), true); err != nil {
		t.Fatal(err)
	}
	if _, err := Rollback(root, ""); !errors.Is(err, ErrNoRollbackTarget) {
		t.Fatalf("rollback without previous error = %v, want ErrNoRollbackTarget", err)
	}
	if _, err := Rollback(root, "missing"); !errors.Is(err, ErrReleaseNotFound) {
		t.Fatalf("rollback to missing error = %v, want ErrReleaseNotFound", err)
	}
	corrupt := releaseDir(root, "v2")
	if err := os.MkdirAll(corrupt, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(corrupt, manifestFileName), []byte("{}"), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := Rollback(root, "v2"); !errors.Is(err, ErrInvalidPack) {
		t.Fatalf("rollback to corrupt release error = %v, want ErrInvalidPack", err)
	}
	status, _ := Inspect(root)
	if status.Current != "v1" {
		t.Fatalf("failed rollback changed current: %+v", status)
	}
}

func TestInspectAndVerifyOnEmptyRoot(t *testing.T) {
	root := filepath.Join(t.TempDir(), "not-created")
	status, err := Inspect(root)
	if err != nil {
		t.Fatalf("Inspect: %v", err)
	}
	if status.Current != "" || status.Previous != "" || len(status.Releases) != 0 {
		t.Fatalf("empty root status = %+v", status)
	}
	if _, err := VerifyActive(root); !errors.Is(err, ErrCatalogUnavailable) {
		t.Fatalf("VerifyActive error = %v, want ErrCatalogUnavailable", err)
	}
}
