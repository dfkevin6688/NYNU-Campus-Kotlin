// Package apierr defines the HTTP-mapped error type shared by all domain packages.
//
// The v2 (native) API serialises Status/Code/Message/Details directly.
// The v1 API collapses every domain error to its legacy 400 body.
package apierr

import "fmt"

// Error carries everything both API versions need to render an error.
type Error struct {
	Status  int
	Code    string
	Message string
	Reason  string
	Details map[string]any
}

func (e *Error) Error() string {
	return fmt.Sprintf("%s (%d %s): %s", e.Reason, e.Status, e.Code, e.Message)
}

// New builds an error with an explicit reason tag.
func New(status int, code, reason, message string) *Error {
	return &Error{Status: status, Code: code, Reason: reason, Message: message}
}

// WithDetail attaches an extra JSON field to the error body.
func (e *Error) WithDetail(key string, value any) *Error {
	if e.Details == nil {
		e.Details = map[string]any{}
	}
	e.Details[key] = value
	return e
}

// Invalid mirrors mimi_native_api.invalid(field).
func Invalid(field string) *Error {
	return New(400, "invalid_request", "invalid:"+field, "参数无效："+field)
}

// InvalidBody is invalid("body").
func InvalidBody() *Error { return Invalid("body") }

// Forbidden covers reasons: device blocked, admin, admin required, own review.
func Forbidden(reason string) *Error {
	return New(403, "forbidden", reason, "没有权限执行此操作")
}

// ResourceNotFound covers reasons: not owner, not found, photo association, photo, task.
func ResourceNotFound(reason string) *Error {
	return New(404, "resource_not_found", reason, "未找到请求的资源")
}

// StateConflict covers reasons: already voted, task closed, already identified,
// not pending, processed, too many identities, votes used.
func StateConflict(reason string) *Error {
	code := "state_conflict"
	if reason == "votes used" {
		code = "vote_limit"
	}
	return New(409, code, reason, "此操作与当前状态冲突")
}

// InvalidRequest covers generic invalid target/parameter reasons.
func InvalidRequest(reason string) *Error {
	return New(400, "invalid_request", reason, "请求参数或目标无效")
}

// Conflict is 409 revision_conflict / identity_migration_conflict.
func Conflict(code, reason, message string) *Error {
	return New(409, code, reason, message)
}

// Unavailable is 503 temporarily_unavailable.
func Unavailable(reason, message string) *Error {
	return New(503, "temporarily_unavailable", reason, message)
}

// UpgradeRequired is 426 upgrade_required with minVersionCode.
func UpgradeRequired(min int) *Error {
	return New(426, "upgrade_required", "upgrade_required", "需要更新客户端").WithDetail("minVersionCode", min)
}

// RateLimited is 429 rate_limited.
func RateLimited() *Error {
	return New(429, "rate_limited", "rate_limited", "请求过于频繁，请稍后再试")
}
