package cats

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"os"
	"path/filepath"
	"strings"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
)

var appealStatuses = map[string]bool{"campus": true, "adopted": true, "missing": true, "pending": true, "deceased": true}

func validCatStatus(s string) bool { return appealStatuses[s] }

// noteBasis mirrors note_basis: SHA-256 over json.dumps((text, updated_at)) or
// json.dumps(None). Kept byte-compatible with the Python format so pending
// note reviews migrated from the old database keep their basis.
func noteBasis(ctx context.Context, tx *sql.Tx, catID string) (string, error) {
	var text, updatedAt string
	err := tx.QueryRowContext(ctx, "SELECT text,updated_at FROM cat_notes WHERE cat_id=?", catID).Scan(&text, &updatedAt)
	if errors.Is(err, sql.ErrNoRows) {
		sum := sha256.Sum256([]byte("null"))
		return hex.EncodeToString(sum[:]), nil
	}
	if err != nil {
		return "", err
	}
	content := apputil.PyDefaultList([]string{
		apputil.PyJSONString(text, false),
		apputil.PyJSONString(updatedAt, false),
	}, false)
	sum := sha256.Sum256([]byte(content))
	return hex.EncodeToString(sum[:]), nil
}

// SaveNoteRevision mirrors save_note_revision.
func (s *Service) SaveNoteRevision(ctx context.Context, token, catID, catName string, text any) (map[string]any, error) {
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" {
			return apierr.Forbidden("device blocked")
		}
		if !auth.CatID.MatchString(catID) {
			return invalid("cat")
		}
		textStr, ok := text.(string)
		if !ok {
			return invalid("text")
		}
		textStr = strings.TrimSpace(textStr)
		if n := len([]rune(textStr)); n < 1 || n > 1200 {
			return invalid("text")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		var one int
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", catID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			name := catName
			if name == "" {
				name = catID
			}
			name = truncRunesBytes(name, 60)
			if _, err := tx.ExecContext(ctx,
				"INSERT INTO cats(cat_id,name,status,created_at) VALUES (?,?,?,?)",
				catID, name, "pending", apputil.IsoNow()); err != nil {
				return err
			}
		} else if err != nil {
			return err
		}
		revisionID := apputil.RandomHex(16)
		taskID := apputil.RandomHex(16)
		stamp := apputil.IsoNow()
		if _, err := tx.ExecContext(ctx,
			"INSERT INTO cat_note_revisions(revision_id,cat_id,text,device_hash,status,created_at) VALUES (?,?,?,?,?,?)",
			revisionID, catID, textStr, dev.Hash, "pending", stamp); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx,
			"INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,quorum,created_at) VALUES (?,?,?,?,?,?,?)",
			taskID, "note", revisionID, catID, "pending", 3, stamp); err != nil {
			return err
		}
		basis, err := noteBasis(ctx, tx, catID)
		if err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "INSERT INTO note_review_basis(task_id,basis) VALUES (?,?)", taskID, basis); err != nil {
			return err
		}
		out = map[string]any{"status": "pending", "revision_id": revisionID, "task_id": taskID}
		return nil
	})
	return out, err
}

// AppealInput holds the raw inputs of save_appeal.
type AppealInput struct {
	Token         string
	TargetType    string
	TargetID      string
	ReasonType    string
	Detail        string
	Contact       string
	SuggestName   string
	SuggestStatus string
	CatID         any // nil when absent/null
}

// SaveAppeal mirrors save_appeal.
func (s *Service) SaveAppeal(ctx context.Context, in AppealInput) (map[string]any, error) {
	suggestName := trimmedTrunc(in.SuggestName, 60)
	suggestStatus := strings.TrimSpace(in.SuggestStatus)
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, in.Token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" {
			return apierr.Forbidden("device blocked")
		}
		if in.TargetType != "cat" && in.TargetType != "photo" && in.TargetType != "note" {
			return invalid("target")
		}
		if !auth.CatID.MatchString(in.TargetID) {
			return invalid("target")
		}
		switch in.ReasonType {
		case "name", "photo", "status", "duplicate", "copyright", "other":
		default:
			return invalid("reason")
		}
		if suggestStatus != "" && !validCatStatus(suggestStatus) {
			return invalid("status")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		var catID string
		switch in.TargetType {
		case "photo":
			if in.CatID == nil {
				var c sql.NullString
				err := tx.QueryRowContext(ctx,
					"SELECT cat_id FROM cat_gallery_members WHERE photo_id=? LIMIT 1", in.TargetID).Scan(&c)
				if err == nil {
					catID = c.String
				} else if !errors.Is(err, sql.ErrNoRows) {
					return err
				}
			} else if cid, ok := in.CatID.(string); ok {
				var c string
				err := tx.QueryRowContext(ctx,
					"SELECT cat_id FROM cat_gallery_members WHERE photo_id=? AND cat_id=?", in.TargetID, cid).Scan(&c)
				if err == nil {
					catID = c
				} else if !errors.Is(err, sql.ErrNoRows) {
					return err
				}
			}
		case "note":
			var c string
			err := tx.QueryRowContext(ctx, "SELECT cat_id FROM cat_note_revisions WHERE revision_id=?", in.TargetID).Scan(&c)
			if err == nil {
				catID = c
			} else if !errors.Is(err, sql.ErrNoRows) {
				return err
			}
		default:
			catID = in.TargetID
		}
		if catID == "" {
			return invalid("target")
		}
		var one int
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", catID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("target")
		}
		if err != nil {
			return err
		}
		detail := trimmedTrunc(in.Detail, 800)
		contact := trimmedTrunc(in.Contact, 120)
		ticket := strings.ToUpper(apputil.RandomHex(8))
		taskID := apputil.RandomHex(16)
		stamp := apputil.IsoNow()
		if _, err := tx.ExecContext(ctx,
			`INSERT INTO appeals(appeal_id,target_type,target_id,reason_type,detail,contact,suggest_name,suggest_status,
			   device_hash,status,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)`,
			ticket, in.TargetType, in.TargetID, in.ReasonType, detail, contact, suggestName, suggestStatus,
			dev.Hash, "pending", stamp); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx,
			"INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,quorum,created_at) VALUES (?,?,?,?,?,?,?)",
			taskID, "appeal", ticket, catID, "pending", 5, stamp); err != nil {
			return err
		}
		out = map[string]any{"ticket": ticket, "task_id": taskID, "status": "pending"}
		return nil
	})
	return out, err
}

// CancelAppeal mirrors cancel_appeal.
func (s *Service) CancelAppeal(ctx context.Context, token, ticket string) (map[string]any, error) {
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" {
			return apierr.Forbidden("device blocked")
		}
		if !ticketRe.MatchString(ticket) {
			return invalid("ticket")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		var status string
		err = tx.QueryRowContext(ctx, "SELECT status FROM appeals WHERE appeal_id=? AND device_hash=?", ticket, dev.Hash).Scan(&status)
		if errors.Is(err, sql.ErrNoRows) {
			return apierr.ResourceNotFound("not found")
		}
		if err != nil {
			return err
		}
		if status != "pending" {
			return apierr.StateConflict("processed")
		}
		if _, err := tx.ExecContext(ctx,
			"DELETE FROM review_votes WHERE task_id IN (SELECT task_id FROM review_tasks WHERE target_type='appeal' AND target_id=?)",
			ticket); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx,
			"DELETE FROM review_tasks WHERE target_type='appeal' AND target_id=?", ticket); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx,
			"DELETE FROM appeals WHERE appeal_id=? AND device_hash=? AND status='pending'", ticket, dev.Hash); err != nil {
			return err
		}
		out = map[string]any{"accepted": true, "cancelled": true}
		return nil
	})
	return out, err
}

// AdminCancelAppeal mirrors admin_cancel_appeal (admin marks a pending appeal cancelled, keeping history).
func (s *Service) AdminCancelAppeal(ctx context.Context, appealID string) error {
	return s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var status string
		err := tx.QueryRowContext(ctx, "SELECT status FROM appeals WHERE appeal_id=?", appealID).Scan(&status)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("not found")
		}
		if err != nil {
			return err
		}
		if status != "pending" {
			return apierr.StateConflict("processed")
		}
		if _, err := tx.ExecContext(ctx,
			"DELETE FROM review_votes WHERE task_id IN (SELECT task_id FROM review_tasks WHERE target_type='appeal' AND target_id=?)",
			appealID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM review_tasks WHERE target_type='appeal' AND target_id=?", appealID); err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx,
			"UPDATE appeals SET status='cancelled',resolved_at=? WHERE appeal_id=? AND status='pending'",
			apputil.IsoNow(), appealID)
		return err
	})
}

// AdminRejectAppeal marks a pending appeal rejected (keeping history, the
// review task decision and all cast votes). Unlike AdminCancelAppeal it does
// not delete the linked task or its votes, mirroring a public-review rejection.
func (s *Service) AdminRejectAppeal(ctx context.Context, appealID string) error {
	return s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var status string
		err := tx.QueryRowContext(ctx, "SELECT status FROM appeals WHERE appeal_id=?", appealID).Scan(&status)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("not found")
		}
		if err != nil {
			return err
		}
		if status != "pending" {
			return apierr.StateConflict("processed")
		}
		stamp := apputil.IsoNow()
		if _, err := tx.ExecContext(ctx,
			"UPDATE review_tasks SET status='rejected',decided_at=? WHERE target_type='appeal' AND target_id=? AND status='pending'",
			stamp, appealID); err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx,
			"UPDATE appeals SET status='rejected',resolved_at=? WHERE appeal_id=? AND status='pending'",
			stamp, appealID)
		return err
	})
}

// CloseMissingPhotoAppeals reconciles pending appeals left by earlier photo deletions.
func (s *Service) CloseMissingPhotoAppeals(ctx context.Context) error {
	return s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return closeMissingPhotoAppeals(ctx, tx, "")
	})
}

func closeMissingPhotoAppeals(ctx context.Context, tx *sql.Tx, photoID string) error {
	// A photo hidden during moderation may return to its album. For photos
	// that are still public, use the album recorded by the appeal's task.
	targets := `
		SELECT a.appeal_id FROM appeals a
		LEFT JOIN cat_photos p ON p.photo_id=a.target_id
		WHERE a.status='pending' AND a.target_type='photo'
		AND (p.photo_id IS NULL OR (p.status='approved' AND EXISTS (
			SELECT 1 FROM review_tasks t
			WHERE t.target_type='appeal' AND t.target_id=a.appeal_id AND NOT EXISTS (
				SELECT 1 FROM cat_gallery_members g
				WHERE g.photo_id=a.target_id AND g.cat_id=t.claimed_cat_id
			)
		)))`
	args := []any{apputil.IsoNow()}
	if photoID != "" {
		targets += " AND a.target_id=?"
		args = append(args, photoID)
	}
	// Keep the tasks and votes for the audit trail. Changing the task state
	// also closes it to clients that fetched it before the removal.
	if _, err := tx.ExecContext(ctx, `
		UPDATE review_tasks SET status='superseded',decided_at=?
		WHERE target_type='appeal' AND status='pending' AND target_id IN (`+targets+`)`, args...); err != nil {
		return err
	}
	_, err := tx.ExecContext(ctx, `
		UPDATE appeals SET status='cancelled',resolved_at=? WHERE appeal_id IN (`+targets+`)`, args...)
	return err
}

// applyAppealChanges mirrors apply_appeal_changes inside an existing write tx.
func applyAppealChanges(ctx context.Context, tx *sql.Tx, ticket string) error {
	var targetType, targetID, suggestName, suggestStatus string
	err := tx.QueryRowContext(ctx,
		"SELECT target_type,target_id,suggest_name,suggest_status FROM appeals WHERE appeal_id=?", ticket).
		Scan(&targetType, &targetID, &suggestName, &suggestStatus)
	if errors.Is(err, sql.ErrNoRows) {
		return nil
	}
	if err != nil {
		return err
	}
	var catID string
	switch targetType {
	case "photo":
		err := tx.QueryRowContext(ctx,
			"SELECT claimed_cat_id FROM review_tasks WHERE target_type='appeal' AND target_id=?", ticket).Scan(&catID)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
	case "note":
		err := tx.QueryRowContext(ctx, "SELECT cat_id FROM cat_note_revisions WHERE revision_id=?", targetID).Scan(&catID)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
	default:
		catID = targetID
	}
	var name, status string
	var coverPath sql.NullString
	err = tx.QueryRowContext(ctx, "SELECT name,status,cover_path FROM cats WHERE cat_id=?", catID).Scan(&name, &status, &coverPath)
	if errors.Is(err, sql.ErrNoRows) {
		return nil
	}
	if err != nil {
		return err
	}
	source := "appeal:" + ticket
	if suggestName != "" && suggestName != name {
		if _, err := tx.ExecContext(ctx, "UPDATE cats SET name=? WHERE cat_id=?", suggestName, catID); err != nil {
			return err
		}
		if err := logCatChange(ctx, tx, catID, "name", name, suggestName, source, "public-review"); err != nil {
			return err
		}
	}
	if suggestStatus != "" && suggestStatus != status {
		if _, err := tx.ExecContext(ctx, "UPDATE cats SET status=? WHERE cat_id=?", suggestStatus, catID); err != nil {
			return err
		}
		if err := logCatChange(ctx, tx, catID, "status", status, suggestStatus, source, "public-review"); err != nil {
			return err
		}
	}
	if targetType == "photo" {
		removed, err := removeGalleryPhoto(ctx, tx, targetID, catID)
		if err != nil {
			return err
		}
		if removed {
			if err := logCatChange(ctx, tx, catID, "photo_removed", targetID, "", source, "public-review"); err != nil {
				return err
			}
		}
		if coverPath.Valid && coverPath.String != "" {
			if _, err := tx.ExecContext(ctx, "UPDATE cats SET cover_path=NULL,cover_revision='' WHERE cat_id=?", catID); err != nil {
				return err
			}
			if err := logCatChange(ctx, tx, catID, "cover", coverPath.String, "", source, "public-review"); err != nil {
				return err
			}
		}
	}
	return nil
}

// AdminCat mirrors admin_cat. note is nil when absent, or the raw value.
func (s *Service) AdminCat(ctx context.Context, token, action, catID, name, status string, note any) (map[string]any, error) {
	noteStr, noteIsStr := note.(string)
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" || dev.Role != "admin" {
			return apierr.Forbidden("admin required")
		}
		if action != "create" && action != "update" {
			return invalid("action")
		}
		if status != "" && !validCatStatus(status) {
			return invalid("status")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		if action == "create" {
			nm := trimmedTrunc(name, 60)
			if nm == "" {
				return invalid("name")
			}
			newID := "cat-local-" + apputil.RandomHex(8)
			stamp := apputil.IsoNow()
			st := status
			if st == "" {
				st = "campus"
			}
			if _, err := tx.ExecContext(ctx, "INSERT INTO cats(cat_id,name,status,created_at) VALUES (?,?,?,?)",
				newID, nm, st, stamp); err != nil {
				return err
			}
			if noteIsStr && strings.TrimSpace(noteStr) != "" {
				text := truncRunesBytes(strings.TrimSpace(noteStr), 1200)
				if _, err := tx.ExecContext(ctx,
					"INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES (?,?,?,?)",
					newID, text, stamp, dev.Hash); err != nil {
					return err
				}
			}
			noteOut := any("")
			if noteStr != "" {
				noteOut = noteStr
			}
			out = map[string]any{"cat_id": newID, "name": nm, "status": st, "note": noteOut}
			return nil
		}
		if !auth.CatID.MatchString(catID) {
			return invalid("cat")
		}
		var oldName, oldStatus string
		err = tx.QueryRowContext(ctx, "SELECT name,status FROM cats WHERE cat_id=?", catID).Scan(&oldName, &oldStatus)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("cat")
		}
		if err != nil {
			return err
		}
		var oldNote sql.NullString
		err = tx.QueryRowContext(ctx, "SELECT text FROM cat_notes WHERE cat_id=?", catID).Scan(&oldNote)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if name != "" {
			nm := trimmedTrunc(name, 60)
			if nm == "" {
				return invalid("name")
			}
			if nm != oldName {
				if _, err := tx.ExecContext(ctx, "UPDATE cats SET name=? WHERE cat_id=?", nm, catID); err != nil {
					return err
				}
			}
		}
		if status != "" && status != oldStatus {
			if _, err := tx.ExecContext(ctx, "UPDATE cats SET status=? WHERE cat_id=?", status, catID); err != nil {
				return err
			}
		}
		if noteIsStr {
			text := truncRunesBytes(strings.TrimSpace(noteStr), 1200)
			if text != oldNote.String {
				if _, err := tx.ExecContext(ctx,
					"INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES (?,?,?,?) "+
						"ON CONFLICT(cat_id) DO UPDATE SET text=excluded.text,updated_at=excluded.updated_at,updated_by=excluded.updated_by",
					catID, text, apputil.IsoNow(), dev.Hash); err != nil {
					return err
				}
			}
		}
		var newName, newStatus string
		if err := tx.QueryRowContext(ctx, "SELECT name,status FROM cats WHERE cat_id=?", catID).Scan(&newName, &newStatus); err != nil {
			return err
		}
		var newNote sql.NullString
		if err := tx.QueryRowContext(ctx, "SELECT text FROM cat_notes WHERE cat_id=?", catID).Scan(&newNote); err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if oldName != newName {
			if err := logCatChange(ctx, tx, catID, "name", oldName, newName, "admin", dev.Hash); err != nil {
				return err
			}
		}
		if oldStatus != newStatus {
			if err := logCatChange(ctx, tx, catID, "status", oldStatus, newStatus, "admin", dev.Hash); err != nil {
				return err
			}
		}
		if noteIsStr {
			if err := logCatChange(ctx, tx, catID, "note", oldNote.String, newNote.String, "admin", dev.Hash); err != nil {
				return err
			}
		}
		out = map[string]any{"cat_id": catID, "name": newName, "status": newStatus, "note": newNote.String}
		return nil
	})
	return out, err
}

// SuggestPhotoTag mirrors suggest_photo_tag.
func (s *Service) SuggestPhotoTag(ctx context.Context, token, photoID, catID string, mark any) (map[string]any, error) {
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		dev, err := s.RegisterDeviceTx(ctx, tx, token, "", "", "", "")
		if err != nil {
			return err
		}
		if dev.Status != "active" {
			return apierr.Forbidden("device blocked")
		}
		if err := lockWrite(ctx, tx, dev.Hash); err != nil {
			return err
		}
		var one int
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cat_gallery_members WHERE photo_id=?", photoID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		if err != nil {
			return err
		}
		if !auth.CatID.MatchString(catID) || strings.HasPrefix(catID, "cat-multi") {
			return invalid("cat")
		}
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cats WHERE cat_id=?", catID).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("cat")
		}
		if err != nil {
			return err
		}
		err = tx.QueryRowContext(ctx, "SELECT 1 FROM cat_gallery_members WHERE photo_id=? AND cat_id=?", photoID, catID).Scan(&one)
		if err == nil {
			return apierr.StateConflict("already identified")
		}
		if !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		var oldTagID, oldStatus string
		oldErr := tx.QueryRowContext(ctx, "SELECT tag_id,status FROM cat_photo_tags WHERE photo_id=? AND cat_id=?", photoID, catID).
			Scan(&oldTagID, &oldStatus)
		if oldErr != nil && !errors.Is(oldErr, sql.ErrNoRows) {
			return oldErr
		}
		if oldErr == nil && oldStatus == "pending" {
			out = map[string]any{"status": "pending", "task_id": oldTagID}
			return nil
		}
		var cnt int
		if err := tx.QueryRowContext(ctx,
			"SELECT COUNT(*) FROM cat_photo_tags WHERE photo_id=? AND status IN ('approved','pending')", photoID).Scan(&cnt); err != nil {
			return err
		}
		if cnt >= 8 {
			return apierr.StateConflict("too many identities")
		}
		if oldErr == nil {
			if _, err := tx.ExecContext(ctx, "DELETE FROM cat_photo_tags WHERE tag_id=?", oldTagID); err != nil {
				return err
			}
		}
		x, y, err := photoMark(mark)
		if err != nil {
			return err
		}
		tagID, err := addPhotoTag(ctx, tx, photoID, catID, dev.Hash, x, y, false)
		if err != nil {
			return err
		}
		out = map[string]any{"status": "pending", "task_id": tagID}
		return nil
	})
	return out, err
}

// OriginalMediaPath returns the private original file path for an approved photo.
func (s *Service) OriginalMediaPath(ctx context.Context, token, photoID string) (string, error) {
	dev, err := s.AuthReadDevice(ctx, token, "", "")
	if err != nil {
		return "", err
	}
	if dev.Status != "active" {
		return "", apierr.Forbidden("device blocked")
	}
	if !idRe.MatchString(photoID) {
		return "", invalid("photo")
	}
	var rel string
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		err := tx.QueryRowContext(ctx,
			"SELECT original_path FROM cat_photos WHERE photo_id=? AND status='approved'", photoID).Scan(&rel)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		return err
	})
	if err != nil {
		return "", err
	}
	abs := s.Media.Abs(rel)
	info, err := os.Stat(abs)
	if err != nil || !info.Mode().IsRegular() || info.Size() <= 0 || info.Size() > 8*1024*1024 {
		return "", invalid("photo")
	}
	clean, err := s.Media.SanitizedOriginalPath(abs, photoID)
	if err != nil {
		return "", invalid("photo")
	}
	return clean, nil
}

// PreviewMediaPath returns the derived browse WebP for an approved photo.
func (s *Service) PreviewMediaPath(ctx context.Context, token, photoID string) (string, error) {
	dev, err := s.AuthReadDevice(ctx, token, "", "")
	if err != nil {
		return "", err
	}
	if dev.Status != "active" {
		return "", apierr.Forbidden("device blocked")
	}
	if !idRe.MatchString(photoID) {
		return "", invalid("photo")
	}
	var rev sql.NullString
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		err := tx.QueryRowContext(ctx,
			"SELECT browse_revision FROM cat_photos WHERE photo_id=? AND status='approved'", photoID).Scan(&rev)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		return err
	})
	if err != nil {
		return "", err
	}
	if !rev.Valid || rev.String == "" {
		return "", invalid("photo")
	}
	abs := filepath.Join(s.Media.Dir, "browse", photoID+"."+rev.String+".webp")
	info, err := os.Stat(abs)
	if err != nil || !info.Mode().IsRegular() {
		return "", invalid("photo")
	}
	return abs, nil
}
