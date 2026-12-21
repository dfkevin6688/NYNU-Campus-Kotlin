// Package apputil contains small pure helpers shared across packages
// (Beijing time, UUID checks, regexes that mirror the Python service).
package apputil

import (
	"crypto/rand"
	"encoding/hex"
	"regexp"
	"strings"
	"time"
)

// Beijing is the fixed UTC+8 zone used for every stored timestamp.
var Beijing = time.FixedZone("CST", 8*3600)

// Now returns the current instant in Beijing time.
func Now() time.Time { return time.Now().In(Beijing) }

// IsoNow mirrors campus_service.iso_now("seconds"): 2026-12-21T19:35:05+08:00.
func IsoNow() string { return Now().Format("2006-01-02T15:04:05-07:00") }

// IsoNowMicro mirrors iso_now("microseconds"): 2026-12-21T19:35:05.123456+08:00.
func IsoNowMicro() string { return Now().Format("2006-01-02T15:04:05.000000-07:00") }

// Today returns today's date string in Beijing time.
func Today() string { return Now().Format("2006-01-02") }

// DayString converts a time to the Beijing date string.
func DayString(t time.Time) string { return t.In(Beijing).Format("2006-01-02") }

// ParseDay validates YYYY-MM-DD and returns the Beijing midnight of that day.
func ParseDay(value string) (time.Time, bool) {
	if !reDay.MatchString(value) {
		return time.Time{}, false
	}
	t, err := time.ParseInLocation("2006-01-02", value, Beijing)
	if err != nil {
		return time.Time{}, false
	}
	return t, true
}

// AddDays returns the YYYY-MM-DD string offset by n days from a day string.
func AddDays(day string, n int) string {
	t, ok := ParseDay(day)
	if !ok {
		return day
	}
	return t.AddDate(0, 0, n).Format("2006-01-02")
}

// DaysBetween returns b - a in whole days for YYYY-MM-DD strings.
func DaysBetween(a, b string) int {
	ta, ok1 := ParseDay(a)
	tb, ok2 := ParseDay(b)
	if !ok1 || !ok2 {
		return 0
	}
	return int(tb.Sub(ta).Hours() / 24)
}

// RandomHex returns n random bytes hex encoded (length 2n).
func RandomHex(n int) string {
	buf := make([]byte, n)
	if _, err := rand.Read(buf); err != nil {
		panic(err)
	}
	return hex.EncodeToString(buf)
}

// NewDeviceCode returns a code like "ABC-234" using the unambiguous alphabet.
func NewDeviceCode() string {
	const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
	buf := make([]byte, 6)
	_, _ = rand.Read(buf)
	var b strings.Builder
	for i, v := range buf {
		if i == 3 {
			b.WriteByte('-')
		}
		b.WriteByte(alphabet[int(v)%len(alphabet)])
	}
	return b.String()
}

// TruncRunes truncates s to at most n Unicode code points (Python s[:n]).
func TruncRunes(s string, n int) string {
	if n <= 0 {
		return ""
	}
	count := 0
	for i := range s {
		if count == n {
			return s[:i]
		}
		count++
	}
	return s
}

var (
	reDay  = regexp.MustCompile(`^\d{4}-\d{2}-\d{2}$`)
	reUUID = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[0-9a-f]{4}-[0-9a-f]{12}$`)
)

// IsUUID mirrors campus_service.is_uuid: canonical lowercase UUID version 4 only.
func IsUUID(value string) bool {
	if len(value) != 36 {
		return false
	}
	return reUUID.MatchString(value)
}

// Matches reports whether the compiled pattern fully matches value.
func Matches(pattern *regexp.Regexp, value string) bool {
	return pattern.MatchString(value)
}

// PythonISO renders t like Python's datetime.isoformat(): microseconds are
// included only when non-zero, and the offset is +08:00.
func PythonISO(t time.Time) string {
	t = t.In(Beijing)
	if t.Nanosecond()/1000 == 0 {
		return t.Format("2006-01-02T15:04:05-07:00")
	}
	return t.Format("2006-01-02T15:04:05.000000-07:00")
}

// NormalizeTimestamp mirrors mimi_native_api.normalized_date: parse an ISO
// timestamp (naive values are interpreted as Beijing time) and render it in
// ISO 8601 with offset. Returns nil for empty or unparseable input.
func NormalizeTimestamp(raw string) *string {
	if raw == "" {
		return nil
	}
	if t, ok := ParseFlexibleISO(raw); ok {
		s := PythonISO(t)
		return &s
	}
	return nil
}

// ParseFlexibleISO parses the timestamp shapes produced by Python's
// datetime.isoformat() and SQLite datetime('now'), treating naive values as Beijing time.
func ParseFlexibleISO(raw string) (time.Time, bool) {
	if t, err := time.Parse(time.RFC3339Nano, raw); err == nil {
		return t.In(Beijing), true
	}
	layouts := []string{
		"2006-01-02T15:04:05.999999999",
		"2006-01-02 15:04:05.999999999",
		"2006-01-02T15:04:05",
		"2006-01-02 15:04:05",
		"2006-01-02",
	}
	for _, layout := range layouts {
		if t, err := time.ParseInLocation(layout, raw, Beijing); err == nil {
			return t, true
		}
	}
	return time.Time{}, false
}

// VersionKey mirrors version_key: numeric tuple sort (returned as comparable slice).
func VersionKey(value string) []int {
	core := value
	if i := strings.Index(value, "-"); i >= 0 {
		core = value[:i]
	}
	parts := strings.FieldsFunc(core, func(r rune) bool { return r == '.' || r == '_' })
	out := make([]int, 0, len(parts))
	for _, part := range parts {
		n := 0
		allDigits := part != ""
		for _, r := range part {
			if r < '0' || r > '9' {
				allDigits = false
				break
			}
			n = n*10 + int(r-'0')
		}
		if !allDigits {
			n = 0
		}
		out = append(out, n)
	}
	return out
}

// CompareVersionKeys compares two version keys numerically; missing parts are 0.
func CompareVersionKeys(a, b []int) int {
	n := len(a)
	if len(b) > n {
		n = len(b)
	}
	for i := 0; i < n; i++ {
		av, bv := 0, 0
		if i < len(a) {
			av = a[i]
		}
		if i < len(b) {
			bv = b[i]
		}
		if av < bv {
			return -1
		}
		if av > bv {
			return 1
		}
	}
	return 0
}
