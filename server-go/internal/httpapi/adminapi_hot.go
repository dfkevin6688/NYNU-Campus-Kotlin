package httpapi

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"time"

	"nynu-campus/server-go/internal/hot"
)

func (s *Server) adminHotGet(w http.ResponseWriter, r *http.Request, parts []string) {
	if s.hot == nil {
		adminAPIErr(w, 404, "not_found", "route not found")
		return
	}
	if len(parts) != 2 {
		adminAPIErr(w, 404, "not_found", "route not found")
		return
	}
	switch parts[1] {
	case "status":
		adminAPIJSON(w, 200, s.hot.Status(r.Context()))
	case "hidden":
		rows, err := s.hot.HiddenRows(r.Context())
		if err != nil {
			adminAPIErr(w, 500, "internal_error", "读取下架列表失败")
			return
		}
		version, ids, _ := s.hot.HiddenList(r.Context())
		adminAPIJSON(w, 200, map[string]any{"items": rows, "version": version, "threadIds": ids})
	default:
		adminAPIErr(w, 404, "not_found", "route not found")
	}
}

func (s *Server) adminHotWrite(w http.ResponseWriter, r *http.Request, parts []string) {
	if s.hot == nil || len(parts) != 2 {
		adminAPIErr(w, 404, "not_found", "route not found")
		return
	}
	switch parts[1] {
	case "refresh":
		s.adminHotRefresh(w, r)
	case "token":
		s.adminHotToken(w, r)
	case "enabled":
		s.adminHotEnabled(w, r)
	case "scope":
		s.adminHotScope(w, r)
	case "hidden":
		s.adminHotHidden(w, r)
	default:
		adminAPIErr(w, 404, "not_found", "route not found")
	}
}

func (s *Server) adminHotRefresh(w http.ResponseWriter, r *http.Request) {
	args, ok := adminAPIBody(r, w)
	if !ok {
		// Allow an empty body for convenience.
		args = map[string]any{}
	}
	trigger := hot.TriggerManual
	if v := adminStr(args, "trigger"); v == hot.TriggerRefresh {
		trigger = hot.TriggerRefresh
	}
	ctx, cancel := context.WithTimeout(r.Context(), 55*time.Second)
	defer cancel()
	id, runStatus, err := s.hot.CaptureManual(ctx, trigger)
	if err != nil {
		switch {
		case errors.Is(err, hot.ErrBusy):
			adminAPIErr(w, 409, "busy", "已有抓取任务正在进行")
		case errors.Is(err, hot.ErrTokenInvalid):
			s.adminAudit(r, "hot.refresh", map[string]any{"result": "token_invalid"})
			adminAPIErr(w, 400, "token_invalid", "校园集市会话失效，请先更新凭证")
		default:
			s.adminAudit(r, "hot.refresh", map[string]any{"result": "failed"})
			adminAPIErr(w, 502, "capture_failed", "抓取失败，请稍后重试或查看状态")
		}
		return
	}
	s.adminAudit(r, "hot.refresh", map[string]any{"result": runStatus, "snapshot_id": id})
	adminAPIJSON(w, 200, map[string]any{
		"ok": true, "snapshotId": id, "runStatus": runStatus, "status": s.hot.Status(r.Context()),
	})
}

func (s *Server) adminHotToken(w http.ResponseWriter, r *http.Request) {
	// Credential updates are sensitive: keep an independent, stricter limiter.
	if s.limited(r, 12, "hot_token_update") {
		adminAPIErr(w, 429, "rate_limited", "操作过于频繁，请稍后再试")
		return
	}
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "bad_request", "请求格式不正确")
		return
	}
	token := adminStr(args, "user_token")
	if token == "" {
		adminAPIErr(w, 400, "bad_request", "缺少 user_token")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	if err := s.hot.UpdateToken(ctx, token); err != nil {
		s.adminAudit(r, "hot.token_update", map[string]any{"result": "failed"})
		if errors.Is(err, hot.ErrTokenInvalid) {
			adminAPIErr(w, 400, "token_invalid", "凭证校验未通过，请确认已在 PC 微信打开校园集市后重试")
		} else {
			adminAPIErr(w, 400, "token_rejected", "凭证校验失败，请稍后重试")
		}
		return
	}
	s.adminAudit(r, "hot.token_update", map[string]any{"result": "ok"})
	// A fresh credential is validated; refresh asynchronously right away so the
	// current edition is updated without blocking the admin request.
	go func() {
		rctx, rcancel := context.WithTimeout(context.Background(), 2*time.Minute)
		defer rcancel()
		_, _, _ = s.hot.CaptureManual(rctx, hot.TriggerRefresh)
	}()
	adminAPIJSON(w, 200, map[string]any{"ok": true, "status": s.hot.Status(r.Context())})
}

func (s *Server) adminHotEnabled(w http.ResponseWriter, r *http.Request) {
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "bad_request", "请求格式不正确")
		return
	}
	var crawl, display *bool
	if v, exists := args["crawl"]; exists {
		b, isBool := v.(bool)
		if !isBool {
			adminAPIErr(w, 400, "bad_request", "crawl 必须是布尔值")
			return
		}
		crawl = &b
	}
	if v, exists := args["display"]; exists {
		b, isBool := v.(bool)
		if !isBool {
			adminAPIErr(w, 400, "bad_request", "display 必须是布尔值")
			return
		}
		display = &b
	}
	if crawl == nil && display == nil {
		adminAPIErr(w, 400, "bad_request", "至少提供 crawl 或 display")
		return
	}
	if err := s.hot.SetEnabled(r.Context(), crawl, display); err != nil {
		adminAPIErr(w, 500, "internal_error", "保存设置失败")
		return
	}
	detail := map[string]any{}
	if crawl != nil {
		detail["crawl"] = *crawl
	}
	if display != nil {
		detail["display"] = *display
	}
	s.adminAudit(r, "hot.toggle", detail)
	adminAPIJSON(w, 200, map[string]any{"ok": true, "status": s.hot.Status(r.Context())})
}

func (s *Server) adminHotScope(w http.ResponseWriter, r *http.Request) {
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "bad_request", "请求格式不正确")
		return
	}
	scope := strings.ToLower(adminStr(args, "scope"))
	if err := s.hot.SetScope(r.Context(), scope); err != nil {
		adminAPIErr(w, 400, "bad_request", "scope 只能是 full 或 summary")
		return
	}
	s.adminAudit(r, "hot.scope", map[string]any{"scope": scope})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "status": s.hot.Status(r.Context())})
}

func (s *Server) adminHotHidden(w http.ResponseWriter, r *http.Request) {
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "bad_request", "请求格式不正确")
		return
	}
	threadID := adminStr(args, "threadId")
	if threadID == "" {
		adminAPIErr(w, 400, "bad_request", "缺少 threadId")
		return
	}
	hidden := true
	if v, exists := args["hidden"]; exists {
		b, isBool := v.(bool)
		if !isBool {
			adminAPIErr(w, 400, "bad_request", "hidden 必须是布尔值")
			return
		}
		hidden = b
	}
	reason := adminStr(args, "reason")
	if err := s.hot.SetHidden(r.Context(), threadID, hidden, reason); err != nil {
		adminAPIErr(w, 500, "internal_error", "保存下架状态失败")
		return
	}
	s.adminAudit(r, "hot.hidden", map[string]any{"thread_id": threadID, "hidden": hidden})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "status": s.hot.Status(r.Context())})
}
