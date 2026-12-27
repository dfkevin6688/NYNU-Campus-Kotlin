package httpapi

import (
	"context"
	"errors"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/media"
)

// ---------------------------------------------------------------------------
// Response normalization (mimi_native_api.public_values)
// ---------------------------------------------------------------------------

func publicValues(v any) any {
	switch t := v.(type) {
	case []any:
		out := make([]any, len(t))
		for i, item := range t {
			out[i] = publicValues(item)
		}
		return out
	case []map[string]any:
		out := make([]any, len(t))
		for i, item := range t {
			out[i] = publicValues(item)
		}
		return out
	case map[string]any:
		out := make(map[string]any, len(t))
		for k, item := range t {
			if k == "created_at" || k == "reviewed_at" || k == "updated_at" {
				if s, ok := item.(string); ok {
					if norm := apputil.NormalizeTimestamp(s); norm != nil {
						out[k] = *norm
					} else {
						out[k] = nil
					}
				} else {
					out[k] = nil
				}
				continue
			}
			out[k] = publicValues(item)
		}
		return out
	}
	return v
}

func mapV2Error(op string, err error) *apierr.Error {
	var ae *apierr.Error
	if errors.As(err, &ae) {
		switch {
		case ae.Reason == "direct forbidden" && op == "photos":
			return apierr.New(403, "forbidden", ae.Reason, "需要有效管理员身份")
		case ae.Reason == "photo" && v2PhotoOps[op]:
			return apierr.New(404, "resource_not_found", ae.Reason, "未找到请求的资源")
		case ae.Reason == "task" && op == "review/references":
			return apierr.New(404, "resource_not_found", ae.Reason, "未找到请求的资源")
		case ae.Reason == "cat" && op == "detail":
			return apierr.New(404, "resource_not_found", ae.Reason, "未找到猫咪档案")
		}
		return ae
	}
	if database.IsBusy(err) {
		return apierr.New(503, "temporarily_unavailable", "busy", "数据库繁忙，请稍后再试")
	}
	if errors.Is(err, media.ErrBusy) {
		return apierr.New(503, "temporarily_unavailable", "media_busy", "图片处理繁忙，请稍后再试")
	}
	if errors.Is(err, context.DeadlineExceeded) {
		return apierr.New(503, "temporarily_unavailable", "timeout", "请求超时，请稍后再试")
	}
	return nil // unexpected: caller logs and returns 500
}

var v2PhotoOps = map[string]bool{
	"photo/original": true, "photo/preview": true, "photo/like": true, "photo/tag": true,
	"admin/photo/identities": true, "admin/photo/delete": true,
}
