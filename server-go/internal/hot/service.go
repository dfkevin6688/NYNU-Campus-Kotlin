package hot

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"math/big"
	"net/url"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/zanao"
)

// Fetcher is the subset of the zanao client used by the hot service.
// Tests inject a fake implementation.
type Fetcher interface {
	Hot(ctx context.Context, count int) ([]zanao.HotThread, error)
	ThreadInfo(ctx context.Context, threadID, shortURL string) (zanao.ThreadDetail, error)
	Comments(ctx context.Context, threadID string, page int) (zanao.CommentPage, error)
}

type captureError struct {
	code string
	msg  string
}

func (e *captureError) Error() string { return e.code + ": " + e.msg }

// Service owns hot snapshots, scheduling, config and public queries.
type Service struct {
	db      *database.DB
	cfgPath string
	logger  *slog.Logger
	loc     *time.Location
	nowFn   func() time.Time
	randFn  func(n int64) int64
	pace    func(ctx context.Context)
	fetcher func(token, alias string) Fetcher

	cfgMu sync.RWMutex
	cfg   Config

	busy    atomic.Bool
	started atomic.Bool
}

// NewService loads the persisted config (best effort) and builds the service.
func NewService(db *database.DB, cfgPath string, logger *slog.Logger) *Service {
	if logger == nil {
		logger = slog.Default()
	}
	if strings.TrimSpace(cfgPath) == "" {
		cfgPath = "zanao.json"
	}
	loc, err := time.LoadLocation(DefaultTimezone)
	if err != nil {
		loc = time.FixedZone("CST", 8*3600)
	}
	cfg, err := loadConfig(cfgPath)
	if err != nil {
		logger.Warn("hot config load failed; using defaults", "error", err)
	}
	s := &Service{
		db: db, cfgPath: cfgPath, logger: logger, loc: loc, cfg: cfg,
		nowFn:   time.Now,
		randFn:  randomInt63n,
		fetcher: func(token, alias string) Fetcher { return zanao.NewClient(token, alias) },
	}
	s.pace = func(ctx context.Context) {
		d := time.Duration(300+s.randInt(500)) * time.Millisecond
		select {
		case <-ctx.Done():
		case <-time.After(d):
		}
	}
	return s
}

func randomInt63n(n int64) int64 {
	if n <= 1 {
		return 0
	}
	v, err := rand.Int(rand.Reader, big.NewInt(n))
	if err != nil {
		return 0
	}
	return v.Int64()
}

func (s *Service) randInt(n int) int {
	if n <= 1 {
		return 0
	}
	return int(s.randFn(int64(n)))
}

// Config returns a copy of the current operator config.
func (s *Service) Config() Config {
	s.cfgMu.RLock()
	defer s.cfgMu.RUnlock()
	return s.cfg
}

func (s *Service) updateConfig(fn func(*Config)) error {
	s.cfgMu.Lock()
	defer s.cfgMu.Unlock()
	c := normalizeConfig(s.cfg)
	fn(&c)
	c = normalizeConfig(c)
	if err := saveConfig(s.cfgPath, c); err != nil {
		return err
	}
	s.cfg = c
	return nil
}

func (s *Service) markTokenInvalid() {
	if err := s.updateConfig(func(c *Config) {
		c.TokenState = TokenStateInv
		c.TokenLastValidatedAt = nowRFC3339(s.nowFn())
	}); err != nil {
		s.logger.Warn("hot config persist failed", "error", err)
	}
}

func (s *Service) markTokenValid(at time.Time) {
	if err := s.updateConfig(func(c *Config) {
		c.TokenState = TokenStateOK
		c.TokenLastValidatedAt = nowRFC3339(at)
		if c.TokenUpdatedAt == "" {
			c.TokenUpdatedAt = nowRFC3339(at)
		}
	}); err != nil {
		s.logger.Warn("hot config persist failed", "error", err)
	}
}

// Start launches the background scheduler. It is safe to call once.
func (s *Service) Start(ctx context.Context) {
	if !s.started.CompareAndSwap(false, true) {
		return
	}
	go func() {
		s.runSchedulerTick(ctx)
		ticker := time.NewTicker(25 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				s.runSchedulerTick(ctx)
			}
		}
	}()
}

func (s *Service) runSchedulerTick(ctx context.Context) {
	if err := s.RunDue(ctx, s.nowFn()); err != nil && !errors.Is(err, context.Canceled) {
		s.logger.Warn("hot scheduler tick failed", "error", err)
	}
}

// ---------------------------------------------------------------------------
// Scheduling

func (s *Service) windowBounds(date, slot string) (time.Time, time.Time, error) {
	d, err := time.ParseInLocation("2006-01-02", date, s.loc)
	if err != nil {
		return time.Time{}, time.Time{}, err
	}
	var startH, endH int
	switch slot {
	case SlotMorning:
		startH, endH = 9, 12
	case SlotEvening:
		startH, endH = 18, 22
	default:
		return time.Time{}, time.Time{}, fmt.Errorf("hot: unknown slot %q", slot)
	}
	start := time.Date(d.Year(), d.Month(), d.Day(), startH, 0, 0, 0, s.loc)
	end := time.Date(d.Year(), d.Month(), d.Day(), endH, 0, 0, 0, s.loc)
	return start, end, nil
}

func (s *Service) endOfDay(date string) time.Time {
	d, err := time.ParseInLocation("2006-01-02", date, s.loc)
	if err != nil {
		return time.Time{}
	}
	return time.Date(d.Year(), d.Month(), d.Day(), 23, 59, 59, 0, s.loc)
}

// ensurePlans makes sure today's and tomorrow's two slots exist with a random
// planned instant inside each window. Existing rows are left untouched.
func (s *Service) ensurePlans(ctx context.Context, now time.Time) error {
	day := now.In(s.loc)
	for d := 0; d <= 1; d++ {
		date := day.AddDate(0, 0, d).Format("2006-01-02")
		for _, slot := range []string{SlotMorning, SlotEvening} {
			start, end, err := s.windowBounds(date, slot)
			if err != nil {
				return err
			}
			secs := int64(end.Sub(start) / time.Second)
			offset := time.Duration(s.randFn(secs)) * time.Second
			planned := start.Add(offset).Format(time.RFC3339)
			nowStr := nowRFC3339(now)
			if err := s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
				_, err := tx.ExecContext(ctx, `INSERT OR IGNORE INTO hot_slots
					(date, slot, planned_at, status, attempts, updated_at) VALUES (?,?,?,?,0,?)`,
					date, slot, planned, StatusPending, nowStr)
				return err
			}); err != nil {
				return err
			}
		}
	}
	return nil
}

func (s *Service) slotsForDate(ctx context.Context, date string) ([]SlotInfo, error) {
	var out []SlotInfo
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, `SELECT date, slot, planned_at, status, attempts,
			COALESCE(next_retry_at,''), COALESCE(snapshot_id,0) FROM hot_slots WHERE date=? ORDER BY slot`, date)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var sl SlotInfo
			if err := rows.Scan(&sl.Date, &sl.Slot, &sl.PlannedAt, &sl.Status, &sl.Attempts, &sl.NextRetryAt, &sl.SnapshotID); err != nil {
				return err
			}
			out = append(out, sl)
		}
		return rows.Err()
	})
	return out, err
}

func (s *Service) claimSlot(ctx context.Context, date, slot string, now time.Time) (int, bool, error) {
	var attempts int
	claimed := false
	err := s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		res, err := tx.ExecContext(ctx, `UPDATE hot_slots SET status=?, attempts=attempts+1, updated_at=?
			WHERE date=? AND slot=? AND status IN (?,?) AND attempts < 2`,
			StatusRunning, nowRFC3339(now), date, slot, StatusPending, StatusFailed)
		if err != nil {
			return err
		}
		n, _ := res.RowsAffected()
		if n == 0 {
			return nil
		}
		claimed = true
		return tx.QueryRowContext(ctx, `SELECT attempts FROM hot_slots WHERE date=? AND slot=?`, date, slot).Scan(&attempts)
	})
	return attempts, claimed, err
}

func (s *Service) setSlotSkipped(ctx context.Context, date, slot string, now time.Time) {
	_ = s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `UPDATE hot_slots SET status=?, updated_at=? WHERE date=? AND slot=? AND status IN (?,?)`,
			StatusSkipped, nowRFC3339(now), date, slot, StatusPending, StatusFailed)
		return err
	})
}

func (s *Service) finishSlotFailed(ctx context.Context, date, slot string, nextRetry *time.Time, now time.Time) {
	next := ""
	if nextRetry != nil {
		next = nowRFC3339(*nextRetry)
	}
	_ = s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `UPDATE hot_slots SET status=?, next_retry_at=NULLIF(?,''), updated_at=? WHERE date=? AND slot=?`,
			StatusFailed, next, nowRFC3339(now), date, slot)
		return err
	})
}

// RunDue executes whichever slots are due at now under the documented rules:
//   - pending slots run when planned_at <= now <= window end; if the window
//     has already passed they are marked skipped (no catch-up);
//   - failed slots run once more at next_retry_at if it is still before the
//     end of the same day (retry may cross the slot window end).
func (s *Service) RunDue(ctx context.Context, now time.Time) error {
	if !s.busy.CompareAndSwap(false, true) {
		return nil
	}
	defer s.busy.Store(false)
	if err := s.ensurePlans(ctx, now); err != nil {
		return err
	}
	cfg := s.Config()
	if !cfg.CrawlEnabled {
		return nil
	}
	day := now.In(s.loc)
	date := day.Format("2006-01-02")
	slots, err := s.slotsForDate(ctx, date)
	if err != nil {
		return err
	}
	for _, sl := range slots {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		plannedAt, perr := time.Parse(time.RFC3339, sl.PlannedAt)
		if perr != nil {
			continue
		}
		switch sl.Status {
		case StatusPending:
			if now.Before(plannedAt) {
				continue
			}
			_, windowEnd, werr := s.windowBounds(date, sl.Slot)
			if werr != nil || now.After(windowEnd) {
				s.setSlotSkipped(ctx, date, sl.Slot, now)
				continue
			}
			s.runSlot(ctx, date, sl.Slot, TriggerSchedule, now)
		case StatusFailed:
			if sl.NextRetryAt == "" {
				continue
			}
			retryAt, rerr := time.Parse(time.RFC3339, sl.NextRetryAt)
			if rerr != nil || now.Before(retryAt) {
				continue
			}
			if now.After(s.endOfDay(date)) {
				s.setSlotSkipped(ctx, date, sl.Slot, now)
				continue
			}
			s.runSlot(ctx, date, sl.Slot, TriggerRetry, now)
		}
	}
	return nil
}

func (s *Service) runSlot(ctx context.Context, date, slot, trigger string, now time.Time) {
	cfg := s.Config()
	if !cfg.CrawlEnabled {
		return
	}
	attempts, ok, err := s.claimSlot(ctx, date, slot, now)
	if err != nil || !ok {
		return
	}
	if strings.TrimSpace(cfg.UserToken) == "" || cfg.TokenState == TokenStateInv {
		s.recordFailedRun(ctx, now, trigger, date, slot, "token_invalid", "校园集市会话失效或未配置", 0, 0, 0, 0, 0)
		s.finishSlotFailed(ctx, date, slot, nil, now)
		return
	}
	started := time.Now()
	res, cerr := s.collect(ctx, cfg, slot, now)
	dur := time.Since(started).Milliseconds()
	if cerr != nil {
		code, msg := classifyCapture(cerr)
		s.recordFailedRun(ctx, now, trigger, date, slot, code, msg, dur, res.detailOK, res.detailTotal, res.commentsOK, res.commentsTotal)
		if code == "token_invalid" {
			s.markTokenInvalid()
			s.finishSlotFailed(ctx, date, slot, nil, now)
			return
		}
		retryAt := now.Add(30 * time.Minute)
		var next *time.Time
		if attempts < 2 && !retryAt.After(s.endOfDay(date)) {
			next = &retryAt
		}
		s.finishSlotFailed(ctx, date, slot, next, now)
		return
	}
	if _, err := s.saveCaptured(ctx, cfg, now, date, slot, trigger, res, dur); err != nil {
		s.logger.Error("hot save snapshot failed", "error", err, "slot", slot)
		s.recordFailedRun(ctx, now, trigger, date, slot, "save_failed", "保存快照失败", dur, res.detailOK, res.detailTotal, res.commentsOK, res.commentsTotal)
		retryAt := now.Add(30 * time.Minute)
		var next *time.Time
		if attempts < 2 && !retryAt.After(s.endOfDay(date)) {
			next = &retryAt
		}
		s.finishSlotFailed(ctx, date, slot, next, now)
	}
}

// ---------------------------------------------------------------------------
// Capture pipeline

func (s *Service) collect(ctx context.Context, cfg Config, slot string, now time.Time) (captureResult, error) {
	res := captureResult{board: Board{Source: SourceLabel, Date: now.Format("2006-01-02"), Slot: slot,
		CapturedAt: nowRFC3339(now), UpdatedAt: now.Format("2006-01-02 15:04"), ContentScope: ScopeFull}}
	fetch := s.fetcher(cfg.UserToken, cfg.Alias)
	list, err := fetch.Hot(ctx, 10)
	if err != nil {
		if zanao.IsAuthError(err) {
			return res, err
		}
		return res, &captureError{code: "list_failed", msg: "热榜请求失败"}
	}
	if len(list) == 0 {
		return res, &captureError{code: "empty_list", msg: "热榜返回为空"}
	}
	if len(list) > 10 {
		list = list[:10]
	}
	items := make([]Item, 0, len(list))
	for i, t := range list {
		if i > 0 && s.pace != nil {
			s.pace(ctx)
		}
		item := Item{
			Rank: t.HotRank, RankShow: t.HotRankShow, ThreadID: t.ThreadID, Title: t.Title,
			Excerpt: t.Excerpt, Cate: t.Cate, HotText: t.HotText, HotVal: t.HotVal, Likes: t.Likes,
			CommentsCount: t.CommentCount, Views: t.Views, PostTime: t.PostTime, Thumb: t.Thumb,
			Nickname: t.Nickname, IsAnon: t.IsAnon, AuthorAvatar: t.Avatar, AuthorLevel: t.AuthorLevel,
			DetailStatus: StatusOK, CommentsStatus: StatusOK,
			Detail:   Detail{Images: []string{}, ShortURL: fmt.Sprintf("https://c.zanao.com/view/info/%s?cid=%s", t.ThreadID, url.QueryEscape(cfg.Alias))},
			Comments: []Comment{},
		}
		if item.Rank <= 0 {
			item.Rank = i + 1
		}
		if item.RankShow == "" {
			item.RankShow = fmt.Sprintf("%02d", item.Rank)
		}

		// Thread detail (degrade to list summary on failure).
		res.detailTotal++
		det, derr := fetch.ThreadInfo(ctx, t.ThreadID, "")
		if derr != nil {
			if zanao.IsAuthError(derr) {
				return res, derr
			}
			item.DetailIncomplete = true
			item.DetailStatus = StatusFailed
		} else {
			res.detailOK++
			content := det.Content
			if strings.TrimSpace(content) == "" {
				content = t.Excerpt
			}
			images := det.Images
			if images == nil {
				images = []string{}
			}
			postTime := strings.TrimSpace(det.PTTime)
			if postTime == "" {
				postTime = strings.TrimSpace(det.PostTime)
			}
			if postTime == "" {
				postTime = t.PostTime
			}
			shortURL := strings.TrimSpace(det.ShortURL)
			if shortURL == "" {
				shortURL = item.Detail.ShortURL
			}
			item.Detail = Detail{Content: content, Images: images, PostTime: postTime, ShortURL: shortURL,
				Views: det.Views, Likes: det.Likes}
			if det.Nickname != "" {
				item.Nickname = det.Nickname
			}
			if det.Avatar != "" {
				item.AuthorAvatar = det.Avatar
			}
			if det.AuthorLevel != "" {
				item.AuthorLevel = det.AuthorLevel
			}
			if det.IsAnon {
				item.IsAnon = true
			}
			if det.Cate != "" && item.Cate == "" {
				item.Cate = det.Cate
			}
			if item.Views == 0 {
				item.Views = det.Views
			}
			if item.Likes == 0 {
				item.Likes = det.Likes
			}
		}

		// Comments (all-or-nothing per item; partial visible comments are kept).
		res.commentsTotal++
		cp, cerr := fetch.Comments(ctx, t.ThreadID, 1)
		if cerr != nil {
			if zanao.IsAuthError(cerr) {
				return res, cerr
			}
			item.CommentsStatus = StatusFailed
			item.Comments = []Comment{}
			item.CommentsCollected = 0
		} else {
			res.commentsOK++
			total := cp.Total
			if total == 0 && len(cp.List) > 0 {
				total = len(cp.List)
			}
			comments := make([]Comment, 0, len(cp.List))
			collected := 0
			for _, c := range cp.List {
				replies := make([]Reply, 0, len(c.Replies))
				for _, r := range c.Replies {
					replies = append(replies, Reply{
						ID: r.ID, Nickname: r.Nickname, Avatar: r.Avatar, Content: r.Content, Time: r.Time,
						Likes: r.Likes, IsAnon: r.IsAnon, IsAuthor: r.IsAuthor, ReplyTo: r.ReplyTo,
					})
				}
				if c.Replies == nil {
					replies = []Reply{}
				}
				comments = append(comments, Comment{
					ID: c.ID, Nickname: c.Nickname, Avatar: c.Avatar, Content: c.Content, Time: c.Time,
					Likes: c.Likes, IsAnon: c.IsAnon, IsAuthor: c.IsAuthor, Replies: replies,
				})
				collected += 1 + len(replies)
			}
			item.CommentTotal = total
			if total == 0 && collected > 0 {
				item.CommentTotal = collected
			}
			item.Comments = comments
			item.CommentsCollected = collected
		}
		if item.CommentsCount == 0 && item.CommentTotal > 0 {
			item.CommentsCount = item.CommentTotal
		}
		items = append(items, item)
	}
	res.board.Items = items
	success := res.detailOK == res.detailTotal && res.commentsOK == res.commentsTotal
	if success {
		for _, it := range res.board.Items {
			if it.CommentsStatus == StatusOK && it.CommentsCollected < it.CommentTotal {
				success = false
				break
			}
		}
	}
	if success {
		res.status = StatusSuccess
	} else {
		res.status = StatusPartial
	}
	return res, nil
}

func classifyCapture(err error) (code, message string) {
	if zanao.IsAuthError(err) {
		return "token_invalid", "校园集市会话失效"
	}
	var ce *captureError
	if errors.As(err, &ce) {
		return ce.code, ce.msg
	}
	return "capture_failed", "抓取失败"
}

func cleanErrorMessage(msg string) string {
	msg = strings.ReplaceAll(msg, "\n", " ")
	msg = strings.ReplaceAll(msg, "\r", " ")
	if len([]rune(msg)) > 160 {
		runes := []rune(msg)
		msg = string(runes[:160]) + "…"
	}
	return msg
}

func (s *Service) recordFailedRun(ctx context.Context, now time.Time, trigger, date, slot, code, msg string, durMs int64,
	detailOK, detailTotal, commentsOK, commentsTotal int) {
	nowStr := nowRFC3339(now)
	code = cleanErrorMessage(code)
	msg = cleanErrorMessage(msg)
	err := s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `INSERT INTO hot_runs
			(started_at, finished_at, trigger, date, slot, status, error_code, error_message, duration_ms,
			 detail_ok, detail_total, comments_ok, comments_total)
			VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)`,
			nowStr, nowStr, trigger, date, slot, StatusFailed, code, msg, durMs,
			detailOK, detailTotal, commentsOK, commentsTotal)
		return err
	})
	if err != nil {
		s.logger.Warn("hot record failed run failed", "error", err)
	}
}

// saveCaptured writes snapshot + run result + slot success in one transaction.
func (s *Service) saveCaptured(ctx context.Context, cfg Config, now time.Time, date, slot, trigger string,
	res captureResult, durMs int64) (int64, error) {
	res.board.Date = date
	res.board.Slot = slot
	res.board.CapturedAt = nowRFC3339(now)
	res.board.UpdatedAt = now.Format("2006-01-02 15:04")
	res.board.Source = SourceLabel
	res.board.ContentScope = ScopeFull
	res.board.SnapshotID = 0
	payload, err := json.Marshal(res.board)
	if err != nil {
		return 0, err
	}
	top := topFromBoard(res.board)
	topRaw, _ := json.Marshal(top)
	sum := sha256.Sum256(payload)
	var snapID int64
	nowStr := nowRFC3339(now)
	err = s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		ins, err := tx.ExecContext(ctx, `INSERT INTO hot_snapshots
			(date, slot, captured_at, item_count, top_json, payload_json, payload_sha256, created_at)
			VALUES (?,?,?,?,?,?,?,?)`,
			date, slot, nowStr, len(res.board.Items), string(topRaw), string(payload), hex.EncodeToString(sum[:]), nowStr)
		if err != nil {
			return err
		}
		snapID, err = ins.LastInsertId()
		if err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx, `INSERT INTO hot_runs
			(started_at, finished_at, trigger, date, slot, status, duration_ms, snapshot_id,
			 detail_ok, detail_total, comments_ok, comments_total)
			VALUES (?,?,?,?,?,?,?,?,?,?,?,?)`,
			nowStr, nowStr, trigger, date, slot, res.status, durMs, snapID,
			res.detailOK, res.detailTotal, res.commentsOK, res.commentsTotal)
		if err != nil {
			return err
		}
		// Only scheduled/retry captures own a planned slot. Manual and token-refresh
		// captures replace the edition in the history catalog but never consume a slot.
		if (trigger == TriggerSchedule || trigger == TriggerRetry) && (slot == SlotMorning || slot == SlotEvening) {
			if _, err := tx.ExecContext(ctx, `UPDATE hot_slots SET status=?, next_retry_at=NULL, snapshot_id=?,
				updated_at=? WHERE date=? AND slot=?`,
				StatusSucceed, snapID, nowStr, date, slot); err != nil {
				return err
			}
		}
		return nil
	})
	if err != nil {
		return 0, err
	}
	s.markTokenValid(now)
	s.logger.Info("hot snapshot saved", "snapshot_id", snapID, "date", date, "slot", slot, "trigger", trigger,
		"status", res.status, "items", len(res.board.Items), "detail_ok", res.detailOK, "detail_total", res.detailTotal,
		"comments_ok", res.commentsOK, "comments_total", res.commentsTotal, "duration_ms", durMs)
	return snapID, nil
}

func topFromBoard(b Board) []TopItem {
	top := make([]TopItem, 0, 3)
	for i, it := range b.Items {
		if i >= 3 {
			break
		}
		top = append(top, TopItem{Rank: it.Rank, Title: it.Title, HotText: it.HotText, CommentsCount: it.CommentsCount})
	}
	return top
}

// CaptureManual runs a manual capture. It replaces the edition of the day
// chosen by the trigger time: before 12:00 the morning edition, otherwise the
// afternoon/evening edition. Manual captures never touch planned slot rows.
func (s *Service) CaptureManual(ctx context.Context, trigger string) (int64, string, error) {
	if trigger == "" {
		trigger = TriggerManual
	}
	if !s.busy.CompareAndSwap(false, true) {
		return 0, "", ErrBusy
	}
	defer s.busy.Store(false)
	cfg := s.Config()
	if strings.TrimSpace(cfg.UserToken) == "" || cfg.TokenState == TokenStateInv {
		return 0, "", ErrTokenInvalid
	}
	now := s.nowFn().In(s.loc)
	date := now.Format("2006-01-02")
	slot := SlotEvening
	if now.Hour() < 12 {
		slot = SlotMorning
	}
	started := time.Now()
	res, cerr := s.collect(ctx, cfg, slot, now)
	dur := time.Since(started).Milliseconds()
	if cerr != nil {
		code, msg := classifyCapture(cerr)
		s.recordFailedRun(ctx, now, trigger, date, slot, code, msg, dur, res.detailOK, res.detailTotal, res.commentsOK, res.commentsTotal)
		if code == "token_invalid" {
			s.markTokenInvalid()
			return 0, "", ErrTokenInvalid
		}
		return 0, "", cerr
	}
	id, err := s.saveCaptured(ctx, cfg, now, date, slot, trigger, res, dur)
	if err != nil {
		s.recordFailedRun(ctx, now, trigger, date, slot, "save_failed", "保存快照失败", dur, res.detailOK, res.detailTotal, res.commentsOK, res.commentsTotal)
		return 0, "", err
	}
	return id, res.status, nil
}

// ---------------------------------------------------------------------------
// Public reads (hidden filtering + content scope)

func (s *Service) hiddenSet(ctx context.Context) (map[string]struct{}, error) {
	ids, err := s.hiddenIDs(ctx)
	if err != nil {
		return nil, err
	}
	m := make(map[string]struct{}, len(ids))
	for _, id := range ids {
		m[id] = struct{}{}
	}
	return m, nil
}

func (s *Service) hiddenIDs(ctx context.Context) ([]string, error) {
	var ids []string
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, `SELECT thread_id FROM hidden_threads WHERE hidden=1 ORDER BY thread_id`)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var id string
			if err := rows.Scan(&id); err != nil {
				return err
			}
			ids = append(ids, id)
		}
		return rows.Err()
	})
	return ids, err
}

func applyHiddenAndScope(board *Board, hidden map[string]struct{}, scope string) {
	if len(hidden) > 0 {
		kept := make([]Item, 0, len(board.Items))
		for _, it := range board.Items {
			if _, hide := hidden[it.ThreadID]; hide {
				continue
			}
			kept = append(kept, it)
		}
		board.Items = kept
	}
	if board.Items == nil {
		board.Items = []Item{}
	}
	if scope == ScopeSummary {
		board.ContentScope = ScopeSummary
		for i := range board.Items {
			board.Items[i].Detail.Content = ""
			board.Items[i].Detail.Images = []string{}
			board.Items[i].Comments = []Comment{}
			board.Items[i].CommentTotal = 0
			board.Items[i].CommentsCollected = 0
			board.Items[i].CommentsStatus = StatusOK
		}
	} else {
		board.ContentScope = ScopeFull
	}
}

func (s *Service) snapshotByID(ctx context.Context, id int64) (Board, error) {
	var payload string
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, `SELECT payload_json FROM hot_snapshots WHERE id=?`, id).Scan(&payload)
	})
	if errors.Is(err, sql.ErrNoRows) {
		return Board{}, ErrSnapshotNotFound
	}
	if err != nil {
		return Board{}, err
	}
	var board Board
	if err := json.Unmarshal([]byte(payload), &board); err != nil {
		return Board{}, err
	}
	board.SnapshotID = id
	return board, nil
}

// Latest returns the newest snapshot (the “today hot list”).
func (s *Service) Latest(ctx context.Context) (Board, error) {
	cfg := s.Config()
	if !cfg.DisplayEnabled {
		return Board{}, ErrDisabled
	}
	var id int64
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, `SELECT id FROM hot_snapshots ORDER BY id DESC LIMIT 1`).Scan(&id)
	})
	if errors.Is(err, sql.ErrNoRows) {
		return Board{}, ErrNoSnapshot
	}
	if err != nil {
		return Board{}, err
	}
	board, err := s.snapshotByID(ctx, id)
	if err != nil {
		return Board{}, err
	}
	hidden, err := s.hiddenSet(ctx)
	if err != nil {
		return Board{}, err
	}
	applyHiddenAndScope(&board, hidden, cfg.ContentScope)
	return board, nil
}

// ByID returns one snapshot (latest or historical) with hidden/scope applied.
func (s *Service) ByID(ctx context.Context, id int64) (Board, error) {
	cfg := s.Config()
	if !cfg.DisplayEnabled {
		return Board{}, ErrDisabled
	}
	board, err := s.snapshotByID(ctx, id)
	if err != nil {
		return Board{}, err
	}
	hidden, err := s.hiddenSet(ctx)
	if err != nil {
		return Board{}, err
	}
	applyHiddenAndScope(&board, hidden, cfg.ContentScope)
	return board, nil
}

// History returns the history catalog: exactly one edition per (date, slot),
// taking the newest snapshot when a slot was replaced by a manual refresh.
func (s *Service) History(ctx context.Context, limit int, beforeID int64) (entries []HistoryEntry, nextBeforeID int64, hasMore bool, err error) {
	cfg := s.Config()
	if !cfg.DisplayEnabled {
		return nil, 0, false, ErrDisabled
	}
	if limit <= 0 {
		limit = 30
	}
	if limit > 100 {
		limit = 100
	}
	hidden, err := s.hiddenSet(ctx)
	if err != nil {
		return nil, 0, false, err
	}
	type row struct {
		id        int64
		date      string
		slot      string
		captured  string
		itemCount int
		topJSON   string
		payload   string
	}
	var rowsOut []row
	err = s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := `SELECT s.id, s.date, s.slot, s.captured_at, s.item_count, s.top_json, s.payload_json
			FROM hot_snapshots s
			JOIN (SELECT date, slot, MAX(id) AS mid FROM hot_snapshots
			      WHERE slot IN (?,?) GROUP BY date, slot) m ON s.id = m.mid
			WHERE (? = 0 OR s.id < ?)
			ORDER BY s.id DESC LIMIT ?`
		rows, qerr := tx.QueryContext(ctx, q, SlotMorning, SlotEvening, beforeID, beforeID, limit+1)
		if qerr != nil {
			return qerr
		}
		defer rows.Close()
		for rows.Next() {
			var r row
			if err := rows.Scan(&r.id, &r.date, &r.slot, &r.captured, &r.itemCount, &r.topJSON, &r.payload); err != nil {
				return err
			}
			rowsOut = append(rowsOut, r)
		}
		return rows.Err()
	})
	if err != nil {
		return nil, 0, false, err
	}
	if len(rowsOut) > limit {
		hasMore = true
		rowsOut = rowsOut[:limit]
	}
	entries = make([]HistoryEntry, 0, len(rowsOut))
	for _, r := range rowsOut {
		top := []TopItem{}
		if len(hidden) > 0 {
			var b Board
			if json.Unmarshal([]byte(r.payload), &b) == nil {
				items := make([]Item, 0, len(b.Items))
				for _, it := range b.Items {
					if _, hide := hidden[it.ThreadID]; !hide {
						items = append(items, it)
					}
				}
				b.Items = items
				top = topFromBoard(b)
			}
		} else if err := json.Unmarshal([]byte(r.topJSON), &top); err != nil {
			top = []TopItem{}
		}
		entries = append(entries, HistoryEntry{
			SnapshotID: r.id, Date: r.date, Slot: r.slot, CapturedAt: r.captured,
			ItemCount: r.itemCount, Top: top,
		})
	}
	if hasMore && len(entries) > 0 {
		nextBeforeID = entries[len(entries)-1].SnapshotID
	}
	return entries, nextBeforeID, hasMore, nil
}

// HiddenList returns the public takedown list plus a version that changes on
// any add/remove so online clients can revalidate their cached snapshot.
func (s *Service) HiddenList(ctx context.Context) (version string, ids []string, err error) {
	ids, err = s.hiddenIDs(ctx)
	if err != nil {
		return "", nil, err
	}
	if ids == nil {
		ids = []string{}
	}
	var maxUpdated sql.NullString
	err = s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, `SELECT MAX(updated_at) FROM hidden_threads`).Scan(&maxUpdated)
	})
	if err != nil {
		return "", nil, err
	}
	version = fmt.Sprintf("%s-%d", maxUpdated.String, len(ids))
	if maxUpdated.String == "" {
		version = fmt.Sprintf("0-0")
	}
	return version, ids, nil
}

// SetHidden hides or restores a thread across the latest list and all history.
func (s *Service) SetHidden(ctx context.Context, threadID string, hidden bool, reason string) error {
	threadID = strings.TrimSpace(threadID)
	if threadID == "" {
		return errors.New("thread_id is required")
	}
	now := nowRFC3339(s.nowFn())
	flag := 0
	if hidden {
		flag = 1
	}
	return s.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `INSERT INTO hidden_threads (thread_id, hidden, reason, created_at, updated_at)
			VALUES (?,?,?,?,?)
			ON CONFLICT(thread_id) DO UPDATE SET hidden=excluded.hidden, reason=excluded.reason, updated_at=excluded.updated_at`,
			threadID, flag, reason, now, now)
		return err
	})
}

// HiddenAdminList returns the raw hidden_threads rows for the admin console.
type HiddenRow struct {
	ThreadID  string `json:"threadId"`
	Hidden    bool   `json:"hidden"`
	Reason    string `json:"reason,omitempty"`
	CreatedAt string `json:"createdAt"`
	UpdatedAt string `json:"updatedAt"`
}

func (s *Service) HiddenRows(ctx context.Context) ([]HiddenRow, error) {
	out := []HiddenRow{}
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, `SELECT thread_id, hidden, COALESCE(reason,''), created_at, updated_at
			FROM hidden_threads ORDER BY updated_at DESC, thread_id`)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var r HiddenRow
			var h int
			if err := rows.Scan(&r.ThreadID, &h, &r.Reason, &r.CreatedAt, &r.UpdatedAt); err != nil {
				return err
			}
			r.Hidden = h != 0
			out = append(out, r)
		}
		return rows.Err()
	})
	return out, err
}

// ---------------------------------------------------------------------------
// Admin operations

// UpdateToken validates a candidate cookie against the hot endpoint and only
// persists it when validation succeeds; on failure the old config is kept.
func (s *Service) UpdateToken(ctx context.Context, token string) error {
	token = strings.TrimSpace(token)
	if len(token) < 8 || len(token) > 512 || strings.ContainsAny(token, " \t\r\n") {
		return errors.New("凭证格式不正确")
	}
	cfg := s.Config()
	fetch := s.fetcher(token, cfg.Alias)
	if _, err := fetch.Hot(ctx, 1); err != nil {
		if zanao.IsAuthError(err) {
			return ErrTokenInvalid
		}
		return errors.New("凭证校验失败，请稍后重试")
	}
	now := s.nowFn()
	return s.updateConfig(func(c *Config) {
		c.UserToken = token
		c.TokenState = TokenStateOK
		c.TokenUpdatedAt = nowRFC3339(now)
		c.TokenLastValidatedAt = nowRFC3339(now)
	})
}

// SetEnabled toggles the two independent switches: crawl and display.
func (s *Service) SetEnabled(ctx context.Context, crawl, display *bool) error {
	return s.updateConfig(func(c *Config) {
		if crawl != nil {
			c.CrawlEnabled = *crawl
		}
		if display != nil {
			c.DisplayEnabled = *display
		}
	})
}

// SetScope switches content scope between full and summary.
func (s *Service) SetScope(ctx context.Context, scope string) error {
	switch strings.ToLower(strings.TrimSpace(scope)) {
	case ScopeFull, ScopeSummary:
	default:
		return errors.New("scope must be full or summary")
	}
	return s.updateConfig(func(c *Config) { c.ContentScope = strings.ToLower(strings.TrimSpace(scope)) })
}

// Status summarizes the data source for the admin console.
func (s *Service) Status(ctx context.Context) Status {
	cfg := s.Config()
	st := Status{
		CrawlEnabled: cfg.CrawlEnabled, DisplayEnabled: cfg.DisplayEnabled, ContentScope: cfg.ContentScope,
		TokenState: cfg.TokenState, TokenUpdatedAt: cfg.TokenUpdatedAt, TokenLastValidatedAt: cfg.TokenLastValidatedAt,
		Fetching: s.busy.Load(),
	}
	now := s.nowFn()
	_ = s.ensurePlans(ctx, now)
	_ = s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		// last success time
		var lastSuccess sql.NullString
		if err := tx.QueryRowContext(ctx, `SELECT captured_at FROM hot_snapshots ORDER BY id DESC LIMIT 1`).Scan(&lastSuccess); err == nil && lastSuccess.Valid {
			st.LastSuccessAt = lastSuccess.String
		}
		// last run
		var lr RunStatus
		var finished sql.NullString
		var date, slot sql.NullString
		var snapID sql.NullInt64
		err := tx.QueryRowContext(ctx, `SELECT id, started_at, finished_at, trigger, date, slot, status,
			COALESCE(error_code,''), COALESCE(error_message,''), COALESCE(duration_ms,0), snapshot_id,
			COALESCE(detail_ok,0), COALESCE(detail_total,0), COALESCE(comments_ok,0), COALESCE(comments_total,0)
			FROM hot_runs ORDER BY id DESC LIMIT 1`).Scan(&lr.ID, &lr.StartedAt, &finished, &lr.Trigger, &date, &slot,
			&lr.Status, &lr.ErrorCode, &lr.ErrorMessage, &lr.DurationMs, &snapID, &lr.DetailOK, &lr.DetailTotal,
			&lr.CommentsOK, &lr.CommentsTotal)
		if err == nil {
			lr.FinishedAt, lr.Date, lr.Slot, lr.SnapshotID = finished.String, date.String, slot.String, snapID.Int64
			st.LastRun = &lr
		}
		// consecutive failures since last success/partial
		_ = tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM hot_runs WHERE status=? AND id > COALESCE(
			(SELECT MAX(id) FROM hot_runs WHERE status IN (?,?)), 0)`, StatusFailed, StatusSuccess, StatusPartial).Scan(&st.ConsecutiveFailures)
		// last snapshot summary
		var le HistoryEntry
		var topJSON string
		if err := tx.QueryRowContext(ctx, `SELECT id, date, slot, captured_at, item_count, top_json
			FROM hot_snapshots ORDER BY id DESC LIMIT 1`).Scan(&le.SnapshotID, &le.Date, &le.Slot, &le.CapturedAt, &le.ItemCount, &topJSON); err == nil {
			le.Top = []TopItem{}
			_ = json.Unmarshal([]byte(topJSON), &le.Top)
			st.LastSnapshot = &le
		}
		_ = tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM hidden_threads WHERE hidden=1`).Scan(&st.HiddenCount)
		// upcoming runs: today's pending/failed + tomorrow's pending
		today := now.In(s.loc).Format("2006-01-02")
		tomorrow := now.In(s.loc).AddDate(0, 0, 1).Format("2006-01-02")
		rows, rerr := tx.QueryContext(ctx, `SELECT date, slot, planned_at, status, attempts,
			COALESCE(next_retry_at,''), COALESCE(snapshot_id,0) FROM hot_slots
			WHERE (date=? AND status IN (?,?)) OR (date=? AND status=?)
			ORDER BY date, CASE slot WHEN 'morning' THEN 0 ELSE 1 END`,
			today, StatusPending, StatusFailed, tomorrow, StatusPending)
		if rerr == nil {
			defer rows.Close()
			for rows.Next() {
				var si SlotInfo
				if rows.Scan(&si.Date, &si.Slot, &si.PlannedAt, &si.Status, &si.Attempts, &si.NextRetryAt, &si.SnapshotID) == nil {
					st.NextRuns = append(st.NextRuns, si)
				}
			}
		}
		if st.NextRuns == nil {
			st.NextRuns = []SlotInfo{}
		}
		return nil
	})
	return st
}
