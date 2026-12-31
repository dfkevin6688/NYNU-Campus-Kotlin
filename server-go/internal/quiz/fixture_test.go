package quiz

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

type testCourse struct {
	id   string
	body []byte
}

func singleQuestion(id, stem string) map[string]any {
	return map[string]any{
		"id": id, "type": "single", "chapter": "第一章", "no": 1, "stem": stem,
		"explanation": "", "note": "",
		"options": [][]string{{"A", "甲"}, {"B", "乙"}}, "answer": "A", "blanks": nil,
	}
}

func judgmentQuestion(id, stem, answer string) map[string]any {
	return map[string]any{
		"id": id, "type": "judgment", "chapter": "第一章", "no": 2, "stem": stem,
		"explanation": "解析", "note": "",
		"options": [][]string{{"A", "正确"}, {"B", "错误"}}, "answer": answer, "blanks": nil,
	}
}

func fillQuestion(id, stem string, blanks ...string) map[string]any {
	gap := append([]string(nil), blanks...)
	return map[string]any{
		"id": id, "type": "fill", "chapter": "第一章", "no": 3, "stem": stem,
		"explanation": "", "note": "", "options": nil, "answer": gap[0], "blanks": [][]string{gap},
	}
}

func bookBody(courseID string, questions ...map[string]any) []byte {
	if questions == nil {
		questions = []map[string]any{}
	}
	body, err := json.Marshal(map[string]any{
		"schemaVersion": 1, "courseId": courseID, "course": "课程" + courseID, "questions": questions,
	})
	if err != nil {
		panic(err)
	}
	return body
}

func defaultCourse(id string) testCourse {
	return testCourse{id: id, body: bookBody(id,
		singleQuestion(id+"-0001", "题干一"), judgmentQuestion(id+"-0002", "题干二", "对"))}
}

// writePackDir writes a valid flat source pack (manifest + course files) whose
// catalog entries, digests, counts and totals are derived from the bodies.
func writePackDir(t *testing.T, dir, version string, courses ...testCourse) {
	t.Helper()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	entries := make([]map[string]any, 0, len(courses))
	totals := map[string]int{"total": 0, "single": 0, "multiple": 0, "judgment": 0, "fill": 0}
	for i, c := range courses {
		var parsed struct {
			Questions []question `json:"questions"`
		}
		if err := json.Unmarshal(c.body, &parsed); err != nil {
			t.Fatalf("test course %s body: %v", c.id, err)
		}
		counts := map[string]int{}
		for _, q := range parsed.Questions {
			counts[q.Type]++
			totals[q.Type]++
		}
		totals["total"] += len(parsed.Questions)
		entries = append(entries, map[string]any{
			"id": c.id, "title": "课程" + c.id, "shortName": c.id, "order": i + 1,
			"counts": counts, "questions": len(parsed.Questions),
			"file": c.id + ".json", "sha256": sha256Hex(c.body), "bytes": len(c.body),
		})
		if err := os.WriteFile(filepath.Join(dir, c.id+".json"), c.body, 0o644); err != nil {
			t.Fatal(err)
		}
	}
	manifestBytes, err := json.Marshal(map[string]any{
		"schemaVersion": 1, "version": version, "totals": totals, "courses": entries,
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, manifestFileName), manifestBytes, 0o644); err != nil {
		t.Fatal(err)
	}
}

func readJSONFile(t *testing.T, path string) map[string]any {
	t.Helper()
	body, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var out map[string]any
	if err := json.Unmarshal(body, &out); err != nil {
		t.Fatalf("%s: %v", path, err)
	}
	return out
}

func writeJSONFile(t *testing.T, path string, value any) {
	t.Helper()
	body, err := json.Marshal(value)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, body, 0o644); err != nil {
		t.Fatal(err)
	}
}

// publishFixture creates a root with one published and activated release.
func publishFixture(t *testing.T, version string) (root string, courses []testCourse) {
	t.Helper()
	root = t.TempDir()
	courses = []testCourse{defaultCourse("c1")}
	source := filepath.Join(t.TempDir(), "src")
	writePackDir(t, source, version, courses...)
	if _, err := PublishPack(root, source, true); err != nil {
		t.Fatalf("PublishPack: %v", err)
	}
	return root, courses
}
