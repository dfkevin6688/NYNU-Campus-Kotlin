package httpapi

import (
	"bytes"
	"strconv"
	"sync"
	"time"
)

type bytesBuffer = bytes.Buffer

func itoa(n int) string { return strconv.Itoa(n) }

// rateLimiter mirrors Handler.limited: fixed one-minute windows keyed by
// (caller, scope), in-process only (single Go process replaces 2 Gunicorn workers).
type rateLimiter struct {
	mu      sync.Mutex
	windows map[rateKey]rateWindow
	now     func() time.Time
}

type rateKey struct{ caller, scope string }
type rateWindow struct {
	minute int64
	count  int
}

func newRateLimiter() *rateLimiter {
	return &rateLimiter{windows: map[rateKey]rateWindow{}, now: time.Now}
}

// limited reports whether the call exceeds quota (and counts it).
func (l *rateLimiter) limited(caller, scope string, quota int) bool {
	minute := l.now().Unix() / 60
	l.mu.Lock()
	defer l.mu.Unlock()
	if len(l.windows) > 4096 {
		for k, w := range l.windows {
			if w.minute != minute {
				delete(l.windows, k)
			}
		}
		if len(l.windows) > 4096 {
			return true
		}
	}
	key := rateKey{caller, scope}
	w := l.windows[key]
	if w.minute == minute {
		w.count++
	} else {
		w = rateWindow{minute: minute, count: 1}
	}
	l.windows[key] = w
	return w.count > quota
}
