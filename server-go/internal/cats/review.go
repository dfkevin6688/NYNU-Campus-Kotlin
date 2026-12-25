package cats

import (
	"context"
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"strings"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/media"
)

// ReviewInput carries the raw arguments of review/next.
type ReviewInput struct {
	Token  string
	Kind   any // nil or string
	Viewed any // nil or []any
}

// NextReview mirrors next_review.
func (s *Service) NextReview(ctx context.Context, in ReviewInput) (map[string]any, error) {
	dev, err := s.AuthReadDevice(ctx, in.Token, "", "")
	if err != nil {
		return nil, err
	}
	if dev.Status != "active" {
		return nil, apierr.Forbidden("device blocked")
	}
	var kind *string
	if in.Kind != nil {
		k, ok := in.Kind.(string)
		if !ok || (k != "photo" && k != "note" && k != "appeal" && k != "overview") {
			return nil, invalid("review kind")
		}
		kind = &k
	}
	var excluded []string
	if kind != nil && in.Viewed != nil {
		list, ok := in.Viewed.([]any)
		if !ok || len(list) > 100 {
			return nil, invalid("viewed tasks")
		}
		for _, item := range list {
			id, ok := item.(string)
			if !ok || !idRe.MatchString(id) {
				return nil, invalid("viewed tasks")
			}
			excluded = append(excluded, id)
		}
	}
	digest := dev.Hash
	var out map[string]any
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		skipViewed := ""
		if len(excluded) > 0 {
			skipViewed = " AND t.task_id NOT IN (" + strings.TrimSuffix(strings.Repeat("?,", len(excluded)), ",") + ") "
		}
		excludedArgs := make([]any, len(excluded))
		for i, e := range excluded {
			excludedArgs[i] = e
		}
		const category = "CASE WHEN t.target_type='tag' THEN 'photo' ELSE t.target_type END"
		const activeTag = ` (t.target_type!='tag' OR EXISTS (
			SELECT 1 FROM cat_photo_tags rt WHERE rt.tag_id=t.target_id AND rt.status='pending'
		)) `
		eligible := " FROM review_tasks t JOIN cats c ON c.cat_id=t.claimed_cat_id " +
			"WHERE t.status='pending' AND " + activeTag + "AND NOT EXISTS (SELECT 1 FROM review_votes v " +
			"WHERE v.task_id=t.task_id AND v.device_hash=?) " + skipViewed

		var pending int
		if kind != nil {
			if *kind == "overview" {
				groups := map[string]any{}
				for _, key := range []string{"photo", "note", "appeal"} {
					groups[key] = map[string]any{"count": 0, "names": []any{}}
				}
				args := append([]any{digest}, excludedArgs...)
				rows, err := tx.QueryContext(ctx, "SELECT "+category+",COUNT(*)"+eligible+"GROUP BY 1", args...)
				if err != nil {
					return err
				}
				type groupRow struct {
					key   string
					count int
				}
				var found []groupRow
				for rows.Next() {
					var kr string
					var cnt int
					if err := rows.Scan(&kr, &cnt); err != nil {
						rows.Close()
						return err
					}
					found = append(found, groupRow{kr, cnt})
				}
				if err := rows.Err(); err != nil {
					rows.Close()
					return err
				}
				rows.Close()
				for _, g := range found {
					if _, ok := groups[g.key]; !ok {
						continue
					}
					names := make([]any, 0)
					nargs := append(append([]any{}, args...), g.key)
					nrows, err := tx.QueryContext(ctx,
						"SELECT c.name"+eligible+"AND ("+category+")=? ORDER BY t.created_at,t.task_id LIMIT 3", nargs...)
					if err != nil {
						return err
					}
					for nrows.Next() {
						var name string
						if err := nrows.Scan(&name); err != nil {
							nrows.Close()
							return err
						}
						names = append(names, name)
					}
					if err := nrows.Err(); err != nil {
						nrows.Close()
						return err
					}
					nrows.Close()
					groups[g.key] = map[string]any{"count": g.count, "names": names}
				}
				out = map[string]any{"groups": groups}
				return nil
			}
			args := append(append([]any{digest}, excludedArgs...), *kind)
			if err := tx.QueryRowContext(ctx, "SELECT COUNT(*)"+eligible+"AND ("+category+")=?", args...).Scan(&pending); err != nil {
				return err
			}
		} else {
			if err := tx.QueryRowContext(ctx,
				"SELECT COUNT(*) FROM review_tasks WHERE status='pending' AND target_type!='tag'").Scan(&pending); err != nil {
				return err
			}
		}

		// --- photo / tag tasks ---
		if kind == nil || *kind == "photo" {
			args := []any{digest}
			isPhotoKind := 0
			if kind != nil && *kind == "photo" {
				isPhotoKind = 1
			}
			args = append(args, isPhotoKind, digest)
			args = append(args, excludedArgs...)
			args = append(args, digest)
			var taskID, catID, photoID, thumbPath, catName, targetType string
			var votesFor, votesAgainst, votesSkip, quorum int
			var own int
			var x, y sql.NullFloat64
			var thumbRev sql.NullString
			err := tx.QueryRowContext(ctx,
				"SELECT t.task_id,t.claimed_cat_id,t.votes_for,t.votes_against,t.votes_skip,t.quorum, "+
					"p.photo_id,p.thumb_path,c.name,CASE WHEN m.device_hash=? THEN 1 ELSE 0 END, "+
					"m.x,m.y,p.thumb_revision,t.target_type "+
					"FROM review_tasks t JOIN review_photo_targets m ON m.target_id=t.target_id AND m.kind=t.target_type "+
					"JOIN cat_photos p ON p.photo_id=m.photo_id JOIN cats c ON c.cat_id=t.claimed_cat_id "+
					"WHERE t.status='pending' AND "+activeTag+
					"AND (t.target_type='photo' OR (t.target_type='tag' AND ?)) "+
					"AND NOT EXISTS(SELECT 1 FROM review_votes v WHERE v.task_id=t.task_id AND v.device_hash=?) "+
					skipViewed+"ORDER BY CASE WHEN m.device_hash=? THEN 1 ELSE 0 END,t.created_at,t.task_id LIMIT 1",
				args...).Scan(&taskID, &catID, &votesFor, &votesAgainst, &votesSkip, &quorum,
				&photoID, &thumbPath, &catName, &own, &x, &y, &thumbRev, &targetType)
			if err != nil && !errors.Is(err, sql.ErrNoRows) {
				return err
			}
			if err == nil {
				references, refTotal := s.reviewReferencePage(ctx, tx, catID, 0)
				thumb := media.JPEGDataURL(s.Media.Abs(thumbPath))
				if kind != nil && *kind == "photo" {
					rev := thumbRev.String
					if u := s.Media.AssetURL("view", photoID, rev); u != "" {
						thumb = u
					} else if d := s.Media.PendingAssetDataURL("view", photoID, rev); d != "" {
						thumb = d
					}
				}
				var mark any
				if x.Valid {
					yv := y.Float64
					if !y.Valid {
						yv = 0
					}
					mark = map[string]any{"x": x.Float64, "y": yv}
				}
				out = map[string]any{
					"task": map[string]any{
						"kind": "photo", "task_id": taskID, "cat_id": catID,
						"votes_for": votesFor, "votes_against": votesAgainst, "votes_skip": votesSkip,
						"quorum": quorum, "photo_id": photoID, "cat_name": catName, "own": own != 0,
						"thumb": thumb, "mark": mark, "references": references, "reference_total": refTotal,
					},
					"pending": pending,
				}
				return nil
			}
		}

		// --- note tasks ---
		if kind == nil || *kind == "note" {
			args := []any{digest, digest}
			args = append(args, excludedArgs...)
			args = append(args, digest)
			var taskID, catID, revisionID, text, catName, oldText string
			var votesFor, votesAgainst, votesSkip, quorum int
			var own int
			err := tx.QueryRowContext(ctx,
				"SELECT t.task_id,t.claimed_cat_id,t.votes_for,t.votes_against,t.votes_skip,t.quorum, "+
					"r.revision_id,r.text,c.name,COALESCE((SELECT text FROM cat_notes WHERE cat_id=t.claimed_cat_id),''), "+
					"CASE WHEN r.device_hash=? THEN 1 ELSE 0 END "+
					"FROM review_tasks t JOIN cat_note_revisions r ON r.revision_id=t.target_id "+
					"JOIN cats c ON c.cat_id=t.claimed_cat_id "+
					"WHERE t.status='pending' AND t.target_type='note' "+
					"AND NOT EXISTS(SELECT 1 FROM review_votes v WHERE v.task_id=t.task_id AND v.device_hash=?) "+
					skipViewed+"ORDER BY CASE WHEN r.device_hash=? THEN 1 ELSE 0 END,t.created_at LIMIT 1",
				args...).Scan(&taskID, &catID, &votesFor, &votesAgainst, &votesSkip, &quorum,
				&revisionID, &text, &catName, &oldText, &own)
			if err != nil && !errors.Is(err, sql.ErrNoRows) {
				return err
			}
			if err == nil {
				var rc int
				rerr := tx.QueryRowContext(ctx, "SELECT 1 FROM note_review_basis WHERE task_id=? AND recheck=1", taskID).Scan(&rc)
				if rerr != nil && !errors.Is(rerr, sql.ErrNoRows) {
					return rerr
				}
				out = map[string]any{
					"task": map[string]any{
						"kind": "note", "task_id": taskID, "cat_id": catID,
						"votes_for": votesFor, "votes_against": votesAgainst, "votes_skip": votesSkip,
						"quorum": quorum, "revision_id": revisionID, "cat_name": catName, "own": own != 0,
						"text": text, "old_text": oldText, "thumb": "", "recheck": rerr == nil,
						"references": []any{},
					},
					"pending": pending,
				}
				return nil
			}
		}

		if kind != nil && *kind != "appeal" {
			out = map[string]any{"task": nil, "pending": pending}
			return nil
		}

		// --- appeal tasks ---
		args := []any{digest, digest}
		args = append(args, excludedArgs...)
		args = append(args, digest)
		var taskID, catID, appealID, targetType, targetID, reasonType, detail, catName string
		var votesFor, votesAgainst, votesSkip, quorum int
		var own int
		var thumbPath, thumbRev sql.NullString
		var suggestName, suggestStatus, oldStatus string
		err := tx.QueryRowContext(ctx,
			"SELECT t.task_id,t.claimed_cat_id,t.votes_for,t.votes_against,t.votes_skip,t.quorum, "+
				"a.appeal_id,a.target_type,a.target_id,a.reason_type,a.detail,c.name, "+
				"CASE WHEN a.device_hash=? THEN 1 ELSE 0 END, "+
				"p.thumb_path,p.thumb_revision,a.suggest_name,a.suggest_status,c.status "+
				"FROM review_tasks t JOIN appeals a ON a.appeal_id=t.target_id "+
				"JOIN cats c ON c.cat_id=t.claimed_cat_id "+
				"LEFT JOIN cat_photos p ON a.target_type='photo' AND p.photo_id=a.target_id "+
				"WHERE t.status='pending' AND t.target_type='appeal' "+
				"AND NOT EXISTS(SELECT 1 FROM review_votes v WHERE v.task_id=t.task_id AND v.device_hash=?) "+
				skipViewed+"ORDER BY CASE WHEN a.device_hash=? THEN 1 ELSE 0 END,t.created_at LIMIT 1",
			args...).Scan(&taskID, &catID, &votesFor, &votesAgainst, &votesSkip, &quorum,
			&appealID, &targetType, &targetID, &reasonType, &detail, &catName,
			&own, &thumbPath, &thumbRev, &suggestName, &suggestStatus, &oldStatus)
		if errors.Is(err, sql.ErrNoRows) {
			out = map[string]any{"task": nil, "pending": pending}
			return nil
		}
		if err != nil {
			return err
		}
		references := []map[string]any{}
		refTotal := 0
		if targetType == "photo" {
			references, refTotal = s.reviewReferencePage(ctx, tx, catID, 0)
		}
		refsAny := make([]any, len(references))
		for i, r := range references {
			refsAny[i] = r
		}
		out = map[string]any{
			"task": map[string]any{
				"kind": "appeal", "task_id": taskID, "cat_id": catID,
				"votes_for": votesFor, "votes_against": votesAgainst, "votes_skip": votesSkip,
				"quorum": quorum, "appeal_id": appealID, "target_type": targetType, "target_id": targetID,
				"reason_type": reasonType, "detail": detail, "cat_name": catName, "own": own != 0,
				"thumb":        s.reviewThumbnail(targetID, thumbRev.String, thumbPath.String),
				"suggest_name": suggestName, "suggest_status": suggestStatus, "old_status": oldStatus,
				"references": refsAny, "reference_total": refTotal,
			},
			"pending": pending,
		}
		return nil
	})
	return out, err
}

func (s *Service) reviewThumbnail(photoID, revision, legacyPath string) string {
	if legacyPath == "" {
		return ""
	}
	if u := s.Media.AssetURL("view", photoID, revision); u != "" {
		return u
	}
	return media.JPEGDataURL(s.Media.Abs(legacyPath))
}

func (s *Service) reviewReferencePage(ctx context.Context, tx *sql.Tx, catID string, offset int) ([]map[string]any, int) {
	var total int
	if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM cat_gallery_members WHERE cat_id=?", catID).Scan(&total); err != nil {
		return []map[string]any{}, 0
	}
	rows, err := tx.QueryContext(ctx,
		"SELECT p.photo_id,p.thumb_revision,p.thumb_path FROM cat_gallery_members m "+
			"JOIN cat_photos p ON p.photo_id=m.photo_id WHERE m.cat_id=? "+
			"ORDER BY p.reviewed_at DESC,p.photo_id DESC LIMIT 6 OFFSET ?", catID, offset)
	if err != nil {
		return []map[string]any{}, total
	}
	defer rows.Close()
	out := make([]map[string]any, 0, 6)
	for rows.Next() {
		var photoID, thumbPath string
		var rev sql.NullString
		if err := rows.Scan(&photoID, &rev, &thumbPath); err != nil {
			return out, total
		}
		out = append(out, map[string]any{
			"photo_id": photoID,
			"thumb":    s.reviewThumbnail(photoID, rev.String, thumbPath),
		})
	}
	return out, total
}

func looseInt(v any) int {
	switch n := v.(type) {
	case nil:
		return 0
	case bool:
		if n {
			return 1
		}
		return 0
	case int:
		return n
	case int64:
		return int(n)
	case float64:
		return int(n)
	case string:
		if i, ok := asInt(stringNumber(n)); ok {
			return int(i)
		}
		return 0
	}
	if i, ok := asInt(v); ok {
		return int(i)
	}
	return 0
}

func stringNumber(s string) any {
	s = strings.TrimSpace(s)
	if s == "" {
		return nil
	}
	return jsonNumber(s)
}

// ReviewReferences mirrors review_references.
func (s *Service) ReviewReferences(ctx context.Context, token, taskID string, offsetRaw any) (map[string]any, error) {
	dev, err := s.AuthReadDevice(ctx, token, "", "")
	if err != nil {
		return nil, err
	}
	if dev.Status != "active" {
		return nil, apierr.Forbidden("device blocked")
	}
	if !idRe.MatchString(taskID) {
		return nil, invalid("task")
	}
	offset := looseInt(offsetRaw)
	if offset < 0 {
		offset = 0
	}
	if offset > 2147483647 {
		offset = 2147483647
	}
	var out map[string]any
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var catID string
		err := tx.QueryRowContext(ctx, `SELECT claimed_cat_id FROM review_tasks t WHERE task_id=?
			AND (t.target_type!='tag' OR t.status!='pending' OR EXISTS (
				SELECT 1 FROM cat_photo_tags rt WHERE rt.tag_id=t.target_id AND rt.status='pending'
			))`, taskID).Scan(&catID)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("task")
		}
		if err != nil {
			return err
		}
		refs, total := s.reviewReferencePage(ctx, tx, catID, offset)
		out = map[string]any{"references": refs, "total": total, "offset": offset + len(refs)}
		return nil
	})
	return out, err
}

// VoteReview mirrors vote_review.
func (s *Service) VoteReview(ctx context.Context, token, taskID, vote string) (map[string]any, error) {
	if !idRe.MatchString(taskID) {
		return nil, invalid("task")
	}
	if vote != "yes" && vote != "no" && vote != "skip" {
		return nil, invalid("vote")
	}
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
		var status, targetID, targetType string
		err = tx.QueryRowContext(ctx, "SELECT status,target_id,target_type FROM review_tasks WHERE task_id=?", taskID).
			Scan(&status, &targetID, &targetType)
		if errors.Is(err, sql.ErrNoRows) || (err == nil && status != "pending") {
			return apierr.StateConflict("task closed")
		}
		if err != nil {
			return err
		}
		var owner string
		switch targetType {
		case "tag":
			err = tx.QueryRowContext(ctx, "SELECT device_hash FROM cat_photo_tags WHERE tag_id=? AND status='pending'", targetID).Scan(&owner)
			if errors.Is(err, sql.ErrNoRows) {
				return apierr.StateConflict("task closed")
			}
		case "photo":
			err = tx.QueryRowContext(ctx, "SELECT device_hash FROM review_photo_targets WHERE kind=? AND target_id=?",
				targetType, targetID).Scan(&owner)
		case "note":
			err = tx.QueryRowContext(ctx, "SELECT device_hash FROM cat_note_revisions WHERE revision_id=?", targetID).Scan(&owner)
		case "appeal":
			err = tx.QueryRowContext(ctx, "SELECT device_hash FROM appeals WHERE appeal_id=?", targetID).Scan(&owner)
		}
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if err == nil && owner == dev.Hash {
			return apierr.Forbidden("own review")
		}

		if targetType == "note" {
			var proposalCat string
			perr := tx.QueryRowContext(ctx, "SELECT cat_id FROM cat_note_revisions WHERE revision_id=?", targetID).Scan(&proposalCat)
			if errors.Is(perr, sql.ErrNoRows) {
				return apierr.StateConflict("task closed")
			}
			if perr != nil {
				return perr
			}
			head, herr := noteBasis(ctx, tx, proposalCat)
			if herr != nil {
				return herr
			}
			var basis string
			berr := tx.QueryRowContext(ctx, "SELECT basis FROM note_review_basis WHERE task_id=?", taskID).Scan(&basis)
			if errors.Is(berr, sql.ErrNoRows) || (berr == nil && head != basis) {
				// Keep the old task and its votes for history; requeue against the current text.
				replacement := apputil.RandomHex(16)
				stamp := apputil.IsoNow()
				var quorum int
				if err := tx.QueryRowContext(ctx, "SELECT quorum FROM review_tasks WHERE task_id=?", taskID).Scan(&quorum); err != nil {
					return err
				}
				if _, err := tx.ExecContext(ctx, "UPDATE review_tasks SET status='superseded',decided_at=? WHERE task_id=?", stamp, taskID); err != nil {
					return err
				}
				if _, err := tx.ExecContext(ctx,
					"INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,quorum,created_at) VALUES (?,?,?,?,?,?,?)",
					replacement, "note", targetID, proposalCat, "pending", quorum, stamp); err != nil {
					return err
				}
				if _, err := tx.ExecContext(ctx, "INSERT INTO note_review_basis(task_id,basis,recheck) VALUES (?,?,1)", replacement, head); err != nil {
					return err
				}
				out = map[string]any{
					"decision": "pending", "votes_for": 0, "votes_against": 0, "votes_skip": 0,
					"quorum": quorum, "kind": "note", "requeued": true, "task_id": replacement,
				}
				return nil
			}
			if berr != nil {
				return berr
			}
		}

		if _, err := tx.ExecContext(ctx,
			"INSERT INTO review_votes(task_id,device_hash,vote,created_at) VALUES (?,?,?,?)",
			taskID, dev.Hash, vote, apputil.IsoNow()); err != nil {
			if isUniqueViolation(err) {
				return apierr.StateConflict("already voted")
			}
			return err
		}
		col := map[string]string{"yes": "votes_for", "no": "votes_against", "skip": "votes_skip"}[vote]
		if _, err := tx.ExecContext(ctx, "UPDATE review_tasks SET "+col+"="+col+"+1 WHERE task_id=?", taskID); err != nil {
			return err
		}
		var votesFor, votesAgainst, votesSkip, quorum int
		var target, ttype string
		if err := tx.QueryRowContext(ctx,
			"SELECT votes_for,votes_against,votes_skip,quorum,target_id,target_type FROM review_tasks WHERE task_id=?", taskID).
			Scan(&votesFor, &votesAgainst, &votesSkip, &quorum, &target, &ttype); err != nil {
			return err
		}
		decision := ""
		threshold := 4
		switch ttype {
		case "note":
			threshold = 2
		case "appeal":
			threshold = 3
		}
		quorumReached := votesFor+votesAgainst+votesSkip >= quorum
		if quorumReached && votesFor >= threshold {
			decision = "approved"
		} else if quorumReached && votesAgainst >= threshold {
			decision = "rejected"
		}
		if decision != "" {
			if _, err := tx.ExecContext(ctx, "UPDATE review_tasks SET status=?,decided_at=? WHERE task_id=?",
				decision, apputil.IsoNow(), taskID); err != nil {
				return err
			}
			switch ttype {
			case "photo":
				if decision == "approved" {
					if err := s.approvePhoto(ctx, tx, target); err != nil {
						return err
					}
				} else {
					if _, err := tx.ExecContext(ctx,
						"UPDATE cat_photos SET status='rejected',reviewed_at=? WHERE photo_id=?",
						apputil.IsoNow(), target); err != nil {
						return err
					}
				}
			case "tag":
				var photoID, pstatus string
				if err := tx.QueryRowContext(ctx,
					"SELECT p.photo_id,p.status FROM cat_photo_tags t JOIN cat_photos p ON p.photo_id=t.photo_id WHERE t.tag_id=?",
					target).Scan(&photoID, &pstatus); err != nil {
					return err
				}
				if decision == "approved" && pstatus != "approved" {
					if err := s.approvePhoto(ctx, tx, photoID); err != nil {
						return err
					}
				}
				if _, err := tx.ExecContext(ctx, "UPDATE cat_photo_tags SET status=? WHERE tag_id=?", decision, target); err != nil {
					return err
				}
				if decision == "rejected" && pstatus == "pending" {
					var one int
					qerr := tx.QueryRowContext(ctx,
						"SELECT 1 FROM cat_photo_tags WHERE photo_id=? AND status='pending'", photoID).Scan(&one)
					if errors.Is(qerr, sql.ErrNoRows) {
						if _, err := tx.ExecContext(ctx,
							"UPDATE cat_photos SET status='rejected',reviewed_at=? WHERE photo_id=?",
							apputil.IsoNow(), photoID); err != nil {
							return err
						}
					} else if qerr != nil {
						return qerr
					}
				}
			case "note":
				if _, err := tx.ExecContext(ctx,
					"UPDATE cat_note_revisions SET status=?,reviewed_at=? WHERE revision_id=?",
					decision, apputil.IsoNow(), target); err != nil {
					return err
				}
				if decision == "approved" {
					var catID, text, deviceHash string
					err := tx.QueryRowContext(ctx,
						"SELECT cat_id,text,device_hash FROM cat_note_revisions WHERE revision_id=?", target).
						Scan(&catID, &text, &deviceHash)
					if err != nil && !errors.Is(err, sql.ErrNoRows) {
						return err
					}
					if err == nil {
						if _, err := tx.ExecContext(ctx,
							"INSERT OR REPLACE INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES (?,?,?,?)",
							catID, text, apputil.IsoNow(), deviceHash); err != nil {
							return err
						}
					}
				}
			case "appeal":
				if _, err := tx.ExecContext(ctx,
					"UPDATE appeals SET status=?,resolved_at=? WHERE appeal_id=?",
					decision, apputil.IsoNow(), target); err != nil {
					return err
				}
				if decision == "approved" {
					if err := applyAppealChanges(ctx, tx, target); err != nil {
						return err
					}
				}
			}
		}
		if decision == "" {
			decision = "pending"
		}
		out = map[string]any{
			"decision": decision, "votes_for": votesFor, "votes_against": votesAgainst,
			"votes_skip": votesSkip, "quorum": quorum, "kind": ttype,
		}
		return nil
	})
	return out, err
}

// approvePhoto mirrors approve_photo. Pending derived assets are published
// atomically with the status change; the rare regeneration fallback runs only
// when the pending assets are missing.
func (s *Service) approvePhoto(ctx context.Context, tx *sql.Tx, photoID string) error {
	var origPath string
	var viewRev, browseRev sql.NullString
	err := tx.QueryRowContext(ctx,
		"SELECT original_path,thumb_revision,browse_revision FROM cat_photos WHERE photo_id=?", photoID).
		Scan(&origPath, &viewRev, &browseRev)
	if errors.Is(err, sql.ErrNoRows) {
		return invalid("photo")
	}
	if err != nil {
		return err
	}
	v, b := viewRev.String, browseRev.String
	pendingOK := func(kind, rev string) bool {
		if rev == "" {
			return false
		}
		info, err := os.Stat(filepath.Join(s.Media.Dir, "pending", kind, photoID+"."+rev+".webp"))
		return err == nil && info.Mode().IsRegular()
	}
	if !pendingOK("view", v) || !pendingOK("browse", b) {
		v, b, err = s.Media.PhotoAssets(ctx, s.Media.Abs(origPath), photoID, true)
		if err != nil {
			return err
		}
	}
	if err := s.Media.PublishReviewAssets(photoID, v, b); err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx,
		"UPDATE cat_photos SET status='approved',reviewed_at=?,thumb_revision=?,browse_revision=? WHERE photo_id=?",
		apputil.IsoNow(), v, b, photoID)
	return err
}
