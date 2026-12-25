package httpapi

import (
	"context"
	"database/sql"
	"net/http"
	"strings"
	"unicode/utf8"

	"golang.org/x/crypto/bcrypt"
	"nynu-campus/server-go/internal/database"
)

func (s *Server) adminAccounts(w http.ResponseWriter, r *http.Request, path string) {
	if path == "accounts" && r.Method == http.MethodGet {
		rows, err := adminRows(r.Context(), s, "SELECT username, enabled, created_at, updated_at FROM admin_accounts ORDER BY username")
		if err != nil {
			adminAPIErr(w, 500, "internal_error", "读取管理员失败")
			return
		}
		adminAPIJSON(w, 200, map[string]any{"items": rows})
		return
	}
	create := path == "accounts" && r.Method == http.MethodPost
	update := strings.HasPrefix(path, "accounts/") && r.Method == http.MethodPatch
	if !create && !update {
		adminAPIErr(w, 405, "method_not_allowed", "method not allowed")
		return
	}
	var input struct {
		Username string  `json:"username"`
		Password *string `json:"password"`
		Enabled  *bool   `json:"enabled"`
	}
	if !decodeAdminInput(w, r, &input) {
		adminAPIErr(w, 400, "invalid_input", "管理员信息格式错误")
		return
	}
	username := strings.ToLower(strings.TrimSpace(input.Username))
	if update {
		if input.Username != "" || (input.Password == nil && input.Enabled == nil) {
			adminAPIErr(w, 400, "invalid_input", "请输入要更新的管理员信息")
			return
		}
		username = strings.TrimPrefix(path, "accounts/")
	}
	if !adminUsername.MatchString(username) || username == "admin" || (create && input.Password == nil) {
		adminAPIErr(w, 400, "invalid_account", "请输入 3–32 位管理账号和密码，账号可用字母、数字、点、下划线或短横线")
		return
	}
	var hash []byte
	if input.Password != nil {
		if utf8.RuneCountInString(*input.Password) < 12 || len(*input.Password) > 72 || strings.TrimSpace(*input.Password) == "" {
			adminAPIErr(w, 400, "invalid_password", "密码至少 12 个字符，且最多 72 字节")
			return
		}
		var err error
		hash, err = bcrypt.GenerateFromPassword([]byte(*input.Password), bcrypt.DefaultCost)
		if err != nil {
			adminAPIErr(w, 500, "internal_error", "无法保存密码")
			return
		}
	}
	var enabled any
	if input.Enabled != nil {
		enabled = *input.Enabled
	}
	s.adminSessions.Lock()
	defer s.adminSessions.Unlock()
	var affected int64
	err := s.db.Write(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		now := adminNow()
		if create {
			_, err := tx.ExecContext(ctx, "INSERT INTO admin_accounts(username,password_hash,enabled,created_at,updated_at) VALUES (?,?,COALESCE(?,1),?,?)", username, hash, enabled, now, now)
			return err
		}
		var passwordHash any
		if hash != nil {
			passwordHash = hash
		}
		result, err := tx.ExecContext(ctx, "UPDATE admin_accounts SET password_hash=COALESCE(?,password_hash), enabled=COALESCE(?,enabled), updated_at=? WHERE username=?", passwordHash, enabled, now, username)
		if err != nil {
			return err
		}
		affected, err = result.RowsAffected()
		return err
	})
	if err != nil {
		if create && database.IsUniqueViolation(err) {
			adminAPIErr(w, 409, "account_exists", "管理账号已存在")
			return
		}
		adminAPIErr(w, 500, "internal_error", "保存管理员失败")
		return
	}
	if update && affected == 0 {
		adminAPIErr(w, 404, "not_found", "管理员不存在")
		return
	}
	s.adminSessions.revoke(username)
	s.adminAudit(r, "accounts.change", map[string]any{"target": username, "created": create, "password_changed": input.Password != nil, "enabled": enabled})
	status := 200
	if create {
		status = 201
	}
	adminAPIJSON(w, status, map[string]any{"username": username, "role": roleCat})
}
