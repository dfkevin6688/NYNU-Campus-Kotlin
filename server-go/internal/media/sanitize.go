package media

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"image"
	"image/gif"
	"image/png"
	"os"
	"path/filepath"
)

// SanitizedOriginalPath returns a cached, metadata-free rendition of a stored
// original. The archive file remains byte-exact, but every client-facing
// download (v2/v1 original) is served from clean/ with EXIF/GPS/XMP/COM and
// text chunks stripped by decode + re-encode.
func (s *Store) SanitizedOriginalPath(source, photoID string) (string, error) {
	raw, err := os.ReadFile(source)
	if err != nil || len(raw) < 12 {
		return "", ErrInvalidImage
	}
	_, format, err := s.DecodeConfigSafe(raw)
	if err != nil {
		return "", err
	}
	ext, ok := OriginalExtForFormat(format)
	if !ok {
		return "", ErrInvalidImage
	}
	sum := sha256.Sum256(raw)
	rel := filepath.Join("clean", photoID+"."+hex.EncodeToString(sum[:16])+"."+ext)
	abs := s.Abs(rel)
	if info, err := os.Stat(abs); err == nil && info.Mode().IsRegular() && info.Size() > 0 {
		return abs, nil
	}
	var clean []byte
	switch format {
	case "jpeg":
		img, derr := s.decodeRGB(raw)
		if derr != nil {
			return "", derr
		}
		clean, err = EncodeJPEG(img, 92)
	case "png":
		img, derr := png.Decode(bytes.NewReader(raw))
		if derr != nil {
			return "", ErrInvalidImage
		}
		var buf bytes.Buffer
		err = png.Encode(&buf, img)
		clean = buf.Bytes()
	case "gif":
		img, derr := gif.Decode(bytes.NewReader(raw))
		if derr != nil {
			return "", ErrInvalidImage
		}
		var buf bytes.Buffer
		err = gif.Encode(&buf, img, nil)
		clean = buf.Bytes()
	case "webp":
		img, _, derr := image.Decode(bytes.NewReader(raw))
		if derr != nil {
			return "", ErrInvalidImage
		}
		clean, err = EncodeWebP(img, 90)
	default:
		return "", errors.New("unsupported original format")
	}
	if err != nil || len(clean) == 0 {
		return "", ErrInvalidImage
	}
	if err := os.MkdirAll(filepath.Dir(abs), 0o755); err != nil {
		return "", err
	}
	if err := AtomicWriteFile(abs, clean, 0o644); err != nil {
		return "", err
	}
	return abs, nil
}
