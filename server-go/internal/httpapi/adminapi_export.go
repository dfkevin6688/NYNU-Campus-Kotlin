package httpapi

import (
	"archive/zip"
	"bytes"
	"encoding/csv"
	"encoding/json"
	"fmt"
	"net/http"
)

func (s *Server) adminExportCats(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	cats, err := adminRows(ctx, s, `
		SELECT c.cat_id, c.name, c.status, c.aliases, COALESCE(n.text,'') AS note, c.created_at,
		 (SELECT COUNT(*) FROM cat_gallery_members m WHERE m.cat_id=c.cat_id) AS photo_count
		FROM cats c LEFT JOIN cat_notes n ON n.cat_id=c.cat_id ORDER BY c.cat_id`)
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "export failed")
		return
	}
	photos, _ := adminRows(ctx, s, `
		SELECT photo_id, cat_id, status, caption, created_at, group_photo, unknown_cats, original_sha256
		FROM cat_photos ORDER BY created_at`)
	tags, _ := adminRows(ctx, s, `SELECT photo_id, cat_id, status FROM cat_photo_tags ORDER BY photo_id`)
	format := r.URL.Query().Get("format")
	if format == "" {
		format = "json"
	}
	payload := map[string]any{
		"generated_at": adminNow(), "cats": cats, "photos": photos, "photo_tags": tags,
	}
	switch format {
	case "json":
		adminAPIJSON(w, 200, payload)
	case "csv":
		var buf bytes.Buffer
		cw := csv.NewWriter(&buf)
		_ = cw.Write([]string{"cat_id", "name", "status", "aliases", "note", "created_at", "photo_count"})
		for _, c := range cats {
			_ = cw.Write([]string{adminStr(c, "cat_id"), adminStr(c, "name"), adminStr(c, "status"),
				adminStr(c, "aliases"), adminStr(c, "note"), adminStr(c, "created_at"), fmt.Sprint(c["photo_count"])})
		}
		cw.Flush()
		w.Header().Set("Content-Type", "text/csv; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Disposition", `attachment; filename="cats-export.csv"`)
		_, _ = w.Write(buf.Bytes())
	case "zip":
		var buf bytes.Buffer
		zw := zip.NewWriter(&buf)
		manifest, _ := json.MarshalIndent(payload, "", "  ")
		if f, err := zw.Create("manifest.json"); err == nil {
			_, _ = f.Write(manifest)
		}
		if f, err := zw.Create("cats.csv"); err == nil {
			cw := csv.NewWriter(f)
			_ = cw.Write([]string{"cat_id", "name", "status", "aliases", "note", "created_at", "photo_count"})
			for _, c := range cats {
				_ = cw.Write([]string{adminStr(c, "cat_id"), adminStr(c, "name"), adminStr(c, "status"),
					adminStr(c, "aliases"), adminStr(c, "note"), adminStr(c, "created_at"), fmt.Sprint(c["photo_count"])})
			}
			cw.Flush()
		}
		_ = zw.Close()
		w.Header().Set("Content-Type", "application/zip")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Disposition", `attachment; filename="cats-export.zip"`)
		_, _ = w.Write(buf.Bytes())
	default:
		adminAPIErr(w, 400, "invalid_format", "format must be json/csv/zip")
	}
}
