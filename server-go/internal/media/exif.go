package media

import (
	"encoding/base64"
	"encoding/binary"
	"image"
)

func base64Encode(raw []byte) string { return base64.StdEncoding.EncodeToString(raw) }

// jpegOrientation extracts the EXIF Orientation tag (0x0112) from JPEG bytes.
// It returns 1 when the tag is absent or malformed. Only metadata is read; the
// image itself is not decoded here.
func jpegOrientation(raw []byte) int {
	if len(raw) < 4 || raw[0] != 0xff || raw[1] != 0xd8 {
		return 1
	}
	i := 2
	for i+4 <= len(raw) {
		if raw[i] != 0xff {
			return 1
		}
		marker := raw[i+1]
		if marker == 0xd8 || marker == 0x01 || (marker >= 0xd0 && marker <= 0xd7) {
			i += 2
			continue
		}
		if marker == 0xda || marker == 0xd9 { // start of scan / end
			return 1
		}
		if i+4 > len(raw) {
			return 1
		}
		segLen := int(binary.BigEndian.Uint16(raw[i+2 : i+4]))
		if segLen < 2 || i+2+segLen > len(raw) {
			return 1
		}
		seg := raw[i+4 : i+2+segLen]
		if marker == 0xe1 && len(seg) > 6 && string(seg[:6]) == "Exif\x00\x00" {
			return parseTIFFOrientation(seg[6:])
		}
		i += 2 + segLen
	}
	return 1
}

func parseTIFFOrientation(tiff []byte) int {
	if len(tiff) < 8 {
		return 1
	}
	var bo binary.ByteOrder
	switch string(tiff[:2]) {
	case "II":
		bo = binary.LittleEndian
	case "MM":
		bo = binary.BigEndian
	default:
		return 1
	}
	if bo.Uint16(tiff[2:4]) != 42 {
		return 1
	}
	off := int(bo.Uint32(tiff[4:8]))
	if off < 8 || off+2 > len(tiff) {
		return 1
	}
	count := int(bo.Uint16(tiff[off : off+2]))
	entry := off + 2
	for n := 0; n < count; n++ {
		if entry+12 > len(tiff) {
			return 1
		}
		tag := bo.Uint16(tiff[entry : entry+2])
		typ := bo.Uint16(tiff[entry+2 : entry+4])
		cnt := bo.Uint32(tiff[entry+4 : entry+8])
		if tag == 0x0112 && typ == 3 && cnt >= 1 {
			v := int(bo.Uint16(tiff[entry+8 : entry+10]))
			if v >= 1 && v <= 8 {
				return v
			}
			return 1
		}
		entry += 12
	}
	return 1
}

// applyOrientation transforms img so it displays upright for EXIF orientation o.
func applyOrientation(img image.Image, o int) image.Image {
	if o <= 1 || o > 8 {
		return img
	}
	src := toRGBA(img)
	switch o {
	case 2:
		return flipH(src)
	case 3:
		return rotate180(src)
	case 4:
		return flipV(src)
	case 5:
		return transpose(src)
	case 6:
		return rotate90CW(src)
	case 7:
		return transverse(src)
	case 8:
		return rotate270CW(src)
	}
	return src
}

func toRGBA(src image.Image) *image.RGBA {
	if r, ok := src.(*image.RGBA); ok {
		return r
	}
	b := src.Bounds()
	dst := image.NewRGBA(image.Rect(0, 0, b.Dx(), b.Dy()))
	for y := 0; y < b.Dy(); y++ {
		for x := 0; x < b.Dx(); x++ {
			dst.Set(x, y, src.At(b.Min.X+x, b.Min.Y+y))
		}
	}
	return dst
}

func transform(src *image.RGBA, w, h int, mapXY func(x, y int) (int, int)) *image.RGBA {
	dst := image.NewRGBA(image.Rect(0, 0, w, h))
	sw, sh := src.Bounds().Dx(), src.Bounds().Dy()
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			sx, sy := mapXY(x, y)
			if sx < 0 || sy < 0 || sx >= sw || sy >= sh {
				continue
			}
			si := src.PixOffset(sx, sy)
			di := dst.PixOffset(x, y)
			copy(dst.Pix[di:di+4], src.Pix[si:si+4])
		}
	}
	return dst
}

func flipH(src *image.RGBA) *image.RGBA {
	w, h := src.Bounds().Dx(), src.Bounds().Dy()
	return transform(src, w, h, func(x, y int) (int, int) { return w - 1 - x, y })
}

func flipV(src *image.RGBA) *image.RGBA {
	w, h := src.Bounds().Dx(), src.Bounds().Dy()
	return transform(src, w, h, func(x, y int) (int, int) { return x, h - 1 - y })
}

func rotate180(src *image.RGBA) *image.RGBA {
	w, h := src.Bounds().Dx(), src.Bounds().Dy()
	return transform(src, w, h, func(x, y int) (int, int) { return w - 1 - x, h - 1 - y })
}

func rotate90CW(src *image.RGBA) *image.RGBA {
	w, h := src.Bounds().Dx(), src.Bounds().Dy()
	return transform(src, h, w, func(x, y int) (int, int) { return y, h - 1 - x })
}

func rotate270CW(src *image.RGBA) *image.RGBA {
	w, h := src.Bounds().Dx(), src.Bounds().Dy()
	return transform(src, h, w, func(x, y int) (int, int) { return w - 1 - y, x })
}

func transpose(src *image.RGBA) *image.RGBA {
	w, h := src.Bounds().Dx(), src.Bounds().Dy()
	return transform(src, h, w, func(x, y int) (int, int) { return y, x })
}

func transverse(src *image.RGBA) *image.RGBA {
	w, h := src.Bounds().Dx(), src.Bounds().Dy()
	return transform(src, h, w, func(x, y int) (int, int) { return w - 1 - y, h - 1 - x })
}
