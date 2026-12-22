package httpapi

import (
	"os"
	"testing"
)

func TestAdminVerifyAPKFile(t *testing.T) {
	path := os.Getenv("NYNU_APK_TEST_FILE")
	if path == "" {
		t.Skip("NYNU_APK_TEST_FILE not set")
	}
	res, err := adminVerifyAPK(path)
	if err != nil {
		t.Fatalf("verify failed: %v", err)
	}
	t.Logf("sha256=%s cert=%s scheme=%s versionCode=%d versionName=%s parsed=%v package=%s",
		res.SHA256, res.CertSHA256, res.SignatureScheme, res.VersionCode, res.VersionName, res.VersionParsed, res.PackageName)
	if !res.VersionParsed {
		t.Fatalf("manifest versionCode not parsed")
	}
	// Formal Kotlin release certificate (CN=NYNU Campus Kotlin) must be stable.
	const kotlinReleaseCertSHA256 = "27ee0941ac6fa72d382868e1adb6c9160a00aacaac196d96356f9fcbecf67d32"
	if res.CertSHA256 != kotlinReleaseCertSHA256 {
		t.Fatalf("unexpected signing cert sha256: %s", res.CertSHA256)
	}
}

func TestParseAXMLManifestSmoke(t *testing.T) {
	// Minimal synthetic AXML is covered indirectly by the real APK test; ensure
	// malformed input fails cleanly.
	if _, _, _, err := parseAXMLManifest([]byte{1, 2, 3}); err == nil {
		t.Fatal("expected error for malformed manifest")
	}
}
