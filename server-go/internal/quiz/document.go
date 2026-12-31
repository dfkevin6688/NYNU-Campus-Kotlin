package quiz

import (
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/hex"
)

// Representation is one transfer encoding of a document. ETag is a strong
// validator for exactly these bytes.
type Representation struct {
	Body []byte
	ETag string
}

// Document is an immutable JSON payload in its identity and gzip forms.
// Encoding variants carry distinct strong ETags ("<sha256>" / "<sha256>-gzip")
// and share the same underlying content hash.
type Document struct {
	Identity Representation
	Gzip     Representation
}

func newDocument(body []byte) Document {
	sha := sha256Hex(body)
	return Document{
		Identity: Representation{Body: body, ETag: quoteETag(sha)},
		Gzip:     Representation{Body: gzipBytes(body), ETag: quoteETag(sha + "-gzip")},
	}
}

func sha256Hex(body []byte) string {
	sum := sha256.Sum256(body)
	return hex.EncodeToString(sum[:])
}

// gzipBytes compresses body in memory. Writing to a bytes.Buffer cannot fail
// with a short write, so compression errors are limited to programmer misuse.
func gzipBytes(body []byte) []byte {
	var buf bytes.Buffer
	zw := gzip.NewWriter(&buf)
	_, _ = zw.Write(body)
	if err := zw.Close(); err != nil {
		return nil
	}
	return buf.Bytes()
}

func quoteETag(etag string) string { return `"` + etag + `"` }

func isHexSHA256(s string) bool {
	if len(s) != 64 {
		return false
	}
	_, err := hex.DecodeString(s)
	return err == nil
}
