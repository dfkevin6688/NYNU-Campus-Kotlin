// Package httpapi wires the HTTP surface: v1 legacy routes, the v2 native Mimi
// contract, the restricted HD map distribution endpoints and the admin mount.
package httpapi

import (
	"encoding/json"
	"net/http"

	"nynu-campus/server-go/internal/apierr"
)

// DefaultCSP is the Content-Security-Policy for JSON responses (mirrors Python).
const DefaultCSP = "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; img-src data:"

func marshalJSON(v any) ([]byte, error) {
	var buf bytesBuffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		return nil, err
	}
	b := buf.Bytes()
	// Encoder.Encode appends a newline; Python json.dumps does not.
	if n := len(b); n > 0 && b[n-1] == '\n' {
		b = b[:n-1]
	}
	return b, nil
}

// writeRaw writes a body with the standard API headers.
func writeRaw(w http.ResponseWriter, status int, contentType string, body []byte, headers [][2]string, csp string) {
	h := w.Header()
	h.Set("Content-Type", contentType)
	h.Set("Content-Length", itoa(len(body)))
	h.Set("Cache-Control", "no-store")
	h.Set("X-Content-Type-Options", "nosniff")
	if csp != "" {
		h.Set("Content-Security-Policy", csp)
	}
	for _, kv := range headers {
		// 显式传入的响应头（如 Cache-Control）覆盖默认值，避免出现 no-store 与 public 并存的双重头。
		h.Set(kv[0], kv[1])
	}
	w.WriteHeader(status)
	if len(body) > 0 {
		_, _ = w.Write(body)
	}
}

// replyJSON mirrors Handler.reply for JSON payloads.
func replyJSON(w http.ResponseWriter, status int, payload any, headers ...[2]string) {
	body, err := marshalJSON(payload)
	if err != nil {
		body = []byte(`{"error":"请求暂时无法处理"}`)
		status = 500
	}
	writeRaw(w, status, "application/json; charset=utf-8", body, headers, DefaultCSP)
}

// replyHTML writes an HTML admin page.
func replyHTML(w http.ResponseWriter, status int, htmlBody string, headers ...[2]string) {
	writeRaw(w, status, "text/html; charset=utf-8", []byte(htmlBody), headers, DefaultCSP)
}

// v1Error writes the generic legacy error body.
func v1Error(w http.ResponseWriter, status int) {
	replyJSON(w, status, map[string]any{"error": "请求暂时无法处理"})
}

// v2Envelope wraps a success payload.
func v2OK(w http.ResponseWriter, status int, data any) {
	replyJSON(w, status, map[string]any{"ok": true, "data": data})
}

// v2Error writes the v2 error envelope.
func v2Error(w http.ResponseWriter, e *apierr.Error) {
	body := map[string]any{"code": e.Code, "message": e.Message}
	for k, v := range e.Details {
		body[k] = v
	}
	replyJSON(w, e.Status, map[string]any{"ok": false, "error": body})
}
