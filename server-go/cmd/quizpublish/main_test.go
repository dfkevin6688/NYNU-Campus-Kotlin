package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func writeCLIPack(t *testing.T, version, stem string) string {
	t.Helper()
	dir := filepath.Join(t.TempDir(), "pack-"+version)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	book, _ := json.Marshal(map[string]any{
		"schemaVersion": 1, "courseId": "c1",
		"questions": []map[string]any{{
			"id": "C1-0001", "type": "single", "chapter": "第一章", "no": 1, "stem": stem,
			"options": [][]string{{"A", "甲"}, {"B", "乙"}}, "answer": "A", "blanks": nil,
		}},
	})
	sum := sha256.Sum256(book)
	manifest, _ := json.Marshal(map[string]any{
		"schemaVersion": 1, "version": version,
		"courses": []map[string]any{{
			"id": "c1", "title": "课程一", "shortName": "一", "order": 1,
			"counts": map[string]int{"single": 1}, "questions": 1,
			"file": "c1.json", "sha256": hex.EncodeToString(sum[:]), "bytes": len(book),
		}},
	})
	if err := os.WriteFile(filepath.Join(dir, "manifest.json"), manifest, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "c1.json"), book, 0o644); err != nil {
		t.Fatal(err)
	}
	return dir
}

func runCLI(args ...string) (int, string, string) {
	var out, errOut bytes.Buffer
	code := run(args, &out, &errOut)
	return code, out.String(), errOut.String()
}

func TestCLIValidatePublishVerifyRollback(t *testing.T) {
	root := filepath.Join(t.TempDir(), "quiz-root")
	v1 := writeCLIPack(t, "v1", "第一版")
	v2 := writeCLIPack(t, "v2", "第二版")

	if code, out, errOut := runCLI("validate", "-source", v1); code != 0 || !strings.Contains(out, "total questions: 1") {
		t.Fatalf("validate => %d out=%q err=%q", code, out, errOut)
	}
	if code, out, _ := runCLI("publish", "-source", v1, "-root", root); code != 0 || !strings.Contains(out, "current -> v1") {
		t.Fatalf("publish v1 => %d out=%q", code, out)
	}
	if code, out, _ := runCLI("publish", "-source", v2, "-root", root); code != 0 || !strings.Contains(out, "current -> v2 (previous: v1)") {
		t.Fatalf("publish v2 => %d out=%q", code, out)
	}
	if code, out, _ := runCLI("status", "-root", root); code != 0 || !strings.Contains(out, "current: v2") || !strings.Contains(out, "* v2") || !strings.Contains(out, "- v1") {
		t.Fatalf("status => %d out=%q", code, out)
	}
	if code, out, errOut := runCLI("verify", "-root", root); code != 0 || !strings.Contains(out, "version: v2") {
		t.Fatalf("verify => %d out=%q err=%q", code, out, errOut)
	}
	if code, out, _ := runCLI("rollback", "-root", root); code != 0 || !strings.Contains(out, "current -> v1") {
		t.Fatalf("rollback => %d out=%q", code, out)
	}
	if code, out, _ := runCLI("activate", "-version", "v2", "-root", root); code != 0 || !strings.Contains(out, "current -> v2 (previous: v1)") {
		t.Fatalf("activate => %d out=%q", code, out)
	}
	// Staging without activation keeps current.
	v3 := writeCLIPack(t, "v3", "第三版")
	if code, out, _ := runCLI("publish", "-source", v3, "-root", root, "-activate=false"); code != 0 || !strings.Contains(out, "staged only") {
		t.Fatalf("stage v3 => %d out=%q", code, out)
	}
	if code, out, _ := runCLI("verify", "-root", root); code != 0 || !strings.Contains(out, "version: v2") {
		t.Fatalf("verify after staging => %d out=%q", code, out)
	}
}

func TestCLIReportsErrorsWithNonZeroExit(t *testing.T) {
	root := filepath.Join(t.TempDir(), "quiz-root")
	if code, _, errOut := runCLI("publish", "-source", filepath.Join(t.TempDir(), "missing"), "-root", root); code == 0 || !strings.Contains(errOut, "invalid quiz pack") {
		t.Fatalf("publish missing source => %d err=%q", code, errOut)
	}
	if code, _, errOut := runCLI("rollback", "-root", root); code == 0 || errOut == "" {
		t.Fatalf("rollback empty root => %d err=%q", code, errOut)
	}
	if code, _, _ := runCLI("nonsense"); code != 2 {
		t.Fatalf("unknown command exit = %d, want 2", code)
	}
	if code, _, _ := runCLI("validate"); code == 0 {
		t.Fatalf("validate without -source must fail")
	}
}
