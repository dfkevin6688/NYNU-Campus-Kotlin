package httpapi

import (
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strings"
)

// maxBodyDrain bounds how many unread request-body bytes are discarded before
// an early error response (mirrors Python Handler._drain_pending_body cap).
const maxBodyDrain = 8 << 20

// drainBody discards an unread request body (bounded) before an early error
// response so the client receives the 4xx reply instead of a TCP reset caused
// by closing a socket with unread data (HTTP/1.1 keep-alive or HTTP/2 RST).
func drainBody(r *http.Request, max int64) {
	if r == nil || r.Body == nil || r.Body == http.NoBody {
		return
	}
	remaining := r.ContentLength
	if remaining <= 0 {
		return
	}
	if remaining > max {
		remaining = max
	}
	_, _ = io.CopyN(io.Discard, r.Body, remaining)
}

var (
	reTerm  = regexp.MustCompile(`^20\d{2}-[12]$`)
	reCatID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	reRev24 = regexp.MustCompile(`^[a-f0-9]{24}$`)
)

// parseQueryForm parses an application/x-www-form-urlencoded body like
// Python's parse_qs (blank values are dropped).
func parseQueryForm(s string) (map[string][]string, error) {
	raw, err := url.ParseQuery(s)
	if err != nil {
		return nil, err
	}
	out := make(map[string][]string, len(raw))
	for k, vs := range raw {
		for _, v := range vs {
			if strings.TrimSpace(v) != "" || (k == "decision" || k == "action") {
				if v == "" {
					continue
				}
				out[k] = append(out[k], v)
			}
		}
	}
	return out, nil
}
