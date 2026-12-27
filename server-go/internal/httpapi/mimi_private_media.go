package httpapi

import (
	"io"
	"net/http"
	"os"
	"strconv"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/media"
)

// servePrivateMedia streams a private original/preview file the way
// mimi_native_api.PrivateMedia + asset_reply do.
func (s *Server) servePrivateMedia(w http.ResponseWriter, path string) {
	f, err := openPrivateMedia(path)
	if err != nil {
		v2Error(w, apierr.New(404, "resource_not_found", "photo", "未找到请求的资源"))
		return
	}
	defer f.Close()
	h := w.Header()
	h.Set("Content-Type", f.mime)
	h.Set("Content-Length", strconv.FormatInt(f.size, 10))
	h.Set("Cache-Control", "private, no-store")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Content-Security-Policy", "default-src 'none'")
	w.WriteHeader(200)
	_, _ = io.CopyN(w, f.file, f.size)
}

type privateMedia struct {
	file *os.File
	size int64
	mime string
}

func (p *privateMedia) Close() error { return p.file.Close() }

func openPrivateMedia(path string) (*privateMedia, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	info, err := f.Stat()
	if err != nil || !info.Mode().IsRegular() || info.Size() <= 0 || info.Size() > 8*1024*1024 {
		f.Close()
		return nil, media.ErrInvalidImage
	}
	head := make([]byte, 12)
	n, _ := f.Read(head)
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		f.Close()
		return nil, err
	}
	return &privateMedia{file: f, size: info.Size(), mime: media.SniffMime(head[:n])}, nil
}
