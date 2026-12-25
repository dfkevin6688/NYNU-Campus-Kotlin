package cats

import (
	"context"
	"database/sql"
	"errors"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
)

// AdminApprovePhoto lets a web administrator approve a pending photo submission
// (closing its pending review tasks with an approved decision).
func (s *Service) AdminApprovePhoto(ctx context.Context, photoID string) error {
	if !idRe.MatchString(photoID) {
		return invalid("photo")
	}
	return s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var status string
		err := tx.QueryRowContext(ctx, "SELECT status FROM cat_photos WHERE photo_id=?", photoID).Scan(&status)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		if err != nil {
			return err
		}
		if status != "pending" {
			return apierr.StateConflict("not pending")
		}
		if _, err := tx.ExecContext(ctx,
			"UPDATE review_tasks SET status='approved',decided_at=? WHERE target_type='photo' AND target_id=? AND status='pending'",
			apputil.IsoNow(), photoID); err != nil {
			return err
		}
		return s.approvePhoto(ctx, tx, photoID)
	})
}

// AdminRejectPhoto lets a web administrator reject a pending photo submission.
func (s *Service) AdminRejectPhoto(ctx context.Context, photoID string) error {
	if !idRe.MatchString(photoID) {
		return invalid("photo")
	}
	return s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var status string
		err := tx.QueryRowContext(ctx, "SELECT status FROM cat_photos WHERE photo_id=?", photoID).Scan(&status)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		if err != nil {
			return err
		}
		if status != "pending" {
			return apierr.StateConflict("not pending")
		}
		stamp := apputil.IsoNow()
		if _, err := tx.ExecContext(ctx, `UPDATE review_tasks SET status='rejected',decided_at=?
			WHERE status='pending' AND (
				(target_type='photo' AND target_id=?) OR
				(target_type='tag' AND target_id IN (SELECT tag_id FROM cat_photo_tags WHERE photo_id=?))
			)`, stamp, photoID, photoID); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx,
			"UPDATE cat_photo_tags SET status='rejected' WHERE photo_id=? AND status='pending'", photoID); err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx,
			"UPDATE cat_photos SET status='rejected',reviewed_at=? WHERE photo_id=? AND status='pending'", stamp, photoID)
		return err
	})
}

// AdminRestoreRejectedToPending returns a rejected submission to the pending
// queue for the native admin API action endpoint.
func (s *Service) AdminRestoreRejectedToPending(ctx context.Context, photoID string) error {
	if !idRe.MatchString(photoID) {
		return invalid("photo")
	}
	return s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var status string
		err := tx.QueryRowContext(ctx, "SELECT status FROM cat_photos WHERE photo_id=?", photoID).Scan(&status)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		if err != nil {
			return err
		}
		if status != "rejected" {
			return apierr.StateConflict("not rejected")
		}
		_, err = tx.ExecContext(ctx,
			"UPDATE cat_photos SET status='pending',reviewed_at=NULL WHERE photo_id=? AND status='rejected'", photoID)
		return err
	})
}

// AdminRestoreRejectedPhoto lets a web administrator re-publish a rejected
// photo submission (reverses AdminRejectPhoto). Public derived files are
// published from the pending directory after the database update commits.
func (s *Service) AdminRestoreRejectedPhoto(ctx context.Context, photoID string) error {
	if !idRe.MatchString(photoID) {
		return invalid("photo")
	}
	var viewRev, browseRev string
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var status string
		err := tx.QueryRowContext(ctx,
			"SELECT status,thumb_revision,browse_revision FROM cat_photos WHERE photo_id=?", photoID).
			Scan(&status, &viewRev, &browseRev)
		if errors.Is(err, sql.ErrNoRows) {
			return invalid("photo")
		}
		if err != nil {
			return err
		}
		if status != "rejected" {
			return apierr.StateConflict("not rejected")
		}
		_, err = tx.ExecContext(ctx,
			"UPDATE cat_photos SET status='approved',reviewed_at=? WHERE photo_id=? AND status='rejected'",
			apputil.IsoNow(), photoID)
		return err
	})
	if err != nil {
		return err
	}
	if viewRev != "" || browseRev != "" {
		return s.Media.PublishReviewAssets(photoID, viewRev, browseRev)
	}
	return nil
}
