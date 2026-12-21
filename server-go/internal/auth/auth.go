// Package auth holds credential formats and constant-time checks shared by the
// HTTP layer and business packages. It never stores raw device tokens.
package auth

import (
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"regexp"
	"strings"
)

var (
	// DeviceToken is the installation credential format (16-128 chars).
	DeviceToken = regexp.MustCompile(`^[A-Za-z0-9_-]{16,128}$`)
	// CatID is a cat identifier: letters, digits, underscore, dash, 1-64 chars.
	CatID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	// DeviceCode is a public device code like ABC-234.
	DeviceCode = regexp.MustCompile(`^[A-Z2-9]{3}-[A-Z2-9]{3}$`)
	// clientPackage and clientChannel are self-reported diagnostics, never auth.
	clientPackageRe = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_.]{0,119}$`)
	clientChannelRe = regexp.MustCompile(`^[A-Za-z0-9_-]{0,32}$`)
)

// DeviceHash returns the SHA-256 hex digest of a raw device token.
func DeviceHash(token string) string {
	sum := sha256.Sum256([]byte(token))
	return hex.EncodeToString(sum[:])
}

// ValidToken reports whether token has the device credential format.
func ValidToken(token string) bool { return DeviceToken.MatchString(token) }

// ValidClientPackage reports whether pkg matches the client package format.
func ValidClientPackage(pkg string) bool { return clientPackageRe.MatchString(pkg) }

// ValidClientChannel reports whether ch matches the client channel format.
func ValidClientChannel(ch string) bool { return clientChannelRe.MatchString(ch) }

// ClientMetadata validates the self-reported X-NYNU-Package / X-NYNU-Channel
// headers. Invalid values are dropped (empty string), matching the old service.
func ClientMetadata(pkg, channel string) (string, string) {
	pkg = strings.TrimSpace(pkg)
	channel = strings.TrimSpace(channel)
	if !clientPackageRe.MatchString(pkg) {
		pkg = ""
	}
	if !clientChannelRe.MatchString(channel) {
		channel = ""
	}
	return pkg, channel
}

// ClientIsKotlin reports whether the package belongs to the Kotlin client line.
func ClientIsKotlin(pkg string) bool {
	pkg = strings.TrimSpace(pkg)
	return pkg == "cn.nynu.campus" || strings.HasPrefix(pkg, "cn.nynu.campus.")
}

// AdminHeader returns the expected Basic Authorization value for the admin password.
func AdminHeader(password string) string {
	return "Basic " + base64.StdEncoding.EncodeToString([]byte("admin:"+password))
}

// CheckAdmin performs a constant-time comparison of the Authorization header.
// An empty configured password never authenticates.
func CheckAdmin(header, password string) bool {
	if password == "" {
		return false
	}
	if len(header) > 1024 {
		header = header[:1024]
	}
	expected := AdminHeader(password)
	return subtle.ConstantTimeCompare([]byte(expected), []byte(header)) == 1
}

// ParseBearer extracts a Bearer token from an Authorization header ("" if absent).
func ParseBearer(header string) string {
	header = strings.TrimSpace(header)
	if len(header) < 7 || !strings.EqualFold(header[:7], "bearer ") {
		return ""
	}
	return strings.TrimSpace(header[7:])
}
