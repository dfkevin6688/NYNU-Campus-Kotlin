// Package offsite uploads a completed backup directory to Aliyun OSS
// (or an OSS-compatible endpoint) using the native OSS REST API and HMAC-SHA1
// request signing. It has no external CLI dependency.
package offsite

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha1"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Config is the OSS destination. Credentials come from a root-owned 0640 env
// file and are never logged or embedded in the release package.
type Config struct {
	Endpoint        string // e.g. https://oss-cn-hangzhou.aliyuncs.com
	Bucket          string
	AccessKeyID     string
	AccessKeySecret string
	Prefix          string // optional object key prefix, e.g. nynu/prod
	PathStyle       bool   // path-style URLs (automatic for IP/localhost endpoints)
}

// FromEnv reads NYNU_OSS_* variables. configured=false means no bucket/AK was
// provided; a partially filled configuration returns an error.
func FromEnv(getenv func(string) string) (Config, bool, error) {
	if getenv == nil {
		getenv = os.Getenv
	}
	c := Config{
		Endpoint:        strings.TrimRight(strings.TrimSpace(getenv("NYNU_OSS_ENDPOINT")), "/"),
		Bucket:          strings.TrimSpace(getenv("NYNU_OSS_BUCKET")),
		AccessKeyID:     strings.TrimSpace(getenv("NYNU_OSS_ACCESS_KEY_ID")),
		AccessKeySecret: strings.TrimSpace(getenv("NYNU_OSS_ACCESS_KEY_SECRET")),
		Prefix:          strings.Trim(strings.TrimSpace(getenv("NYNU_OSS_PREFIX")), "/"),
		PathStyle:       getenv("NYNU_OSS_PATH_STYLE") == "1",
	}
	if c.Bucket == "" && c.AccessKeyID == "" && c.AccessKeySecret == "" && c.Endpoint == "" {
		return c, false, nil
	}
	if c.Endpoint == "" || c.Bucket == "" || c.AccessKeyID == "" || c.AccessKeySecret == "" {
		return c, true, errors.New("OSS 配置不完整：需要同时设置 NYNU_OSS_ENDPOINT/BUCKET/ACCESS_KEY_ID/ACCESS_KEY_SECRET")
	}
	u, err := url.Parse(c.Endpoint)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return c, true, fmt.Errorf("NYNU_OSS_ENDPOINT 无效: %q", c.Endpoint)
	}
	host := u.Hostname()
	if host == "localhost" || net.ParseIP(host) != nil {
		c.PathStyle = true
	}
	if strings.ContainsAny(c.Bucket, "/\\") || strings.Contains(c.Bucket, "..") {
		return c, true, errors.New("NYNU_OSS_BUCKET 无效")
	}
	if strings.Contains(c.Prefix, "..") || strings.HasPrefix(c.Prefix, "/") {
		return c, true, errors.New("NYNU_OSS_PREFIX 无效")
	}
	return c, true, nil
}

// Result summarizes one offsite upload.
type Result struct {
	OK          bool   `json:"ok"`
	Target      string `json:"target"`
	ObjectCount int    `json:"object_count"`
	Bytes       int64  `json:"bytes"`
	DurationMS  int64  `json:"duration_ms"`
}

// ObjectURL returns the request URL for an object key.
func (c Config) ObjectURL(key string) (string, error) {
	u, err := url.Parse(c.Endpoint)
	if err != nil {
		return "", err
	}
	escaped := escapeKey(key)
	if c.PathStyle {
		u.Path = strings.TrimRight(u.Path, "/") + "/" + url.PathEscape(c.Bucket) + "/" + key
		u.RawPath = strings.TrimRight(u.EscapedPath(), "/") + "/" + url.PathEscape(c.Bucket) + "/" + escaped
	} else {
		u.Host = c.Bucket + "." + u.Host
		u.Path = strings.TrimRight(u.Path, "/") + "/" + key
		u.RawPath = strings.TrimRight(u.EscapedPath(), "/") + "/" + escaped
	}
	return u.String(), nil
}

func escapeKey(key string) string {
	parts := strings.Split(key, "/")
	for i, p := range parts {
		parts[i] = url.PathEscape(p)
	}
	return strings.Join(parts, "/")
}

// Sign returns the OSS Authorization header value for a PUT object request.
func (c Config) Sign(method, key, contentType, date string) string {
	// CanonicalizedOSSHeaders is empty (no x-oss-* headers are sent).
	stringToSign := method + "\n\n" + contentType + "\n" + date + "\n/" + c.Bucket + "/" + key
	mac := hmac.New(sha1.New, []byte(c.AccessKeySecret))
	mac.Write([]byte(stringToSign))
	sig := base64.StdEncoding.EncodeToString(mac.Sum(nil))
	return "OSS " + c.AccessKeyID + ":" + sig
}

// UploadDir uploads every regular file below backupDir. Symlinks and special
// files are refused (a backup must contain only regular files/dirs).
func UploadDir(ctx context.Context, c Config, backupDir string) (*Result, error) {
	started := time.Now()
	st, err := os.Lstat(backupDir)
	if err != nil {
		return nil, err
	}
	if st.Mode()&os.ModeSymlink != 0 || !st.IsDir() {
		return nil, fmt.Errorf("backup dir is not a real directory: %s", backupDir)
	}
	base := filepath.Base(filepath.Clean(backupDir))
	res := &Result{Target: "oss://" + c.Bucket + "/" + joinKey(c.Prefix, base)}
	client := &http.Client{Timeout: 10 * time.Minute}
	err = filepath.WalkDir(backupDir, func(path string, d os.DirEntry, werr error) error {
		if werr != nil {
			return werr
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		if d.IsDir() {
			return nil
		}
		if d.Type()&os.ModeSymlink != 0 || !d.Type().IsRegular() {
			return fmt.Errorf("refusing non-regular file in backup: %s", path)
		}
		rel, rerr := filepath.Rel(backupDir, path)
		if rerr != nil {
			return rerr
		}
		key := joinKey(c.Prefix, base, filepath.ToSlash(rel))
		n, uerr := uploadFile(ctx, client, c, path, key)
		if uerr != nil {
			return fmt.Errorf("upload %s: %w", filepath.ToSlash(rel), uerr)
		}
		res.ObjectCount++
		res.Bytes += n
		return nil
	})
	res.DurationMS = time.Since(started).Milliseconds()
	if err != nil {
		return res, err
	}
	res.OK = true
	return res, nil
}

func joinKey(parts ...string) string {
	var out []string
	for _, p := range parts {
		p = strings.Trim(p, "/")
		if p != "" {
			out = append(out, p)
		}
	}
	return strings.Join(out, "/")
}

func uploadFile(ctx context.Context, client *http.Client, c Config, path, key string) (int64, error) {
	f, err := os.Open(path)
	if err != nil {
		return 0, err
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		return 0, err
	}
	u, err := c.ObjectURL(key)
	if err != nil {
		return 0, err
	}
	var lastErr error
	for attempt := 0; attempt < 3; attempt++ {
		if attempt > 0 {
			select {
			case <-ctx.Done():
				return 0, ctx.Err()
			case <-time.After(time.Duration(attempt) * time.Second):
			}
			if _, err := f.Seek(0, io.SeekStart); err != nil {
				return 0, err
			}
		}
		req, err := http.NewRequestWithContext(ctx, http.MethodPut, u, f)
		if err != nil {
			return 0, err
		}
		req.ContentLength = st.Size()
		date := time.Now().UTC().Format(http.TimeFormat)
		req.Header.Set("Date", date)
		req.Header.Set("Content-Type", "application/octet-stream")
		req.Header.Set("Authorization", c.Sign(http.MethodPut, key, "application/octet-stream", date))
		resp, err := client.Do(req)
		if err != nil {
			lastErr = err
			continue
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 2048))
		resp.Body.Close()
		if resp.StatusCode >= 200 && resp.StatusCode < 300 {
			return st.Size(), nil
		}
		lastErr = fmt.Errorf("OSS PUT %s returned %d: %s", key, resp.StatusCode, strings.TrimSpace(string(bytes.TrimSpace(body))))
		if resp.StatusCode < 500 && resp.StatusCode != 429 {
			return 0, lastErr
		}
	}
	return 0, lastErr
}
