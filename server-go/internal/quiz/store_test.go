package quiz

import (
	"bytes"
	"compress/gzip"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

func gunzip(t *testing.T, body []byte) []byte {
	t.Helper()
	zr, err := gzip.NewReader(bytes.NewReader(body))
	if err != nil {
		t.Fatalf("gzip reader: %v", err)
	}
	defer zr.Close()
	out, err := io.ReadAll(zr)
	if err != nil {
		t.Fatalf("gunzip: %v", err)
	}
	return out
}

func TestCatalogServesActiveManifestWithDigestETags(t *testing.T) {
	root, _ := publishFixture(t, "v1")
	store := NewStore(root)
	want, err := os.ReadFile(filepath.Join(releaseDir(root, "v1"), manifestFileName))
	if err != nil {
		t.Fatal(err)
	}
	doc, err := store.Catalog()
	if err != nil {
		t.Fatalf("Catalog: %v", err)
	}
	sum := sha256Hex(want)
	if string(doc.Identity.Body) != string(want) {
		t.Fatalf("catalog body differs from active release manifest")
	}
	if doc.Identity.ETag != `"`+sum+`"` || doc.Gzip.ETag != `"`+sum+`-gzip"` {
		t.Fatalf("catalog ETags = %s / %s", doc.Identity.ETag, doc.Gzip.ETag)
	}
	if string(gunzip(t, doc.Gzip.Body)) != string(want) {
		t.Fatalf("catalog gzip body does not decompress to the manifest")
	}
	if len(doc.Gzip.Body) >= len(want) {
		t.Fatalf("gzip body (%d) is not smaller than identity (%d)", len(doc.Gzip.Body), len(want))
	}
}

func TestBookIsServedFromTheSameReleaseAsTheCatalog(t *testing.T) {
	root, courses := publishFixture(t, "v1")
	doc, err := NewStore(root).Book("c1")
	if err != nil {
		t.Fatalf("Book: %v", err)
	}
	if string(doc.Identity.Body) != string(courses[0].body) {
		t.Fatalf("book body differs from published pack")
	}
	sum := sha256Hex(courses[0].body)
	if doc.Identity.ETag != `"`+sum+`"` || doc.Gzip.ETag != `"`+sum+`-gzip"` {
		t.Fatalf("book ETags = %s / %s", doc.Identity.ETag, doc.Gzip.ETag)
	}
	if string(gunzip(t, doc.Gzip.Body)) != string(courses[0].body) {
		t.Fatalf("book gzip body does not decompress to the pack")
	}
}

func TestCatalogUnavailableWithoutUsablePointerOrRelease(t *testing.T) {
	root, _ := publishFixture(t, "v1")
	cases := map[string]func(string){
		"missing pointer": func(r string) { _ = os.Remove(filepath.Join(r, currentPointer)) },
		"empty pointer":   func(r string) { _ = os.WriteFile(filepath.Join(r, currentPointer), []byte("\n"), 0o644) },
		"invalid pointer": func(r string) { _ = os.WriteFile(filepath.Join(r, currentPointer), []byte("../escape\n"), 0o644) },
		"dangling pointer": func(r string) {
			_ = os.WriteFile(filepath.Join(r, currentPointer), []byte("v9\n"), 0o644)
		},
		"invalid manifest": func(r string) {
			_ = os.WriteFile(filepath.Join(releaseDir(r, "v1"), manifestFileName), []byte("{"), 0o644)
		},
	}
	for name, breakIt := range cases {
		t.Run(name, func(t *testing.T) {
			rootCopy := t.TempDir()
			copyTree(t, root, rootCopy)
			breakIt(rootCopy)
			store := NewStore(rootCopy)
			if _, err := store.Catalog(); !errors.Is(err, ErrCatalogUnavailable) {
				t.Fatalf("Catalog error = %v, want ErrCatalogUnavailable", err)
			}
			if _, err := store.Book("c1"); !errors.Is(err, ErrCatalogUnavailable) && !errors.Is(err, ErrBookUnavailable) {
				t.Fatalf("Book error = %v, want unavailable", err)
			}
		})
	}
	if _, err := NewStore("").Catalog(); !errors.Is(err, ErrCatalogUnavailable) {
		t.Fatalf("unconfigured store error = %v", err)
	}
}

func copyTree(t *testing.T, src, dst string) {
	t.Helper()
	err := filepath.Walk(src, func(path string, info os.FileInfo, err error) error {
		if err != nil {
			return err
		}
		rel, _ := filepath.Rel(src, path)
		if rel == "." {
			return nil
		}
		target := filepath.Join(dst, rel)
		if info.IsDir() {
			return os.MkdirAll(target, 0o755)
		}
		body, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		return os.WriteFile(target, body, 0o644)
	})
	if err != nil {
		t.Fatal(err)
	}
}

func TestBookRejectsUnknownOrInvalidCourse(t *testing.T) {
	root, _ := publishFixture(t, "v1")
	store := NewStore(root)
	for _, id := range []string{"missing", "", "../c1", "c1/extra", "c1.json", strings.Repeat("a", 65)} {
		if _, err := store.Book(id); !errors.Is(err, ErrCourseNotFound) {
			t.Fatalf("Book(%q) error = %v, want ErrCourseNotFound", id, err)
		}
	}
}

func TestBookUnavailableWhenPackIsMissingTamperedOrInvalid(t *testing.T) {
	root, _ := publishFixture(t, "v1")
	release := releaseDir(root, "v1")
	bookPath := filepath.Join(release, "c1.json")

	if err := os.Remove(bookPath); err != nil {
		t.Fatal(err)
	}
	if _, err := NewStore(root).Book("c1"); !errors.Is(err, ErrBookUnavailable) {
		t.Fatalf("missing file error = %v, want ErrBookUnavailable", err)
	}

	if err := os.WriteFile(bookPath, bookBody("c1", singleQuestion("c1-0001", "被篡改的题干")), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := NewStore(root).Book("c1"); !errors.Is(err, ErrBookUnavailable) {
		t.Fatalf("digest mismatch error = %v, want ErrBookUnavailable", err)
	}

	// Rewrite the release with a self-consistent manifest whose pack is
	// semantically invalid: only deep validation rejects it.
	badQ := singleQuestion("c1-0001", "题干一")
	badQ["answer"] = "D"
	badBody := bookBody("c1", badQ, judgmentQuestion("c1-0002", "题干二", "对"))
	writePackDir(t, release, "v1", testCourse{id: "c1", body: badBody})
	if _, err := NewStore(root).Book("c1"); !errors.Is(err, ErrBookUnavailable) {
		t.Fatalf("invalid answer error = %v, want ErrBookUnavailable", err)
	}
}

func TestVersionSwitchServesNewReleaseWithoutStaleCache(t *testing.T) {
	root, _ := publishFixture(t, "v1")
	store := NewStore(root)
	first, err := store.Book("c1")
	if err != nil {
		t.Fatalf("v1 Book: %v", err)
	}

	v2 := testCourse{id: "c1", body: bookBody("c1",
		singleQuestion("c1-0001", "新版题干"), judgmentQuestion("c1-0002", "新版判断题", "错"))}
	source := filepath.Join(t.TempDir(), "v2")
	writePackDir(t, source, "v2", v2)
	if _, err := PublishPack(root, source, true); err != nil {
		t.Fatalf("publish v2: %v", err)
	}

	cat, err := store.Catalog()
	if err != nil {
		t.Fatalf("v2 Catalog: %v", err)
	}
	if !strings.Contains(string(cat.Identity.Body), `"version":"v2"`) {
		t.Fatalf("catalog still serves a stale version")
	}
	second, err := store.Book("c1")
	if err != nil {
		t.Fatalf("v2 Book: %v", err)
	}
	if string(second.Identity.Body) != string(v2.body) || second.Identity.ETag == first.Identity.ETag {
		t.Fatalf("book cache was not replaced after version switch")
	}

	// Missing pointer must not fall back to the previously cached release.
	_ = os.Remove(filepath.Join(root, currentPointer))
	if _, err := store.Catalog(); !errors.Is(err, ErrCatalogUnavailable) {
		t.Fatalf("catalog after pointer removal = %v, want ErrCatalogUnavailable", err)
	}
}

func TestPinnedBookStaysConsistentAcrossReleaseSwitches(t *testing.T) {
	root, _ := publishFixture(t, "v1")
	stage := func(version, stem string) {
		source := filepath.Join(t.TempDir(), version)
		body := bookBody("c1", singleQuestion("c1-0001", stem), judgmentQuestion("c1-0002", stem+"判断", "对"))
		writePackDir(t, source, version, testCourse{id: "c1", body: body})
		if _, err := PublishPack(root, source, false); err != nil {
			t.Fatalf("stage %s: %v", version, err)
		}
	}
	stage("v2", "第二版题干")
	stage("v3", "第三版题干")

	store := NewStore(root)
	errCh := make(chan error, 1)
	stop := make(chan struct{})
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				select {
				case <-stop:
					return
				default:
				}
				cat, err := store.Catalog()
				if err != nil {
					reportOnce(errCh, err)
					return
				}
				m, err := parseManifest(cat.Identity.Body)
				if err != nil {
					reportOnce(errCh, err)
					return
				}
				wantSHA, err := entrySHA(cat.Identity.Body, "c1")
				if err != nil {
					reportOnce(errCh, err)
					return
				}
				doc, err := store.BookAt("c1", m.Version)
				if err != nil {
					reportOnce(errCh, err)
					return
				}
				if got := sha256Hex(doc.Identity.Body); got != wantSHA {
					reportOnce(errCh, errors.New("pinned book digest does not match the catalog version it was requested with"))
					return
				}
			}
		}()
	}
	for _, version := range []string{"v2", "v3", "v2", "v1"} {
		if err := ActivateRelease(root, version); err != nil {
			t.Fatalf("activate %s: %v", version, err)
		}
	}
	close(stop)
	wg.Wait()
	select {
	case err := <-errCh:
		t.Fatalf("inconsistent pinned read during switch: %v", err)
	default:
	}
}

func reportOnce(ch chan<- error, err error) {
	select {
	case ch <- err:
	default:
	}
}

func entrySHA(manifestBody []byte, id string) (string, error) {
	m, err := parseManifest(manifestBody)
	if err != nil {
		return "", err
	}
	for _, e := range m.Courses {
		if e.ID == id {
			return e.SHA256, nil
		}
	}
	return "", errors.New("course " + id + " not in manifest")
}
