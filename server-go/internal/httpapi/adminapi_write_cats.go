package httpapi

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"errors"
	"net/http"
	"strings"
)

func adminRandomHex(n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		return strings.Repeat("0", n*2)
	}
	return hex.EncodeToString(b)
}

func adminValidStatus(v string) bool {
	switch v {
	case "campus", "adopted", "missing", "pending", "deceased":
		return true
	}
	return false
}

func (s *Server) adminCreateCat(w http.ResponseWriter, r *http.Request) {
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	name := adminStr(args, "name")
	if name == "" || len([]rune(name)) > 60 {
		adminAPIErr(w, 400, "invalid_name", "name required (<=60)")
		return
	}
	status := adminStr(args, "status")
	if status == "" {
		status = "campus"
	}
	if !adminValidStatus(status) {
		adminAPIErr(w, 400, "invalid_status", "invalid status")
		return
	}
	aliases := adminStr(args, "aliases")
	note := adminStr(args, "note")
	id := "cat-local-" + adminRandomHex(8)
	err := s.db.Write(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		if _, err := tx.ExecContext(ctx, "INSERT INTO cats(cat_id,name,status,created_at,aliases) VALUES (?,?,?,?,?)",
			id, name, status, adminNow(), aliases); err != nil {
			return err
		}
		if note != "" {
			if _, err := tx.ExecContext(ctx,
				"INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES (?,?,?,?)",
				id, note, adminNow(), "admin-api"); err != nil {
				return err
			}
		}
		_, err := tx.ExecContext(ctx,
			"INSERT INTO cat_change_log(cat_id,field,old_value,new_value,source,actor,created_at) VALUES (?,?,?,?,?,?,?)",
			id, "create", "", name, "windows-desktop", "admin-api", adminNow())
		return err
	})
	if err != nil {
		adminAPIErr(w, 500, "internal_error", "create failed")
		return
	}
	s.adminAudit(r, "cats.create", map[string]any{"cat_id": id})
	adminAPIJSON(w, 201, map[string]any{"cat_id": id, "name": name, "status": status, "note": note})
}

func (s *Server) adminUpdateCat(w http.ResponseWriter, r *http.Request, id string) {
	if !adminValidCatID(id) {
		adminAPIErr(w, 400, "invalid_cat_id", "invalid cat_id")
		return
	}
	args, ok := adminAPIBody(r, w)
	if !ok {
		adminAPIErr(w, 400, "invalid_json", "invalid JSON body")
		return
	}
	if p := r.Context().Value(adminIdentityKey{}).(adminIdentity); p.Role == roleCat && !allowedCatProfileFields(args) {
		adminAPIErr(w, 400, "invalid_profile_fields", "仅允许名称、别名、状态和备注")
		return
	}
	actor := adminActor(r)
	changed := []string{}
	err := s.db.Write(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		var oldName, oldStatus, oldAliases, oldNote string
		if err := tx.QueryRowContext(ctx, `
    SELECT c.name, c.status, c.aliases, COALESCE(n.text,'')
    FROM cats c LEFT JOIN cat_notes n ON n.cat_id=c.cat_id WHERE c.cat_id=?`, id).
			Scan(&oldName, &oldStatus, &oldAliases, &oldNote); err != nil {
			return err
		}
		log := func(field, oldV, newV string) error {
			if oldV == newV {
				return nil
			}
			changed = append(changed, field)
			_, e := tx.ExecContext(ctx,
				"INSERT INTO cat_change_log(cat_id,field,old_value,new_value,source,actor,created_at) VALUES (?,?,?,?,?,?,?)",
				id, field, oldV, newV, "windows-desktop", actor, adminNow())
			return e
		}
		if _, has := args["name"]; has {
			name := adminStr(args, "name")
			if name == "" || len([]rune(name)) > 60 {
				return errors.New("invalid_name")
			}
			if name != oldName {
				if _, e := tx.ExecContext(ctx, "UPDATE cats SET name=? WHERE cat_id=?", name, id); e != nil {
					return e
				}
				if e := log("name", oldName, name); e != nil {
					return e
				}
			}
		}
		if _, has := args["status"]; has {
			st := adminStr(args, "status")
			if !adminValidStatus(st) {
				return errors.New("invalid_status")
			}
			if st != oldStatus {
				if _, e := tx.ExecContext(ctx, "UPDATE cats SET status=? WHERE cat_id=?", st, id); e != nil {
					return e
				}
				if e := log("status", oldStatus, st); e != nil {
					return e
				}
			}
		}
		if _, has := args["aliases"]; has {
			al := adminStr(args, "aliases")
			if al != oldAliases {
				if _, e := tx.ExecContext(ctx, "UPDATE cats SET aliases=? WHERE cat_id=?", al, id); e != nil {
					return e
				}
				if e := log("aliases", oldAliases, al); e != nil {
					return e
				}
			}
		}
		if _, has := args["note"]; has {
			nt := adminStr(args, "note")
			if nt != oldNote {
				if _, e := tx.ExecContext(ctx,
					"INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES (?,?,?,?) "+
						"ON CONFLICT(cat_id) DO UPDATE SET text=excluded.text,updated_at=excluded.updated_at,updated_by=excluded.updated_by",
					id, nt, adminNow(), actor); e != nil {
					return e
				}
				if e := log("note", oldNote, nt); e != nil {
					return e
				}
			}
		}
		return nil
	})
	if err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			adminAPIErr(w, 404, "not_found", "cat not found")
		} else if err.Error() == "invalid_name" || err.Error() == "invalid_status" {
			adminAPIErr(w, 400, err.Error(), err.Error())
		} else {
			adminAPIErr(w, 500, "internal_error", "update failed")
		}
		return
	}
	s.adminAudit(r, "cats.update", map[string]any{"cat_id": id, "changed": changed})
	adminAPIJSON(w, 200, map[string]any{"ok": true, "cat_id": id, "changed": changed})
}
