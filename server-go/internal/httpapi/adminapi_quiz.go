package httpapi

import (
	"archive/zip"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"nynu-campus/server-go/internal/quiz"
)

const quizZipLimit = 16 << 20
const quizExpandedLimit = 32 << 20
const quizStageLimit = 8

var quizFileName = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}\.json$`)
var quizStageName = regexp.MustCompile(`^quiz-[a-f0-9]{32}$`)

func (s *Server) adminQuizWriteEnabled() bool { return s.cfg.QuizWrite && s.cfg.AdminPassword != "" }
func (s *Server) quizStageRoot() string       { return filepath.Join(s.adminStagingDir(), "quiz") }
func quizSummary(p quiz.PackSummary) map[string]any {
	courses := make([]map[string]any, 0, len(p.Courses))
	for _, c := range p.Courses {
		courses = append(courses, map[string]any{"id": c.ID, "title": c.Title, "questions": c.Questions, "counts": c.ByType, "sha256": c.SHA256, "bytes": c.Bytes})
	}
	return map[string]any{"version": p.Version, "total": p.Total, "counts": p.ByType, "with_explanation": p.WithExplanation, "courses": courses}
}
func (s *Server) adminQuizStatus(w http.ResponseWriter, r *http.Request) {
	if !s.quizAdminMu.TryLock() {
		adminAPIErr(w, 409, "quiz_busy", "another quiz operation is in progress")
		return
	}
	defer s.quizAdminMu.Unlock()
	st, err := quiz.Inspect(s.cfg.QuizDir)
	if err != nil {
		adminAPIErr(w, 503, "quiz_status_unavailable", "unable to inspect quiz releases")
		return
	}
	var summary any
	valid := false
	if st.Current != "" {
		if p, e := quiz.VerifyActive(s.cfg.QuizDir); e == nil {
			summary = quizSummary(p)
			valid = true
		}
	}
	if st.Releases == nil {
		st.Releases = []string{}
	}
	adminAPIJSON(w, 200, map[string]any{"current": st.Current, "previous": st.Previous, "releases": st.Releases, "summary": summary, "valid": valid, "write_enabled": s.adminQuizWriteEnabled()})
}
func (s *Server) lockQuizWrite(w http.ResponseWriter) bool {
	if !s.adminQuizWriteEnabled() {
		adminAPIErr(w, 403, "feature_disabled", "quiz management writes are locked")
		return false
	}
	if !s.quizAdminMu.TryLock() {
		adminAPIErr(w, 409, "quiz_busy", "another quiz operation is in progress")
		return false
	}
	return true
}

// Extract exactly a flat collection of regular JSON files, rejecting traversal,
// duplicates, symlinks, unknown entries and decompression bombs. Never expose the
// staged pack through the public release tree.
func unpackQuizZip(path, dir string) error {
	z, err := zip.OpenReader(path)
	if err != nil {
		return err
	}
	defer z.Close()
	if len(z.File) < 2 || len(z.File) > 65 {
		return errors.New("invalid file count")
	}
	seen := map[string]bool{}
	var total int64
	for _, f := range z.File {
		name := f.Name
		if !quizFileName.MatchString(name) || !f.Mode().IsRegular() || seen[strings.ToLower(name)] {
			return errors.New("invalid or duplicate file name")
		}
		seen[strings.ToLower(name)] = true
		limit := int64(16 << 20)
		if name == "manifest.json" {
			limit = 1 << 20
		}
		if f.UncompressedSize64 > uint64(limit) {
			return errors.New("entry exceeds size limit")
		}
		if int64(f.UncompressedSize64) > quizExpandedLimit-total {
			return errors.New("expanded pack exceeds size limit")
		}
		in, e := f.Open()
		if e != nil {
			return e
		}
		out, e := os.OpenFile(filepath.Join(dir, name), os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
		if e != nil {
			in.Close()
			return e
		}
		n, e := io.Copy(out, io.LimitReader(in, limit+1))
		ce := out.Close()
		ie := in.Close()
		if e != nil || ce != nil || ie != nil || n != int64(f.UncompressedSize64) || n > limit {
			return errors.New("invalid archive entry")
		}
		total += n
	}
	return nil
}
func (s *Server) adminQuizStage(w http.ResponseWriter, r *http.Request) {
	if !s.lockQuizWrite(w) {
		return
	}
	defer s.quizAdminMu.Unlock()
	if !strings.HasPrefix(strings.ToLower(r.Header.Get("Content-Type")), "application/zip") {
		adminAPIErr(w, 400, "invalid_pack", "application/zip required")
		return
	}
	root := s.quizStageRoot()
	if err := os.MkdirAll(root, 0o700); err != nil {
		adminAPIErr(w, 503, "staging_unavailable", "cannot stage pack")
		return
	}
	entries, err := os.ReadDir(root)
	if err != nil {
		adminAPIErr(w, 503, "staging_unavailable", "cannot inspect staging")
		return
	}
	count := 0
	for _, e := range entries {
		if !e.IsDir() || !quizStageName.MatchString(e.Name()) {
			continue
		}
		info, err := e.Info()
		if err == nil && time.Since(info.ModTime()) > 24*time.Hour {
			if os.RemoveAll(filepath.Join(root, e.Name())) == nil {
				continue
			}
		}
		count++
	}
	if count >= quizStageLimit {
		adminAPIErr(w, 409, "quiz_stage_full", "staging capacity reached; retry after staged packs expire")
		return
	}
	var buf [16]byte
	if _, err = rand.Read(buf[:]); err != nil {
		adminAPIErr(w, 503, "staging_unavailable", "cannot create stage ID")
		return
	}
	id := "quiz-" + hex.EncodeToString(buf[:])
	dir := filepath.Join(root, id)
	if err = os.Mkdir(dir, 0o700); err != nil {
		adminAPIErr(w, 503, "staging_unavailable", "cannot create stage")
		return
	}
	keep := false
	defer func() {
		if !keep {
			_ = os.RemoveAll(dir)
		}
	}()
	archive := filepath.Join(dir, "upload.zip")
	f, err := os.OpenFile(archive, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if err != nil {
		adminAPIErr(w, 503, "staging_unavailable", "cannot write stage")
		return
	}
	n, copyErr := io.Copy(f, io.LimitReader(r.Body, quizZipLimit+1))
	closeErr := f.Close()
	if n > quizZipLimit {
		adminAPIErr(w, 413, "payload_too_large", "quiz archive exceeds 16 MiB")
		return
	}
	if copyErr != nil || closeErr != nil || n == 0 {
		adminAPIErr(w, 400, "invalid_pack", "invalid upload")
		return
	}
	pack := filepath.Join(dir, "pack")
	if err = os.Mkdir(pack, 0o700); err != nil {
		adminAPIErr(w, 503, "staging_unavailable", "cannot create pack directory")
		return
	}
	if err = unpackQuizZip(archive, pack); err != nil {
		adminAPIErr(w, 400, "invalid_pack", "invalid quiz archive or content validation failed")
		return
	}
	_ = os.Remove(archive)
	if err := quiz.ValidateDistributionMetadata(pack); err != nil {
		adminAPIErr(w, 400, "invalid_pack", "course digest and byte count required")
		return
	}
	p, err := quiz.ValidatePack(pack)
	if err != nil {
		adminAPIErr(w, 400, "invalid_pack", "quiz pack validation failed")
		return
	}
	files, err := os.ReadDir(pack)
	if err != nil || len(files) != len(p.Courses)+1 {
		adminAPIErr(w, 400, "invalid_pack", "unlisted archive entry")
		return
	}
	keep = true
	s.adminAudit(r, "quiz_stage", map[string]any{"version": p.Version, "total": p.Total})
	adminAPIJSON(w, 201, map[string]any{"staged_id": id, "summary": quizSummary(p)})
}
func (s *Server) adminQuizSwitch(w http.ResponseWriter, r *http.Request, rollback bool) {
	if !s.lockQuizWrite(w) {
		return
	}
	defer s.quizAdminMu.Unlock()
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_body", "JSON object required")
		return
	}
	target := adminStr(args, "version")
	expected, ok := args["expected_current"].(string)
	if !ok {
		adminAPIErr(w, 400, "expected_current_required", "refresh current version first")
		return
	}
	verb := "PUBLISH"
	if rollback {
		verb = "ROLLBACK"
	}
	if target == "" || adminStr(args, "confirm") != fmt.Sprintf("%s QUIZ %s", verb, target) {
		adminAPIErr(w, 400, "confirmation_required", "version confirmation required")
		return
	}
	st, err := quiz.Inspect(s.cfg.QuizDir)
	if err != nil {
		adminAPIErr(w, 503, "quiz_status_unavailable", "cannot inspect current release")
		return
	}
	if st.Current != expected {
		adminAPIErr(w, 409, "quiz_current_changed", "current version changed; refresh and confirm again")
		return
	}
	if rollback {
		_, err = quiz.Rollback(s.cfg.QuizDir, target)
	} else {
		id := adminStr(args, "staged_id")
		if !quizStageName.MatchString(id) {
			adminAPIErr(w, 400, "invalid_stage", "invalid staged identifier")
			return
		}
		dir := filepath.Join(s.quizStageRoot(), id)
		pack := filepath.Join(dir, "pack")
		if e := quiz.ValidateDistributionMetadata(pack); e != nil {
			adminAPIErr(w, 400, "invalid_stage", "course digest and byte count required")
			return
		}
		p, e := quiz.ValidatePack(pack)
		if e != nil || p.Version != target {
			adminAPIErr(w, 400, "invalid_stage", "stage missing, changed or version mismatch")
			return
		}
		_, err = quiz.PublishPack(s.cfg.QuizDir, pack, true)
		if err == nil {
			_ = os.RemoveAll(dir)
		}
	}
	if err != nil {
		switch {
		case errors.Is(err, quiz.ErrReleaseConflict), errors.Is(err, quiz.ErrAlreadyActive):
			adminAPIErr(w, 409, "quiz_conflict", "release conflicts with existing version")
		case errors.Is(err, quiz.ErrReleaseNotFound):
			adminAPIErr(w, 404, "quiz_release_not_found", "release not found")
		case errors.Is(err, quiz.ErrInvalidPack):
			adminAPIErr(w, 400, "invalid_pack", "release validation failed")
		default:
			adminAPIErr(w, 503, "quiz_write_failed", "quiz switch failed; refresh status")
		}
		return
	}
	s.adminAudit(r, "quiz_"+strings.ToLower(verb), map[string]any{"from": st.Current, "version": target})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "current": target, "previous": st.Current})
}
