// Package media implements image validation, EXIF orientation handling,
// resizing, WebP/JPEG encoding and the content-addressed derived asset store.
//
// Layout under the configured cat directory (NYNU_CAT_DIR):
//
//	original/<photo_id>.<ext>               私有原图归档：逐字节保留的上传原始字节
//	                                         （ext 为 jpg/png/webp/gif，由真实解码格式决定；
//	                                        可含 EXIF/GPS 等私有元数据，仅鉴权接口可读）
//	thumb/<photo_id>.jpg                    私有 300x300 裁剪缩略图（重编码，不含 EXIF/GPS）
//	view/<photo_id>.<sha256>.webp           公开派生小图 ≤360px（重编码，已剥离元数据）
//	browse/<photo_id>.<sha256>.webp         公开派生大图 ≤1080px（重编码，已剥离元数据）
//	covers/<cat_id>.<sha256>.webp           公开派生封面 ≤160px（重编码，已剥离元数据）
//	cover-sources/<cat_id>.<sha256>.jpg     私有封面源 600x600 JPEG（重编码）
//	pending/view|browse/<photo>.webp        待审派生图（私有，批准后发布为公开）
//
// 原图归档与公开派生图严格分离：只有 view/browse/covers 目录由 Nginx 公开，original/
// thumb/cover-sources/pending 永不进入公开静态目录。
package media

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"image"
	"image/draw"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"io"
	"math"
	"os"
	"path/filepath"
	"strings"

	"github.com/gen2brain/webp"
	xdraw "golang.org/x/image/draw"
	_ "golang.org/x/image/webp"

	"nynu-campus/server-go/internal/monitor"
)

// Asset kinds and their maximum edge and WebP quality (mirrors versioned_asset).
var assetSpec = map[string]struct {
	size    int
	quality int
}{
	"view":   {360, 78},
	"browse": {1080, 80},
	"covers": {160, 80},
}

// Errors returned by image processing. Callers translate them to API errors.
var (
	ErrInvalidImage = errors.New("invalid image")
	ErrDimensions   = errors.New("invalid image dimensions")
	ErrTooLarge     = errors.New("image too large")
	// ErrBusy is returned when the worker is busy and the bounded wait queue
	// is full. Callers map it to HTTP 503 without decoding more images.
	ErrBusy = errors.New("media queue full")
)

// Store owns the media directory and bounds concurrent image processing.
type Store struct {
	Dir        string
	BaseURL    string
	maxPixels  int64
	sem        chan struct{}
	waiters    chan struct{}
	queueLimit int
	metrics    *monitor.Metrics
}

// DefaultQueueLimit bounds how many image jobs may wait for a worker in
// non-configured (test/development) stores.
const DefaultQueueLimit = 4

const (
	// DefaultMaxDecodePixels fits square 1707px Android uploads (1707*1707 =
	// 2,914,849) while rejecting 12MP+ phone originals on low-memory hosts.
	DefaultMaxDecodePixels int64 = 3_000_000
	// FallbackSafeMaxPixels is the hard ceiling when a dynamic-enabled build
	// unexpectedly falls back to the high-memory transpiled Go encoder.
	FallbackSafeMaxPixels int64 = 3_000_000
)

// EffectiveMaxPixels applies the fallback safety ceiling. A dynamic-enabled
// build that cannot load libwebp must never process large images through the
// transpiled Go encoder; explicit static/nodynamic builds are governed only
// by the configured limit (production validation caps configuration too).
func EffectiveMaxPixels(configured int64, buildTag string, fallback bool) int64 {
	if configured <= 0 {
		configured = DefaultMaxDecodePixels
	}
	if fallback && buildTag == "dynamic-enabled" && configured > FallbackSafeMaxPixels {
		return FallbackSafeMaxPixels
	}
	return configured
}

// NewStore creates a Store. workers bounds concurrent CPU-heavy image jobs.
func NewStore(dir, baseURL string, workers int, maxPixels int64) *Store {
	if workers < 1 {
		workers = 1
	}
	wb := WebPBackend()
	maxPixels = EffectiveMaxPixels(maxPixels, wb.BuildTag, wb.Fallback)
	return &Store{
		Dir: dir, BaseURL: strings.TrimRight(baseURL, "/"), maxPixels: maxPixels,
		sem: make(chan struct{}, workers), queueLimit: DefaultQueueLimit,
		waiters: make(chan struct{}, DefaultQueueLimit),
	}
}

// SetQueueLimit bounds the number of jobs allowed to wait for a worker.
// limit=0 rejects immediately when the worker is busy. Must be called before
// serving requests; production configuration allows 1..2.
func (s *Store) SetQueueLimit(limit int) {
	if limit < 0 {
		limit = 0
	}
	s.queueLimit = limit
	if limit == 0 {
		s.waiters = nil
		return
	}
	s.waiters = make(chan struct{}, limit)
}

// QueueLimit returns the configured wait-queue bound.
func (s *Store) QueueLimit() int { return s.queueLimit }

// MaxDecodePixels returns the effective pixel ceiling enforced before full decode.
func (s *Store) MaxDecodePixels() int64 { return s.maxPixels }

// SetMetrics attaches the optional business monitor for worker queue gauges.
// It must be called before serving requests.
func (s *Store) SetMetrics(m *monitor.Metrics) { s.metrics = m }

// Acquire obtains a media worker slot, waiting only if the bounded wait queue
// has room. When the worker and queue are saturated it returns ErrBusy
// immediately so callers can fail fast instead of retaining request bodies.
func (s *Store) Acquire(ctx context.Context) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	// Fast path: worker slot free, no queue bookkeeping needed.
	select {
	case s.sem <- struct{}{}:
		if s.metrics != nil {
			s.metrics.ImageJobActive(1)
		}
		return nil
	default:
	}
	if s.waiters == nil {
		return ErrBusy
	}
	select {
	case s.waiters <- struct{}{}:
	default:
		return ErrBusy
	}
	if s.metrics != nil {
		s.metrics.ImageJobQueued(1)
	}
	select {
	case s.sem <- struct{}{}:
		<-s.waiters
		if s.metrics != nil {
			s.metrics.ImageJobQueued(-1)
			s.metrics.ImageJobActive(1)
		}
		return nil
	case <-ctx.Done():
		<-s.waiters
		if s.metrics != nil {
			s.metrics.ImageJobQueued(-1)
		}
		return ctx.Err()
	}
}

// Release frees a worker slot.
func (s *Store) Release() {
	if s.metrics != nil {
		s.metrics.ImageJobActive(-1)
	}
	<-s.sem
}

// Rel converts a stored path (relative or legacy absolute under Dir) to a
// slash-separated relative path.
func (s *Store) Rel(p string) string {
	if p == "" {
		return ""
	}
	clean := filepath.Clean(p)
	if filepath.IsAbs(clean) {
		base := filepath.Clean(s.Dir)
		if rel, err := filepath.Rel(base, clean); err == nil && !strings.HasPrefix(rel, "..") {
			return filepath.ToSlash(rel)
		}
		return filepath.ToSlash(clean)
	}
	return filepath.ToSlash(clean)
}

// Abs resolves a stored path (relative to Dir, or absolute) to a filesystem path.
func (s *Store) Abs(p string) string {
	if p == "" {
		return ""
	}
	if filepath.IsAbs(p) {
		return filepath.Clean(p)
	}
	return filepath.Join(s.Dir, filepath.FromSlash(p))
}

// AbsUnder resolves p and verifies that it stays inside Dir (defence in depth).
func (s *Store) AbsUnder(p string) (string, bool) {
	abs := s.Abs(p)
	base := filepath.Clean(s.Dir)
	rel, err := filepath.Rel(base, abs)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		return "", false
	}
	return abs, true
}

// AssetURL mirrors asset_url: returns the public URL when the versioned file
// exists, otherwise "".
func (s *Store) AssetURL(kind, identifier, revision string) string {
	if revision == "" || identifier == "" {
		return ""
	}
	name := identifier + "." + revision + ".webp"
	info, err := os.Stat(filepath.Join(s.Dir, kind, name))
	if err != nil || !info.Mode().IsRegular() {
		return ""
	}
	return s.BaseURL + "/" + kind + "/" + name
}

// PendingAssetDataURL returns a data URL for a pending derived asset (review previews).
func (s *Store) PendingAssetDataURL(kind, photoID, revision string) string {
	if revision == "" {
		return ""
	}
	raw, err := os.ReadFile(filepath.Join(s.Dir, "pending", kind, photoID+"."+revision+".webp"))
	if err != nil {
		return ""
	}
	return "data:image/webp;base64," + base64Encode(raw)
}

// JPEGDataURL encodes a JPEG file as a data URL (thumb_data).
func JPEGDataURL(p string) string {
	raw, err := os.ReadFile(p)
	if err != nil {
		return ""
	}
	return "data:image/jpeg;base64," + base64Encode(raw)
}

// FileDataURL encodes a private original file as a data URL using the MIME
// type detected from its actual bytes (JPEG/PNG/WebP/GIF), so v1 clients see
// the true format instead of a hardcoded image/jpeg prefix.
func FileDataURL(p string) string {
	raw, err := os.ReadFile(p)
	if err != nil || len(raw) == 0 {
		return ""
	}
	mime := SniffMime(raw)
	if mime == "application/octet-stream" {
		mime = "image/jpeg"
	}
	return "data:" + mime + ";base64," + base64Encode(raw)
}

// WebPDataURL encodes a WebP file as a data URL (webp_data).
func WebPDataURL(p string) string {
	raw, err := os.ReadFile(p)
	if err != nil {
		return ""
	}
	return "data:image/webp;base64," + base64Encode(raw)
}

// SniffMime mirrors mimi_native_api.PrivateMedia's content-type detection.
func SniffMime(head []byte) string {
	switch {
	case bytes.HasPrefix(head, []byte{0xff, 0xd8, 0xff}):
		return "image/jpeg"
	case bytes.HasPrefix(head, []byte{0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a}):
		return "image/png"
	case len(head) >= 12 && string(head[:4]) == "RIFF" && string(head[8:12]) == "WEBP":
		return "image/webp"
	case bytes.HasPrefix(head, []byte("GIF87a")) || bytes.HasPrefix(head, []byte("GIF89a")):
		return "image/gif"
	}
	return "application/octet-stream"
}

// withinPixelLimit reports whether w*h fits maxPixels without integer
// overflow (division avoids multiplying potentially huge header dimensions).
func withinPixelLimit(w, h int, maxPixels int64) bool {
	if w <= 0 || h <= 0 || maxPixels <= 0 {
		return false
	}
	iw, ih := int64(w), int64(h)
	if iw > maxPixels {
		return false
	}
	return ih <= maxPixels/iw
}

// DecodeConfigSafe decodes only the image header and rejects invalid/oversized
// pixel counts before any full decode or WebP encoding takes place.
func (s *Store) DecodeConfigSafe(raw []byte) (image.Config, string, error) {
	cfg, format, err := image.DecodeConfig(bytes.NewReader(raw))
	if err != nil {
		return image.Config{}, "", ErrInvalidImage
	}
	if !withinPixelLimit(cfg.Width, cfg.Height, s.maxPixels) {
		return image.Config{}, "", ErrDimensions
	}
	return cfg, format, nil
}

// decodeRGB decodes raw with header validation, applies EXIF orientation and
// converts to 8-bit RGB (no alpha), mimicking PIL open().verify()+convert("RGB")+exif_transpose.
func (s *Store) decodeRGB(raw []byte) (*image.RGBA, error) {
	cfg, format, err := s.DecodeConfigSafe(raw)
	if err != nil {
		return nil, err
	}
	img, _, err := image.Decode(bytes.NewReader(raw))
	if err != nil {
		return nil, ErrInvalidImage
	}
	if format == "jpeg" {
		if orientation := jpegOrientation(raw); orientation > 1 {
			img = applyOrientation(img, orientation)
		}
	}
	_ = cfg
	return toRGB(img), nil
}

// toRGB converts any image to *image.RGBA with opaque pixels, using raw RGB for
// non-premultiplied sources (PIL drops alpha instead of compositing on black).
func toRGB(src image.Image) *image.RGBA {
	b := src.Bounds()
	w, h := b.Dx(), b.Dy()
	dst := image.NewRGBA(image.Rect(0, 0, w, h))
	if nrgba, ok := src.(*image.NRGBA); ok {
		for y := 0; y < h; y++ {
			srcOff := nrgba.PixOffset(b.Min.X, b.Min.Y+y)
			dstOff := dst.PixOffset(0, y)
			copy(dst.Pix[dstOff:dstOff+w*4], nrgba.Pix[srcOff:srcOff+w*4])
		}
		for i := 3; i < len(dst.Pix); i += 4 {
			dst.Pix[i] = 0xff
		}
		return dst
	}
	draw.Draw(dst, dst.Bounds(), src, b.Min, draw.Src)
	return dst
}

// roundAspect mirrors PIL's thumbnail round_aspect: choose floor or ceil of the
// exact scaled edge, whichever keeps the aspect ratio closer.
func roundAspect(exact float64) int {
	f := int(math.Floor(exact))
	c := f + 1
	if math.Abs(exact-float64(f)) <= math.Abs(exact-float64(c)) {
		if f < 1 {
			return 1
		}
		return f
	}
	return c
}

// fitWithin scales (w,h) down so both edges fit in maxEdge; never upscales
// (PIL Image.thumbnail with round_aspect).
func fitWithin(w, h, maxEdge int) (int, int) {
	if w <= maxEdge && h <= maxEdge {
		return w, h
	}
	if w >= h {
		return maxEdge, roundAspect(float64(h) * float64(maxEdge) / float64(w))
	}
	return roundAspect(float64(w) * float64(maxEdge) / float64(h)), maxEdge
}

// resize scales src to exactly w x h using Catmull-Rom (close to Lanczos).
func resize(src image.Image, w, h int) *image.RGBA {
	dst := image.NewRGBA(image.Rect(0, 0, w, h))
	if w == 0 || h == 0 {
		return dst
	}
	xdraw.CatmullRom.Scale(dst, dst.Bounds(), src, src.Bounds(), draw.Src, nil)
	return dst
}

// thumbnail scales src down to fit within maxSize preserving aspect ratio.
func thumbnail(src image.Image, maxW, maxH int) *image.RGBA {
	b := src.Bounds()
	w, h := b.Dx(), b.Dy()
	if w <= maxW && h <= maxH {
		out := image.NewRGBA(image.Rect(0, 0, w, h))
		draw.Draw(out, out.Bounds(), src, b.Min, draw.Src)
		return out
	}
	if w*maxH >= h*maxW {
		nw := maxW
		nh := min(maxH, max(1, roundAspect(float64(h)*float64(maxW)/float64(w))))
		return resize(src, nw, nh)
	}
	nh := maxH
	nw := min(maxW, max(1, roundAspect(float64(w)*float64(maxH)/float64(h))))
	return resize(src, nw, nh)
}

// cropSquareFit mirrors PIL ImageOps.fit(image, (size,size)): scale to cover
// then centre-crop.
func cropSquareFit(src image.Image, size int) *image.RGBA {
	b := src.Bounds()
	w, h := b.Dx(), b.Dy()
	ratio := float64(size) / float64(min(w, h))
	nw := max(size, int(float64(w)*ratio+0.5))
	nh := max(size, int(float64(h)*ratio+0.5))
	scaled := resize(src, nw, nh)
	offX := (nw - size) / 2
	offY := (nh - size) / 2
	out := image.NewRGBA(image.Rect(0, 0, size, size))
	draw.Draw(out, out.Bounds(), scaled, image.Pt(offX, offY), draw.Src)
	return out
}

// EncodeJPEG encodes img as JPEG with the given quality.
func EncodeJPEG(img image.Image, quality int) ([]byte, error) {
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: quality}); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}

// EncodeWebP encodes img as lossy WebP.
func EncodeWebP(img image.Image, quality int) ([]byte, error) {
	var buf bytes.Buffer
	if err := webp.Encode(&buf, img, webp.Options{Quality: quality, Method: 4}); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}

// LegacyCompatibleJPEG transcodes any accepted original (JPEG/PNG/WebP/GIF)
// into a re-encoded RGB JPEG without metadata, respecting EXIF orientation.
// It is used by rollback export so the legacy Python service can serve
// Go-period non-JPEG originals through its JPEG-only v1 data URL contract.
func LegacyCompatibleJPEG(raw []byte, quality int, maxPixels int64) ([]byte, error) {
	if quality < 1 || quality > 100 {
		quality = 92
	}
	s := &Store{maxPixels: maxPixels}
	img, err := s.decodeRGB(raw)
	if err != nil {
		return nil, err
	}
	return EncodeJPEG(img, quality)
}

// originalExtByFormat maps the actual decoded format to the archive file
// extension. The extension always follows the real bytes (not the data URL
// label), so PNG/WebP/GIF uploads are never stored with a misleading .jpg name.
var originalExtByFormat = map[string]string{
	"jpeg": "jpg",
	"png":  "png",
	"webp": "webp",
	"gif":  "gif",
}

// OriginalExtForFormat returns the archive extension for a decoded format.
func OriginalExtForFormat(format string) (string, bool) {
	ext, ok := originalExtByFormat[format]
	return ext, ok
}

// UploadResult is the validated/processed result of a user photo upload.
// OriginalRaw is always the byte-exact uploaded original archive; public and
// private derivatives are generated separately from the decoded pixels.
type UploadResult struct {
	OriginalRaw []byte // byte-exact original upload (archived privately)
	OriginalExt string // jpg|png|webp|gif from the actual decoded format
	Image       *image.RGBA
	ThumbJPEG   []byte // private 300x300 crop, re-encoded (no EXIF/GPS)
}

// ProcessUpload validates image rules (decodable image, 120..6000 edges,
// decoded pixel cap enforced by DecodeConfigSafe) and returns the byte-exact
// original archive plus the private 300x300 cropped thumbnail derived from
// the oriented RGB pixels. JPEG/PNG/WebP/GIF originals are all preserved
// verbatim regardless of the legacy `raw` request flag (compat with the
// legacy Python service which always stored uploaded JPEG bytes).
func (s *Store) ProcessUpload(raw []byte) (*UploadResult, error) {
	cfg, format, err := s.DecodeConfigSafe(raw)
	if err != nil {
		return nil, err
	}
	ext, ok := OriginalExtForFormat(format)
	if !ok {
		return nil, ErrInvalidImage
	}
	if cfg.Width < 120 || cfg.Height < 120 || cfg.Width > 6000 || cfg.Height > 6000 {
		return nil, ErrInvalidImage
	}
	img, err := s.decodeRGB(raw)
	if err != nil {
		return nil, ErrInvalidImage
	}
	th := thumbnail(img, 2000, 2000)
	thumb := cropSquareFit(th, 300)
	return &UploadResult{
		Image:       th,
		OriginalRaw: raw,
		OriginalExt: ext,
		ThumbJPEG:   mustJPEG(thumb, 82),
	}, nil
}

// ProcessImport mirrors save_import_photo's image branch: same validation
// rules (120..6000 edges, pixel cap), byte-exact original archive in its real
// format and a private thumbnail scaled within 300x300 without cropping.
func (s *Store) ProcessImport(raw []byte) (originalRaw []byte, originalExt string, thumbJPEG []byte, err error) {
	cfg, format, cerr := s.DecodeConfigSafe(raw)
	if cerr != nil {
		return nil, "", nil, cerr
	}
	ext, ok := OriginalExtForFormat(format)
	if !ok {
		return nil, "", nil, ErrInvalidImage
	}
	if cfg.Width < 120 || cfg.Height < 120 || cfg.Width > 6000 || cfg.Height > 6000 {
		return nil, "", nil, ErrInvalidImage
	}
	img, derr := s.decodeRGB(raw)
	if derr != nil {
		return nil, "", nil, ErrInvalidImage
	}
	th := thumbnail(img, 2000, 2000)
	thumb := thumbnail(th, 300, 300)
	return raw, ext, mustJPEG(thumb, 88), nil
}

// ValidateJPEG verifies raw bytes are a decodable JPEG and within maxBytes.
func ValidateJPEG(raw []byte, minBytes, maxBytes int) bool {
	if len(raw) < minBytes || len(raw) > maxBytes {
		return false
	}
	_, format, err := image.DecodeConfig(bytes.NewReader(raw))
	return err == nil && format == "jpeg"
}

// ProcessCoverSource mirrors the image branch of save_cat_cover: 120..1200
// edges (no EXIF transpose), resized to exactly 600x600, JPEG q88.
func (s *Store) ProcessCoverSource(raw []byte) ([]byte, error) {
	cfg, _, err := s.DecodeConfigSafe(raw)
	if err != nil {
		return nil, err
	}
	if cfg.Width < 120 || cfg.Height < 120 || cfg.Width > 1200 || cfg.Height > 1200 {
		return nil, ErrInvalidImage
	}
	img, _, err := image.Decode(bytes.NewReader(raw))
	if err != nil {
		return nil, ErrInvalidImage
	}
	out := resize(toRGB(img), 600, 600)
	return EncodeJPEG(out, 88)
}

// ThumbFromPreview mirrors the fallback branch of save_import_preview.
func (s *Store) ThumbFromPreview(previewRaw []byte) ([]byte, error) {
	if _, _, err := s.DecodeConfigSafe(previewRaw); err != nil {
		return nil, err
	}
	img, _, err := image.Decode(bytes.NewReader(previewRaw))
	if err != nil {
		return nil, ErrInvalidImage
	}
	out := thumbnail(toRGB(img), 600, 600)
	return EncodeJPEG(out, 88)
}

// VersionedAsset mirrors versioned_asset: decode source, EXIF transpose, fit
// within the kind's size, encode WebP, verify, write atomically and return the
// SHA-256 content revision. private=true writes under pending/<kind>.
func (s *Store) VersionedAsset(ctx context.Context, source, kind, identifier string, private bool) (string, error) {
	revs, err := s.versionedAssets(ctx, source, identifier, []string{kind}, private)
	if err != nil {
		return "", err
	}
	return revs[kind], nil
}

// PhotoAssets generates the view and browse assets for a photo. The source
// image is read and decoded once; both sizes are derived from the same RGB
// bitmap (previously each kind decoded and EXIF-transposed the file again).
func (s *Store) PhotoAssets(ctx context.Context, source, photoID string, private bool) (view, browse string, err error) {
	revs, err := s.versionedAssets(ctx, source, photoID, []string{"view", "browse"}, private)
	if err != nil {
		return "", "", err
	}
	return revs["view"], revs["browse"], nil
}

// versionedAssets decodes source once and writes one versioned WebP per kind.
func (s *Store) versionedAssets(ctx context.Context, source, identifier string, kinds []string, private bool) (map[string]string, error) {
	for _, kind := range kinds {
		if _, ok := assetSpec[kind]; !ok {
			return nil, fmt.Errorf("unknown asset kind %q", kind)
		}
	}
	if err := s.Acquire(ctx); err != nil {
		return nil, err
	}
	defer s.Release()
	raw, err := os.ReadFile(source)
	if err != nil {
		return nil, err
	}
	img, err := s.decodeRGB(raw)
	if err != nil {
		return nil, ErrInvalidImage
	}
	out := make(map[string]string, len(kinds))
	for _, kind := range kinds {
		spec := assetSpec[kind]
		fitted := thumbnail(img, spec.size, spec.size)
		content, err := EncodeWebP(fitted, spec.quality)
		if err != nil {
			return nil, err
		}
		if err := verifyDerivedWebP(content, spec.size); err != nil {
			return nil, err
		}
		sum := sha256.Sum256(content)
		revision := hex.EncodeToString(sum[:])
		folder := filepath.Join(s.Dir, kind)
		if private {
			folder = filepath.Join(s.Dir, "pending", kind)
		}
		if err := os.MkdirAll(folder, 0o755); err != nil {
			return nil, err
		}
		target := filepath.Join(folder, identifier+"."+revision+".webp")
		if err := AtomicWriteFile(target, content, 0o644); err != nil {
			return nil, err
		}
		out[kind] = revision
	}
	return out, nil
}

// verifyDerivedWebP decodes the produced WebP once and checks its edge bound.
func verifyDerivedWebP(content []byte, maxEdge int) error {
	img, _, err := image.Decode(bytes.NewReader(content))
	if err != nil {
		return errors.New("derived image invalid")
	}
	b := img.Bounds()
	if b.Dx() > maxEdge || b.Dy() > maxEdge {
		return errors.New("derived image invalid")
	}
	return nil
}

// PublishReviewAssets hard-links (or copies) pending derived assets into the
// public directories after approval.
func (s *Store) PublishReviewAssets(photoID, viewRev, browseRev string) error {
	for kind, rev := range map[string]string{"view": viewRev, "browse": browseRev} {
		if rev == "" {
			continue
		}
		name := photoID + "." + rev + ".webp"
		src := filepath.Join(s.Dir, "pending", kind, name)
		dst := filepath.Join(s.Dir, kind, name)
		if info, err := os.Stat(dst); err == nil && info.Mode().IsRegular() {
			continue
		}
		if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
			return err
		}
		if err := os.Link(src, dst); err == nil {
			continue
		} else if errors.Is(err, os.ErrExist) {
			continue
		}
		// Fallback for filesystems without hard links.
		data, err := os.ReadFile(src)
		if err != nil {
			return err
		}
		if err := AtomicWriteFile(dst, data, 0o644); err != nil {
			return err
		}
	}
	return nil
}

// AtomicWriteFile writes data to a temporary file in the same directory, syncs
// and renames it over path (atomic replacement on POSIX and Windows).
func AtomicWriteFile(path string, data []byte, perm os.FileMode) error {
	dir := filepath.Dir(path)
	tmp, err := os.CreateTemp(dir, ".tmp-*")
	if err != nil {
		return err
	}
	name := tmp.Name()
	cleanup := func() { _ = os.Remove(name) }
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		cleanup()
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		cleanup()
		return err
	}
	if err := tmp.Close(); err != nil {
		cleanup()
		return err
	}
	if err := os.Chmod(name, perm); err != nil {
		cleanup()
		return err
	}
	if err := os.Rename(name, path); err != nil {
		cleanup()
		return err
	}
	return nil
}

// CopyFileAtomic copies src to dst via AtomicWriteFile, creating parent dirs.
func CopyFileAtomic(src, dst string, perm os.FileMode) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(dst), ".tmp-*")
	if err != nil {
		return err
	}
	name := tmp.Name()
	if _, err := io.Copy(tmp, in); err != nil {
		tmp.Close()
		_ = os.Remove(name)
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		_ = os.Remove(name)
		return err
	}
	if err := tmp.Close(); err != nil {
		_ = os.Remove(name)
		return err
	}
	_ = os.Chmod(name, perm)
	if err := os.Rename(name, dst); err != nil {
		_ = os.Remove(name)
		return err
	}
	return nil
}

func mustJPEG(img image.Image, quality int) []byte {
	out, err := EncodeJPEG(img, quality)
	if err != nil {
		panic(err)
	}
	return out
}
