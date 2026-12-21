package campusmap

import (
	"encoding/json"
	"os"
	"strings"
	"time"
)

// Identity decision statuses.
const (
	StatusOK              = "ok"
	StatusUnauthenticated = "unauthenticated"
	StatusForbidden       = "forbidden"
	StatusUnavailable     = "unavailable"
)

// IdentityDecision is the outcome of authorizing a campus-membership credential.
type IdentityDecision struct {
	Status  string
	Subject string
	Reason  string
}

// IdentityProvider authorizes the Authorization header of an HD request.
// Client-controlled headers (package/version/channel), device tokens and
// self-reported student ids are never accepted as proof of campus membership.
type IdentityProvider interface {
	Authorize(authorizationHeader string) IdentityDecision
}

// DenyAllProvider is the production default until a reviewed school identity
// provider is wired and licensed: fail closed (HTTP 503).
type DenyAllProvider struct{}

// Authorize always returns unavailable.
func (DenyAllProvider) Authorize(string) IdentityDecision {
	return IdentityDecision{Status: StatusUnavailable, Reason: "identity_provider_not_configured"}
}

type testRecord struct {
	Status    string   `json:"status"`
	ExpiresAt *float64 `json:"expires_at"`
	Subject   string   `json:"subject"`
}

// TestTokenProvider is a static bearer-token table for integration tests only.
// It is refused in production and requires NYNU_HD_TEST_MODE=1.
type TestTokenProvider struct {
	records map[string]testRecord
	now     func() time.Time
}

// Authorize checks the bearer token against the static table.
func (p *TestTokenProvider) Authorize(header string) IdentityDecision {
	trimmed := strings.TrimSpace(header)
	if len(trimmed) < 7 || !strings.EqualFold(trimmed[:7], "bearer ") {
		return IdentityDecision{Status: StatusUnauthenticated, Reason: "missing_credential"}
	}
	token := strings.TrimSpace(trimmed[7:])
	if token == "" {
		return IdentityDecision{Status: StatusUnauthenticated, Reason: "unknown_credential"}
	}
	record, ok := p.records[token]
	if !ok {
		return IdentityDecision{Status: StatusUnauthenticated, Reason: "unknown_credential"}
	}
	if record.Status == "expired" || (record.ExpiresAt != nil && int64(*record.ExpiresAt) <= p.now().Unix()) {
		return IdentityDecision{Status: StatusUnauthenticated, Reason: "expired"}
	}
	switch record.Status {
	case "non_campus":
		return IdentityDecision{Status: StatusForbidden, Reason: "not_campus_member"}
	case "campus":
		subject := record.Subject
		if len([]rune(subject)) > 64 {
			subject = string([]rune(subject)[:64])
		}
		return IdentityDecision{Status: StatusOK, Subject: subject}
	}
	return IdentityDecision{Status: StatusUnauthenticated, Reason: "invalid_record"}
}

// NewTestTokenProvider validates records and builds a test provider.
func NewTestTokenProvider(records map[string]map[string]any, now func() time.Time) (*TestTokenProvider, error) {
	out := &TestTokenProvider{records: map[string]testRecord{}, now: now}
	if out.now == nil {
		out.now = time.Now
	}
	for token, rec := range records {
		if len(token) < 8 || rec == nil {
			return nil, errInvalidTestRecords
		}
		status, _ := rec["status"].(string)
		if status != "campus" && status != "non_campus" && status != "expired" {
			return nil, errInvalidTestRecords
		}
		t := testRecord{Status: status}
		if exp, ok := rec["expires_at"]; ok && exp != nil {
			if f, ok := exp.(float64); ok {
				t.ExpiresAt = &f
			} else {
				return nil, errInvalidTestRecords
			}
		}
		if subj, ok := rec["subject"].(string); ok {
			t.Subject = subj
		}
		out.records[token] = t
	}
	return out, nil
}

type testRecordsError struct{}

func (testRecordsError) Error() string { return "invalid test identity records" }

var errInvalidTestRecords = testRecordsError{}

// NewProvider resolves the configured provider; unknown or misconfigured
// values fail closed. Test tokens are refused in production.
func NewProvider(env, kind string, testMode bool, identityFile string) IdentityProvider {
	if strings.EqualFold(strings.TrimSpace(env), "production") {
		return DenyAllProvider{}
	}
	if kind == "test-tokens" && testMode && identityFile != "" {
		raw, err := os.ReadFile(identityFile)
		if err != nil {
			return DenyAllProvider{}
		}
		var records map[string]map[string]any
		if err := json.Unmarshal(raw, &records); err != nil {
			return DenyAllProvider{}
		}
		p, err := NewTestTokenProvider(records, nil)
		if err != nil {
			return DenyAllProvider{}
		}
		return p
	}
	return DenyAllProvider{}
}
