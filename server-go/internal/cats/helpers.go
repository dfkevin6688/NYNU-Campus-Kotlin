package cats

import (
	"encoding/base64"
	"encoding/json"
	"regexp"
	"strings"

	"nynu-campus/server-go/internal/apierr"
)

func jsonNumber(s string) any { return json.Number(s) }

var (
	idRe     = regexp.MustCompile(`^[a-f0-9]{32}$`)
	cursorRe = regexp.MustCompile(`^[0-9T:+.Z-]{0,40}\|[a-f0-9]{32}$`)
	base64Re = regexp.MustCompile(`^[A-Za-z0-9+/]*={0,2}$`)
	ticketRe = regexp.MustCompile(`^[A-F0-9]{16}$`)
	rev24Re  = regexp.MustCompile(`^[a-f0-9]{24}$`)
)

// decodeDataURL validates and decodes a "data:<mime>;base64,<payload>" string
// with the same strictness as Python's base64.b64decode(..., validate=True).
func decodeDataURL(value string) ([]byte, bool) {
	idx := strings.Index(value, ",")
	if idx < 0 {
		return nil, false
	}
	payload := value[idx+1:]
	if len(payload)%4 != 0 || !base64Re.MatchString(payload) {
		return nil, false
	}
	raw, err := base64.StdEncoding.DecodeString(payload)
	if err != nil {
		return nil, false
	}
	return raw, true
}

// anyToString converts a loosely typed v1 JSON value the way Python's
// str(value or "") would for strings/numbers/bools; nil becomes "".
func anyToString(v any) string {
	switch t := v.(type) {
	case nil:
		return ""
	case string:
		return t
	case bool:
		if t {
			return "True"
		}
		return "False"
	default:
		return ""
	}
}

// trimmedTrunc mirrors str(value or "").strip()[:n].
func trimmedTrunc(s string, n int) string {
	return strings.TrimSpace(truncRunesBytes(strings.TrimSpace(s), n))
}

func truncRunesBytes(s string, n int) string {
	count := 0
	for i := range s {
		if count == n {
			return s[:i]
		}
		count++
	}
	return s
}

func invalid(reason string) error { return apierr.InvalidRequest(reason) }
