package hot

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"time"
)

type configFile struct {
	Alias                string `json:"alias"`
	UserToken            string `json:"user_token"`
	TokenUpdatedAt       string `json:"token_updated_at,omitempty"`
	TokenLastValidatedAt string `json:"token_last_validated_at,omitempty"`
	TokenState           string `json:"token_state,omitempty"`
	CrawlEnabled         *bool  `json:"crawl_enabled,omitempty"`
	DisplayEnabled       *bool  `json:"display_enabled,omitempty"`
	ContentScope         string `json:"content_scope,omitempty"`
}

func defaultConfig() Config {
	return Config{
		Alias:          DefaultAlias,
		TokenState:     TokenStateUnk,
		CrawlEnabled:   true,
		DisplayEnabled: true,
		ContentScope:   ScopeFull,
	}
}

func normalizeConfig(c Config) Config {
	c.Alias = strings.TrimSpace(c.Alias)
	if c.Alias == "" {
		c.Alias = DefaultAlias
	}
	c.UserToken = strings.TrimSpace(c.UserToken)
	switch strings.ToLower(strings.TrimSpace(c.ContentScope)) {
	case ScopeSummary:
		c.ContentScope = ScopeSummary
	default:
		c.ContentScope = ScopeFull
	}
	switch c.TokenState {
	case TokenStateOK, TokenStateInv, TokenStateUnk:
	default:
		if c.UserToken == "" {
			c.TokenState = TokenStateUnk
		} else {
			c.TokenState = TokenStateOK
		}
	}
	if c.UserToken == "" && c.TokenState == TokenStateOK {
		c.TokenState = TokenStateUnk
	}
	return c
}

// loadConfig reads the operator config. A missing file yields defaults
// (crawl/display enabled, no token, token state unknown).
func loadConfig(path string) (Config, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return defaultConfig(), nil
		}
		return defaultConfig(), err
	}
	var fc configFile
	if err := json.Unmarshal(raw, &fc); err != nil {
		return defaultConfig(), err
	}
	c := Config{
		Alias: fc.Alias, UserToken: fc.UserToken, TokenUpdatedAt: fc.TokenUpdatedAt,
		TokenLastValidatedAt: fc.TokenLastValidatedAt, TokenState: fc.TokenState,
		CrawlEnabled: true, DisplayEnabled: true, ContentScope: fc.ContentScope,
	}
	if fc.CrawlEnabled != nil {
		c.CrawlEnabled = *fc.CrawlEnabled
	}
	if fc.DisplayEnabled != nil {
		c.DisplayEnabled = *fc.DisplayEnabled
	}
	return normalizeConfig(c), nil
}

// saveConfig writes the config atomically with 0600 permissions, keeping a
// single .bak copy of the previous file.
func saveConfig(path string, c Config) error {
	c = normalizeConfig(c)
	dir := filepath.Dir(path)
	if dir != "" && dir != "." {
		if err := os.MkdirAll(dir, 0o700); err != nil {
			return err
		}
	}
	if prev, err := os.ReadFile(path); err == nil {
		_ = os.WriteFile(path+".bak", prev, 0o600)
	}
	raw, err := json.MarshalIndent(c, "", "  ")
	if err != nil {
		return err
	}
	tmp := path + ".tmp-" + time.Now().Format("20060102150405.000000000")
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}
