package media

import (
	"context"
	"errors"
	"testing"
	"time"
)

func TestAcquireBoundedQueueRejectsExcess(t *testing.T) {
	s := NewStore(t.TempDir(), "", 1, 3_000_000)
	s.SetQueueLimit(1)
	if s.QueueLimit() != 1 {
		t.Fatalf("queue limit = %d", s.QueueLimit())
	}
	ctx := context.Background()
	if err := s.Acquire(ctx); err != nil {
		t.Fatalf("first acquire: %v", err)
	}
	// Second job may wait (queue capacity 1).
	secondDone := make(chan error, 1)
	go func() { secondDone <- s.Acquire(ctx) }()
	deadline := time.Now().Add(2 * time.Second)
	for len(s.waiters) != 1 {
		if time.Now().After(deadline) {
			t.Fatal("second job did not enter wait queue")
		}
		time.Sleep(2 * time.Millisecond)
	}
	// Third job must be rejected immediately without waiting.
	start := time.Now()
	if err := s.Acquire(ctx); !errors.Is(err, ErrBusy) {
		t.Fatalf("third acquire = %v, want ErrBusy", err)
	}
	if time.Since(start) > 200*time.Millisecond {
		t.Fatalf("rejection was not immediate: %v", time.Since(start))
	}
	select {
	case err := <-secondDone:
		t.Fatalf("second acquire returned before worker released: %v", err)
	default:
	}
	s.Release()
	select {
	case err := <-secondDone:
		if err != nil {
			t.Fatalf("second acquire after release: %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("second job did not acquire after release")
	}
	s.Release()
	if len(s.waiters) != 0 {
		t.Fatalf("waiters leaked: %d", len(s.waiters))
	}
}

func TestAcquireQueueZeroRejectsWhenBusyAndHonoursContext(t *testing.T) {
	s := NewStore(t.TempDir(), "", 1, 3_000_000)
	s.SetQueueLimit(0)
	if err := s.Acquire(context.Background()); err != nil {
		t.Fatal(err)
	}
	if err := s.Acquire(context.Background()); !errors.Is(err, ErrBusy) {
		t.Fatalf("queue zero busy acquire = %v, want ErrBusy", err)
	}
	s.Release()

	// Waiting job respects context cancellation and leaves no queued counter.
	s.SetQueueLimit(1)
	if err := s.Acquire(context.Background()); err != nil {
		t.Fatal(err)
	}
	cctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- s.Acquire(cctx) }()
	deadline := time.Now().Add(2 * time.Second)
	for len(s.waiters) != 1 {
		if time.Now().After(deadline) {
			t.Fatal("cancel job did not enter wait queue")
		}
		time.Sleep(2 * time.Millisecond)
	}
	cancel()
	select {
	case err := <-done:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("cancelled acquire = %v, want context.Canceled", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("cancelled acquire did not return")
	}
	s.Release()
}
