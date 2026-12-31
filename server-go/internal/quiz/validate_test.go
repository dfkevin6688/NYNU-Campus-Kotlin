package quiz

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestValidatePackSummarizesCoursesAndTotals(t *testing.T) {
	dir := t.TempDir()
	writePackDir(t, dir, "v1",
		defaultCourse("c1"),
		testCourse{id: "c2", body: bookBody("c2", fillQuestion("c2-0001", "（）是关键", "新时代"))},
	)
	summary, err := ValidatePack(dir)
	if err != nil {
		t.Fatalf("ValidatePack: %v", err)
	}
	if summary.Version != "v1" || summary.Total != 3 {
		t.Fatalf("summary = %+v", summary)
	}
	if summary.ByType["single"] != 1 || summary.ByType["judgment"] != 1 || summary.ByType["fill"] != 1 {
		t.Fatalf("by type = %v", summary.ByType)
	}
	if summary.WithExplanation != 1 {
		t.Fatalf("withExplanation = %d, want 1", summary.WithExplanation)
	}
	if len(summary.Courses) != 2 || summary.Courses[0].ID != "c1" || summary.Courses[0].Questions != 2 {
		t.Fatalf("courses = %+v", summary.Courses)
	}
}

func TestValidatePackRejectsBrokenPacks(t *testing.T) {
	cases := map[string]func(t *testing.T, dir string){
		"missing manifest": func(t *testing.T, dir string) {
			_ = os.Remove(filepath.Join(dir, manifestFileName))
		},
		"malformed manifest": func(t *testing.T, dir string) {
			_ = os.WriteFile(filepath.Join(dir, manifestFileName), []byte("{"), 0o644)
		},
		"invalid version name": func(t *testing.T, dir string) {
			editManifest(t, dir, func(m map[string]any) { m["version"] = "bad/version" })
		},
		"duplicate course id": func(t *testing.T, dir string) {
			editManifest(t, dir, func(m map[string]any) {
				courses := m["courses"].([]any)
				m["courses"] = append(courses, courses[0])
			})
		},
		"totals mismatch": func(t *testing.T, dir string) {
			editManifest(t, dir, func(m map[string]any) {
				m["totals"].(map[string]any)["total"] = float64(99)
			})
		},
		"counts sum differs from questions": func(t *testing.T, dir string) {
			editManifest(t, dir, func(m map[string]any) {
				first := m["courses"].([]any)[0].(map[string]any)
				first["counts"].(map[string]any)["single"] = float64(5)
			})
		},
		"type counts differ from pack": func(t *testing.T, dir string) {
			editManifest(t, dir, func(m map[string]any) {
				first := m["courses"].([]any)[0].(map[string]any)
				first["counts"] = map[string]any{"single": 1, "multiple": 1}
			})
		},
		"question count differs from pack": func(t *testing.T, dir string) {
			editManifest(t, dir, func(m map[string]any) {
				first := m["courses"].([]any)[0].(map[string]any)
				first["questions"] = 3
				first["counts"].(map[string]any)["single"] = first["counts"].(map[string]any)["single"].(float64) + 1
			})
		},
		"declared bytes differ": func(t *testing.T, dir string) {
			editManifest(t, dir, func(m map[string]any) {
				first := m["courses"].([]any)[0].(map[string]any)
				first["bytes"] = first["bytes"].(float64) + 1
			})
		},
		"digest mismatch": func(t *testing.T, dir string) {
			_ = os.WriteFile(filepath.Join(dir, "c1.json"), bookBody("c1", singleQuestion("c1-0001", "被篡改")), 0o644)
		},
		"missing course file": func(t *testing.T, dir string) {
			_ = os.Remove(filepath.Join(dir, "c1.json"))
		},
		"malformed course file": func(t *testing.T, dir string) {
			_ = os.WriteFile(filepath.Join(dir, "c1.json"), []byte("{"), 0o644)
		},
	}
	questions := map[string]map[string]any{
		"duplicate question id": func() map[string]any {
			return singleQuestion("c1-0001", "题干一")
		}(),
		"unknown question type": func() map[string]any {
			q := singleQuestion("c1-0001", "题干一")
			q["type"] = "essay"
			return q
		}(),
		"single answer outside options": func() map[string]any {
			q := singleQuestion("c1-0001", "题干一")
			q["answer"] = "D"
			return q
		}(),
		"multiple answer repeats option": func() map[string]any {
			q := singleQuestion("c1-0001", "题干一")
			q["type"] = "multiple"
			q["answer"] = "AA"
			return q
		}(),
		"judgment answer wording": func() map[string]any {
			return judgmentQuestion("c1-0001", "题干一", "正确")
		}(),
		"fill without blanks": func() map[string]any {
			q := singleQuestion("c1-0001", "（）")
			q["type"] = "fill"
			q["options"] = nil
			q["blanks"] = [][]string{}
			return q
		}(),
		"fill with empty accepted answer": func() map[string]any {
			q := singleQuestion("c1-0001", "（）")
			q["type"] = "fill"
			q["options"] = nil
			q["answer"] = "甲"
			q["blanks"] = [][]string{{""}}
			return q
		}(),
		"duplicate option key": func() map[string]any {
			q := singleQuestion("c1-0001", "题干一")
			q["options"] = [][]string{{"A", "甲"}, {"A", "乙"}}
			return q
		}(),
		"empty stem": func() map[string]any {
			return singleQuestion("c1-0001", "  ")
		}(),
		"empty chapter": func() map[string]any {
			q := singleQuestion("c1-0001", "题干一")
			q["chapter"] = ""
			return q
		}(),
		"non-positive number": func() map[string]any {
			q := singleQuestion("c1-0001", "题干一")
			q["no"] = 0
			return q
		}(),
	}
	for name, bad := range questions {
		name, bad := name, bad
		cases[name] = func(t *testing.T, dir string) {
			body := bookBody("c1", singleQuestion("c1-0001", "题干一"), bad)
			writePackDir(t, dir, "v1", testCourse{id: "c1", body: body})
		}
	}
	for name, breakIt := range cases {
		t.Run(name, func(t *testing.T) {
			dir := t.TempDir()
			writePackDir(t, dir, "v1", defaultCourse("c1"))
			breakIt(t, dir)
			if _, err := ValidatePack(dir); err == nil {
				t.Fatalf("ValidatePack accepted a broken pack")
			}
		})
	}
}

func TestDuplicateQuestionIDIsReportedWithLocation(t *testing.T) {
	dir := t.TempDir()
	body := bookBody("c1", singleQuestion("c1-0001", "第一题"), singleQuestion("c1-0001", "重复编号"))
	writePackDir(t, dir, "v1", testCourse{id: "c1", body: body})
	_, err := ValidatePack(dir)
	if err == nil || !strings.Contains(err.Error(), "c1") || !strings.Contains(err.Error(), "duplicate question id") {
		t.Fatalf("error = %v, want course/question location", err)
	}
}

func editManifest(t *testing.T, dir string, mutate func(map[string]any)) {
	t.Helper()
	m := readJSONFile(t, filepath.Join(dir, manifestFileName))
	mutate(m)
	writeJSONFile(t, filepath.Join(dir, manifestFileName), m)
}
