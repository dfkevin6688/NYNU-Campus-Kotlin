package httpapi

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/bcrypt"
	"nynu-campus/server-go/internal/auth"
)

const (
	adminSessionPrefix = "nynu-admin."
	roleSuper          = "super_admin"
	roleCat            = "cat_profile_admin"
	adminSessionTTL    = 8 * time.Hour
)

var adminUsername = regexp.MustCompile(`^[a-z0-9][a-z0-9_.-]{2,31}$`)
var dummyAdminHash = sync.OnceValue(func() []byte {
	hash, err := bcrypt.GenerateFromPassword([]byte(rand.Text()), bcrypt.DefaultCost)
	if err != nil {
		panic(err)
	}
	return hash
})

type adminIdentity struct {
	Username  string    `json:"username"`
	Role      string    `json:"role"`
	CSRF      string    `json:"csrf"`
	ExpiresAt time.Time `json:"expires_at,omitempty"`
}
type adminIdentityKey struct{}

type adminSessions struct {
	sync.RWMutex  // Serialize limited-role requests with revocation.
	mu            sync.Mutex
	byToken       map[[32]byte]adminIdentity
	passwordSlots chan struct{}
}

func newAdminSessions() *adminSessions {
	return &adminSessions{byToken: make(map[[32]byte]adminIdentity), passwordSlots: make(chan struct{}, 4)}
}

func adminCredential() string {
	var raw [32]byte
	_, _ = rand.Read(raw[:])
	return base64.RawURLEncoding.EncodeToString(raw[:])
}

func (a *adminSessions) get(token string) (adminIdentity, bool) {
	if len(token) != len(adminSessionPrefix)+43 || !strings.HasPrefix(token, adminSessionPrefix) {
		return adminIdentity{}, false
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	key := sha256.Sum256([]byte(token))
	p, ok := a.byToken[key]
	if ok && !time.Now().Before(p.ExpiresAt) {
		delete(a.byToken, key)
		return adminIdentity{}, false
	}
	return p, ok
}

func (a *adminSessions) add(token string, p adminIdentity) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	now := time.Now()
	for key, old := range a.byToken {
		if !now.Before(old.ExpiresAt) {
			delete(a.byToken, key)
		}
	}
	if len(a.byToken) >= 1024 {
		return false
	}
	a.byToken[sha256.Sum256([]byte(token))] = p
	return true
}

func (a *adminSessions) revoke(username string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	for key, p := range a.byToken {
		if p.Username == username {
			delete(a.byToken, key)
		}
	}
}

func isDesktopAdminToken(r *http.Request) bool {
	return strings.HasPrefix(auth.ParseBearer(r.Header.Get("Authorization")), adminSessionPrefix)
}

func (s *Server) adminIdentity(r *http.Request) (adminIdentity, bool) {
	header := r.Header.Get("Authorization")
	if auth.CheckAdmin(header, s.cfg.AdminPassword) {
		return adminIdentity{Username: "admin", Role: roleSuper, CSRF: s.admin.CSRF()}, true
	}
	return s.adminSessions.get(auth.ParseBearer(header))
}

func adminActor(r *http.Request) string {
	if p, ok := r.Context().Value(adminIdentityKey{}).(adminIdentity); ok {
		return p.Username
	}
	return "admin"
}

func decodeAdminInput(w http.ResponseWriter, r *http.Request, dst any) bool {
	r.Body = http.MaxBytesReader(w, r.Body, 4096)
	dec := json.NewDecoder(r.Body)
	dec.DisallowUnknownFields()
	return dec.Decode(dst) == nil && dec.Decode(new(any)) == io.EOF
}

func (s *Server) adminPasswordRecord(ctx context.Context, username string) ([]byte, bool, error) {
	var hash []byte
	var enabled bool
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, "SELECT password_hash, enabled FROM admin_accounts WHERE username=?", username).Scan(&hash, &enabled)
	})
	if errors.Is(err, sql.ErrNoRows) {
		return nil, false, nil
	}
	return hash, enabled, err
}

func (s *Server) adminLogin(w http.ResponseWriter, r *http.Request) {
	if !s.cfg.OriginAllowed(r.Header.Get("Origin")) {
		adminAPIErr(w, 403, "origin_not_allowed", "Origin rejected")
		return
	}
	if s.limited(r, 8, "admin_login") || (!s.cfg.RateLimitDisabled && s.limiter.limited("", "admin_login_global", 60)) {
		adminAPIErr(w, 429, "rate_limited", "登录请求过于频繁")
		return
	}
	var input struct {
		Username string `json:"username"`
		Password string `json:"password"`
	}
	if !decodeAdminInput(w, r, &input) || len(input.Password) > 700 {
		adminAPIErr(w, 400, "invalid_input", "登录请求格式错误")
		return
	}
	username := strings.ToLower(strings.TrimSpace(input.Username))
	role := roleCat
	invalid := func() { adminAPIErr(w, 401, "invalid_credentials", "管理账号或密码无效") }
	if username == "admin" {
		if !auth.CheckAdmin(auth.AdminHeader(input.Password), s.cfg.AdminPassword) {
			invalid()
			return
		}
		role = roleSuper
	} else {
		select {
		case s.adminSessions.passwordSlots <- struct{}{}:
			defer func() { <-s.adminSessions.passwordSlots }()
		default:
			adminAPIErr(w, 429, "rate_limited", "登录请求过于频繁")
			return
		}
		hash, enabled, err := s.adminPasswordRecord(r.Context(), username)
		if err != nil {
			adminAPIErr(w, 503, "unavailable", "登录暂不可用")
			return
		}
		if len(hash) == 0 {
			hash = dummyAdminHash()
		}
		if len(input.Password) > 72 || bcrypt.CompareHashAndPassword(hash, []byte(input.Password)) != nil || !enabled {
			invalid()
			return
		}
		s.adminSessions.RLock()
		defer s.adminSessions.RUnlock()
		currentHash, active, err := s.adminPasswordRecord(r.Context(), username)
		if err != nil {
			adminAPIErr(w, 503, "unavailable", "登录暂不可用")
			return
		}
		if !active || !bytes.Equal(hash, currentHash) {
			invalid()
			return
		}
	}
	p := adminIdentity{Username: username, Role: role, CSRF: adminCredential(), ExpiresAt: time.Now().UTC().Add(adminSessionTTL)}
	token := adminSessionPrefix + adminCredential()
	if !s.adminSessions.add(token, p) {
		adminAPIErr(w, 503, "session_limit", "会话过多，请稍后登录")
		return
	}
	s.adminAudit(r.WithContext(context.WithValue(r.Context(), adminIdentityKey{}, p)), "session.login", nil)
	adminAPIJSON(w, 200, struct {
		adminIdentity
		Token string `json:"token"`
	}{p, token})
}

func (s *Server) adminLogout(w http.ResponseWriter, r *http.Request) {
	token := auth.ParseBearer(r.Header.Get("Authorization"))
	if token != "" {
		s.adminSessions.mu.Lock()
		delete(s.adminSessions.byToken, sha256.Sum256([]byte(token)))
		s.adminSessions.mu.Unlock()
	}
	s.adminAudit(r, "session.logout", nil)
	adminAPIJSON(w, 200, map[string]bool{"ok": true})
}

func (s *Server) adminSessionInfo(w http.ResponseWriter, r *http.Request) {
	p := r.Context().Value(adminIdentityKey{}).(adminIdentity)
	out := map[string]any{
		"authenticated": true, "username": p.Username, "role": p.Role, "csrf": p.CSRF,
		"api_version": adminAPIVersion, "service_version": adminAPIServiceVersion, "generated_at": adminNow(),
	}
	if !p.ExpiresAt.IsZero() {
		out["expires_at"] = p.ExpiresAt
	}
	adminAPIJSON(w, 200, out)
}
