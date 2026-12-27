package httpapi

import (
	"archive/zip"
	"bytes"
	"context"
	"database/sql"
	"encoding/csv"
	"encoding/json"
	"fmt"
	"net/http"
)

const adminExportCatsQuery = `
	SELECT c.cat_id, c.name, c.status, c.aliases, COALESCE(n.text,'') AS note, c.created_at,
	 (SELECT COUNT(*) FROM cat_gallery_members m WHERE m.cat_id=c.cat_id) AS photo_count
	FROM cats c LEFT JOIN cat_notes n ON n.cat_id=c.cat_id ORDER BY c.cat_id`

const adminExportPhotosQuery = `
	SELECT photo_id, cat_id, status, caption, created_at, group_photo, unknown_cats, original_sha256
	FROM cat_photos ORDER BY created_at`

const adminExportTagsQuery = `SELECT photo_id, cat_id, status FROM cat_photo_tags ORDER BY photo_id`

func writeAdminExportCSV(buf *bytes.Buffer, cats []map[string]any) error {
	cw := csv.NewWriter(buf)
	if err := cw.Write([]string{"cat_id", "name", "status", "aliases", "note", "created_at", "photo_count"}); err != nil {
		return err
	}
	for _, c := range cats {
		if err := cw.Write([]string{adminStr(c, "cat_id"), adminStr(c, "name"), adminStr(c, "status"),
			adminStr(c, "aliases"), adminStr(c, "note"), adminStr(c, "created_at"), fmt.Sprint(c["photo_count"])}); err != nil {
			return err
		}
	}
	cw.Flush()
	return cw.Error()
}

func (s *Server) adminExportCats(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	format := r.URL.Query().Get("format")
	if format == "" {
		format = "json"
	}
	if format != "json" && format != "csv" && format != "zip" {
		adminAPIErr(w, 400, "invalid_format", "format must be json/csv/zip")
		return
	}
	// CSV only contains cat columns; never read photo/tag tables for it.
	if format == "csv" {
		cats, err := adminRows(ctx, s, adminExportCatsQuery)
		if err != nil {
			adminAPIErr(w, 500, "internal_error", "export failed")
			return
		}
		var buf bytes.Buffer
		if err := writeAdminExportCSV(&buf, cats); err != nil {
			adminAPIErr(w, 500, "internal_error", "export failed")
			return
		}
		w.Header().Set("Content-Type", "text/csv; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Disposition", `attachment; filename="cats-export.csv"`)
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buf.Bytes())
		return
	}

	// JSON and ZIP share one read transaction so all three sections come from the
	// same SQLite snapshot. Any query error aborts before a partial file is written.
	var cats, photos, tags []map[string]any
	err := s.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		if cats, err = adminScanRows(ctx, tx, adminExportCatsQuery); err != nil {
			return err
		}
		if photos, err = adminScanRows(ctx, tx, adminExportPhotosQuery); err != nil {
			return err
		}
		if tags, err = adminScanRows(ctx, tx, adminExportTagsQuery); err != nil {
			return err
		}
		return nil
	})
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "export failed")
		return
	}
	payload := map[string]any{
		"generated_at": adminNow(), "cats": cats, "photos": photos, "photo_tags": tags,
	}
	if format == "json" {
		raw, err := json.Marshal(payload)
		if err != nil {
			adminAPIErr(w, 500, "internal_error", "export failed")
			return
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(raw)
		return
	}
	manifest, err := json.MarshalIndent(payload, "", "  ")
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "export failed")
		return
	}
	var csvBuf bytes.Buffer
	if err := writeAdminExportCSV(&csvBuf, cats); err != nil {
		adminAPIErr(w, 500, "internal_error", "export failed")
		return
	}
	var buf bytes.Buffer
	zw := zip.NewWriter(&buf)
	manifestFile, err := zw.Create("manifest.json")
	if err == nil {
		_, err = manifestFile.Write(manifest)
	}
	if err == nil {
		var csvFile interface{ Write([]byte) (int, error) }
		csvFile, err = zw.Create("cats.csv")
		if err == nil {
			_, err = csvFile.Write(csvBuf.Bytes())
		}
	}
	if closeErr := zw.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "export failed")
		return
	}
	w.Header().Set("Content-Type", "application/zip")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Disposition", `attachment; filename="cats-export.zip"`)
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(buf.Bytes())
}
