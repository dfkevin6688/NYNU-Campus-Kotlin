package httpapi

import (
	"errors"
	"net/http"
	"strconv"
	"strings"

	"nynu-campus/server-go/internal/hot"
)

func (s *Server) v1HotTopics(w http.ResponseWriter, r *http.Request) {
	if s.hot == nil {
		replyJSON(w, 404, map[string]any{"error": "hot_unavailable"})
		return
	}
	var (
		board    hot.Board
		err      error
		snapshot bool
	)
	if raw := strings.TrimSpace(r.URL.Query().Get("snapshot")); raw != "" {
		id, perr := strconv.ParseInt(raw, 10, 64)
		if perr != nil || id <= 0 {
			replyJSON(w, 400, map[string]any{"error": "bad_snapshot"})
			return
		}
		snapshot = true
		board, err = s.hot.ByID(r.Context(), id)
	} else {
		board, err = s.hot.Latest(r.Context())
	}
	if err != nil {
		switch {
		case errors.Is(err, hot.ErrDisabled):
			replyJSON(w, 404, map[string]any{"error": "hot_disabled"}, [2]string{"Cache-Control", "no-store"})
		case errors.Is(err, hot.ErrNoSnapshot):
			replyJSON(w, 404, map[string]any{"error": "hot_unavailable"})
		case errors.Is(err, hot.ErrSnapshotNotFound):
			replyJSON(w, 404, map[string]any{"error": "snapshot_not_found"})
		default:
			s.logger.Warn("hot latest read failed", "error", err)
			replyJSON(w, 503, map[string]any{"error": "hot_unavailable"})
		}
		return
	}
	replyJSON(w, 200, board, [2]string{"Cache-Control", hotTopicsCacheControl(snapshot)})
}

// hotTopicsCacheControl: 最新榜（无 snapshot 参数）随时可能被后台刷新替换，响应要求共享缓存每次
// 重新验证，避免代理在 300 秒内继续返回旧榜；历史快照内容不可变，保持独立的长缓存策略。
func hotTopicsCacheControl(snapshot bool) string {
	if snapshot {
		return "public, max-age=300"
	}
	return "no-cache"
}

func (s *Server) v1HotHistory(w http.ResponseWriter, r *http.Request) {
	if s.hot == nil {
		replyJSON(w, 404, map[string]any{"error": "hot_unavailable"})
		return
	}
	limit := 30
	if raw := strings.TrimSpace(r.URL.Query().Get("limit")); raw != "" {
		if n, err := strconv.Atoi(raw); err == nil && n > 0 {
			limit = n
		}
	}
	var beforeID int64
	if raw := strings.TrimSpace(r.URL.Query().Get("before_id")); raw != "" {
		if n, err := strconv.ParseInt(raw, 10, 64); err == nil && n > 0 {
			beforeID = n
		} else {
			replyJSON(w, 400, map[string]any{"error": "bad_before_id"})
			return
		}
	}
	entries, next, hasMore, err := s.hot.History(r.Context(), limit, beforeID)
	if err != nil {
		switch {
		case errors.Is(err, hot.ErrDisabled):
			replyJSON(w, 404, map[string]any{"error": "hot_disabled"}, [2]string{"Cache-Control", "no-store"})
		default:
			s.logger.Warn("hot history read failed", "error", err)
			replyJSON(w, 503, map[string]any{"error": "hot_unavailable"})
		}
		return
	}
	if entries == nil {
		entries = []hot.HistoryEntry{}
	}
	replyJSON(w, 200, map[string]any{
		"snapshots": entries, "nextBeforeId": next, "hasMore": hasMore,
	}, [2]string{"Cache-Control", "public, max-age=300"})
}

func (s *Server) v1HotHidden(w http.ResponseWriter, r *http.Request) {
	if s.hot == nil {
		replyJSON(w, 404, map[string]any{"error": "hot_unavailable"})
		return
	}
	version, ids, err := s.hot.HiddenList(r.Context())
	if err != nil {
		replyJSON(w, 503, map[string]any{"error": "hot_unavailable"})
		return
	}
	if ids == nil {
		ids = []string{}
	}
	replyJSON(w, 200, map[string]any{"version": version, "threadIds": ids},
		[2]string{"Cache-Control", "public, max-age=60"})
}
