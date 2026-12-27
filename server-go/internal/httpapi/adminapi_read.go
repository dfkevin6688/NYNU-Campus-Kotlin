package httpapi

import (
	"context"
	"database/sql"
	"net/http"
	"time"
)

// SQL expression counting images stored in the legacy single-image column:
// empty/NULL -> 0, JSON array -> its length, any other non-empty value -> 1.
// This mirrors adminSuggestionImages without loading image payloads into memory.
const adminImageCountSQL = `CASE WHEN image IS NULL OR image='' THEN 0
	WHEN json_valid(image) AND json_type(image)='array' THEN json_array_length(image) ELSE 1 END`

func adminScanRows(ctx context.Context, tx *sql.Tx, query string, args ...any) ([]map[string]any, error) {
	out := make([]map[string]any, 0)
	rows, err := tx.QueryContext(ctx, query, args...)
	if err != nil {
		return out, err
	}
	defer rows.Close()
	cols, err := rows.Columns()
	if err != nil {
		return out, err
	}
	for rows.Next() {
		vals := make([]any, len(cols))
		ptrs := make([]any, len(cols))
		for i := range vals {
			ptrs[i] = &vals[i]
		}
		if err := rows.Scan(ptrs...); err != nil {
			return out, err
		}
		row := make(map[string]any, len(cols))
		for i, c := range cols {
			if b, ok := vals[i].([]byte); ok {
				row[c] = string(b)
			} else {
				row[c] = vals[i]
			}
		}
		out = append(out, row)
	}
	return out, rows.Err()
}

func adminRows(ctx context.Context, s *Server, query string, args ...any) ([]map[string]any, error) {
	var out []map[string]any
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var scanErr error
		out, scanErr = adminScanRows(ctx, tx, query, args...)
		return scanErr
	})
	return out, err
}

// adminCountAndRows runs the count and the page query inside one read transaction
// so the reported total always matches the returned rows.
func adminCountAndRows(ctx context.Context, s *Server, countQuery string, countArgs []any, query string, args ...any) (int64, []map[string]any, error) {
	var total int64
	var out []map[string]any
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := tx.QueryRowContext(ctx, countQuery, countArgs...).Scan(&total); err != nil {
			return err
		}
		var scanErr error
		out, scanErr = adminScanRows(ctx, tx, query, args...)
		return scanErr
	})
	return total, out, err
}

func adminScalar(ctx context.Context, s *Server, query string, args ...any) (int64, error) {
	var n int64
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, query, args...).Scan(&n)
	})
	return n, err
}

func adminNow() string { return time.Now().Format(time.RFC3339) }

func (s *Server) adminAPIGet(w http.ResponseWriter, r *http.Request, parts []string) {
	switch parts[0] {
	case "capabilities":
		s.adminGetCapabilities(w, r)
	case "summary":
		s.adminGetSummary(w, r)
	case "cats":
		if len(parts) == 1 {
			s.adminGetCats(w, r)
		} else if len(parts) == 2 {
			s.adminGetCat(w, r, parts[1])
		} else if len(parts) == 3 && parts[2] == "sightings" {
			s.adminGetCatSightings(w, r, parts[1])
		} else {
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case "photos":
		if len(parts) == 1 {
			s.adminGetPhotos(w, r)
		} else if len(parts) == 2 {
			s.adminGetPhoto(w, r, parts[1])
		} else {
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case "export":
		if len(parts) == 2 && parts[1] == "cats" {
			s.adminExportCats(w, r)
		} else {
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case "feedback":
		if len(parts) == 1 {
			s.adminGetFeedbackList(w, r)
		} else if len(parts) == 2 {
			s.adminGetFeedback(w, r, parts[1])
		} else {
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case "devices":
		s.adminGetDevices(w, r)
	case "errors":
		s.adminGetErrors(w, r)
	case "reviews":
		if len(parts) == 1 {
			s.adminGetReviews(w, r)
		} else {
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case "appeals", "changes":
		s.adminGetList(w, r, parts[0])
	case "courses":
		if len(parts) == 1 {
			s.adminGetCourses(w, r)
		} else {
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case "update":
		if len(parts) >= 2 && (parts[1] == "history" || parts[1] == "current") {
			s.adminGetUpdate(w, r, parts[1])
		} else if len(parts) == 3 && parts[1] == "stage" {
			adminAPIErr(w, 405, "method_not_allowed", "method not allowed")
		} else {
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case "map":
		if len(parts) == 2 && parts[1] == "packs" {
			s.adminGetMapPacks(w, r)
		} else if len(parts) == 4 && parts[1] == "packs" && parts[3] == "history" {
			s.adminGetMapHistory(w, r, parts[2])
		} else if len(parts) == 3 && parts[1] == "packs" {
			s.adminGetMapPack(w, r, parts[2])
		} else {
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	case "backups":
		s.adminGetBackups(w, r)
	case "hot":
		s.adminHotGet(w, r, parts)
	case "ops":
		if len(parts) != 2 {
			adminAPIErr(w, 404, "not_found", "route not found")
			return
		}
		switch parts[1] {
		case "deployment":
			s.adminGetDeployment(w, r)
		case "cert":
			s.adminGetCert(w, r)
		case "health":
			s.adminGetOpsHealth(w, r)
		default:
			adminAPIErr(w, 404, "not_found", "route not found")
		}
	default:
		adminAPIErr(w, 404, "not_found", "route not found")
	}
}
