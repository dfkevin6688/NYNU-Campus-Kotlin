package config

import (
	"strings"
	"testing"
)

func TestProductionRejectsDisabledRateLimitAndTestIdentity(t *testing.T) {
	base := map[string]string{
		"NYNU_ENV":                  "production",
		"NYNU_LISTEN_ADDR":          "127.0.0.1:8790",
		"NYNU_DB":                   "/tmp/x.sqlite3",
		"NYNU_CAT_DIR":              "/tmp/cats",
		"NYNU_ORIGIN":               "https://example.edu",
		"NYNU_ADMIN_PASSWORD":       "test-only-admin-passphrase-not-for-any-deployment",
		"NYNU_RATE_LIMIT_DISABLED":  "0",
		"NYNU_HD_IDENTITY_PROVIDER": "deny",
	}
	set := func(t *testing.T, overrides map[string]string) (*Config, error) {
		t.Helper()
		for k, v := range base {
			t.Setenv(k, v)
		}
		for k, v := range overrides {
			t.Setenv(k, v)
		}
		return Load()
	}
	if _, err := set(t, nil); err != nil {
		t.Fatalf("baseline production config should load: %v", err)
	}
	// Production must never allow disabling rate limiting through ordinary config.
	if _, err := set(t, map[string]string{"NYNU_RATE_LIMIT_DISABLED": "1"}); err == nil || !strings.Contains(err.Error(), "RATE_LIMIT") {
		t.Fatalf("production with rate limit disabled must be rejected, got %v", err)
	}
	if _, err := set(t, map[string]string{"NYNU_HD_IDENTITY_PROVIDER": "test-tokens"}); err == nil {
		t.Fatalf("test identity provider must be rejected in production")
	}
	if _, err := set(t, map[string]string{"NYNU_HD_IDENTITY_PROVIDER": "bogus"}); err == nil {
		t.Fatalf("unknown HD identity provider must be rejected")
	}
	// HD download switch defaults to off.
	c, err := set(t, nil)
	if err != nil || c.HDEnabled {
		t.Fatalf("HD download must default to disabled: %v %+v", err, c)
	}
	// Enabled with device-token is accepted in production.
	c, err = set(t, map[string]string{"NYNU_HD_ENABLED": "1", "NYNU_HD_IDENTITY_PROVIDER": "device-token"})
	if err != nil || !c.HDEnabled || c.HDIdentityProvider != "device-token" {
		t.Fatalf("device-token HD config should load: %v %+v", err, c)
	}
}

func TestMonitoringEnabledConfig(t *testing.T) {
	base := map[string]string{
		"NYNU_ENV":                  "production",
		"NYNU_LISTEN_ADDR":          "127.0.0.1:8790",
		"NYNU_DB":                   "/tmp/x.sqlite3",
		"NYNU_CAT_DIR":              "/tmp/cats",
		"NYNU_ORIGIN":               "https://example.edu",
		"NYNU_ADMIN_PASSWORD":       "test-only-admin-passphrase-not-for-any-deployment",
		"NYNU_RATE_LIMIT_DISABLED":  "0",
		"NYNU_HD_IDENTITY_PROVIDER": "deny",
	}
	set := func(t *testing.T, extra map[string]string) (*Config, error) {
		t.Helper()
		for k, v := range base {
			t.Setenv(k, v)
		}
		for k, v := range extra {
			t.Setenv(k, v)
		}
		return Load()
	}
	if c, err := set(t, map[string]string{"NYNU_MONITOR_ENABLED": ""}); err != nil || !c.MonitoringEnabled {
		t.Fatalf("monitoring should default to enabled: %v %+v", err, c)
	}
	if c, err := set(t, map[string]string{"NYNU_MONITOR_ENABLED": "0"}); err != nil || c.MonitoringEnabled {
		t.Fatalf("NYNU_MONITOR_ENABLED=0 should disable monitoring: %v %+v", err, c)
	}
	if c, err := set(t, map[string]string{"NYNU_MONITOR_ENABLED": "false"}); err != nil || c.MonitoringEnabled {
		t.Fatalf("NYNU_MONITOR_ENABLED=false should disable monitoring: %v %+v", err, c)
	}
}

func TestProductionLowMemoryConfig(t *testing.T) {
	base := map[string]string{
		"NYNU_ENV":                  "production",
		"NYNU_LISTEN_ADDR":          "127.0.0.1:8790",
		"NYNU_DB":                   "/tmp/x.sqlite3",
		"NYNU_CAT_DIR":              "/tmp/cats",
		"NYNU_ORIGIN":               "https://example.edu",
		"NYNU_ADMIN_PASSWORD":       "test-only-admin-passphrase-not-for-any-deployment",
		"NYNU_RATE_LIMIT_DISABLED":  "0",
		"NYNU_HD_IDENTITY_PROVIDER": "device-token",
		"NYNU_MEDIA_WORKERS":        "1",
		"NYNU_MAX_DECODE_PIXELS":    "3000000",
		"NYNU_MEMORY_LIMIT_MB":      "256",
	}
	load := func(t *testing.T, extra map[string]string) (*Config, error) {
		t.Helper()
		for k, v := range base {
			t.Setenv(k, v)
		}
		for k, v := range extra {
			t.Setenv(k, v)
		}
		return Load()
	}
	c, err := load(t, map[string]string{"NYNU_MEDIA_WORKERS": "", "NYNU_MAX_DECODE_PIXELS": "", "NYNU_MEMORY_LIMIT_MB": ""})
	if err != nil {
		t.Fatalf("production defaults should load: %v", err)
	}
	if c.MediaWorkers != 1 || c.MaxDecodePixels != 3_000_000 || c.MemoryLimitMB != 256 {
		t.Fatalf("production low-memory defaults wrong: workers=%d pixels=%d mem=%d", c.MediaWorkers, c.MaxDecodePixels, c.MemoryLimitMB)
	}
	if _, err := load(t, map[string]string{"NYNU_MEDIA_WORKERS": "2"}); err == nil {
		t.Fatalf("production must reject NYNU_MEDIA_WORKERS=2")
	}
	if _, err := load(t, map[string]string{"NYNU_MAX_DECODE_PIXELS": "12000000"}); err == nil {
		t.Fatalf("production must reject 12MP pixel cap")
	}
	if _, err := load(t, map[string]string{"NYNU_MEMORY_LIMIT_MB": "64"}); err == nil {
		t.Fatalf("production must reject too-small memory limit")
	}
	if _, err := load(t, map[string]string{"NYNU_MAX_DECODE_PIXELS": "3000001"}); err == nil {
		t.Fatalf("production must reject cap above 3,000,000 pixels")
	}
	if c2, err := load(t, map[string]string{"NYNU_MAX_DECODE_PIXELS": "3000000"}); err != nil || c2.MaxDecodePixels != 3_000_000 {
		t.Fatalf("3MP cap should be accepted: %v %+v", err, c2)
	}
}
