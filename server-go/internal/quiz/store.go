// Package quiz distributes read-only quiz question packs: a catalog
// (manifest.json) and one JSON pack per course, produced by
// scripts/quiz/import_quiz_bank.py and published as immutable releases by the
// quizpublish command. Store owns validation, version binding and caching;
// HTTP concerns live in internal/httpapi.
package quiz

import (
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"sync"
)

var (
	// ErrCatalogUnavailable means no usable catalog is currently published
	// (directory unconfigured, pointer missing, release manifest missing/invalid).
	ErrCatalogUnavailable = errors.New("quiz catalog unavailable")
	// ErrCourseNotFound means the requested course is not in the published catalog.
	ErrCourseNotFound = errors.New("quiz course not found")
	// ErrBookUnavailable means the course is listed but its pack is missing,
	// does not match the catalog digest or is malformed.
	ErrBookUnavailable = errors.New("quiz book unavailable")
)

type catalogState struct {
	doc     Document
	entries map[string]entry
	modTime int64
	size    int64
}

type bookState struct {
	doc     Document
	modTime int64
	size    int64
}

// Store serves the currently active release under root. It is safe for
// concurrent use. The current pointer and files are re-checked on each call,
// so publishing or rolling back takes effect without a restart.
type Store struct {
	root string

	mu            sync.Mutex
	activeVersion string
	active        *catalogState
	books         map[string]*bookState // keyed by course ID, valid for activeVersion only
}

// NewStore returns a store rooted at dir. An empty or missing directory is not
// an error at construction time; requests then report ErrCatalogUnavailable.
func NewStore(dir string) *Store {
	return &Store{root: dir, books: map[string]*bookState{}}
}

// Catalog returns the active release's manifest bytes as a document.
func (s *Store) Catalog() (Document, error) {
	_, cat, err := s.activeCatalog()
	if err != nil {
		return Document{}, err
	}
	return cat.doc, nil
}

// Book returns the pack for courseID from the same release the catalog came
// from. The pack must match the digest recorded in that release's manifest.
func (s *Store) Book(courseID string) (Document, error) {
	if !courseIDPattern.MatchString(courseID) {
		return Document{}, ErrCourseNotFound
	}
	version, cat, err := s.activeCatalog()
	if err != nil {
		return Document{}, err
	}
	entry, ok := cat.entries[courseID]
	if !ok {
		return Document{}, ErrCourseNotFound
	}
	path := filepath.Join(releaseDir(s.root, version), courseID+".json")
	info, err := os.Stat(path)
	if err != nil {
		return Document{}, fmt.Errorf("%w: %v", ErrBookUnavailable, err)
	}
	if cached := s.cachedBook(courseID, entry, info); cached != nil {
		return *cached, nil
	}
	body, err := readLimited(path, maxBookBytes)
	if err != nil {
		return Document{}, fmt.Errorf("%w: %v", ErrBookUnavailable, err)
	}
	if _, err := validateBook(courseID, entry, body, sha256Hex(body)); err != nil {
		return Document{}, fmt.Errorf("%w: %v", ErrBookUnavailable, err)
	}
	doc := newDocument(body)
	s.rememberBook(version, courseID, doc, info)
	return doc, nil
}

// BookAt serves the pack for courseID from one specific published release.
// Pinning the release version returned by the catalog removes any race with a
// concurrent publish or rollback: catalog(version) and book(version) always
// come from the same immutable release directory.
func (s *Store) BookAt(courseID, version string) (Document, error) {
	if !courseIDPattern.MatchString(courseID) {
		return Document{}, ErrCourseNotFound
	}
	if !versionPattern.MatchString(version) {
		return Document{}, fmt.Errorf("%w: %q", ErrReleaseNotFound, version)
	}
	dir := releaseDir(s.root, version)
	manifestBody, err := readLimited(filepath.Join(dir, manifestFileName), maxCatalogBytes)
	if err != nil {
		return Document{}, fmt.Errorf("%w: %s: %v", ErrReleaseNotFound, version, err)
	}
	m, err := parseManifest(manifestBody)
	if err != nil {
		return Document{}, fmt.Errorf("%w: %s: %v", ErrReleaseNotFound, version, err)
	}
	entry, ok := indexEntries(m)[courseID]
	if !ok {
		return Document{}, ErrCourseNotFound
	}
	body, err := readLimited(filepath.Join(dir, courseID+".json"), maxBookBytes)
	if err != nil {
		return Document{}, fmt.Errorf("%w: %v", ErrBookUnavailable, err)
	}
	if _, err := validateBook(courseID, entry, body, sha256Hex(body)); err != nil {
		return Document{}, fmt.Errorf("%w: %v", ErrBookUnavailable, err)
	}
	return newDocument(body), nil
}

func (s *Store) cachedBook(courseID string, entry entry, info os.FileInfo) *Document {
	s.mu.Lock()
	defer s.mu.Unlock()
	cached := s.books[courseID]
	if cached == nil || cached.modTime != info.ModTime().UnixNano() || cached.size != info.Size() {
		return nil
	}
	if entry.SHA256 != "" && cached.doc.Identity.ETag != quoteETag(entry.SHA256) {
		return nil
	}
	return &cached.doc
}

// rememberBook caches doc only while version is still active, so a request
// racing a version switch cannot poison the next release's cache.
func (s *Store) rememberBook(version, courseID string, doc Document, info os.FileInfo) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.active == nil || s.activeVersion != version {
		return
	}
	if s.books == nil {
		s.books = map[string]*bookState{}
	}
	s.books[courseID] = &bookState{doc: doc, modTime: info.ModTime().UnixNano(), size: info.Size()}
}

func (s *Store) activeCatalog() (string, *catalogState, error) {
	if s.root == "" {
		return "", nil, fmt.Errorf("%w: quiz directory is not configured", ErrCatalogUnavailable)
	}
	version, err := readPointer(s.root, currentPointer)
	if err != nil {
		return "", nil, fmt.Errorf("%w: %v", ErrCatalogUnavailable, err)
	}
	path := filepath.Join(releaseDir(s.root, version), manifestFileName)
	info, err := os.Stat(path)
	if err != nil {
		return "", nil, fmt.Errorf("%w: %v", ErrCatalogUnavailable, err)
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.active != nil && s.activeVersion == version &&
		s.active.modTime == info.ModTime().UnixNano() && s.active.size == info.Size() {
		return version, s.active, nil
	}
	body, err := readLimited(path, maxCatalogBytes)
	if err != nil {
		return "", nil, fmt.Errorf("%w: %v", ErrCatalogUnavailable, err)
	}
	parsed, err := parseManifest(body)
	if err != nil {
		return "", nil, fmt.Errorf("%w: %v", ErrCatalogUnavailable, err)
	}
	state := &catalogState{
		doc:     newDocument(body),
		entries: indexEntries(parsed),
		modTime: info.ModTime().UnixNano(),
		size:    info.Size(),
	}
	s.activeVersion = version
	s.active = state
	s.books = map[string]*bookState{} // release changed: drop previous version's packs
	return version, state, nil
}

func indexEntries(m *manifest) map[string]entry {
	entries := make(map[string]entry, len(m.Courses))
	for _, e := range m.Courses {
		entries[e.ID] = e
	}
	return entries
}

func readLimited(path string, limit int64) ([]byte, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil {
		return nil, err
	}
	if info.Size() > limit {
		return nil, fmt.Errorf("%s exceeds %d bytes", filepath.Base(path), limit)
	}
	body := make([]byte, info.Size())
	if _, err := io.ReadFull(f, body); err != nil {
		return nil, err
	}
	return body, nil
}

// StoreStatus is the operator-facing view of a distribution root.
type StoreStatus struct {
	Root     string
	Current  string
	Previous string
	Releases []string
}

// Inspect lists the published releases and active pointers without reading
// pack contents. Missing pointers are reported as empty strings.
func Inspect(root string) (StoreStatus, error) {
	status := StoreStatus{Root: root}
	if v, err := readPointer(root, currentPointer); err == nil {
		status.Current = v
	}
	if v, err := readPointer(root, previousPointer); err == nil {
		status.Previous = v
	}
	entries, err := os.ReadDir(filepath.Join(root, releasesDirName))
	if err != nil {
		if errNotExist(err) {
			return status, nil
		}
		return status, err
	}
	for _, item := range entries {
		name := item.Name()
		if !item.IsDir() || !versionPattern.MatchString(name) {
			continue
		}
		status.Releases = append(status.Releases, name)
	}
	sort.Strings(status.Releases)
	return status, nil
}

// VerifyActive fully validates the release current points to.
func VerifyActive(root string) (PackSummary, error) {
	version, err := readPointer(root, currentPointer)
	if err != nil {
		return PackSummary{}, fmt.Errorf("%w: %v", ErrCatalogUnavailable, err)
	}
	summary, err := ValidatePack(releaseDir(root, version))
	if err != nil {
		return PackSummary{}, fmt.Errorf("%w: %v", ErrCatalogUnavailable, err)
	}
	return summary, nil
}
