package httpapi

import (
	"errors"
	"io"
	"mime"
	"net/http"
	"strconv"
	"strings"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/auth"
)

const (
	mimiPrefix         = "/v2/mimi/"
	mimiJSONMax        = 24_000
	mimiUploadMax      = 7 * 1024 * 1024
	mimiPhotoUploadMax = 2560 * 1024 // base64(1.5MiB raw) + JSON envelope
)

func mimiMethodError(w http.ResponseWriter, path string) {
	op := strings.TrimPrefix(path, mimiPrefix)
	if _, ok := v2Routes[op]; ok {
		replyJSON(w, 405, map[string]any{"ok": false, "error": map[string]any{
			"code": "method_not_allowed", "message": "仅支持 POST"}}, [2]string{"Allow", "POST"})
		return
	}
	replyJSON(w, 404, map[string]any{"ok": false, "error": map[string]any{
		"code": "route_not_found", "message": "接口不存在"}})
}

func (s *Server) handleMimi(w http.ResponseWriter, r *http.Request) {
	op := strings.TrimPrefix(r.URL.Path, mimiPrefix)
	spec, ok := v2Routes[op]
	if !ok {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(404, "route_not_found", "route_not_found", "接口不存在"))
		return
	}
	ctx := r.Context()
	pkg := r.Header.Get("X-NYNU-Package")
	kotlin := auth.ClientIsKotlin(pkg)
	minVer, gerr := s.upd.GatingStrict(kotlin)
	if gerr != nil {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(503, "temporarily_unavailable", "manifest", "服务配置暂不可用"))
		return
	}
	if minVer > 0 {
		verHeader := r.Header.Get("X-NYNU-Version")
		okVersion := reMimiDigits.MatchString(verHeader)
		var vnum int64
		if okVersion {
			vnum, _ = strconv.ParseInt(verHeader, 10, 64)
		}
		if !okVersion || vnum < minVer {
			drainBody(r, maxBodyDrain)
			v2Error(w, apierr.UpgradeRequired(int(minVer)))
			return
		}
	}
	if s.limited(r, spec.Quota, spec.Legacy) {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.RateLimited())
		return
	}
	mt, _, mErr := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if mErr != nil || mt != "application/json" {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(415, "unsupported_media_type", "content_type", "需要 application/json"))
		return
	}
	rawLen := r.Header.Get("Content-Length")
	if !reMimiDigits.MatchString(rawLen) {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(400, "invalid_request", "length", "需要有效的 JSON 请求体"))
		return
	}
	size, _ := strconv.ParseInt(rawLen, 10, 64)
	if size <= 0 || r.ContentLength != size {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(400, "invalid_request", "length", "需要有效的 JSON 请求体"))
		return
	}
	limit := int64(mimiJSONMax)
	if spec.Large {
		limit = mimiUploadMax
		if op == "photos" || op == "admin/cover" {
			limit = mimiPhotoUploadMax
		}
	}
	if size > limit {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(413, "payload_too_large", "size", "请求体超过大小上限"))
		return
	}
	if spec.Large {
		release, ok := s.acquireUpload()
		if !ok {
			drainBody(r, maxBodyDrain)
			v2Error(w, apierr.New(503, "temporarily_unavailable", "media_busy", "图片处理繁忙，请稍后再试"))
			return
		}
		defer release()
	}
	body := make([]byte, size)
	if _, err := io.ReadFull(r.Body, body); err != nil {
		drainBody(r, maxBodyDrain)
		v2Error(w, apierr.New(400, "invalid_request", "body", "请求参数或目标无效"))
		return
	}
	val, err := decodeJSONStrict(body)
	if err != nil {
		if errors.Is(err, errDuplicateKey) {
			v2Error(w, apierr.Invalid("body"))
		} else {
			v2Error(w, apierr.New(400, "invalid_request", "json", "请求参数或目标无效"))
		}
		return
	}
	data, ok := asObject(val)
	if !ok {
		v2Error(w, apierr.Invalid("body"))
		return
	}
	token, args, verr := validateV2(op, spec, data)
	if verr != nil {
		var ae *apierr.Error
		if errors.As(verr, &ae) {
			s.logger.Warn("v2 validation rejected", "request_id", RequestIDFrom(ctx), "op", op, "code", ae.Code, "reason", ae.Reason)
			v2Error(w, ae)
		} else {
			v2Error(w, apierr.InvalidBody())
		}
		return
	}
	channel := r.Header.Get("X-NYNU-Channel")
	clientPkg, clientChannel := auth.ClientMetadata(pkg, channel)
	if op == "photos" {
		key := r.Header.Get("Idempotency-Key")
		if key != "" {
			if !uploadKey(key) {
				v2Error(w, apierr.Invalid("idempotency_key"))
				return
			}
			principal := "v2:" + auth.DeviceHash(token)
			digest, derr := v2UploadRequestDigest(args)
			if derr != nil {
				s.logger.Error("idempotency digest failed", "request_id", RequestIDFrom(ctx), "error", derr)
				v2Error(w, apierr.New(500, "internal_error", "internal", "请求暂时无法处理"))
				return
			}
			release := s.lockIdempotency(principal + "\x00" + key)
			defer release()
			res, status, found, rerr := s.readIdempotency(ctx, principal, key, digest)
			if rerr != nil {
				var ae *apierr.Error
				if errors.As(rerr, &ae) {
					v2Error(w, ae)
				} else {
					s.logger.Error("idempotency lookup failed", "request_id", RequestIDFrom(ctx), "error", rerr)
					v2Error(w, apierr.New(500, "internal_error", "internal", "请求暂时无法处理"))
				}
				return
			}
			if found {
				if status < 200 || status > 299 {
					status = 202
				}
				v2OK(w, status, publicValues(res))
				return
			}
			args["idempotency_principal"] = principal
			args["idempotency_key"] = key
			args["idempotency_sha"] = digest
		}
	}
	res, mediaPath, derr := s.dispatchV2(ctx, op, spec, token, args, clientPkg, clientChannel)
	if derr != nil {
		mapped := mapV2Error(op, derr)
		if mapped == nil {
			s.logger.Error("v2 handler error", "request_id", RequestIDFrom(ctx), "op", op, "error", derr)
			v2Error(w, apierr.New(500, "internal_error", "internal", "请求暂时无法处理"))
			return
		}
		s.logger.Warn("v2 handler rejected", "request_id", RequestIDFrom(ctx), "op", op, "code", mapped.Code, "reason", mapped.Reason)
		v2Error(w, mapped)
		return
	}
	if mediaPath != "" {
		s.servePrivateMedia(w, mediaPath)
		return
	}
	if c, ok := res["conflict"].(bool); ok && c {
		v2Error(w, apierr.New(409, "revision_conflict", "revision_conflict", "数据已更新，请重新读取"))
		return
	}
	v2OK(w, spec.Status, publicValues(res))
}
