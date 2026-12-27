package tests_test

import (
	"context"
	"fmt"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestConcurrentLikesAreAtomic(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("并发猫")
	pid := e.photo(cat, true, adminToken)["photo_id"].(string)

	const workers = 24
	var wg sync.WaitGroup
	errs := make(chan string, workers*2)
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			r := e.v2Raw("photo/like", userToken, map[string]any{"photo_id": pid, "liked": true})
			if r.status != 200 {
				errs <- fmt.Sprintf("like status %d: %s", r.status, r.body)
			}
		}()
	}
	wg.Wait()
	close(errs)
	for msg := range errs {
		t.Fatal(msg)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM cat_photo_likes WHERE photo_id=?", pid); n != 1 {
		t.Fatalf("expected exactly 1 like row after concurrent idempotent likes, got %d", n)
	}
	// concurrent unlike + like mix must converge to a single consistent row
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			liked := i%2 == 0
			r := e.v2Raw("photo/like", userToken, map[string]any{"photo_id": pid, "liked": liked})
			if r.status != 200 {
				errs <- fmt.Sprintf("mixed like status %d: %s", r.status, r.body)
			}
		}(i)
	}
	wg.Wait()
	if n := e.queryInt("SELECT COUNT(*) FROM cat_photo_likes WHERE photo_id=?", pid); n != 0 && n != 1 {
		t.Fatalf("like row count inconsistent: %d", n)
	}
}

func TestConcurrentDeviceRegistration(t *testing.T) {
	e := newEnv(t)
	const workers = 12
	tok := "concurrent-device-token-01"
	codes := make(chan string, workers)
	var wg sync.WaitGroup
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			r := e.v2Raw("device", tok, map[string]any{"code": "CON-234"})
			if r.status != 200 {
				t.Errorf("register status %d: %s", r.status, r.body)
				return
			}
			data := r.json(t)["data"].(map[string]any)
			codes <- data["code"].(string)
		}()
	}
	wg.Wait()
	close(codes)
	first := ""
	for c := range codes {
		if first == "" {
			first = c
			continue
		}
		if c != first {
			t.Fatalf("concurrent registration returned different codes: %s vs %s", first, c)
		}
	}
	if n := e.queryInt("SELECT COUNT(*) FROM devices WHERE device_hash=?", hashToken(tok)); n != 1 {
		t.Fatalf("expected 1 device row, got %d", n)
	}
}

func TestConcurrentVotesRespectDailyLimit(t *testing.T) {
	e := newEnv(t)
	var cats []string
	for i := 0; i < 8; i++ {
		cats = append(cats, e.cat(fmt.Sprintf("投票猫%d", i)))
	}
	const workers = 16
	var wg sync.WaitGroup
	accepted := make(chan string, workers)
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			cat := cats[i%len(cats)]
			r := e.v2Raw("vote", userToken, map[string]any{"cat_id": cat})
			switch r.status {
			case 200:
				accepted <- cat
			case 409:
				// vote_limit expected once quota exhausted; must be the right code
				if code := r.json(t)["error"].(map[string]any)["code"]; code != "vote_limit" {
					t.Errorf("unexpected 409 code: %v", code)
				}
			default:
				t.Errorf("unexpected vote status %d: %s", r.status, r.body)
			}
		}(i)
	}
	wg.Wait()
	close(accepted)
	distinct := map[string]bool{}
	for c := range accepted {
		distinct[c] = true
	}
	if len(distinct) != 5 {
		t.Fatalf("expected exactly 5 distinct accepted votes, got %d", len(distinct))
	}
	if n := e.queryInt("SELECT COUNT(*) FROM cat_votes WHERE device_hash=?", hashToken(userToken)); n > 5 {
		t.Fatalf("daily vote limit exceeded: %d rows", n)
	}
}

func TestConcurrentReviewVotes(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("公审猫")
	up := e.photo(cat, false, userToken)
	task := up["task_id"].(string)
	yesVoters := []string{"race-yes-voter-0001", "race-yes-voter-0002", "race-yes-voter-0003", "race-yes-voter-0004"}
	skipVoters := []string{"race-skip-voter-001", "race-skip-voter-002", "race-skip-voter-003"}
	var wg sync.WaitGroup
	for _, tok := range append(append([]string{}, yesVoters...), skipVoters...) {
		wg.Add(1)
		vote := "yes"
		if strings.Contains(tok, "skip") {
			vote = "skip"
		}
		go func(tok, vote string) {
			defer wg.Done()
			r := e.v2Raw("review/vote", tok, map[string]any{"task_id": task, "vote": vote})
			// Votes arriving after the decision is reached are rejected as closed.
			if r.status != 200 {
				if r.status == 409 {
					if code := r.json(t)["error"].(map[string]any)["code"]; code != "state_conflict" {
						t.Errorf("vote by %s rejected with unexpected code %v", tok, code)
					}
					return
				}
				t.Errorf("vote by %s failed: %d %s", tok, r.status, r.body)
			}
		}(tok, vote)
	}
	wg.Wait()
	var status string
	var vf, va, vs int
	var err error
	err = e.db.Read(t.Context(), func(ctx context.Context, tx *sqlTx) error {
		return tx.QueryRowContext(ctx, "SELECT status,votes_for,votes_against,votes_skip FROM review_tasks WHERE task_id=?", task).Scan(&status, &vf, &va, &vs)
	})
	if err != nil {
		t.Fatalf("read task: %v", err)
	}
	if status != "approved" || vf != 4 || va != 0 || vs < 1 || vs > 3 {
		t.Fatalf("concurrent review votes inconsistent: status=%s for=%d against=%d skip=%d", status, vf, va, vs)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM review_votes WHERE task_id=?", task); n != int64(vf+va+vs) {
		t.Fatalf("vote rows (%d) must equal tallied votes (%d)", n, vf+va+vs)
	}
	if e.queryString("SELECT status FROM cat_photos WHERE photo_id=?", up["photo_id"]) != "approved" {
		t.Fatalf("photo should be approved after quorum")
	}
}

func TestConcurrentUploadsAndIdentityTransfer(t *testing.T) {
	e := newEnv(t)
	cat := e.cat("并发上传猫")
	const workers = 5
	var wg sync.WaitGroup
	ids := make(chan string, workers)
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			r := e.v2Raw("photos", adminToken, map[string]any{"cat_id": cat, "image": e.image, "direct": true})
			if r.status != 202 {
				t.Errorf("upload failed: %d %s", r.status, r.body)
				return
			}
			ids <- r.json(t)["data"].(map[string]any)["photo_id"].(string)
		}()
	}
	wg.Wait()
	close(ids)
	seen := map[string]bool{}
	for id := range ids {
		if seen[id] {
			t.Fatalf("duplicate photo id %s", id)
		}
		seen[id] = true
	}
	if len(seen) != workers {
		t.Fatalf("expected %d unique uploads, got %d", workers, len(seen))
	}
	if n := e.queryInt("SELECT COUNT(*) FROM cat_photos WHERE cat_id=? AND status='approved'", cat); n != workers {
		t.Fatalf("expected %d approved photos, got %d", workers, n)
	}
	// concurrent identity transfer retry must produce one receipt and one device
	legacy := "race-legacy-token-0001"
	canonical := "race-canonical-token-1"
	e.v2("device", legacy, 200, map[string]any{"code": "RAC-234"})
	expires := e.queryInt("SELECT 1")
	_ = expires
	e.exec(`INSERT INTO identity_canary(id,legacy_hash,canonical_hash,expires_epoch) VALUES (1,?,?,4102444800)
		ON CONFLICT(id) DO UPDATE SET legacy_hash=excluded.legacy_hash,canonical_hash=excluded.canonical_hash,expires_epoch=excluded.expires_epoch`,
		hashToken(legacy), hashToken(canonical))
	e.exec("UPDATE identity_policy SET accept_new=1 WHERE id=1")
	errCh := make(chan string, 6)
	for i := 0; i < 6; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			r := e.v2Raw("device", canonical, map[string]any{"legacy_token": legacy, "identity_migration": "preserve_history_v1", "code": "RAC-234"})
			if r.status != 200 {
				errCh <- fmt.Sprintf("transfer status %d: %s", r.status, r.body)
				return
			}
			data := r.json(t)["data"].(map[string]any)
			if data["identity_migrated"] != true || data["code"] != "RAC-234" {
				errCh <- fmt.Sprintf("unexpected transfer data: %v", data)
			}
		}()
	}
	wg.Wait()
	close(errCh)
	for msg := range errCh {
		t.Fatal(msg)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM identity_migrations WHERE legacy_hash=?", hashToken(legacy)); n != 1 {
		t.Fatalf("expected 1 migration receipt, got %d", n)
	}
	if n := e.queryInt("SELECT COUNT(*) FROM devices WHERE device_hash IN (?,?)", hashToken(legacy), hashToken(canonical)); n != 1 {
		t.Fatalf("expected only canonical device row, got %d", n)
	}
}

func TestCleanupRecoversAfterTransactionFailure(t *testing.T) {
	e := newEnv(t)
	const add = "insert into media_cleanup(path,photo_id,stamp,next_try) values('thumb/absent.jpg','absent','0',0)"
	const count = "select count(*) from media_cleanup"
	e.exec(add)
	e.exec("create trigger fail_cleanup before delete on media_cleanup begin select raise(abort,'fixture'); end")
	e.catSvc.ScheduleMediaCleanup(time.Second)
	e.catSvc.ScheduleMediaCleanup(time.Second)
	time.Sleep(1500 * time.Millisecond)
	if e.queryInt(count) != 1 {
		t.Fatal("failed drain must preserve job")
	}
	e.exec("drop trigger fail_cleanup")
	deadline := time.Now().Add(6 * time.Second)
	for e.queryInt(count) != 0 {
		if time.Now().After(deadline) {
			t.Fatal("retry did not recover without another deletion")
		}
		time.Sleep(50 * time.Millisecond)
	}
	e.catSvc.StopCleanup()
	e.exec(add)
	e.catSvc.ScheduleMediaCleanup(time.Second)
	time.Sleep(1100 * time.Millisecond)
	if e.queryInt(count) != 1 {
		t.Fatal("cleanup resumed after stop")
	}
}
