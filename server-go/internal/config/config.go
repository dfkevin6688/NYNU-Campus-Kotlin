// Package config loads and validates runtime configuration from environment variables.
package config

import (
	"errors"
	"fmt"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// Config is the complete runtime configuration of the Go backend.
type Config struct {
	Env string // development | test | production

	ListenAddr string // host:port; defaults to loopback 127.0.0.1:8790
	DBPath     string
	CatDir     string
	QuizDir    string // NYNU_QUIZ_DIR, directory for versioned quiz releases

	PublicOrigin *url.URL // NYNU_ORIGIN, e.g. https://example.edu/nynu
	MediaPrefix  string   // path prefix for public derived media, default /nynu/media
	MediaBase    string   // absolute or relative base used when building media URL

	AdminPassword string // NYNU_ADMIN_PASSWORD

	UpdateManifest       string
	KotlinUpdateManifest string
	HotConfigPath        string // NYNU_HOT_CONFIG, default zanao.json (hot list token + switches)

	RateLimitDisabled bool

	// TrustedProxies are CIDRs whose X-Real-IP / X-Forwarded-For headers are honoured.
	TrustedProxies []*net.IPNet

	// Campus map HD distribution.
	HDEnabled          bool // NYNU_HD_ENABLED: global download switch, default off
	HDDir              string
	HDAccelPrefix      string
	HDIdentityProvider string // device-token (default when enabled) | deny | test-tokens (test only)
	HDTestMode         bool
	HDTestIdentityFile string

	// Campus map base pack distribution (independent switch, default off).
	MapBaseEnabled     bool // NYNU_MAP_BASE_ENABLED: base map download switch, default off
	MapBaseDir         string
	MapBaseAccelPrefix string

	// HTTP server tuning.
	ReadHeaderTimeout time.Duration
	ReadTimeout       time.Duration
	WriteTimeout      time.Duration
	IdleTimeout       time.Duration
	ShutdownTimeout   time.Duration
	RequestTimeout    time.Duration

	// Media processing limits.
	MediaWorkers    int
	MaxDecodePixels int64
	// MemoryLimitMB is the Go runtime soft memory limit (GOMEMLIMIT equivalent) in MiB; 0 disables.
	MemoryLimitMB int
	// MediaQueueLimit bounds how many image jobs may wait for the single media
	// worker. Excess upload requests are rejected quickly with 503 instead of
	// piling up request bodies in memory.
	MediaQueueLimit int
	// SQLiteCacheKB is the per-connection SQLite page cache size in KiB.
	SQLiteCacheKB int
	// DBReadPoolMax is the maximum number of SQLite read connections.
	DBReadPoolMax int

	// MonitoringEnabled toggles the in-process business monitor.
	MonitoringEnabled bool

	// Operations/release paths used by the native admin API (read-only status
	// by default; write/publish stays locked unless explicitly enabled).
	AppRoot           string // NYNU_APP_ROOT, default /opt/nynu-campus-go
	BackupDir         string // NYNU_BACKUP_DIR, default /var/backups/nynu-campus-go
	ReleaseAPKDir     string // NYNU_RELEASE_APK_DIR, default /var/www/nynu-releases
	AdminStagingDir   string // NYNU_ADMIN_STAGING_DIR, default <data dir>/admin-staging
	ReleaseWrite      bool   // NYNU_ADMIN_RELEASE_WRITE=1 enables high-risk publish/rollback
	QuizWrite         bool   // NYNU_ADMIN_QUIZ_WRITE=1 independently enables quiz administration
	SigningCertSHA256 string // NYNU_ADMIN_SIGNING_CERT_SHA256 pins trusted APK signing cert
	TLSCertPath       string // NYNU_TLS_CERT_PATH (optional; derived from NYNU_ORIGIN host)

	LogLevel string
}

// Load reads the environment, applies defaults and validates the result.
func Load() (*Config, error) {
	c := &Config{
		Env:                  envOr("NYNU_ENV", "development"),
		ListenAddr:           envOr("NYNU_LISTEN_ADDR", "127.0.0.1:8790"),
		DBPath:               envOr("NYNU_DB", "data/service.sqlite3"),
		CatDir:               envOr("NYNU_CAT_DIR", "data/cats"),
		QuizDir:              envOr("NYNU_QUIZ_DIR", "data/quiz"),
		MediaPrefix:          strings.TrimRight(envOr("NYNU_MEDIA_PREFIX", "/nynu/media"), "/"),
		AdminPassword:        os.Getenv("NYNU_ADMIN_PASSWORD"),
		UpdateManifest:       envOr("NYNU_UPDATE_MANIFEST", "update.json"),
		KotlinUpdateManifest: envOr("NYNU_KOTLIN_UPDATE_MANIFEST", "update-kotlin.json"),
		HotConfigPath:        envOr("NYNU_HOT_CONFIG", "zanao.json"),
		RateLimitDisabled:    os.Getenv("NYNU_RATE_LIMIT_DISABLED") == "1",
		HDEnabled:            os.Getenv("NYNU_HD_ENABLED") == "1",
		HDDir:                strings.TrimSpace(os.Getenv("NYNU_HD_DIR")),
		HDAccelPrefix:        strings.TrimRight(strings.TrimSpace(os.Getenv("NYNU_HD_ACCEL_PREFIX")), "/"),
		HDIdentityProvider:   strings.ToLower(strings.TrimSpace(envOr("NYNU_HD_IDENTITY_PROVIDER", "device-token"))),
		HDTestMode:           os.Getenv("NYNU_HD_TEST_MODE") == "1",
		HDTestIdentityFile:   os.Getenv("NYNU_HD_TEST_IDENTITY_FILE"),
		MapBaseEnabled:       os.Getenv("NYNU_MAP_BASE_ENABLED") == "1",
		MapBaseDir:           strings.TrimSpace(os.Getenv("NYNU_MAP_BASE_DIR")),
		MapBaseAccelPrefix:   strings.TrimRight(strings.TrimSpace(os.Getenv("NYNU_MAP_BASE_ACCEL_PREFIX")), "/"),
		ReadHeaderTimeout:    10 * time.Second,
		ReadTimeout:          60 * time.Second,
		WriteTimeout:         120 * time.Second,
		IdleTimeout:          90 * time.Second,
		ShutdownTimeout:      20 * time.Second,
		RequestTimeout:       60 * time.Second,
		MediaWorkers:         envIntOr("NYNU_MEDIA_WORKERS", 1),
		MaxDecodePixels:      int64(envIntOr("NYNU_MAX_DECODE_PIXELS", 3_000_000)),
		MemoryLimitMB:        envIntOr("NYNU_MEMORY_LIMIT_MB", 0),
		MediaQueueLimit:      envIntOr("NYNU_MEDIA_QUEUE", 2),
		SQLiteCacheKB:        envIntOr("NYNU_SQLITE_CACHE_KB", 2000),
		DBReadPoolMax:        envIntOr("NYNU_DB_READ_POOL", 4),
		MonitoringEnabled:    envEnabled("NYNU_MONITOR_ENABLED", true),
		AppRoot:              envOr("NYNU_APP_ROOT", "/opt/nynu-campus-go"),
		BackupDir:            envOr("NYNU_BACKUP_DIR", "/var/backups/nynu-campus-go"),
		ReleaseAPKDir:        envOr("NYNU_RELEASE_APK_DIR", "/var/www/nynu-releases"),
		AdminStagingDir:      strings.TrimSpace(os.Getenv("NYNU_ADMIN_STAGING_DIR")),
		ReleaseWrite:         os.Getenv("NYNU_ADMIN_RELEASE_WRITE") == "1",
		QuizWrite:            os.Getenv("NYNU_ADMIN_QUIZ_WRITE") == "1",
		SigningCertSHA256:    strings.ToLower(strings.TrimSpace(os.Getenv("NYNU_ADMIN_SIGNING_CERT_SHA256"))),
		TLSCertPath:          strings.TrimSpace(os.Getenv("NYNU_TLS_CERT_PATH")),
		LogLevel:             envOr("NYNU_LOG_LEVEL", "info"),
	}
	c.Env = strings.ToLower(strings.TrimSpace(c.Env))

	if raw := strings.TrimSpace(os.Getenv("NYNU_ORIGIN")); raw != "" {
		u, err := url.Parse(raw)
		if err != nil || u.Scheme == "" || u.Host == "" {
			return nil, errors.New("NYNU_ORIGIN must be an absolute URL like https://example.edu/nynu")
		}
		c.PublicOrigin = u
	} else {
		c.PublicOrigin = &url.URL{}
	}
	if c.PublicOrigin.Scheme != "" && c.PublicOrigin.Host != "" {
		c.MediaBase = c.PublicOrigin.Scheme + "://" + c.PublicOrigin.Host + c.MediaPrefix
	} else {
		c.MediaBase = c.MediaPrefix
	}

	if err := c.parseTrustedProxies(envOr("NYNU_TRUSTED_PROXIES", "127.0.0.1/32,::1/128")); err != nil {
		return nil, err
	}
	if err := c.Validate(); err != nil {
		return nil, err
	}
	return c, nil
}

func (c *Config) parseTrustedProxies(raw string) error {
	for _, part := range strings.Split(raw, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		if !strings.Contains(part, "/") {
			ip := net.ParseIP(part)
			if ip == nil {
				return fmt.Errorf("NYNU_TRUSTED_PROXIES: invalid address %q", part)
			}
			bits := 32
			if ip.To4() == nil {
				bits = 128
			}
			part = fmt.Sprintf("%s/%d", part, bits)
		}
		_, network, err := net.ParseCIDR(part)
		if err != nil {
			return fmt.Errorf("NYNU_TRUSTED_PROXIES: invalid CIDR %q", part)
		}
		c.TrustedProxies = append(c.TrustedProxies, network)
	}
	return nil
}

// IsProduction reports whether NYNU_ENV is production.
func (c *Config) IsProduction() bool { return c.Env == "production" }

// IsTest reports whether NYNU_ENV is test.
func (c *Config) IsTest() bool { return c.Env == "test" }

// Validate enforces invariants that must hold in every environment.
func (c *Config) Validate() error {
	switch c.Env {
	case "development", "test", "production":
	default:
		return fmt.Errorf("NYNU_ENV must be development, test or production, got %q", c.Env)
	}
	if c.DBPath == "" {
		return errors.New("NYNU_DB must not be empty")
	}
	if c.CatDir == "" {
		return errors.New("NYNU_CAT_DIR must not be empty")
	}
	if c.QuizDir == "" {
		return errors.New("NYNU_QUIZ_DIR must not be empty")
	}
	if c.ListenAddr == "" {
		return errors.New("NYNU_LISTEN_ADDR must not be empty")
	}
	if _, _, err := net.SplitHostPort(c.ListenAddr); err != nil {
		return fmt.Errorf("NYNU_LISTEN_ADDR must be host:port: %w", err)
	}
	if c.PublicOrigin != nil && c.PublicOrigin.Host != "" {
		if p := strings.TrimRight(c.PublicOrigin.Path, "/"); p != "" && !strings.HasPrefix(p, "/") {
			return errors.New("NYNU_ORIGIN path must start with /")
		}
	}
	if c.AdminPassword != "" && len(c.AdminPassword) < 16 {
		return errors.New("NYNU_ADMIN_PASSWORD must be at least 16 characters")
	}
	if c.IsProduction() {
		if len(c.AdminPassword) < 16 {
			return errors.New("production requires NYNU_ADMIN_PASSWORD (>=16 chars)")
		}
		if c.PublicOrigin == nil || c.PublicOrigin.Scheme != "https" || c.PublicOrigin.Host == "" {
			return errors.New("production requires an https NYNU_ORIGIN")
		}
		if host, _, _ := net.SplitHostPort(c.ListenAddr); host != "127.0.0.1" && host != "::1" && host != "localhost" {
			return errors.New("production listener must bind to loopback; put Nginx in front")
		}
		if c.HDIdentityProvider == "test-tokens" {
			return errors.New("test identity provider is refused in production")
		}
		if c.RateLimitDisabled {
			return errors.New("NYNU_RATE_LIMIT_DISABLED=1 is refused in production; keep rate limiting enabled")
		}
	}
	if c.HDDir != "" && (!filepath.IsAbs(c.HDDir)) {
		// relative paths are allowed but resolved by the caller; keep as-is
	}
	if c.HDAccelPrefix != "" && (!strings.HasPrefix(c.HDAccelPrefix, "/") || strings.Contains(c.HDAccelPrefix, "..") || strings.Contains(c.HDAccelPrefix, "://")) {
		return errors.New("NYNU_HD_ACCEL_PREFIX must be a local absolute path prefix like /__nynu_hd_internal")
	}
	if c.MapBaseAccelPrefix != "" && (!strings.HasPrefix(c.MapBaseAccelPrefix, "/") || strings.Contains(c.MapBaseAccelPrefix, "..") || strings.Contains(c.MapBaseAccelPrefix, "://")) {
		return errors.New("NYNU_MAP_BASE_ACCEL_PREFIX must be a local absolute path prefix like /__nynu_map_base_internal")
	}
	if c.MapBaseAccelPrefix != "" && c.MapBaseAccelPrefix == c.HDAccelPrefix {
		return errors.New("NYNU_MAP_BASE_ACCEL_PREFIX must differ from NYNU_HD_ACCEL_PREFIX")
	}
	switch c.HDIdentityProvider {
	case "device-token", "deny", "test-tokens":
	default:
		return fmt.Errorf("NYNU_HD_IDENTITY_PROVIDER must be device-token, deny or test-tokens, got %q", c.HDIdentityProvider)
	}
	if c.MediaWorkers < 1 || c.MediaWorkers > 16 {
		return errors.New("NYNU_MEDIA_WORKERS must be between 1 and 16")
	}
	if c.MaxDecodePixels < 14_400 || c.MaxDecodePixels > 100_000_000 {
		return errors.New("NYNU_MAX_DECODE_PIXELS must be between 14400 and 100000000")
	}
	if c.MemoryLimitMB < 0 || c.MemoryLimitMB > 4096 {
		return errors.New("NYNU_MEMORY_LIMIT_MB must be between 0 and 4096")
	}
	if c.MediaQueueLimit < 0 || c.MediaQueueLimit > 16 {
		return errors.New("NYNU_MEDIA_QUEUE must be between 0 and 16")
	}
	if c.SQLiteCacheKB < 256 || c.SQLiteCacheKB > 16384 {
		return errors.New("NYNU_SQLITE_CACHE_KB must be between 256 and 16384")
	}
	if c.DBReadPoolMax < 1 || c.DBReadPoolMax > 8 {
		return errors.New("NYNU_DB_READ_POOL must be between 1 and 8")
	}
	if c.IsProduction() {
		// Fixed single media worker and low-memory pixel cap for a low-memory production host.
		if c.MediaWorkers != 1 {
			return errors.New("production requires NYNU_MEDIA_WORKERS=1 (single media worker)")
		}
		if c.MaxDecodePixels > 3_000_000 {
			return errors.New("production requires NYNU_MAX_DECODE_PIXELS <= 3000000 (low-memory host; 1707x1707=2914849 pixels fits)")
		}
		if c.MemoryLimitMB == 0 {
			c.MemoryLimitMB = 256
		}
		if c.MemoryLimitMB < 128 || c.MemoryLimitMB > 512 {
			return errors.New("production NYNU_MEMORY_LIMIT_MB must be between 128 and 512")
		}
		if c.MediaQueueLimit < 1 || c.MediaQueueLimit > 2 {
			return errors.New("production NYNU_MEDIA_QUEUE must be between 1 and 2 (bounded upload wait queue)")
		}
		if c.SQLiteCacheKB < 512 || c.SQLiteCacheKB > 4096 {
			return errors.New("production NYNU_SQLITE_CACHE_KB must be between 512 and 4096")
		}
		if c.DBReadPoolMax > 4 {
			return errors.New("production NYNU_DB_READ_POOL must be <= 4")
		}
	}
	return nil
}

// AdminBasicRealm is the realm advertised by the admin Basic auth challenge.
const AdminBasicRealm = "NYNU"

// OriginAllowed reports whether an Origin header matches NYNU_ORIGIN.
func (c *Config) OriginAllowed(origin string) bool {
	if c.PublicOrigin == nil || c.PublicOrigin.Host == "" {
		return false
	}
	// The browser Origin header carries scheme://host[:port] without the path.
	want := c.PublicOrigin.Scheme + "://" + c.PublicOrigin.Host
	return origin == want
}

// AdminCookiePath returns the cookie path for the public admin mount.
func (c *Config) AdminCookiePath() string {
	base := strings.TrimRight(c.PublicOrigin.Path, "/")
	return base + "/admin"
}

func envIntOr(key string, fallback int) int {
	raw := strings.TrimSpace(os.Getenv(key))
	if raw == "" {
		return fallback
	}
	n, err := strconv.Atoi(raw)
	if err != nil {
		return fallback
	}
	return n
}

func envEnabled(key string, fallback bool) bool {
	raw := strings.ToLower(strings.TrimSpace(os.Getenv(key)))
	if raw == "" {
		return fallback
	}
	switch raw {
	case "0", "false", "off", "no":
		return false
	}
	return true
}

func envOr(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}
