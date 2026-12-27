// Package feedback implements app suggestions (with images), course feedback
// and client error reports.
package feedback

import (
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"regexp"
	"strconv"
	"strings"
	"unicode/utf8"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/database"
)

// SuggestionCategories maps the API category key to its admin label.
var SuggestionCategories = map[string]string{
	"feature":     "新增功能",
	"improvement": "改进建议",
	"issue":       "问题反馈",
}

const (
	suggestionImagePrefix = "data:image/jpeg;base64,"
	suggestionMaxImages   = 5
	// Display-only client metadata sent by the app. Values are sanitised and
	// truncated; they never take part in ownership, auth or rate limiting.
	suggestionClientModelMax   = 64
	suggestionClientVersionMax = 32
	suggestionOSVersionMax     = 40
)

var (
	base64Re = regexp.MustCompile(`^[A-Za-z0-9+/]*={0,2}$`)
	courseRe = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	termRe   = regexp.MustCompile(`^20\d{2}-[12]$`)
)

func invalid(reason string) error { return apierr.InvalidRequest(reason) }

// Service bundles the feedback use cases.
type Service struct {
	DB *database.DB
}

// NewService builds the feedback service.
func NewService(db *database.DB) *Service { return &Service{DB: db} }

// ---------------------------------------------------------------------------
// App suggestions (/v1/suggestions, /v1/suggestions/cancel)
// ---------------------------------------------------------------------------

// SuggestionOwner validates the submitter token and returns its device hash.
func SuggestionOwner(token any) (string, error) {
	s, ok := token.(string)
	if !ok || !auth.ValidToken(s) {
		return "", invalid("device")
	}
	return auth.DeviceHash(s), nil
}

// SuggestionImage validates one JPEG data URL (prefix, length, base64, raw size).
func SuggestionImage(value any) (string, error) {
	s, ok := value.(string)
	if !ok || !strings.HasPrefix(s, suggestionImagePrefix) || len([]rune(s)) > 700_000 {
		return "", invalid("image")
	}
	payload := s[len(suggestionImagePrefix):]
	if len(payload)%4 != 0 || !base64Re.MatchString(payload) {
		return "", invalid("image")
	}
	raw, err := decodeBase64(payload)
	if err != nil || len(raw) < 200 || len(raw) > 512*1024 {
		return "", invalid("image")
	}
	return s, nil
}

// SuggestionImages decodes the stored image column (legacy single data URL or
// a JSON array of up to 5 data URLs) into the display list.
func SuggestionImages(raw string) []string {
	if raw == "" {
		return nil
	}
	if strings.HasPrefix(raw, "[") {
		var values []string
		if err := json.Unmarshal([]byte(raw), &values); err != nil {
			return nil
		}
		if len(values) > suggestionMaxImages {
			return nil
		}
		for _, v := range values {
			if !strings.HasPrefix(v, suggestionImagePrefix) {
				return nil
			}
		}
		return values
	}
	return []string{raw}
}

func decodeBase64(payload string) ([]byte, error) {
	return base64.StdEncoding.DecodeString(payload)
}

func jsonKeySet(m map[string]any) map[string]struct{} {
	out := make(map[string]struct{}, len(m))
	for k := range m {
		out[k] = struct{}{}
	}
	return out
}

// suggestionClientField reads an optional display-metadata string, strips
// control characters, trims and truncates it to maxRunes. Missing/null means
// "not reported"; non-strings are rejected like other malformed fields.
func suggestionClientField(data map[string]any, key string, maxRunes int) (string, error) {
	raw, ok := data[key]
	if !ok || raw == nil {
		return "", nil
	}
	s, ok := raw.(string)
	if !ok {
		return "", invalid("format")
	}
	s = strings.Map(func(r rune) rune {
		if r < 0x20 || r == 0x7f {
			return -1
		}
		return r
	}, s)
	s = strings.Join(strings.Fields(s), " ")
	runes := []rune(s)
	if len(runes) > maxRunes {
		s = string(runes[:maxRunes])
	}
	return strings.TrimSpace(s), nil
}

// SaveSuggestion mirrors save_suggestion. data is the decoded JSON body.
func (s *Service) SaveSuggestion(ctx context.Context, data map[string]any) error {
	if data == nil {
		return invalid("format")
	}
	keys := jsonKeySet(data)
	for _, req := range []string{"id", "category", "message", "token"} {
		if _, ok := keys[req]; !ok {
			return invalid("format")
		}
	}
	_, hasImage := keys["image"]
	_, hasImages := keys["images"]
	if hasImage && hasImages {
		return invalid("format")
	}
	for k := range keys {
		switch k {
		case "id", "category", "message", "token", "image", "images",
			"client_model", "client_version", "os_version":
		default:
			return invalid("format")
		}
	}
	key, _ := data["id"].(string)
	category, _ := data["category"].(string)
	if !apputil.IsUUID(key) {
		return invalid("category")
	}
	if _, ok := SuggestionCategories[category]; !ok {
		return invalid("category")
	}
	message, ok := data["message"].(string)
	if !ok {
		return invalid("message")
	}
	trimmed := strings.TrimSpace(message)
	if n := utf8.RuneCountInString(trimmed); n < 1 || n > 500 {
		return invalid("message")
	}
	var image string
	if hasImages {
		rawList, ok := data["images"].([]any)
		if !ok || len(rawList) > suggestionMaxImages {
			return invalid("image")
		}
		items := make([]string, 0, len(rawList))
		for _, item := range rawList {
			v, err := SuggestionImage(item)
			if err != nil {
				return err
			}
			items = append(items, v)
		}
		if len(items) > 0 {
			parts := make([]string, len(items))
			for i, v := range items {
				parts[i] = apputil.PyJSONString(v, false)
			}
			image = apputil.PyDefaultList(parts, false)
		}
	} else {
		single, present := data["image"]
		if present && single != nil {
			if sv, ok := single.(string); ok {
				if sv != "" {
					v, err := SuggestionImage(sv)
					if err != nil {
						return err
					}
					image = v
				}
			} else {
				return invalid("image")
			}
		}
	}
	owner, err := SuggestionOwner(data["token"])
	if err != nil {
		return err
	}
	clientModel, err := suggestionClientField(data, "client_model", suggestionClientModelMax)
	if err != nil {
		return err
	}
	clientVersion, err := suggestionClientField(data, "client_version", suggestionClientVersionMax)
	if err != nil {
		return err
	}
	osVersion, err := suggestionClientField(data, "os_version", suggestionOSVersionMax)
	if err != nil {
		return err
	}
	message = strings.ReplaceAll(strings.ReplaceAll(trimmed, "\r\n", "\n"), "\r", "\n")
	return s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		retired, err := retiredDigest(ctx, tx, owner)
		if err != nil {
			return err
		}
		if retired {
			return apierr.Forbidden("device blocked")
		}
		res, err := tx.ExecContext(ctx,
			"INSERT OR IGNORE INTO suggestions(id,received,category,message,device_hash,image,client_model,client_version,os_version) VALUES (?,?,?,?,?,?,?,?,?)",
			key, apputil.IsoNow(), category, message, owner, image, clientModel, clientVersion, osVersion)
		if err != nil {
			return err
		}
		// Only a conflicting same-ID replay needs the row read back for equality;
		// a fresh insert skips loading the (potentially large) image text.
		if inserted, err := res.RowsAffected(); err != nil {
			return err
		} else if inserted == 1 {
			return nil
		}
		var sCategory, sMessage, sOwner, sImage, sModel, sVersion, sOS string
		if err := tx.QueryRowContext(ctx,
			"SELECT category,message,device_hash,image,client_model,client_version,os_version FROM suggestions WHERE id=?", key).
			Scan(&sCategory, &sMessage, &sOwner, &sImage, &sModel, &sVersion, &sOS); err != nil {
			return err
		}
		if sCategory != category || sMessage != message || sOwner != owner || sImage != image ||
			sModel != clientModel || sVersion != clientVersion || sOS != osVersion {
			return invalid("submission id already used")
		}
		return nil
	})
}

// CancelSuggestion mirrors cancel_suggestion.
func (s *Service) CancelSuggestion(ctx context.Context, data map[string]any) (map[string]any, error) {
	if data == nil || len(data) != 2 {
		return nil, invalid("format")
	}
	id, _ := data["id"].(string)
	if _, ok := data["token"]; !ok || !apputil.IsUUID(id) {
		return nil, invalid("format")
	}
	owner, err := SuggestionOwner(data["token"])
	if err != nil {
		return nil, err
	}
	err = s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		retired, err := retiredDigest(ctx, tx, owner)
		if err != nil {
			return err
		}
		if retired {
			return apierr.Forbidden("device blocked")
		}
		var status string
		err = tx.QueryRowContext(ctx, "SELECT status FROM suggestions WHERE id=? AND device_hash=?", id, owner).Scan(&status)
		if errors.Is(err, sql.ErrNoRows) || (err == nil && status != "pending" && status != "cancelled") {
			return invalid("suggestion unavailable")
		}
		if err != nil {
			return err
		}
		if status == "pending" {
			if _, err := tx.ExecContext(ctx,
				"UPDATE suggestions SET status='cancelled', message='', image='' WHERE id=?", id); err != nil {
				return err
			}
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	return map[string]any{"accepted": true}, nil
}

// ListSuggestions returns the caller's own submissions, newest first. The
// token is the same anonymous credential used for submit/cancel; only its hash
// is compared against device_hash, so the server still stores no raw token.
// The public status collapses the admin's internal states into pending /
// handled / cancelled (cancelled with an empty message means the author
// withdrew it before review).
func (s *Service) ListSuggestions(ctx context.Context, data map[string]any) (map[string]any, error) {
	if data == nil || len(data) != 1 {
		return nil, invalid("format")
	}
	token, ok := data["token"]
	if !ok {
		return nil, invalid("format")
	}
	owner, err := SuggestionOwner(token)
	if err != nil {
		return nil, err
	}
	items := make([]any, 0)
	err = s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		retired, err := retiredDigest(ctx, tx, owner)
		if err != nil {
			return err
		}
		if retired {
			return apierr.Forbidden("device blocked")
		}
		rows, err := tx.QueryContext(ctx,
			`SELECT id,received,category,message,status,
			        CASE WHEN image IS NULL OR image='' THEN 0
			             WHEN json_valid(image) AND json_type(image)='array' THEN json_array_length(image)
			             ELSE 1 END
			 FROM suggestions WHERE device_hash=? ORDER BY received DESC, rowid DESC LIMIT 100`, owner)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var id, received, category, message, status string
			var imageCount int
			if err := rows.Scan(&id, &received, &category, &message, &status, &imageCount); err != nil {
				return err
			}
			state := "pending"
			switch status {
			case "cancelled":
				if message == "" {
					state = "cancelled"
				} else {
					// Legacy rows stored "handled" as cancelled + non-empty message.
					state = "handled"
				}
			case "handled", "dismissed":
				state = "handled"
			}
			items = append(items, map[string]any{
				"id": id, "received": received, "category": category,
				"message": message, "status": state,
				"images": imageCount,
			})
		}
		return rows.Err()
	})
	if err != nil {
		return nil, err
	}
	return map[string]any{"items": items}, nil
}

func retiredDigest(ctx context.Context, tx *sql.Tx, digest string) (bool, error) {
	var one int
	err := tx.QueryRowContext(ctx, "SELECT 1 FROM identity_migrations WHERE legacy_hash=?", digest).Scan(&one)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	return true, nil
}

// ---------------------------------------------------------------------------
// Course feedback (/v1/feedback)
// ---------------------------------------------------------------------------

// SaveCourseFeedback mirrors the /v1/feedback handler. It upserts a pending
// course assessment-method report.
func (s *Service) SaveCourseFeedback(ctx context.Context, data map[string]any) error {
	if data == nil {
		return invalid("format")
	}
	for k := range data {
		if k != "term" && k != "course" && k != "method" && k != "name" {
			return invalid("format")
		}
	}
	term, ok1 := data["term"].(string)
	course, ok2 := data["course"].(string)
	method, ok3 := data["method"].(string)
	_, hasTerm := data["term"]
	_, hasCourse := data["course"]
	_, hasMethod := data["method"]
	if !hasTerm || !hasCourse || !hasMethod || !ok1 || !ok2 || !ok3 {
		return invalid("format")
	}
	if !termRe.MatchString(term) || !courseRe.MatchString(course) || (method != "考试" && method != "考查") {
		return invalid("format")
	}
	name := ""
	if rawName, present := data["name"]; present {
		s, ok := rawName.(string)
		if !ok {
			return invalid("format")
		}
		for _, r := range s {
			if r < 32 {
				return invalid("format")
			}
		}
		name = strings.TrimSpace(s)
		if utf8.RuneCountInString(name) > 80 {
			return invalid("format")
		}
	}
	return s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx,
			"INSERT INTO feedback(term,course,method,name) VALUES (?,?,?,?) "+
				"ON CONFLICT(term,course,method) DO UPDATE SET "+
				"name=CASE WHEN excluded.name<>'' THEN excluded.name ELSE feedback.name END",
			term, course, method, name)
		return err
	})
}

// ---------------------------------------------------------------------------
// Client error reports (/v1/error-report)
// ---------------------------------------------------------------------------

var errSanitizeRe = regexp.MustCompile(`[^0-9A-Za-z\x{4e00}-\x{9fa5} .:/_\-()\[\]#,=&?%+!]`)

func errorText(data map[string]any, key string, limit int) string {
	value, ok := data[key]
	if !ok {
		return ""
	}
	s, ok := value.(string)
	if !ok {
		return ""
	}
	cleaned := errSanitizeRe.ReplaceAllString(s, "")
	return apputil.TruncRunes(cleaned, limit)
}

// SaveErrorReport mirrors save_error_report.
func (s *Service) SaveErrorReport(ctx context.Context, data map[string]any) (map[string]any, error) {
	if data == nil {
		return nil, invalid("format")
	}
	version := errorText(data, "version", 24)
	kind := errorText(data, "kind", 24)
	phase := errorText(data, "phase", 32)
	code := errorText(data, "code", 40)
	message := errorText(data, "message", 240)
	detailText := "{}"
	if rawDetail, ok := data["detail"]; ok {
		switch rawDetail.(type) {
		case map[string]any, []any:
			var buf bytes.Buffer
			enc := json.NewEncoder(&buf)
			enc.SetEscapeHTML(false)
			if err := enc.Encode(rawDetail); err == nil {
				detailText = apputil.TruncRunes(strings.TrimSuffix(buf.String(), "\n"), 6000)
			}
		}
	}
	rawDevice := errorText(data, "device", 80)
	if rawDevice == "" {
		rawDevice = "unknown"
	}
	sum := sha256.Sum256([]byte("error:" + rawDevice))
	device := hex.EncodeToString(sum[:])[:16]
	versionCode := looseInt(data["version_code"])
	if kind == "" || message == "" {
		return nil, invalid("missing")
	}
	var out map[string]any
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		stamp := apputil.IsoNow()
		hour := stamp[:13]
		var used int
		if err := tx.QueryRowContext(ctx,
			"SELECT COUNT(*) FROM error_reports WHERE device=? AND substr(received,1,13)=?", device, hour).Scan(&used); err != nil {
			return err
		}
		if used >= 5 {
			out = map[string]any{"accepted": false, "reason": "rate"}
			return nil
		}
		if _, err := tx.ExecContext(ctx,
			"INSERT INTO error_reports(received,version,version_code,device,kind,phase,code,message,detail) VALUES (?,?,?,?,?,?,?,?,?)",
			stamp, version, versionCode, device, kind, phase, code, message, detailText); err != nil {
			return err
		}
		out = map[string]any{"accepted": true}
		return nil
	})
	return out, err
}

func looseInt(v any) int64 {
	switch n := v.(type) {
	case nil:
		return 0
	case bool:
		if n {
			return 1
		}
		return 0
	case json.Number:
		if i, err := n.Int64(); err == nil {
			return i
		}
		if f, err := n.Float64(); err == nil {
			return int64(f)
		}
		return 0
	case float64:
		return int64(n)
	case string:
		s := strings.TrimSpace(n)
		if s == "" {
			return 0
		}
		if i, err := strconv.ParseInt(s, 10, 64); err == nil {
			return i
		}
		if f, err := strconv.ParseFloat(s, 64); err == nil {
			return int64(f)
		}
	}
	return 0
}
