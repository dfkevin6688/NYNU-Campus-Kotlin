package httpapi

import (
	"archive/zip"
	"bytes"
	"crypto"
	"crypto/ecdsa"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/sha512"
	"crypto/x509"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"hash"
	"io"
	"os"
	"strings"
)

const (
	apkSigBlockMagic = "APK Sig Block 42"
	apkSigV2ID       = 0x7109871a
	apkSigV3ID       = 0xf05368c0
	apkMaxManifest   = 4 << 20
)

type apkVerifyResult struct {
	SHA256          string
	CertSHA256      string
	SignatureScheme string
	VersionCode     int64
	VersionName     string
	PackageName     string
	VersionParsed   bool
}

func le32(b []byte) uint32 { return binary.LittleEndian.Uint32(b) }
func le64(b []byte) uint64 { return binary.LittleEndian.Uint64(b) }

// readLenPrefixed reads a uint32-length-prefixed slice.
func readLenPrefixed(b []byte) ([]byte, []byte, error) {
	if len(b) < 4 {
		return nil, nil, errors.New("truncated length prefix")
	}
	n := int(le32(b[:4]))
	if n < 0 || n > len(b)-4 {
		return nil, nil, errors.New("invalid length prefix")
	}
	return b[4 : 4+n], b[4+n:], nil
}

// adminVerifyAPK performs server-side APK validation: ZIP structure,
// AndroidManifest.xml, v2/v3 APK Signing Block cryptographic signature
// verification, and content digest verification. The signing certificate
// SHA-256 is derived from the verified certificate, never from caller input.
func adminVerifyAPK(path string) (*apkVerifyResult, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil || !info.Mode().IsRegular() || info.Size() < 1024 {
		return nil, errors.New("apk file invalid")
	}
	size := info.Size()
	zr, err := zip.OpenReader(path)
	if err != nil {
		return nil, errors.New("not a valid APK/ZIP archive")
	}
	defer zr.Close()
	hasManifest := false
	hasDex := false
	var manifestEntry *zip.File
	for _, zf := range zr.File {
		if zf.Name == "AndroidManifest.xml" {
			hasManifest = true
			manifestEntry = zf
		}
		if strings.HasPrefix(zf.Name, "classes") && strings.HasSuffix(zf.Name, ".dex") {
			hasDex = true
		}
	}
	if !hasManifest || !hasDex {
		return nil, errors.New("APK_STRUCTURE: missing AndroidManifest.xml or classes.dex")
	}

	sum := sha256.New()
	if _, err := io.Copy(sum, f); err != nil {
		return nil, err
	}
	res := &apkVerifyResult{SHA256: hex.EncodeToString(sum.Sum(nil))}

	// Locate EOCD.
	if size < 22 {
		return nil, errors.New("APK_EOCD: file too small")
	}
	tailLen := int64(65557)
	if tailLen > size {
		tailLen = size
	}
	tail := make([]byte, tailLen)
	if _, err := f.ReadAt(tail, size-tailLen); err != nil {
		return nil, err
	}
	eocdRel := -1
	for i := len(tail) - 22; i >= 0; i-- {
		if le32(tail[i:i+4]) == 0x06054b50 {
			commentLen := int(binary.LittleEndian.Uint16(tail[i+20 : i+22]))
			if i+22+commentLen == len(tail) {
				eocdRel = i
				break
			}
		}
	}
	if eocdRel < 0 {
		return nil, errors.New("APK_EOCD: end of central directory not found")
	}
	eocdOff := size - tailLen + int64(eocdRel)
	eocd := append([]byte(nil), tail[eocdRel:]...)
	cdSize := int64(le32(eocd[12:16]))
	cdOff32 := le32(eocd[16:20])
	if cdOff32 == 0xffffffff || le32(eocd[12:16]) == 0xffffffff {
		return nil, errors.New("APK_ZIP64: ZIP64 APK is not supported")
	}
	cdOff := int64(cdOff32)
	if cdOff < 0 || cdSize < 0 || cdOff+cdSize > eocdOff {
		return nil, errors.New("APK_EOCD: invalid central directory bounds")
	}

	// APK Signing Block sits immediately before the Central Directory.
	if cdOff < 32 {
		return nil, errors.New("APK_SIG: missing APK Signing Block (v2/v3 signature required)")
	}
	footer := make([]byte, 24)
	if _, err := f.ReadAt(footer, cdOff-24); err != nil {
		return nil, err
	}
	if string(footer[8:24]) != apkSigBlockMagic {
		return nil, errors.New("APK_SIG: missing APK Signing Block (v2/v3 signature required)")
	}
	blockSizeField := le64(footer[0:8])
	if blockSizeField < 24 || blockSizeField > uint64(cdOff-8) || blockSizeField > 64<<20 {
		return nil, errors.New("APK_SIG: invalid signing block size")
	}
	blockTotal := int64(blockSizeField) + 8
	blockStart := cdOff - blockTotal
	block := make([]byte, blockTotal)
	if _, err := f.ReadAt(block, blockStart); err != nil {
		return nil, err
	}
	if le64(block[0:8]) != blockSizeField {
		return nil, errors.New("APK_SIG: signing block header mismatch")
	}
	pairs := block[8 : len(block)-24]
	var v2Val, v3Val []byte
	for len(pairs) >= 12 {
		pairLen := le64(pairs[0:8])
		if pairLen < 4 || pairLen > uint64(len(pairs)-8) {
			return nil, errors.New("APK_SIG: malformed pair")
		}
		id := le32(pairs[8:12])
		val := pairs[12 : 8+pairLen]
		if id == apkSigV2ID {
			v2Val = val
		} else if id == apkSigV3ID {
			v3Val = val
		}
		pairs = pairs[8+pairLen:]
	}
	blockID := apkSigV3ID
	scheme := "v3"
	val := v3Val
	if val == nil {
		blockID = apkSigV2ID
		scheme = "v2"
		val = v2Val
	}
	if val == nil {
		return nil, errors.New("APK_SIG: no v2/v3 signature block found")
	}
	certDER, digestSet, err := adminVerifyAPKSigner(val, blockID == apkSigV3ID)
	if err != nil {
		return nil, err
	}
	cert, err := x509.ParseCertificate(certDER)
	if err != nil {
		return nil, errors.New("APK_CERT: invalid signing certificate")
	}
	certSum := sha256.Sum256(cert.Raw)
	res.CertSHA256 = hex.EncodeToString(certSum[:])
	res.SignatureScheme = scheme

	// Verify APK content digest (chunked digest over zip entries, central
	// directory, and EOCD with the central directory offset repointed to the
	// start of the signing block). Signature algorithm may be SHA-256 or
	// SHA-512 (e.g. RSA-4096 signing selects SHA-512), so compute lazily for
	// the hash required by each signed digest record.
	eocdForDigest := append([]byte(nil), eocd...)
	binary.LittleEndian.PutUint32(eocdForDigest[16:20], uint32(blockStart))
	computeDigest := func(newHash func() hash.Hash) ([]byte, error) {
		var chunkDigests bytes.Buffer
		chunkCount := uint32(0)
		feedChunk := func(chunk []byte) {
			if len(chunk) == 0 {
				return
			}
			h := newHash()
			var hdr [5]byte
			hdr[0] = 0xa5
			binary.LittleEndian.PutUint32(hdr[1:], uint32(len(chunk)))
			_, _ = h.Write(hdr[:])
			_, _ = h.Write(chunk)
			chunkDigests.Write(h.Sum(nil))
			chunkCount++
		}
		feedSection := func(r io.Reader) error {
			buf := make([]byte, 1<<20)
			for {
				n, rerr := io.ReadFull(r, buf)
				if n > 0 {
					feedChunk(buf[:n])
				}
				if rerr == io.EOF || rerr == io.ErrUnexpectedEOF {
					return nil
				}
				if rerr != nil {
					return rerr
				}
			}
		}
		if err := feedSection(io.NewSectionReader(f, 0, blockStart)); err != nil {
			return nil, err
		}
		if err := feedSection(io.NewSectionReader(f, cdOff, cdSize)); err != nil {
			return nil, err
		}
		if err := feedSection(bytes.NewReader(eocdForDigest)); err != nil {
			return nil, err
		}
		final := newHash()
		var top [5]byte
		top[0] = 0x5a
		binary.LittleEndian.PutUint32(top[1:], chunkCount)
		_, _ = final.Write(top[:])
		_, _ = final.Write(chunkDigests.Bytes())
		return final.Sum(nil), nil
	}
	if len(digestSet) == 0 {
		return nil, errors.New("APK_DIGEST: no supported content digest in signed data")
	}
	computed := map[crypto.Hash][]byte{}
	matched := false
	for _, d := range digestSet {
		h, _ := adminHashForAlgo(d.algo)
		var newHash func() hash.Hash
		switch h {
		case crypto.SHA256:
			newHash = sha256.New
		case crypto.SHA512:
			newHash = sha512.New
		default:
			continue
		}
		digest, ok := computed[h]
		if !ok {
			var derr error
			digest, derr = computeDigest(newHash)
			if derr != nil {
				return nil, derr
			}
			computed[h] = digest
		}
		if bytes.Equal(d.value, digest) {
			matched = true
			break
		}
	}
	if !matched {
		return nil, errors.New("APK_DIGEST: content digest mismatch (APK modified after signing)")
	}

	// Best-effort AXML parse for versionCode/versionName/package; strict when
	// present, otherwise publish still requires metadata match on sha/cert.
	if manifestEntry != nil && manifestEntry.UncompressedSize64 <= apkMaxManifest {
		if rc, err := manifestEntry.Open(); err == nil {
			raw, rerr := io.ReadAll(io.LimitReader(rc, apkMaxManifest+1))
			_ = rc.Close()
			if rerr == nil && len(raw) <= apkMaxManifest {
				if vc, vn, pkg, aerr := parseAXMLManifest(raw); aerr == nil {
					if vc > 0 {
						res.VersionCode = vc
						res.VersionParsed = true
					}
					res.VersionName = vn
					res.PackageName = pkg
				}
			}
		}
	}
	return res, nil
}

type apkDigestRecord struct {
	algo  uint32
	value []byte
}

func adminVerifyAPKSigner(block []byte, v3 bool) ([]byte, []apkDigestRecord, error) {
	signersSeq, _, err := readLenPrefixed(block)
	if err != nil {
		return nil, nil, errors.New("APK_SIG: malformed signers")
	}
	if len(signersSeq) == 0 {
		return nil, nil, errors.New("APK_SIG: no signers")
	}
	signer, _, err := readLenPrefixed(signersSeq)
	if err != nil {
		return nil, nil, errors.New("APK_SIG: malformed signer")
	}
	signedData, rest, err := readLenPrefixed(signer)
	if err != nil {
		return nil, nil, errors.New("APK_SIG: malformed signed data")
	}
	sigsSeq, rest, err := readLenPrefixed(rest)
	if err != nil {
		return nil, nil, errors.New("APK_SIG: malformed signatures")
	}
	pubKey, _, err := readLenPrefixed(rest)
	if err != nil || len(pubKey) == 0 {
		return nil, nil, errors.New("APK_SIG: missing public key")
	}
	pk, err := x509.ParsePKIXPublicKey(pubKey)
	if err != nil {
		return nil, nil, errors.New("APK_SIG: unsupported public key")
	}
	// Verify at least one signature over signedData.
	verified := false
	for s := sigsSeq; len(s) >= 4; {
		rec, remain, rerr := readLenPrefixed(s)
		if rerr != nil {
			break
		}
		s = remain
		if len(rec) < 8 {
			continue
		}
		algo := le32(rec[:4])
		sig, _, serr := readLenPrefixed(rec[4:])
		if serr != nil {
			continue
		}
		if adminVerifySignature(pk, algo, signedData, sig) {
			verified = true
			break
		}
	}
	if !verified {
		return nil, nil, errors.New("APK_SIGNATURE: signature verification failed")
	}

	// Parse signedData: digests, certificates, (v3: minSDK/maxSDK), attrs.
	digestsSeq, rest2, err := readLenPrefixed(signedData)
	if err != nil {
		return nil, nil, errors.New("APK_SIG: malformed digests")
	}
	certsSeq, rest3, err := readLenPrefixed(rest2)
	if err != nil {
		return nil, nil, errors.New("APK_SIG: malformed certificates")
	}
	if v3 {
		if len(rest3) < 8 {
			return nil, nil, errors.New("APK_SIG: malformed v3 signed data")
		}
	}
	cert, _, err := readLenPrefixed(certsSeq)
	if err != nil || len(cert) == 0 {
		return nil, nil, errors.New("APK_SIG: no signing certificate")
	}
	parsedCert, err := x509.ParseCertificate(cert)
	if err != nil {
		return nil, nil, errors.New("APK_SIG: invalid signing certificate")
	}
	certPKIX, err := x509.MarshalPKIXPublicKey(parsedCert.PublicKey)
	if err != nil || !bytes.Equal(certPKIX, pubKey) {
		return nil, nil, errors.New("APK_SIG: signer public key does not match certificate")
	}
	digests := []apkDigestRecord{}
	for d := digestsSeq; len(d) >= 4; {
		rec, remain, rerr := readLenPrefixed(d)
		if rerr != nil {
			break
		}
		d = remain
		if len(rec) < 8 {
			continue
		}
		dval, _, derr := readLenPrefixed(rec[4:])
		if derr != nil {
			continue
		}
		digests = append(digests, apkDigestRecord{algo: le32(rec[:4]), value: append([]byte(nil), dval...)})
	}
	return cert, digests, nil
}

func adminHashForAlgo(algo uint32) (crypto.Hash, int) {
	switch algo {
	case 0x0103, 0x0101, 0x0201, 0x0301:
		return crypto.SHA256, 32
	case 0x0104, 0x0102, 0x0202, 0x0302:
		return crypto.SHA512, 64
	}
	return 0, 0
}

func adminDigestFor(h crypto.Hash, msg []byte) []byte {
	switch h {
	case crypto.SHA256:
		s := sha256.Sum256(msg)
		return s[:]
	case crypto.SHA512:
		s := sha512.Sum512(msg)
		return s[:]
	}
	return nil
}

func adminVerifySignature(pk any, algo uint32, data, sig []byte) bool {
	h, _ := adminHashForAlgo(algo)
	if h == 0 {
		return false
	}
	var d hash.Hash
	switch h {
	case crypto.SHA256:
		d = sha256.New()
	case crypto.SHA512:
		d = sha512.New()
	}
	_, _ = d.Write(data)
	digest := d.Sum(nil)
	switch algo {
	case 0x0103, 0x0104: // RSA PKCS#1 v1.5
		rsaKey, ok := pk.(*rsa.PublicKey)
		return ok && rsa.VerifyPKCS1v15(rsaKey, h, digest, sig) == nil
	case 0x0101, 0x0102: // RSA-PSS, salt length = digest length
		rsaKey, ok := pk.(*rsa.PublicKey)
		return ok && rsa.VerifyPSS(rsaKey, h, digest, sig, &rsa.PSSOptions{SaltLength: rsa.PSSSaltLengthEqualsHash, Hash: h}) == nil
	case 0x0201, 0x0202: // ECDSA
		ecKey, ok := pk.(*ecdsa.PublicKey)
		return ok && ecdsa.VerifyASN1(ecKey, digest, sig)
	}
	return false
}

// ---- Minimal AXML parser (AndroidManifest.xml) --------------------------------

func parseAXMLManifest(raw []byte) (versionCode int64, versionName, pkg string, err error) {
	if len(raw) < 8 {
		return 0, "", "", errors.New("axml too short")
	}
	chunkType := binary.LittleEndian.Uint16(raw[0:2])
	headerSize := int(binary.LittleEndian.Uint16(raw[2:4]))
	if chunkType != 0x0003 || headerSize < 8 || headerSize > len(raw) {
		return 0, "", "", errors.New("not a binary XML document")
	}
	pos := headerSize
	var stringsPool []string
	var resIDs []uint32
	for pos+8 <= len(raw) {
		ctype := binary.LittleEndian.Uint16(raw[pos : pos+2])
		chdr := int(binary.LittleEndian.Uint16(raw[pos+2 : pos+4]))
		csize := int(binary.LittleEndian.Uint32(raw[pos+4 : pos+8]))
		if csize < 8 || chdr < 8 || pos+csize > len(raw) {
			return 0, "", "", errors.New("truncated axml chunk")
		}
		chunk := raw[pos : pos+csize]
		switch ctype {
		case 0x0001: // string pool
			stringsPool, err = parseStringPool(chunk, chdr)
			if err != nil {
				return 0, "", "", err
			}
		case 0x0180: // resource map
			n := (len(chunk) - chdr) / 4
			resIDs = make([]uint32, 0, n)
			for i := 0; i < n; i++ {
				resIDs = append(resIDs, le32(chunk[chdr+i*4:]))
			}
		case 0x0102: // start element
			if chdr+20 > len(chunk) {
				return 0, "", "", errors.New("bad element chunk")
			}
			nameIdx := le32(chunk[chdr+4:])
			attrStart := int(binary.LittleEndian.Uint16(chunk[chdr+8:]))
			attrSize := int(binary.LittleEndian.Uint16(chunk[chdr+10:]))
			attrCount := int(binary.LittleEndian.Uint16(chunk[chdr+12:]))
			if nameIdx >= uint32(len(stringsPool)) {
				return 0, "", "", errors.New("bad element name")
			}
			if stringsPool[nameIdx] != "manifest" {
				pos += csize
				continue
			}
			base := chdr + attrStart
			if attrSize < 20 {
				attrSize = 20
			}
			for i := 0; i < attrCount; i++ {
				off := base + i*attrSize
				if off+20 > len(chunk) {
					break
				}
				aName := le32(chunk[off+4:])
				rawVal := le32(chunk[off+8:])
				dataType := chunk[off+15]
				data := le32(chunk[off+16:])
				var resID uint32
				if int(aName) < len(resIDs) {
					resID = resIDs[aName]
				}
				nameStr := ""
				if int(aName) < len(stringsPool) {
					nameStr = stringsPool[aName]
				}
				resolved := ""
				switch dataType {
				case 0x03:
					if int(data) < len(stringsPool) {
						resolved = stringsPool[data]
					}
				case 0x10, 0x11:
					resolved = fmt.Sprint(int64(int32(data)))
				default:
					if int(rawVal) < len(stringsPool) {
						resolved = stringsPool[rawVal]
					}
				}
				switch {
				case resID == 0x0101021b || nameStr == "versionCode":
					if v, perr := fmt.Sscanf(resolved, "%d", &versionCode); perr != nil || v != 1 {
						if dataType == 0x10 || dataType == 0x11 {
							versionCode = int64(int32(data))
						}
					}
				case resID == 0x0101021c || nameStr == "versionName":
					versionName = resolved
				case nameStr == "package":
					pkg = resolved
				}
			}
			return versionCode, versionName, pkg, nil
		}
		pos += csize
	}
	return 0, "", "", errors.New("manifest element not found")
}

func parseStringPool(chunk []byte, chdr int) ([]string, error) {
	if len(chunk) < 28 || chdr < 0 || chdr > len(chunk) {
		return nil, errors.New("bad string pool")
	}
	count := int(le32(chunk[8:12]))
	flags := le32(chunk[16:20])
	stringsStart := int(le32(chunk[20:24]))
	offsetsStart := chdr
	if offsetsStart > len(chunk) {
		return nil, errors.New("bad string pool offsets")
	}
	utf8Flag := flags&0x100 != 0
	out := make([]string, 0, count)
	for i := 0; i < count; i++ {
		offPos := offsetsStart + i*4
		if offPos+4 > len(chunk) {
			break
		}
		off := stringsStart + int(le32(chunk[offPos:]))
		if off < 0 || off >= len(chunk) {
			out = append(out, "")
			continue
		}
		if utf8Flag {
			p := off
			// UTF-16 length (skip value), then UTF-8 byte length.
			_, n1 := readLen8(chunk, p)
			p += n1
			byteLen, n2 := readLen8(chunk, p)
			p += n2
			if p > len(chunk) || byteLen < 0 || p+byteLen > len(chunk) {
				out = append(out, "")
				continue
			}
			out = append(out, string(chunk[p:p+byteLen]))
		} else {
			p := off
			if p+2 > len(chunk) {
				out = append(out, "")
				continue
			}
			l := int(binary.LittleEndian.Uint16(chunk[p : p+2]))
			p += 2
			if l&0x8000 != 0 {
				if p+2 > len(chunk) {
					out = append(out, "")
					continue
				}
				l = (l&0x7fff)<<16 | int(binary.LittleEndian.Uint16(chunk[p:p+2]))
				p += 2
			}
			end := p + l*2
			if end > len(chunk) {
				end = len(chunk)
			}
			out = append(out, decodeUTF16LE(chunk[p:end]))
		}
	}
	return out, nil
}

func readLen8(b []byte, p int) (int, int) {
	if p >= len(b) {
		return 0, 0
	}
	v := int(b[p])
	if v&0x80 != 0 {
		if p+1 >= len(b) {
			return 0, 1
		}
		return ((v & 0x7f) << 8) | int(b[p+1]), 2
	}
	return v, 1
}

func decodeUTF16LE(b []byte) string {
	r := make([]rune, 0, len(b)/2)
	for i := 0; i+1 < len(b); i += 2 {
		r = append(r, rune(binary.LittleEndian.Uint16(b[i:i+2])))
	}
	return string(r)
}
