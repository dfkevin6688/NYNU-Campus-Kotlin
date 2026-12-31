package httpapi

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
)

func (s *Server) adminGetCapabilities(w http.ResponseWriter, r *http.Request) {
	adminAPIJSON(w, 200, map[string]any{
		"service_version":          adminAPIServiceVersion,
		"api_version":              adminAPIVersion,
		"photo_upload_idempotency": true,
		"generated_at":             adminNow(),
		"features": map[string]bool{
			"session": true, "summary": true,
			"cats_read": true, "cats_write": true,
			"photos_read": true, "photos_upload": true, "photos_review": true, "photos_tags": true,
			"feedback_read": true, "feedback_write": true,
			"devices_read": true, "devices_manage": true,
			"errors_read": true, "reviews_read": true, "appeals_read": true, "appeals_write": true, "appeals_reject": true, "changes_read": true,
			"courses_read": true, "courses_write": true, "devices_roles": true,
			"export":      true,
			"update_read": true, "update_publish": s.adminReleaseWriteEnabled(), "update_stage": true,
			"map_read": true, "map_publish": s.adminReleaseWriteEnabled(), "map_rollback": s.adminReleaseWriteEnabled(), "map_stage": true,
			"quiz_read": true, "quiz_stage": s.adminQuizWriteEnabled(), "quiz_publish": s.adminQuizWriteEnabled(), "quiz_rollback": s.adminQuizWriteEnabled(),
			"backups_read": true, "ops_read": true, "ops_health": true,
			"ops_service_restart": false, "ops_nginx_reload": false, "ops_nginx_check": false,
		},
		"limits": map[string]int{
			"page_size_default": 20, "page_size_max": 100,
			"upload_max_bytes": 4 * 1024 * 1024,
		},
	})
}

func (s *Server) adminGetSummary(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	count := func(q string, args ...any) int64 {
		n, _ := adminScalar(ctx, s, q, args...)
		return n
	}
	photos := map[string]int64{"pending": 0, "approved": 0, "rejected": 0, "cancelled": 0}
	if rows, err := adminRows(ctx, s, "SELECT status,COUNT(*) AS n FROM cat_photos GROUP BY status"); err == nil {
		for _, row := range rows {
			if st, ok := row["status"].(string); ok {
				if n, ok := row["n"].(int64); ok {
					photos[st] = n
				}
			}
		}
	}
	var publicVersion any
	if m, err := s.upd.Manifest(true); err == nil {
		publicVersion = map[string]any{"versionName": m["versionName"], "versionCode": m["versionCode"]}
	} else {
		publicVersion = nil
	}
	var backupStatus any
	path := filepath.Join(filepath.Dir(s.cfg.DBPath), "backup-status.json")
	if raw, err := os.ReadFile(path); err == nil && len(raw) <= 65536 {
		var parsed any
		if json.Unmarshal(raw, &parsed) == nil {
			backupStatus = parsed
		}
	}
	adminAPIJSON(w, 200, map[string]any{
		"generated_at":          adminNow(),
		"csrf_token":            r.Context().Value(adminIdentityKey{}).(adminIdentity).CSRF,
		"service_version":       adminAPIServiceVersion,
		"public_version":        publicVersion,
		"feedback_total":        count("SELECT COUNT(*) FROM suggestions WHERE status!='cancelled'"),
		"pending_feedback":      count("SELECT COUNT(*) FROM suggestions WHERE status='pending'"),
		"handled_feedback":      count("SELECT COUNT(*) FROM suggestions WHERE status IN ('handled','dismissed')"),
		"pending_reviews":       count("SELECT COUNT(*) FROM review_tasks t WHERE t.status='pending' AND (t.target_type!='tag' OR EXISTS (SELECT 1 FROM cat_photo_tags rt WHERE rt.tag_id=t.target_id AND rt.status='pending'))"),
		"pending_photo_reviews": count("SELECT COUNT(*) FROM review_tasks t WHERE t.status='pending' AND t.target_type IN ('photo','tag') AND (t.target_type!='tag' OR EXISTS (SELECT 1 FROM cat_photo_tags rt WHERE rt.tag_id=t.target_id AND rt.status='pending'))"),
		"pending_appeals":       count("SELECT COUNT(*) FROM appeals WHERE status='pending'"),
		"suggestions_total":     count("SELECT COUNT(*) FROM suggestions"),
		"devices_total":         count("SELECT COUNT(*) FROM devices"),
		"cats_total":            count("SELECT COUNT(*) FROM cats"),
		"photos":                photos,
		"backup":                backupStatus,
	})
}
