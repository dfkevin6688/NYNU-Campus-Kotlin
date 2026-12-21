package media

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"hash/crc32"
	"image"
	"image/color"
	"image/gif"
	"image/jpeg"
	"image/png"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func makeJPEG(t *testing.T, w, h int) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			switch {
			case x < w/2 && y < h/2:
				img.Set(x, y, color.RGBA{220, 30, 30, 255})
			case x >= w/2 && y < h/2:
				img.Set(x, y, color.RGBA{30, 200, 30, 255})
			case x < w/2 && y >= h/2:
				img.Set(x, y, color.RGBA{30, 30, 220, 255})
			default:
				img.Set(x, y, color.RGBA{230, 230, 30, 255})
			}
		}
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: 92}); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

// addExifOrientation inserts an APP1 Exif segment carrying Orientation right after SOI.
func addExifOrientation(t *testing.T, jpg []byte, orientation uint16) []byte {
	t.Helper()
	tiff := make([]byte, 26)
	copy(tiff[0:2], "II")
	binary.LittleEndian.PutUint16(tiff[2:4], 42)
	binary.LittleEndian.PutUint32(tiff[4:8], 8) // IFD0 offset
	binary.LittleEndian.PutUint16(tiff[8:10], 1)
	binary.LittleEndian.PutUint16(tiff[10:12], 0x0112) // Orientation
	binary.LittleEndian.PutUint16(tiff[12:14], 3)      // SHORT
	binary.LittleEndian.PutUint32(tiff[14:18], 1)
	binary.LittleEndian.PutUint16(tiff[18:20], orientation)
	binary.LittleEndian.PutUint32(tiff[22:26], 0) // next IFD
	payload := append([]byte("Exif\x00\x00"), tiff...)
	seg := make([]byte, 4+len(payload))
	seg[0], seg[1] = 0xff, 0xe1
	binary.BigEndian.PutUint16(seg[2:4], uint16(2+len(payload)))
	copy(seg[4:], payload)
	out := make([]byte, 0, len(jpg)+len(seg))
	out = append(out, jpg[:2]...)
	out = append(out, seg...)
	out = append(out, jpg[2:]...)
	return out
}

func TestJPEGOrientationParsingAndTransform(t *testing.T) {
	for _, o := range []uint16{1, 2, 3, 4, 5, 6, 7, 8} {
		raw := addExifOrientation(t, makeJPEG(t, 200, 100), o)
		if got := jpegOrientation(raw); got != int(o) {
			t.Fatalf("orientation %d parsed as %d", o, got)
		}
	}
	if got := jpegOrientation(makeJPEG(t, 10, 10)); got != 1 {
		t.Fatalf("plain jpeg orientation should be 1, got %d", got)
	}
	// orientation 6: rotate 90° clockwise. Old top-left (red) moves to top-right.
	store := NewStore(t.TempDir(), "", 1, 0)
	raw := addExifOrientation(t, makeJPEG(t, 200, 100), 6)
	img, err := store.decodeRGB(raw)
	if err != nil {
		t.Fatal(err)
	}
	if img.Bounds().Dx() != 100 || img.Bounds().Dy() != 200 {
		t.Fatalf("rotated dims = %dx%d, want 100x200", img.Bounds().Dx(), img.Bounds().Dy())
	}
	tr := img.RGBAAt(95, 5) // top-right should be red-ish
	if tr.R < 150 || tr.G > 110 || tr.B > 110 {
		t.Fatalf("top-right pixel should be red after 90CW rotation, got %v", tr)
	}
	// after 90° CW: old top-right (green) -> bottom-right, old bottom-left (blue) -> top-left
	br := img.RGBAAt(95, 195)
	if !(br.G > 150 && br.R < 110) {
		t.Fatalf("bottom-right pixel should be green after 90CW rotation, got %v", br)
	}
	tl := img.RGBAAt(5, 5)
	if !(tl.B > 150 && tl.R < 110) {
		t.Fatalf("top-left pixel should be blue after 90CW rotation, got %v", tl)
	}
	// orientation 3: 180° keeps dims, swaps corners
	img3, err := store.decodeRGB(addExifOrientation(t, makeJPEG(t, 200, 100), 3))
	if err != nil {
		t.Fatal(err)
	}
	if img3.Bounds().Dx() != 200 || img3.Bounds().Dy() != 100 {
		t.Fatalf("180 rotation changed dims")
	}
	br3 := img3.RGBAAt(195, 95)
	if !(br3.R > 150 && br3.G < 110) {
		t.Fatalf("180 rotation bottom-right should be red-ish, got %v", br3)
	}
}

func TestVersionedAssetsAndPublish(t *testing.T) {
	dir := t.TempDir()
	store := NewStore(dir, "https://example.invalid/nynu/media", 2, 0)
	ctx := context.Background()
	raw := makeJPEG(t, 900, 600)
	orig := filepath.Join(dir, "original")
	if err := os.MkdirAll(orig, 0o755); err != nil {
		t.Fatal(err)
	}
	src := filepath.Join(orig, "abc.jpg")
	if err := os.WriteFile(src, raw, 0o644); err != nil {
		t.Fatal(err)
	}
	view, browse, err := store.PhotoAssets(ctx, src, strings.Repeat("a", 32), false)
	if err != nil {
		t.Fatal(err)
	}
	if len(view) != 64 || len(browse) != 64 {
		t.Fatalf("revisions should be sha256 hex: %s %s", view, browse)
	}
	url := store.AssetURL("view", strings.Repeat("a", 32), view)
	if !strings.HasPrefix(url, "https://example.invalid/nynu/media/view/") || !strings.HasSuffix(url, ".webp") {
		t.Fatalf("unexpected asset url %q", url)
	}
	// output decodes as webp and respects max edge
	data, err := os.ReadFile(filepath.Join(dir, "view", strings.Repeat("a", 32)+"."+view+".webp"))
	if err != nil {
		t.Fatal(err)
	}
	if string(data[:4]) != "RIFF" || string(data[8:12]) != "WEBP" {
		t.Fatalf("not a webp header")
	}
	cfg, format, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil || format != "webp" || cfg.Width > 360 || cfg.Height > 360 {
		t.Fatalf("view asset wrong: %v %s %dx%d", err, format, cfg.Width, cfg.Height)
	}
	if cfg.Width != 360 || cfg.Height != 240 {
		t.Fatalf("view should be 360x240, got %dx%d", cfg.Width, cfg.Height)
	}
	bdata, _ := os.ReadFile(filepath.Join(dir, "browse", strings.Repeat("a", 32)+"."+browse+".webp"))
	bcfg, _, err := image.DecodeConfig(bytes.NewReader(bdata))
	if err != nil || bcfg.Width != 900 || bcfg.Height != 600 {
		t.Fatalf("browse should keep 900x600 (<=1080): %v %dx%d", err, bcfg.Width, bcfg.Height)
	}
	// content addressed: same source gives same revision
	view2, _, err := store.PhotoAssets(ctx, src, strings.Repeat("b", 32), false)
	if err != nil || view2 != view {
		t.Fatalf("revision should be deterministic content hash: %s vs %s (%v)", view2, view, err)
	}
	// private assets go to pending/ and become public after publish
	pv, pb, err := store.PhotoAssets(ctx, src, strings.Repeat("c", 32), true)
	if err != nil {
		t.Fatal(err)
	}
	if store.AssetURL("view", strings.Repeat("c", 32), pv) != "" {
		t.Fatalf("pending asset must not be publicly addressable")
	}
	if d := store.PendingAssetDataURL("view", strings.Repeat("c", 32), pv); !strings.HasPrefix(d, "data:image/webp;base64,") {
		t.Fatalf("pending data url missing")
	}
	if err := store.PublishReviewAssets(strings.Repeat("c", 32), pv, pb); err != nil {
		t.Fatal(err)
	}
	if store.AssetURL("view", strings.Repeat("c", 32), pv) == "" {
		t.Fatalf("published asset should be publicly addressable")
	}
}

func TestPhotoAssetsMatchesSingleKindEncoding(t *testing.T) {
	dir := t.TempDir()
	store := NewStore(dir, "", 2, 0)
	ctx := context.Background()
	raw := makeJPEG(t, 1200, 800)
	src := filepath.Join(dir, "src.jpg")
	if err := os.WriteFile(src, raw, 0o644); err != nil {
		t.Fatal(err)
	}
	id := strings.Repeat("d", 32)
	view, browse, err := store.PhotoAssets(ctx, src, id, false)
	if err != nil {
		t.Fatal(err)
	}
	// The single-decode path must produce byte-identical revisions to the
	// per-kind encoder used by migration/rebuild paths.
	v2, err := store.VersionedAsset(ctx, src, "view", strings.Repeat("e", 32), false)
	if err != nil || v2 != view {
		t.Fatalf("view revision changed by single-decode path: %s vs %s (%v)", view, v2, err)
	}
	b2, err := store.VersionedAsset(ctx, src, "browse", strings.Repeat("f", 32), false)
	if err != nil || b2 != browse {
		t.Fatalf("browse revision changed by single-decode path: %s vs %s (%v)", browse, b2, err)
	}
}

func solidRGBA(w, h int) *image.RGBA {
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.Set(x, y, color.RGBA{uint8(x), uint8(y), 120, 255})
		}
	}
	return img
}

func makePNG(t *testing.T, w, h int) []byte {
	t.Helper()
	var buf bytes.Buffer
	if err := png.Encode(&buf, solidRGBA(w, h)); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func makeGIF(t *testing.T, w, h int) []byte {
	t.Helper()
	var buf bytes.Buffer
	if err := gif.Encode(&buf, solidRGBA(w, h), nil); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func makeWebP(t *testing.T, w, h int) []byte {
	t.Helper()
	raw, err := EncodeWebP(solidRGBA(w, h), 80)
	if err != nil {
		t.Fatal(err)
	}
	return raw
}

// pngWithText inserts a real tEXt chunk carrying secret metadata after IHDR.
func pngWithText(t *testing.T, w, h int, secret string) []byte {
	t.Helper()
	raw := makePNG(t, w, h)
	ihdrLen := int(binary.BigEndian.Uint32(raw[8:12]))
	pos := 8 + 12 + ihdrLen
	payload := append([]byte("Comment\x00"), []byte(secret)...)
	chunk := make([]byte, 12+len(payload))
	binary.BigEndian.PutUint32(chunk[0:4], uint32(len(payload)))
	copy(chunk[4:8], "tEXt")
	copy(chunk[8:8+len(payload)], payload)
	binary.BigEndian.PutUint32(chunk[8+len(payload):], crc32.ChecksumIEEE(chunk[4:8+len(payload)]))
	return append(append(append([]byte{}, raw[:pos]...), chunk...), raw[pos:]...)
}

// insertJPEGSegment inserts a marker segment (e.g. APP1/COM) right after SOI.
func insertJPEGSegment(jpg []byte, marker byte, payload []byte) []byte {
	seg := make([]byte, 4+len(payload))
	seg[0], seg[1] = 0xff, marker
	binary.BigEndian.PutUint16(seg[2:4], uint16(len(payload)+2))
	copy(seg[4:], payload)
	out := make([]byte, 0, len(jpg)+len(seg))
	out = append(out, jpg[:2]...)
	out = append(out, seg...)
	out = append(out, jpg[2:]...)
	return out
}

// jpegWithMetadata carries EXIF + XMP APP1 + COM segments with recognizable
// secret strings so tests can assert private originals keep them byte-exact
// while re-encoded derivatives never contain them.
func jpegWithMetadata(t *testing.T, w, h int, secret string) []byte {
	t.Helper()
	raw := makeJPEG(t, w, h)
	raw = insertJPEGSegment(raw, 0xe1, append([]byte("http://ns.adobe.com/xap/1.0/\x00"),
		[]byte("<x:xmpmeta>"+secret+"</x:xmpmeta>")...))
	raw = insertJPEGSegment(raw, 0xfe, []byte("COM-"+secret))
	raw = addExifOrientation(t, raw, 1)
	return raw
}

func TestProcessUploadAcceptsFormatsAndPreservesRaw(t *testing.T) {
	store := NewStore(t.TempDir(), "", 1, 0)
	cases := []struct {
		name string
		raw  []byte
		ext  string
	}{
		{"jpeg", makeJPEG(t, 320, 240), "jpg"},
		{"png", makePNG(t, 320, 240), "png"},
		{"gif", makeGIF(t, 320, 240), "gif"},
		{"webp", makeWebP(t, 320, 240), "webp"},
	}
	for _, tc := range cases {
		res, err := store.ProcessUpload(tc.raw)
		if err != nil {
			t.Fatalf("%s upload should be accepted: %v", tc.name, err)
		}
		if res.OriginalExt != tc.ext || !bytes.Equal(res.OriginalRaw, tc.raw) {
			t.Fatalf("%s must archive byte-exact original with extension %s, got ext=%s len=%d",
				tc.name, tc.ext, res.OriginalExt, len(res.OriginalRaw))
		}
		cfg, format, err := image.DecodeConfig(bytes.NewReader(res.ThumbJPEG))
		if err != nil || format != "jpeg" || cfg.Width != 300 || cfg.Height != 300 {
			t.Fatalf("%s thumb wrong: %v %s %dx%d", tc.name, err, format, cfg.Width, cfg.Height)
		}
	}
	// Admin import preserves raw bytes and the real format extension too.
	pngRaw := makePNG(t, 320, 240)
	origRaw, ext, thumb, err := store.ProcessImport(pngRaw)
	if err != nil || ext != "png" || !bytes.Equal(origRaw, pngRaw) {
		t.Fatalf("import should preserve PNG raw/ext: err=%v ext=%s", err, ext)
	}
	cfg, _, err := image.DecodeConfig(bytes.NewReader(thumb))
	if err != nil || cfg.Width != 300 || cfg.Height != 225 {
		t.Fatalf("import thumb should be 300x225 (fit within 300), got %dx%d (%v)", cfg.Width, cfg.Height, err)
	}
}

func TestProcessUploadRulesAndPixelCap(t *testing.T) {
	store := NewStore(t.TempDir(), "", 1, 0)
	// too small (100x100 < 120)
	small := makeJPEG(t, 100, 100)
	if _, err := store.ProcessUpload(small); err == nil {
		t.Fatalf("small image should be rejected")
	}
	// width > 6000 rejected
	if _, err := store.ProcessUpload(makePNG(t, 6001, 120)); err == nil {
		t.Fatalf("edge > 6000 should be rejected")
	}
	// valid 400x300 -> raw archive unchanged + 300x300 thumb crop
	ok := makeJPEG(t, 400, 300)
	res, err := store.ProcessUpload(ok)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(res.OriginalRaw, ok) || res.OriginalExt != "jpg" {
		t.Fatalf("raw original must be preserved byte-exact")
	}
	cfg, _, _ := image.DecodeConfig(bytes.NewReader(res.ThumbJPEG))
	if cfg.Width != 300 || cfg.Height != 300 {
		t.Fatalf("thumb should be 300x300, got %dx%d", cfg.Width, cfg.Height)
	}
	// large 2600x600 JPEG: archive keeps full source dims; derived thumb is cropped 300x300
	wide := makeJPEG(t, 2600, 600)
	res3, err := store.ProcessUpload(wide)
	if err != nil {
		t.Fatal(err)
	}
	ocfg, format, err := image.DecodeConfig(bytes.NewReader(res3.OriginalRaw))
	if err != nil || format != "jpeg" || ocfg.Width != 2600 || ocfg.Height != 600 {
		t.Fatalf("original archive must not be resized: %v %s %dx%d", err, format, ocfg.Width, ocfg.Height)
	}
	tcfg, _, _ := image.DecodeConfig(bytes.NewReader(res3.ThumbJPEG))
	if tcfg.Width != 300 || tcfg.Height != 300 {
		t.Fatalf("wide thumb should be 300x300 crop, got %dx%d", tcfg.Width, tcfg.Height)
	}
	// garbage rejected
	if _, err := store.ProcessUpload([]byte("not an image")); err == nil {
		t.Fatalf("garbage must be rejected")
	}
	// decoded pixel cap enforced (independent from max edge)
	capStore := NewStore(t.TempDir(), "", 1, 20_000)
	if _, err := capStore.ProcessUpload(makePNG(t, 150, 150)); err == nil {
		t.Fatalf("pixel cap (22500 > 20000) should be rejected")
	}
	if _, err := capStore.ProcessUpload(makePNG(t, 120, 120)); err != nil {
		t.Fatalf("120x120 under pixel cap should pass: %v", err)
	}
}

func TestDerivedAssetsStripMetadata(t *testing.T) {
	dir := t.TempDir()
	store := NewStore(dir, "https://example.invalid/nynu/media", 1, 0)
	ctx := context.Background()
	if err := os.MkdirAll(filepath.Join(dir, "original"), 0o755); err != nil {
		t.Fatal(err)
	}

	// JPEG with EXIF + XMP + COM metadata.
	secret := "GPS_SECRET_31.2345_118.7890"
	jpegRaw := jpegWithMetadata(t, 640, 480, secret)
	res, err := store.ProcessUpload(jpegRaw)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(res.OriginalRaw, jpegRaw) || !bytes.Contains(res.OriginalRaw, []byte(secret)) {
		t.Fatalf("private original archive must retain byte-exact metadata")
	}
	assertNoMetadata(t, "jpeg thumb", res.ThumbJPEG, secret)
	if bytes.Contains(res.ThumbJPEG, []byte("Exif")) || bytes.Contains(res.ThumbJPEG, []byte("xmpmeta")) || bytes.Contains(res.ThumbJPEG, []byte("Exif\x00")) {
		t.Fatalf("jpeg thumb leaked metadata")
	}
	jpegID := strings.Repeat("a", 32)
	srcJPEG := filepath.Join(dir, "original", jpegID+".jpg")
	if err := os.WriteFile(srcJPEG, jpegRaw, 0o644); err != nil {
		t.Fatal(err)
	}
	view, browse, err := store.PhotoAssets(ctx, srcJPEG, jpegID, false)
	if err != nil {
		t.Fatal(err)
	}
	assertWebPDerived(t, dir, "view", jpegID, view, 360, 270, secret)
	assertWebPDerived(t, dir, "browse", jpegID, browse, 640, 480, secret)

	// PNG with tEXt metadata.
	pngSecret := "PNG_TEXT_SECRET_AUTHOR_LOCATION"
	pngRaw := pngWithText(t, 640, 480, pngSecret)
	pres, err := store.ProcessUpload(pngRaw)
	if err != nil {
		t.Fatal(err)
	}
	if pres.OriginalExt != "png" || !bytes.Equal(pres.OriginalRaw, pngRaw) || !bytes.Contains(pres.OriginalRaw, []byte(pngSecret)) {
		t.Fatalf("PNG original archive must retain byte-exact metadata")
	}
	assertNoMetadata(t, "png thumb", pres.ThumbJPEG, pngSecret)
	pngID := strings.Repeat("b", 32)
	srcPNG := filepath.Join(dir, "original", pngID+".png")
	if err := os.WriteFile(srcPNG, pngRaw, 0o644); err != nil {
		t.Fatal(err)
	}
	pview, pbrowse, err := store.PhotoAssets(ctx, srcPNG, pngID, false)
	if err != nil {
		t.Fatal(err)
	}
	assertWebPDerived(t, dir, "view", pngID, pview, 360, 270, pngSecret)
	assertWebPDerived(t, dir, "browse", pngID, pbrowse, 640, 480, pngSecret)

	// Only content-addressed derived assets are exposed by URL helpers.
	if store.AssetURL("view", pngID, pview) == "" {
		t.Fatalf("public view asset should be addressable")
	}
	if store.AssetURL("original", pngID, pview) != "" {
		t.Fatalf("original archive must not be addressable through asset URLs")
	}
}

func assertNoMetadata(t *testing.T, what string, data []byte, secret string) {
	t.Helper()
	for _, marker := range [][]byte{[]byte(secret), []byte("Exif\x00"), []byte("xmpmeta"), []byte("EXIF"), []byte("XMP ")} {
		if bytes.Contains(data, marker) {
			t.Fatalf("%s leaked metadata marker %q", what, marker)
		}
	}
}

func assertWebPDerived(t *testing.T, dir, kind, id, rev string, wantW, wantH int, secret string) {
	t.Helper()
	data, err := os.ReadFile(filepath.Join(dir, kind, id+"."+rev+".webp"))
	if err != nil {
		t.Fatalf("%s derived missing: %v", kind, err)
	}
	if len(data) < 12 || string(data[:4]) != "RIFF" || string(data[8:12]) != "WEBP" {
		t.Fatalf("%s derived is not WebP", kind)
	}
	assertNoMetadata(t, kind+" webp", data, secret)
	cfg, format, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil || format != "webp" || cfg.Width != wantW || cfg.Height != wantH {
		t.Fatalf("%s derived wrong: %v %s %dx%d (want %dx%d)", kind, err, format, cfg.Width, cfg.Height, wantW, wantH)
	}
}

func TestSniffMime(t *testing.T) {
	cases := map[string]string{
		"\xff\xd8\xff\xe0rest":         "image/jpeg",
		"\x89PNG\r\n\x1a\nrest":        "image/png",
		"RIFF\x00\x00\x00\x00WEBPVP8 ": "image/webp",
		"GIF89a.....":                  "image/gif",
		"plain text":                   "application/octet-stream",
	}
	for in, want := range cases {
		if got := SniffMime([]byte(in)); got != want {
			t.Fatalf("SniffMime(%q)=%s want %s", in, got, want)
		}
	}
}

func TestEffectiveMaxPixelsFallbackGuard(t *testing.T) {
	if got := EffectiveMaxPixels(0, "nodynamic", true); got != 3_000_000 {
		t.Fatalf("default cap = %d", got)
	}
	// A dynamic-enabled build that failed to load libwebp must never process
	// large images with the transpiled Go encoder.
	if got := EffectiveMaxPixels(40_000_000, "dynamic-enabled", true); got != 3_000_000 {
		t.Fatalf("fallback dynamic build cap = %d want %d", got, FallbackSafeMaxPixels)
	}
	if got := EffectiveMaxPixels(40_000_000, "dynamic-enabled", false); got != 40_000_000 {
		t.Fatalf("loaded dynamic build should honour configured cap for benchmarks: %d", got)
	}
	if got := EffectiveMaxPixels(40_000_000, "nodynamic", true); got != 40_000_000 {
		t.Fatalf("explicit static control should honour configured cap: %d", got)
	}
	if got := EffectiveMaxPixels(2_000_000, "dynamic-enabled", true); got != 2_000_000 {
		t.Fatalf("lower configured cap must be kept: %d", got)
	}
}

func TestThumbFromPreviewRejectsOversizedBeforeDecode(t *testing.T) {
	store := NewStore(t.TempDir(), "", 1, 20_000) // 150x150 = 22,500 > 20,000
	if _, err := store.ThumbFromPreview(makePNG(t, 150, 150)); err == nil {
		t.Fatalf("oversized preview must be rejected before full decode")
	}
	store2 := NewStore(t.TempDir(), "", 1, 40_000)
	if _, err := store2.ThumbFromPreview(makePNG(t, 120, 120)); err != nil {
		t.Fatalf("valid preview should work: %v", err)
	}
}

func TestPixelLimitOverflowAndPreDecodeRejection(t *testing.T) {
	if !withinPixelLimit(1707, 1707, 3_000_000) {
		t.Fatalf("1707x1707 (2914849) must fit the 3,000,000 cap")
	}
	if withinPixelLimit(1733, 1733, 3_000_000) {
		t.Fatalf("1733x1733 (3003289) must exceed the 3,000,000 cap")
	}
	maxInt := int(^uint(0) >> 1)
	for _, tc := range [][2]int{{6_000_000, 1}, {maxInt, 2}, {maxInt, maxInt}, {-1, 100}, {100, 0}} {
		if withinPixelLimit(tc[0], tc[1], 3_000_000) {
			t.Fatalf("unsafe dimensions %v must be rejected", tc)
		}
	}
	if withinPixelLimit(120, 120, 0) {
		t.Fatalf("non-positive cap must reject")
	}
	store := NewStore(t.TempDir(), "", 1, 3_000_000)
	// Square 1707x1707 synthetic PNG passes the pre-decode header check; a
	// 1733x1733 header-only PNG is rejected before its pixel data is decoded.
	if _, _, err := store.DecodeConfigSafe(makePNG(t, 1707, 1707)); err != nil {
		t.Fatalf("1707x1707 should pass header check: %v", err)
	}
	headerOnly := makePNGHeaderOnly(t, 1733, 1733)
	if _, _, err := store.DecodeConfigSafe(headerOnly); !errors.Is(err, ErrDimensions) {
		t.Fatalf("oversized header must be ErrDimensions, got %v", err)
	}
	if _, err := store.ProcessUpload(headerOnly); !errors.Is(err, ErrInvalidImage) && !errors.Is(err, ErrDimensions) {
		t.Fatalf("oversized header upload should fail before decode, got %v", err)
	}
	if _, _, _, err := store.ProcessImport(headerOnly); err == nil {
		t.Fatalf("oversized import should be rejected before decode")
	}
}

func makePNGHeaderOnly(t *testing.T, w, h int) []byte {
	t.Helper()
	ihdr := make([]byte, 13)
	ihdr[0], ihdr[1], ihdr[2], ihdr[3] = byte(w>>24), byte(w>>16), byte(w>>8), byte(w)
	ihdr[4], ihdr[5], ihdr[6], ihdr[7] = byte(h>>24), byte(h>>16), byte(h>>8), byte(h)
	ihdr[8] = 8 // bit depth
	ihdr[9] = 2 // RGB
	chunk := func(tag string, data []byte) []byte {
		out := make([]byte, 12+len(data))
		binary.BigEndian.PutUint32(out[0:4], uint32(len(data)))
		copy(out[4:8], tag)
		copy(out[8:8+len(data)], data)
		binary.BigEndian.PutUint32(out[8+len(data):], crc32.ChecksumIEEE(out[4:8+len(data)]))
		return out
	}
	return append(append([]byte{0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a}, chunk("IHDR", ihdr)...), chunk("IEND", nil)...)
}
