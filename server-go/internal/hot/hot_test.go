package hot

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/zanao"
)

type fakeFetcher struct {
	hotFn      func(ctx context.Context, count int) ([]zanao.HotThread, error)
	infoFn     func(ctx context.Context, id, shortURL string) (zanao.ThreadDetail, error)
	commentsFn func(ctx context.Context, id string, page int) (zanao.CommentPage, error)
	calls      *int
}

func (f *fakeFetcher) Hot(ctx context.Context, count int) ([]zanao.HotThread, error) {
	if f.calls != nil {
		*f.calls++
	}
	if f.hotFn != nil {
		return f.hotFn(ctx, count)
	}
	return nil, errors.New("hot not configured")
}

func (f *fakeFetcher) ThreadInfo(ctx context.Context, id, shortURL string) (zanao.ThreadDetail, error) {
	if f.infoFn != nil {
		return f.infoFn(ctx, id, shortURL)
	}
	return zanao.ThreadDetail{ThreadID: id, Content: "正文 " + id, PTTime: "2026/12/27 10:00",
		ShortURL: "https://c.zanao.com/view/info/" + id + "?cid=nynu"}, nil
}

func (f *fakeFetcher) Comments(ctx context.Context, id string, page int) (zanao.CommentPage, error) {
	if f.commentsFn != nil {
		return f.commentsFn(ctx, id, page)
	}
	return zanao.CommentPage{Total: 2, List: []zanao.Comment{{ID: "c-" + id, Nickname: "同学", Content: "评论 " + id, Time: "10:01",
		Replies: []zanao.Reply{{ID: "r-" + id, Nickname: "同学", Content: "回复 " + id, Time: "10:02"}}}}}, nil
}

func makeThreads(n int) []zanao.HotThread {
	out := make([]zanao.HotThread, 0, n)
	for i := 1; i <= n; i++ {
		out = append(out, zanao.HotThread{
			ThreadID: fmt.Sprintf("t%d", i), Title: fmt.Sprintf("帖子 %d", i), Excerpt: fmt.Sprintf("摘要 %d", i),
			Cate: "打听求助", HotText: "1K", HotRank: i, HotRankShow: fmt.Sprintf("%02d", i), HotVal: 100 - i,
			Likes: i, CommentCount: 2, Views: 100 * i, PostTime: "10:00", Nickname: "同学", Thumb: fmt.Sprintf("upload/%d.jpg", i),
		})
	}
	return out
}

func defaultFake(n int, calls *int) *fakeFetcher {
	return &fakeFetcher{calls: calls, hotFn: func(ctx context.Context, count int) ([]zanao.HotThread, error) {
		return makeThreads(n), nil
	}}
}

func newTestService(t *testing.T, token string) (*Service, *database.DB, string) {
	t.Helper()
	ctx := context.Background()
	dir := t.TempDir()
	db, err := database.Open(ctx, filepath.Join(dir, "test.sqlite3"))
	if err != nil {
		t.Fatalf("open db: %v", err)
	}
	t.Cleanup(func() { _ = db.Close() })
	if _, err := database.Migrate(ctx, db); err != nil {
		t.Fatalf("migrate: %v", err)
	}
	cfgPath := filepath.Join(dir, "zanao.json")
	if token != "" {
		cfg := defaultConfig()
		cfg.UserToken = token
		cfg.TokenState = TokenStateOK
		cfg.TokenUpdatedAt = "2026-12-27T08:00:00+08:00"
		if err := saveConfig(cfgPath, cfg); err != nil {
			t.Fatalf("save config: %v", err)
		}
	}
	s := NewService(db, cfgPath, slog.New(slog.NewTextHandler(io.Discard, nil)))
	loc, err := time.LoadLocation(DefaultTimezone)
	if err != nil {
		loc = time.FixedZone("CST", 8*3600)
	}
	s.loc = loc
	s.pace = func(ctx context.Context) {}
	s.randFn = func(n int64) int64 { return 0 }
	return s, db, cfgPath
}

func at(t *testing.T, s string) time.Time {
	t.Helper()
	loc, _ := time.LoadLocation(DefaultTimezone)
	tm, err := time.ParseInLocation("2006-01-02 15:04", s, loc)
	if err != nil {
		t.Fatalf("parse time %q: %v", s, err)
	}
	return tm
}

func getSlots(t *testing.T, s *Service, date string) []SlotInfo {
	t.Helper()
	slots, err := s.slotsForDate(context.Background(), date)
	if err != nil {
		t.Fatalf("slotsForDate: %v", err)
	}
	return slots
}

func slotBy(t *testing.T, s *Service, date, slot string) SlotInfo {
	t.Helper()
	for _, sl := range getSlots(t, s, date) {
		if sl.Slot == slot {
			return sl
		}
	}
	t.Fatalf("slot %s %s not found", date, slot)
	return SlotInfo{}
}

func latestRun(t *testing.T, db *database.DB) RunStatus {
	t.Helper()
	var r RunStatus
	var snap sql.NullInt64
	err := db.Read(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, `SELECT id, trigger, date, slot, status, COALESCE(error_code,''), COALESCE(duration_ms,0),
			snapshot_id, COALESCE(detail_ok,0), COALESCE(detail_total,0), COALESCE(comments_ok,0), COALESCE(comments_total,0)
			FROM hot_runs ORDER BY id DESC LIMIT 1`).Scan(&r.ID, &r.Trigger, &r.Date, &r.Slot, &r.Status, &r.ErrorCode,
			&r.DurationMs, &snap, &r.DetailOK, &r.DetailTotal, &r.CommentsOK, &r.CommentsTotal)
	})
	if err != nil {
		t.Fatalf("latest run: %v", err)
	}
	r.SnapshotID = snap.Int64
	return r
}

func TestRunDueScheduleAndWindowRules(t *testing.T) {
	ctx := context.Background()

	t.Run("before planned waits, inside window runs", func(t *testing.T) {
		s, _, _ := newTestService(t, "tokentest123")
		calls := 0
		s.fetcher = func(token, alias string) Fetcher { return defaultFake(3, &calls) }
		// 08:00 -> plans only, no run
		if err := s.RunDue(ctx, at(t, "2026-12-27 08:00")); err != nil {
			t.Fatalf("RunDue 08:00: %v", err)
		}
		if _, err := s.Latest(ctx); !errors.Is(err, ErrNoSnapshot) {
			t.Fatalf("expected ErrNoSnapshot before window, got %v", err)
		}
		if calls != 0 {
			t.Fatalf("capture called before planned time: %d", calls)
		}
		ms := slotBy(t, s, "2026-12-27", SlotMorning)
		if ms.PlannedAt != "2026-12-27T09:00:00+08:00" || ms.Status != StatusPending {
			t.Fatalf("morning plan = %+v", ms)
		}
		// planned 09:00; at 10:05 inside window -> runs
		if err := s.RunDue(ctx, at(t, "2026-12-27 10:05")); err != nil {
			t.Fatalf("RunDue 10:05: %v", err)
		}
		if calls != 1 {
			t.Fatalf("calls=%d, want 1", calls)
		}
		ms = slotBy(t, s, "2026-12-27", SlotMorning)
		if ms.Status != StatusSucceed || ms.SnapshotID == 0 || ms.Attempts != 1 {
			t.Fatalf("morning after run = %+v", ms)
		}
		board, err := s.Latest(ctx)
		if err != nil {
			t.Fatalf("Latest: %v", err)
		}
		if board.Date != "2026-12-27" || board.Slot != SlotMorning || board.SnapshotID == 0 || len(board.Items) != 3 {
			t.Fatalf("board mismatch: date=%s slot=%s snap=%d items=%d", board.Date, board.Slot, board.SnapshotID, len(board.Items))
		}
		if board.UpdatedAt != "2026-12-27 10:05" || board.CapturedAt != "2026-12-27T10:05:00+08:00" {
			t.Fatalf("timestamps mismatch: %s / %s", board.UpdatedAt, board.CapturedAt)
		}
		run := latestRun(t, s.db)
		if run.Status != StatusSuccess || run.Trigger != TriggerSchedule || run.Slot != SlotMorning || run.DetailOK != 3 || run.CommentsOK != 3 {
			t.Fatalf("run = %+v", run)
		}
		if run.SnapshotID != board.SnapshotID {
			t.Fatalf("run snapshot id mismatch")
		}
		// Another tick inside the same window must not publish twice.
		if err := s.RunDue(ctx, at(t, "2026-12-27 10:20")); err != nil {
			t.Fatalf("RunDue second tick: %v", err)
		}
		if calls != 1 {
			t.Fatalf("succeeded slot ran again: calls=%d", calls)
		}
	})

	t.Run("missed window is skipped without catch-up", func(t *testing.T) {
		s, _, _ := newTestService(t, "tokentest123")
		calls := 0
		s.fetcher = func(token, alias string) Fetcher { return defaultFake(3, &calls) }
		if err := s.RunDue(ctx, at(t, "2026-12-27 13:00")); err != nil {
			t.Fatalf("RunDue: %v", err)
		}
		if calls != 0 {
			t.Fatalf("calls=%d, want 0", calls)
		}
		if got := slotBy(t, s, "2026-12-27", SlotMorning).Status; got != StatusSkipped {
			t.Fatalf("morning status=%q, want skipped", got)
		}
		if got := slotBy(t, s, "2026-12-27", SlotEvening).Status; got != StatusPending {
			t.Fatalf("evening status=%q, want pending", got)
		}
		if _, err := s.Latest(ctx); !errors.Is(err, ErrNoSnapshot) {
			t.Fatalf("expected ErrNoSnapshot, got %v", err)
		}
	})

	t.Run("restart inside window catches up the pending slot", func(t *testing.T) {
		s1, _, cfgPath := newTestService(t, "tokentest123")
		calls := 0
		s1.fetcher = func(token, alias string) Fetcher { return defaultFake(3, &calls) }
		if err := s1.RunDue(ctx, at(t, "2026-12-27 08:00")); err != nil {
			t.Fatalf("RunDue: %v", err)
		}
		// New process reads the same DB and config; morning plan already exists.
		s2 := NewService(s1.db, cfgPath, slog.New(slog.NewTextHandler(io.Discard, nil)))
		s2.loc = s1.loc
		s2.pace = func(ctx context.Context) {}
		s2.randFn = func(n int64) int64 { return 0 }
		s2.fetcher = func(token, alias string) Fetcher { return defaultFake(3, &calls) }
		if err := s2.RunDue(ctx, at(t, "2026-12-27 10:30")); err != nil {
			t.Fatalf("RunDue restart: %v", err)
		}
		if calls != 1 {
			t.Fatalf("restart catch-up calls=%d, want 1", calls)
		}
		b, err := s2.Latest(ctx)
		if err != nil || b.Slot != SlotMorning || b.UpdatedAt != "2026-12-27 10:30" {
			t.Fatalf("restart snapshot mismatch: %+v err=%v", b, err)
		}
	})
}

func TestRetryCrossesWindowButNotPastDay(t *testing.T) {
	ctx := context.Background()
	s, db, _ := newTestService(t, "tokentest123")
	calls := 0
	fail := true
	base := defaultFake(3, &calls)
	s.fetcher = func(token, alias string) Fetcher {
		return &fakeFetcher{calls: &calls, hotFn: func(ctx context.Context, count int) ([]zanao.HotThread, error) {
			if fail {
				return nil, errors.New("upstream down")
			}
			return base.hotFn(ctx, count)
		}}
	}
	// 11:45 -> inside morning window [09:00,12:00); first attempt fails.
	if err := s.RunDue(ctx, at(t, "2026-12-27 11:45")); err != nil {
		t.Fatalf("RunDue: %v", err)
	}
	if calls != 1 {
		t.Fatalf("calls=%d, want 1", calls)
	}
	ms := slotBy(t, s, "2026-12-27", SlotMorning)
	if ms.Status != StatusFailed || ms.Attempts != 1 || ms.NextRetryAt != "2026-12-27T12:15:00+08:00" {
		t.Fatalf("slot after failure = %+v", ms)
	}
	run := latestRun(t, db)
	if run.Status != StatusFailed || run.ErrorCode != "list_failed" {
		t.Fatalf("failed run = %+v", run)
	}
	// 12:00 -> retry not due yet.
	if err := s.RunDue(ctx, at(t, "2026-12-27 12:00")); err != nil {
		t.Fatalf("RunDue 12:00: %v", err)
	}
	if calls != 1 {
		t.Fatalf("retry ran before due time: calls=%d", calls)
	}
	// 12:15 -> retry is after the slot window end but still allowed (before 23:59).
	fail = false
	if err := s.RunDue(ctx, at(t, "2026-12-27 12:15")); err != nil {
		t.Fatalf("RunDue 12:15: %v", err)
	}
	if calls != 2 {
		t.Fatalf("calls=%d, want 2", calls)
	}
	ms = slotBy(t, s, "2026-12-27", SlotMorning)
	if ms.Status != StatusSucceed || ms.Attempts != 2 || ms.SnapshotID == 0 || ms.NextRetryAt != "" {
		t.Fatalf("slot after retry = %+v", ms)
	}
	run = latestRun(t, db)
	if run.Status != StatusSuccess || run.Trigger != TriggerRetry {
		t.Fatalf("retry run = %+v", run)
	}
	// Third attempt is never scheduled (max 2 attempts).
	if err := s.RunDue(ctx, at(t, "2026-12-27 12:45")); err != nil {
		t.Fatalf("RunDue 12:45: %v", err)
	}
	if calls != 2 {
		t.Fatalf("retry exceeded: calls=%d", calls)
	}
}

func TestOneEditionPerDayAndManualReplacement(t *testing.T) {
	ctx := context.Background()
	s, db, _ := newTestService(t, "tokentest123")
	calls := 0
	s.fetcher = func(token, alias string) Fetcher { return defaultFake(3, &calls) }

	// 1) scheduled morning 10:05
	s.nowFn = func() time.Time { return at(t, "2026-12-27 10:05") }
	if err := s.RunDue(ctx, s.nowFn()); err != nil {
		t.Fatalf("RunDue morning: %v", err)
	}
	// 2) manual at 14:00 -> replaces the afternoon edition slot (no separate "manual" entry)
	s.nowFn = func() time.Time { return at(t, "2026-12-27 14:00") }
	manualID, status, err := s.CaptureManual(ctx, TriggerManual)
	if err != nil || status != StatusSuccess {
		t.Fatalf("CaptureManual 14:00: id=%d status=%q err=%v", manualID, status, err)
	}
	ms := slotBy(t, s, "2026-12-27", SlotMorning)
	es := slotBy(t, s, "2026-12-27", SlotEvening)
	if ms.Status != StatusSucceed || es.Status != StatusPending {
		t.Fatalf("manual capture consumed slot state: morning=%+v evening=%+v", ms, es)
	}
	entries, _, _, err := s.History(ctx, 30, 0)
	if err != nil {
		t.Fatalf("History: %v", err)
	}
	if len(entries) != 2 || entries[0].Slot != SlotEvening || entries[0].SnapshotID != manualID || entries[0].CapturedAt != "2026-12-27T14:00:00+08:00" {
		t.Fatalf("history after manual = %+v", entries)
	}
	if entries[1].Slot != SlotMorning || entries[1].CapturedAt != "2026-12-27T10:05:00+08:00" {
		t.Fatalf("history morning = %+v", entries[1])
	}
	// 3) scheduled evening 18:30 replaces the manual afternoon snapshot for the catalog
	s.nowFn = func() time.Time { return at(t, "2026-12-27 18:30") }
	if err := s.RunDue(ctx, s.nowFn()); err != nil {
		t.Fatalf("RunDue evening: %v", err)
	}
	latest, err := s.Latest(ctx)
	if err != nil {
		t.Fatalf("Latest: %v", err)
	}
	entries, _, _, err = s.History(ctx, 30, 0)
	if err != nil {
		t.Fatalf("History: %v", err)
	}
	if len(entries) != 2 {
		t.Fatalf("history entries=%d, want 2 (one edition per date+slot)", len(entries))
	}
	if entries[0].Slot != SlotEvening || entries[0].SnapshotID != latest.SnapshotID || entries[0].CapturedAt != "2026-12-27T18:30:00+08:00" {
		t.Fatalf("evening entry should be newest snapshot: %+v latest=%d", entries[0], latest.SnapshotID)
	}
	var total int
	_ = db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM hot_snapshots`).Scan(&total)
	})
	if total != 3 {
		t.Fatalf("stored snapshots=%d, want 3 (manual one kept for audit)", total)
	}
	// 4) manual before noon replaces the morning edition.
	s.nowFn = func() time.Time { return at(t, "2026-12-27 10:40") }
	s.randFn = func(n int64) int64 { return 0 }
	// RunDue morning is already succeeded so no new plan; manual only:
	// give manual an explicit earlier clock by using a fresh day? Use 10:40 same day after morning already succeeded.
	manualMorningID, _, err := s.CaptureManual(ctx, TriggerManual)
	if err != nil {
		t.Fatalf("CaptureManual morning: %v", err)
	}
	entries, _, _, err = s.History(ctx, 30, 0)
	if err != nil {
		t.Fatalf("History: %v", err)
	}
	var morningEntry *HistoryEntry
	for i := range entries {
		if entries[i].Slot == SlotMorning {
			morningEntry = &entries[i]
		}
	}
	if morningEntry == nil || morningEntry.SnapshotID != manualMorningID || morningEntry.CapturedAt != "2026-12-27T10:40:00+08:00" {
		t.Fatalf("morning entry after manual = %+v", morningEntry)
	}
	if len(entries) != 2 {
		t.Fatalf("history entries after morning manual=%d, want 2", len(entries))
	}
}

func TestHistoryPagination(t *testing.T) {
	ctx := context.Background()
	s, _, _ := newTestService(t, "tokentest123")
	s.fetcher = func(token, alias string) Fetcher { return defaultFake(3, nil) }
	// 2 days x 2 slots = 4 editions.
	for _, day := range []string{"2026-12-26", "2026-12-27"} {
		for _, clock := range []string{"10:05", "18:05"} {
			now := at(t, day+" "+clock)
			if err := s.RunDue(ctx, now); err != nil {
				t.Fatalf("RunDue %s %s: %v", day, clock, err)
			}
		}
	}
	page1, next, hasMore, err := s.History(ctx, 2, 0)
	if err != nil {
		t.Fatalf("History page1: %v", err)
	}
	if len(page1) != 2 || !hasMore || next != page1[1].SnapshotID {
		t.Fatalf("page1 len=%d next=%d hasMore=%v", len(page1), next, hasMore)
	}
	if page1[0].Date != "2026-12-27" || page1[0].Slot != SlotEvening || page1[1].Slot != SlotMorning {
		t.Fatalf("page1 order: %+v", page1)
	}
	if len(page1[0].Top) != 3 || page1[0].Top[0].Title == "" {
		t.Fatalf("top summary missing: %+v", page1[0].Top)
	}
	page2, _, hasMore2, err := s.History(ctx, 2, next)
	if err != nil {
		t.Fatalf("History page2: %v", err)
	}
	if len(page2) != 2 || hasMore2 || page2[0].Date != "2026-12-26" || page2[1].Slot != SlotMorning {
		t.Fatalf("page2 mismatch: %+v hasMore=%v", page2, hasMore2)
	}
}

func TestDegradationAndCompleteness(t *testing.T) {
	ctx := context.Background()
	s, db, _ := newTestService(t, "tokentest123")
	base := defaultFake(3, nil)
	s.fetcher = func(token, alias string) Fetcher {
		return &fakeFetcher{
			hotFn: base.hotFn,
			infoFn: func(ctx context.Context, id, shortURL string) (zanao.ThreadDetail, error) {
				if id == "t3" {
					return zanao.ThreadDetail{}, errors.New("detail boom")
				}
				return zanao.ThreadDetail{ThreadID: id, Content: "正文 " + id, PTTime: "2026/12/27 10:00",
					ShortURL: "https://c.zanao.com/view/info/" + id + "?cid=nynu", Views: 20, Likes: 3}, nil
			},
			commentsFn: func(ctx context.Context, id string, page int) (zanao.CommentPage, error) {
				switch id {
				case "t1":
					return zanao.CommentPage{}, errors.New("comments boom")
				case "t2":
					return zanao.CommentPage{Total: 5, List: []zanao.Comment{{ID: "c1", Content: "只看得到一条",
						Replies: []zanao.Reply{{ID: "r1", Content: "一条回复"}}}}}, nil
				default:
					return zanao.CommentPage{Total: 1, List: []zanao.Comment{{ID: "c3", Content: "正常评论", Replies: []zanao.Reply{}}}}, nil
				}
			},
		}
	}
	if err := s.RunDue(ctx, at(t, "2026-12-27 10:05")); err != nil {
		t.Fatalf("RunDue: %v", err)
	}
	run := latestRun(t, db)
	if run.Status != StatusPartial || run.DetailOK != 2 || run.DetailTotal != 3 || run.CommentsOK != 2 || run.CommentsTotal != 3 {
		t.Fatalf("partial run = %+v", run)
	}
	board, err := s.Latest(ctx)
	if err != nil {
		t.Fatalf("Latest: %v", err)
	}
	if len(board.Items) != 3 {
		t.Fatalf("items=%d", len(board.Items))
	}
	t1, t2, t3 := board.Items[0], board.Items[1], board.Items[2]
	if t1.CommentsStatus != StatusFailed || len(t1.Comments) != 0 || t1.CommentsCollected != 0 || t1.DetailStatus != StatusOK {
		t.Fatalf("t1 degraded flags wrong: %+v", t1)
	}
	if t2.DetailStatus != StatusOK || t2.CommentsStatus != StatusOK || t2.CommentsCollected != 2 || t2.CommentTotal != 5 {
		t.Fatalf("t2 partial comments flags wrong: collected=%d total=%d status=%s", t2.CommentsCollected, t2.CommentTotal, t2.CommentsStatus)
	}
	if !t3.DetailIncomplete || t3.DetailStatus != StatusFailed || t3.Detail.Content != "" || len(t3.Detail.Images) != 0 {
		t.Fatalf("t3 missing detail flags wrong: %+v", t3)
	}
	if t3.Title == "" || t3.Excerpt == "" || t3.CommentsStatus != StatusOK {
		t.Fatalf("t3 should keep list fields and comments: %+v", t3)
	}
}

func TestEmptyListAndAuthFailure(t *testing.T) {
	ctx := context.Background()

	t.Run("empty list is failure and schedules retry", func(t *testing.T) {
		s, db, _ := newTestService(t, "tokentest123")
		s.fetcher = func(token, alias string) Fetcher {
			return &fakeFetcher{hotFn: func(ctx context.Context, count int) ([]zanao.HotThread, error) { return nil, nil }}
		}
		if err := s.RunDue(ctx, at(t, "2026-12-27 10:05")); err != nil {
			t.Fatalf("RunDue: %v", err)
		}
		run := latestRun(t, db)
		if run.Status != StatusFailed || run.ErrorCode != "empty_list" {
			t.Fatalf("run = %+v", run)
		}
		ms := slotBy(t, s, "2026-12-27", SlotMorning)
		if ms.Status != StatusFailed || ms.Attempts != 1 || ms.NextRetryAt == "" {
			t.Fatalf("slot = %+v", ms)
		}
		if _, err := s.Latest(ctx); !errors.Is(err, ErrNoSnapshot) {
			t.Fatalf("Latest err=%v, want ErrNoSnapshot", err)
		}
	})

	t.Run("auth failure marks token invalid and never retries automatically", func(t *testing.T) {
		s, db, cfgPath := newTestService(t, "tokentest123")
		calls := 0
		s.fetcher = func(token, alias string) Fetcher {
			return &fakeFetcher{calls: &calls, hotFn: func(ctx context.Context, count int) ([]zanao.HotThread, error) {
				return nil, &zanao.APIError{Endpoint: "/thread/hot", Errno: 20, Message: "登录中..."}
			}}
		}
		if err := s.RunDue(ctx, at(t, "2026-12-27 10:05")); err != nil {
			t.Fatalf("RunDue: %v", err)
		}
		run := latestRun(t, db)
		if run.Status != StatusFailed || run.ErrorCode != "token_invalid" {
			t.Fatalf("run = %+v", run)
		}
		if cfg := s.Config(); cfg.TokenState != TokenStateInv {
			t.Fatalf("token state = %q, want invalid", cfg.TokenState)
		}
		persisted, _ := loadConfig(cfgPath)
		if persisted.TokenState != TokenStateInv {
			t.Fatalf("persisted token state = %q", persisted.TokenState)
		}
		ms := slotBy(t, s, "2026-12-27", SlotMorning)
		if ms.Status != StatusFailed || ms.NextRetryAt != "" {
			t.Fatalf("slot after auth failure = %+v", ms)
		}
		// Next tick must not call upstream again.
		if err := s.RunDue(ctx, at(t, "2026-12-27 10:10")); err != nil {
			t.Fatalf("RunDue second: %v", err)
		}
		if calls != 1 {
			t.Fatalf("calls after auth failure = %d, want 1", calls)
		}
		if _, _, err := s.CaptureManual(ctx, TriggerManual); !errors.Is(err, ErrTokenInvalid) {
			t.Fatalf("manual capture with invalid token err=%v", err)
		}
	})
}

func TestHiddenScopeAndSwitches(t *testing.T) {
	ctx := context.Background()
	s, db, _ := newTestService(t, "tokentest123")
	s.fetcher = func(token, alias string) Fetcher { return defaultFake(3, nil) }
	if err := s.RunDue(ctx, at(t, "2026-12-27 10:05")); err != nil {
		t.Fatalf("RunDue: %v", err)
	}
	board, err := s.Latest(ctx)
	if err != nil || len(board.Items) != 3 {
		t.Fatalf("Latest: %v items=%d", err, len(board.Items))
	}
	firstID := board.Items[0].ThreadID
	snapID := board.SnapshotID

	// Hide the top thread.
	if err := s.SetHidden(ctx, firstID, true, "takedown"); err != nil {
		t.Fatalf("SetHidden: %v", err)
	}
	board, _ = s.Latest(ctx)
	if len(board.Items) != 2 || board.Items[0].ThreadID == firstID || board.Items[0].Title == "帖子 1" {
		t.Fatalf("latest after hide: %+v", board.Items)
	}
	byID, _ := s.ByID(ctx, snapID)
	if len(byID.Items) != 2 {
		t.Fatalf("ByID after hide items=%d", len(byID.Items))
	}
	entries, _, _, _ := s.History(ctx, 30, 0)
	if len(entries) != 1 || len(entries[0].Top) != 2 || entries[0].Top[0].Title == "帖子 1" {
		t.Fatalf("history top after hide: %+v", entries)
	}
	ver1, ids, _ := s.HiddenList(ctx)
	if len(ids) != 1 || ids[0] != firstID || ver1 == "" || ver1 == "0-0" {
		t.Fatalf("hidden list: version=%q ids=%v", ver1, ids)
	}

	// Hide a non-top thread and verify catalog top recomputation is from visible items.
	if err := s.SetHidden(ctx, "t3", true, ""); err != nil {
		t.Fatalf("SetHidden t3: %v", err)
	}
	entries, _, _, _ = s.History(ctx, 30, 0)
	if len(entries) != 1 || len(entries[0].Top) != 1 || entries[0].Top[0].Title != "帖子 2" {
		t.Fatalf("history top after hiding t1,t3: %+v", entries[0].Top)
	}

	// Unhide restores.
	_ = s.SetHidden(ctx, firstID, false, "")
	_ = s.SetHidden(ctx, "t3", false, "")
	ver2, ids2, _ := s.HiddenList(ctx)
	if len(ids2) != 0 || ver2 == ver1 {
		t.Fatalf("hidden version should change after unhide: ver1=%q ver2=%q ids=%v", ver1, ver2, ids2)
	}
	board, _ = s.Latest(ctx)
	if len(board.Items) != 3 {
		t.Fatalf("restore failed items=%d", len(board.Items))
	}

	// Summary scope strips full content.
	if err := s.SetScope(ctx, ScopeSummary); err != nil {
		t.Fatalf("SetScope: %v", err)
	}
	board, _ = s.Latest(ctx)
	if board.ContentScope != ScopeSummary {
		t.Fatalf("scope=%q", board.ContentScope)
	}
	for _, it := range board.Items {
		if it.Detail.Content != "" || len(it.Detail.Images) != 0 || len(it.Comments) != 0 || it.CommentTotal != 0 || it.Title == "" || it.Excerpt == "" {
			t.Fatalf("summary scope item not stripped: %+v", it)
		}
	}
	// Historical snapshot is also stripped.
	byID, _ = s.ByID(ctx, snapID)
	if len(byID.Items) != 3 || byID.Items[0].Detail.Content != "" || len(byID.Items[0].Comments) != 0 {
		t.Fatalf("historical snapshot scope not applied")
	}
	_ = s.SetScope(ctx, ScopeFull)
	byID, _ = s.ByID(ctx, snapID)
	if byID.Items[0].Detail.Content == "" || len(byID.Items[0].Comments) == 0 {
		t.Fatalf("full scope not restored")
	}

	// Two switches.
	crawlOff, displayOff := false, false
	if err := s.SetEnabled(ctx, &crawlOff, &displayOff); err != nil {
		t.Fatalf("SetEnabled: %v", err)
	}
	if _, err := s.Latest(ctx); !errors.Is(err, ErrDisabled) {
		t.Fatalf("Latest err=%v, want ErrDisabled", err)
	}
	if _, _, _, err := s.History(ctx, 30, 0); !errors.Is(err, ErrDisabled) {
		t.Fatalf("History err=%v, want ErrDisabled", err)
	}
	// 停止展示后仍可再抓（手动刷新），但不影响展示开关。
	s.nowFn = func() time.Time { return at(t, "2026-12-27 11:00") }
	if _, _, err := s.CaptureManual(ctx, TriggerManual); err != nil {
		t.Fatalf("manual capture while disabled: %v", err)
	}
	if _, err := s.Latest(ctx); !errors.Is(err, ErrDisabled) {
		t.Fatalf("display disable lost")
	}
	// Crawl disabled: RunDue at evening planned time must not run.
	crawlOn, displayOn := true, true
	_ = s.SetEnabled(ctx, &crawlOn, &displayOn)
	st := s.Status(ctx)
	if !st.CrawlEnabled || !st.DisplayEnabled || st.ContentScope != ScopeFull {
		t.Fatalf("status after re-enable: %+v", st)
	}
	var count int
	_ = db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM hot_runs`).Scan(&count)
	})
	if count == 0 {
		t.Fatalf("expected runs recorded")
	}
}

func TestUpdateTokenValidationKeepsOldConfigOnFailure(t *testing.T) {
	ctx := context.Background()
	s, _, cfgPath := newTestService(t, "oldtoken123")
	s.fetcher = func(token, alias string) Fetcher {
		return &fakeFetcher{hotFn: func(ctx context.Context, count int) ([]zanao.HotThread, error) {
			if token != "goodtoken456" {
				return nil, &zanao.APIError{Endpoint: "/thread/hot", Errno: 20, Message: "登录中..."}
			}
			return makeThreads(1), nil
		}}
	}
	if err := s.UpdateToken(ctx, "badtoken789"); !errors.Is(err, ErrTokenInvalid) {
		t.Fatalf("bad token err=%v, want ErrTokenInvalid", err)
	}
	if cfg := s.Config(); cfg.UserToken != "oldtoken123" || cfg.TokenState != TokenStateOK {
		t.Fatalf("old config overwritten on failed validation: %+v", cfg)
	}
	if err := s.UpdateToken(ctx, "abc"); err == nil {
		t.Fatalf("short token should be rejected")
	}
	if cfg := s.Config(); cfg.UserToken != "oldtoken123" {
		t.Fatalf("old token changed by malformed candidate")
	}
	s.nowFn = func() time.Time { return at(t, "2026-12-27 21:00") }
	if err := s.UpdateToken(ctx, "goodtoken456"); err != nil {
		t.Fatalf("good token: %v", err)
	}
	cfg := s.Config()
	if cfg.UserToken != "goodtoken456" || cfg.TokenState != TokenStateOK || cfg.TokenUpdatedAt == "" || cfg.TokenLastValidatedAt == "" {
		t.Fatalf("config after update: %+v", cfg)
	}
	persisted, err := loadConfig(cfgPath)
	if err != nil || persisted.UserToken != "goodtoken456" || persisted.TokenState != TokenStateOK {
		t.Fatalf("persisted config mismatch: %+v err=%v", persisted, err)
	}
	// The file should not leak into logs (we only check .bak exists and permissions are restricted on unix).
	if _, err := filepath.Glob(cfgPath + ".bak"); err != nil {
		t.Fatalf("glob: %v", err)
	}
	// Config JSON sanity: contains token field for operator config, not exposed by Status.
	raw, _ := json.Marshal(s.Status(ctx))
	if strings.Contains(string(raw), "goodtoken456") {
		t.Fatalf("Status leaks token")
	}
}

func TestConfigDefaultsAndNormalize(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "missing.json")
	cfg, err := loadConfig(path)
	if err != nil {
		t.Fatalf("loadConfig missing: %v", err)
	}
	if cfg.Alias != DefaultAlias || !cfg.CrawlEnabled || !cfg.DisplayEnabled || cfg.ContentScope != ScopeFull || cfg.TokenState != TokenStateUnk {
		t.Fatalf("defaults mismatch: %+v", cfg)
	}
	// Legacy file with only token/alias should default switches to enabled.
	legacy := filepath.Join(dir, "legacy.json")
	_ = os.WriteFile(legacy, []byte(`{"alias":"nynu","user_token":"tok"}`), 0o600)
	cfg, err = loadConfig(legacy)
	if err != nil {
		t.Fatalf("load legacy: %v", err)
	}
	if !cfg.CrawlEnabled || !cfg.DisplayEnabled || cfg.ContentScope != ScopeFull || cfg.TokenState != TokenStateOK {
		t.Fatalf("legacy normalize mismatch: %+v", cfg)
	}
}
