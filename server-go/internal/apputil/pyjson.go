package apputil

import (
	"fmt"
	"strconv"
	"strings"
)

// PyJSONString renders a Go string exactly like Python's json.dumps(s) with
// ensure_ascii=True (default) or False.
func PyJSONString(s string, ensureASCII bool) string {
	var b strings.Builder
	b.WriteByte('"')
	for _, r := range s {
		switch r {
		case '"':
			b.WriteString(`\"`)
		case '\\':
			b.WriteString(`\\`)
		case '\b':
			b.WriteString(`\b`)
		case '\f':
			b.WriteString(`\f`)
		case '\n':
			b.WriteString(`\n`)
		case '\r':
			b.WriteString(`\r`)
		case '\t':
			b.WriteString(`\t`)
		default:
			switch {
			case r < 0x20:
				fmt.Fprintf(&b, `\u%04x`, r)
			case r < 0x7f:
				b.WriteRune(r)
			case ensureASCII:
				if r > 0xffff {
					r -= 0x10000
					hi := 0xd800 + (r >> 10)
					lo := 0xdc00 + (r & 0x3ff)
					fmt.Fprintf(&b, `\u%04x\u%04x`, hi, lo)
				} else {
					fmt.Fprintf(&b, `\u%04x`, r)
				}
			default:
				b.WriteRune(r)
			}
		}
	}
	b.WriteByte('"')
	return b.String()
}

// PyCompactList renders a list of JSON-ready values using Python's
// json.dumps(value, separators=(",", ":"), ensure_ascii=ensureASCII).
func PyCompactList(values []string, ensureASCII bool) string {
	return "[" + strings.Join(values, ",") + "]"
}

// PyDefaultList renders a list of JSON-ready values using Python's
// json.dumps(value, ensure_ascii=ensureASCII) default separators (", ", ": ").
func PyDefaultList(values []string, ensureASCII bool) string {
	return "[" + strings.Join(values, ", ") + "]"
}

// PyInt renders an int as JSON.
func PyInt(n int64) string { return strconv.FormatInt(n, 10) }

// PyBool renders a bool as JSON.
func PyBool(b bool) string {
	if b {
		return "true"
	}
	return "false"
}
