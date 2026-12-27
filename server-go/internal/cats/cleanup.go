package cats

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// mediaStamp identifies a file version by size and nanosecond mtime. It is used
// to avoid deleting a path that was replaced after the cleanup job was queued.
func mediaStamp(path string) (string, error) {
	info, err := os.Stat(path)
	if err != nil {
		return "", err
	}
	return fmt.Sprintf("%d:%d", info.Size(), info.ModTime().UnixNano()), nil
}

// enqueueMediaTx records candidate files of a deleted photo for deferred removal
// (mirrors enqueue_media). Files are removed only after commit by the cleanup worker.
func (s *Service) enqueueMediaTx(ctx context.Context, tx *sql.Tx, photoID string, recorded []string) error {
	for _, abs := range s.photoFileCandidates(photoID, recorded) {
		info, err := os.Lstat(abs)
		if err != nil {
			continue
		}
		if info.Mode()&os.ModeSymlink != 0 {
			continue
		}
		stamp, err := mediaStamp(abs)
		if err != nil {
			continue
		}
		rel := s.Media.Rel(abs)
		if rel == "" || strings.HasPrefix(rel, "..") || filepath.IsAbs(rel) {
			continue
		}
		if _, err := tx.ExecContext(ctx,
			"INSERT OR REPLACE INTO media_cleanup(path,photo_id,stamp,next_try) VALUES (?,?,?,0)",
			rel, photoID, stamp); err != nil {
			return err
		}
	}
	return nil
}

// ScheduleMediaCleanup starts (if idle) a one-shot timer that drains the
// cleanup queue, re-arming itself while jobs remain. Safe to call repeatedly.
func (s *Service) ScheduleMediaCleanup(delay time.Duration) {
	if delay < time.Second {
		delay = time.Second
	}
	if delay > time.Minute {
		delay = time.Minute
	}
	s.cleanupMu.Lock()
	if s.cleanupRunning && !s.closed {
		// A new deletion can commit after the drain's final SELECT.
		s.cleanupRequested = true
	}
	if s.closed || s.cleanupTimer != nil {
		s.cleanupMu.Unlock()
		return
	}
	s.cleanupTimer = time.AfterFunc(delay, s.runCleanup)
	s.cleanupMu.Unlock()
}

func (s *Service) runCleanup() {
	// Register the in-flight run under cleanupMu so StopCleanup cannot return
	// while a drain is still touching the database/files.
	s.cleanupMu.Lock()
	if s.closed {
		s.cleanupMu.Unlock()
		return
	}
	s.cleanupRunning = true
	s.cleanupWG.Add(1)
	s.cleanupMu.Unlock()
	defer s.cleanupWG.Done()

	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	_, next, err := s.DrainMediaCleanup(ctx)
	s.cleanupMu.Lock()
	s.cleanupTimer = nil
	s.cleanupRunning = false
	if err != nil {
		s.cleanupBackoff = min(time.Minute, max(2*time.Second, 2*s.cleanupBackoff))
		next = s.cleanupBackoff
	} else {
		s.cleanupBackoff = 0
		if s.cleanupRequested && next <= 0 {
			next = time.Second
		}
	}
	s.cleanupRequested = false
	if !s.closed && next > 0 {
		s.cleanupTimer = time.AfterFunc(next, s.runCleanup)
	}
	s.cleanupMu.Unlock()
	if err != nil {
		slog.Warn("media cleanup failed", "retry_delay", next, "error_type", fmt.Sprintf("%T", err))
	}
}

// StopCleanup prevents future cleanup timers from firing and waits for an
// in-flight drain to finish (used on shutdown before closing the database).
func (s *Service) StopCleanup() {
	s.cleanupMu.Lock()
	s.closed = true
	if s.cleanupTimer != nil {
		s.cleanupTimer.Stop()
		s.cleanupTimer = nil
	}
	s.cleanupMu.Unlock()
	s.cleanupWG.Wait()
}

// DrainMediaCleanup removes queued files that are still safe to delete.
// It returns the number of queue rows processed and, when jobs remain, the
// delay after which the queue should be drained again.
func (s *Service) DrainMediaCleanup(ctx context.Context) (int, time.Duration, error) {
	base := filepath.Clean(s.Media.Dir)
	var processed int
	var pending sql.NullInt64
	now := time.Now().Unix()
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx,
			"SELECT path,photo_id,stamp FROM media_cleanup WHERE next_try<=? ORDER BY rowid LIMIT 32", now)
		if err != nil {
			return err
		}
		type job struct{ rel, photoID, stamp string }
		var jobs []job
		for rows.Next() {
			var j job
			if err := rows.Scan(&j.rel, &j.photoID, &j.stamp); err != nil {
				rows.Close()
				return err
			}
			jobs = append(jobs, j)
		}
		if err := rows.Err(); err != nil {
			rows.Close()
			return err
		}
		rows.Close()

		if len(jobs) > 0 {
			live := map[string]struct{}{}
			lrows, err := tx.QueryContext(ctx,
				"SELECT original_path,thumb_path FROM cat_photos UNION ALL SELECT cover_path,NULL FROM cats WHERE cover_path IS NOT NULL")
			if err != nil {
				return err
			}
			for lrows.Next() {
				var a string
				var b sql.NullString
				if err := lrows.Scan(&a, &b); err != nil {
					lrows.Close()
					return err
				}
				if a != "" {
					live[filepath.Clean(s.Media.Abs(a))] = struct{}{}
				}
				if b.Valid && b.String != "" {
					live[filepath.Clean(s.Media.Abs(b.String))] = struct{}{}
				}
			}
			if err := lrows.Err(); err != nil {
				lrows.Close()
				return err
			}
			lrows.Close()

			for _, j := range jobs {
				processed++
				candidate := filepath.Join(base, filepath.FromSlash(j.rel))
				safe := filepath.ToSlash(s.Media.Rel(candidate)) == j.rel && safeMediaFile(base, candidate)
				reused := false
				if safe {
					var one int
					qerr := tx.QueryRowContext(ctx, "SELECT 1 FROM cat_photos WHERE photo_id=?", j.photoID).Scan(&one)
					if qerr == nil {
						reused = true
					} else if !errors.Is(qerr, sql.ErrNoRows) {
						return qerr
					}
				}
				_, isLive := live[filepath.Clean(candidate)]
				if safe && !reused && !isLive {
					if stamp, serr := mediaStamp(candidate); serr == nil && stamp == j.stamp {
						if rmErr := os.Remove(candidate); rmErr != nil && !errors.Is(rmErr, os.ErrNotExist) {
							// Transient failure: retry later.
							if _, err := tx.ExecContext(ctx,
								"UPDATE media_cleanup SET next_try=? WHERE path=?", time.Now().Unix()+60, j.rel); err != nil {
								return err
							}
							continue
						}
					}
				}
				if _, err := tx.ExecContext(ctx, "DELETE FROM media_cleanup WHERE path=?", j.rel); err != nil {
					return err
				}
			}
		}
		return tx.QueryRowContext(ctx, "SELECT MIN(next_try) FROM media_cleanup").Scan(&pending)
	})
	if err != nil {
		return processed, 0, err
	}
	var next time.Duration
	if pending.Valid {
		next = time.Until(time.Unix(pending.Int64, 0))
		if next < time.Second {
			next = time.Second
		}
		if next > time.Minute {
			next = time.Minute
		}
	}
	return processed, next, nil
}

// Reject traversal, directories and symlinks in any component below the store.
func safeMediaFile(base, path string) bool {
	rel, err := filepath.Rel(base, path)
	if err != nil || !filepath.IsLocal(rel) || rel == "." {
		return false
	}
	cur := base
	for _, part := range strings.Split(rel, string(filepath.Separator)) {
		cur = filepath.Join(cur, part)
		st, err := os.Lstat(cur)
		if err != nil || st.Mode()&os.ModeSymlink != 0 {
			return false
		}
		if cur == filepath.Clean(path) {
			return st.Mode().IsRegular()
		}
	}
	return false
}
