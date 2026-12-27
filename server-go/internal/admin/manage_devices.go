package admin

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"regexp"
	"strings"
)

var (
	reDeviceQuery = regexp.MustCompile(`^[A-Za-z0-9]{1,6}$`)
	reDeviceCode  = regexp.MustCompile(`^[A-Z2-9]{3}-[A-Z2-9]{3}$`)
)

var deviceRoles = map[string]string{"admin": "管理员", "reviewer": "审核员", "user": "普通用户"}

// NormalizeDeviceSearch mirrors normalize_device_search: returns (token, valid).
// valid is false when the query is non-empty but malformed.
func NormalizeDeviceSearch(query string) (string, bool) {
	if strings.TrimSpace(query) == "" {
		return "", true
	}
	value := strings.ToUpper(strings.ReplaceAll(strings.ReplaceAll(strings.TrimSpace(query), "-", ""), " ", ""))
	if !reDeviceQuery.MatchString(value) {
		return "", false
	}
	return value, true
}

type deviceRow struct {
	code, role, status, firstSeen, lastSeen, pkg, channel string
}

func (h *Handler) renderDevices(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	q := r.URL.Query().Get("q")
	message := r.URL.Query().Get("message")
	if len(q) > 24 {
		q = q[:24]
	}
	q = strings.TrimSpace(q)
	token, valid := NormalizeDeviceSearch(q)
	var rows []deviceRow
	var admins, total int
	var caption, listing string
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM devices WHERE role='admin' AND status='active'").Scan(&admins); err != nil {
			return err
		}
		cols := "SELECT device_code,role,status,first_seen,last_seen,client_package,client_channel FROM devices"
		scan := func(rr *sql.Rows) ([]deviceRow, error) {
			var out []deviceRow
			for rr.Next() {
				var d deviceRow
				if err := rr.Scan(&d.code, &d.role, &d.status, &d.firstSeen, &d.lastSeen, &d.pkg, &d.channel); err != nil {
					return nil, err
				}
				out = append(out, d)
			}
			return out, rr.Err()
		}
		switch {
		case !valid:
			caption = "请输入 1 至 6 位字母或数字，可以带连字符。"
			listing = `<p class="empty">设备码格式不正确</p>`
		case token != "":
			where := " WHERE replace(device_code, '-', '') LIKE ?"
			param := "%" + token + "%"
			if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM devices"+where, param).Scan(&total); err != nil {
				return err
			}
			rr, err := tx.QueryContext(ctx, cols+where+" ORDER BY last_seen DESC,device_code LIMIT 500", param)
			if err != nil {
				return err
			}
			rows, err = scan(rr)
			rr.Close()
			if err != nil {
				return err
			}
			caption = fmt.Sprintf("找到 %d 台设备", total)
			if total > 500 {
				caption += " · 仅显示最近 500 台"
			}
			if len(rows) == 0 {
				listing = `<p class="empty">没有匹配的设备</p>`
			}
		default:
			rr, err := tx.QueryContext(ctx, cols+" ORDER BY last_seen DESC,device_code LIMIT 500")
			if err != nil {
				return err
			}
			rows, err = scan(rr)
			rr.Close()
			if err != nil {
				return err
			}
			caption = fmt.Sprintf("显示最近 %d 台设备 · 当前启用 %d 台管理员设备 · 最多显示 500 台", len(rows), admins)
		}
		return nil
	})
	if err != nil {
		return err
	}
	if listing == "" {
		if len(rows) == 0 {
			listing = `<p class="empty">暂无设备</p>`
		} else {
			var b strings.Builder
			b.WriteString(`<ul class="device-list">`)
			for _, d := range rows {
				roleLabel := deviceRoles[d.role]
				if roleLabel == "" {
					roleLabel = d.role
				}
				statusLabel := d.status
				if d.status == "active" {
					statusLabel = "正常"
				} else if d.status == "blocked" {
					statusLabel = "已封禁"
				}
				var clientParts []string
				if d.pkg != "" {
					clientParts = append(clientParts, d.pkg)
				}
				if d.channel != "" {
					clientParts = append(clientParts, d.channel)
				}
				clientLabel := strings.Join(clientParts, " · ")
				if clientLabel == "" {
					clientLabel = "未上报（旧客户端）"
				}
				b.WriteString(`<li class="device-row"><div class="device-ident"><strong class="device-code">` + esc(d.code) +
					`</strong><p class="device-meta">` + esc(roleLabel) + ` · ` + esc(statusLabel) + `</p></div>`)
				b.WriteString(`<p class="device-meta"><strong>客户端</strong> ` + esc(clientLabel) + `</p>`)
				b.WriteString(`<p class="device-meta"><strong>首次出现</strong> <time>` + esc(shortTime(d.firstSeen)) + `</time></p>`)
				b.WriteString(`<p class="device-meta"><strong>最近出现</strong> <time>` + esc(shortTime(d.lastSeen)) + `</time></p>`)
				b.WriteString(`<details class="device-actions"><summary>设备操作</summary><form method="post" action="../admin/device" data-confirm="确认执行该设备操作？">` +
					`<input type="hidden" name="csrf" value="` + esc(h.csrf) + `">` +
					`<input type="hidden" name="code" value="` + esc(d.code) + `">` +
					`<input type="hidden" name="q" value="` + esc(token) + `">` +
					`<label>选择操作<select name="action" required><option value="" selected disabled>请选择</option>` +
					`<option value="admin">设为管理员</option><option value="reviewer">设为审核员</option><option value="user">设为普通用户</option><option value="ban">封禁设备</option><option value="unban">解封设备</option></select></label>` +
					`<button type="submit">确认执行</button></form></details></li>`)
			}
			b.WriteString(`</ul>`)
			listing = b.String()
		}
	}
	notice := ""
	if message != "" {
		notice = `<p class="sub">` + esc(message) + `</p>`
	}
	searchForm := `<form class="device-search" method="get" action="devices" role="search" aria-label="搜索设备">` +
		`<label>搜索设备码<input type="search" name="q" value="` + esc(q) + `" placeholder="例如 ABC-234 或 ABC" maxlength="24" autocomplete="off" spellcheck="false"></label>` +
		`<button type="submit">搜索</button><a class="button" href="devices">清除</a></form>`
	body := `<section class="card wide devices-panel">` + searchForm + `<p class="sub">` + esc(caption) + `</p>` + notice + listing +
		`<p class="sub footnote">请先核对设备码，再选择权限或封禁操作。</p></section>`
	h.render(w, "/devices", "查看设备状态及权限", body)
	return nil
}

// ChangeDevice mirrors change_device. It returns a non-nil error for invalid input.
func (h *Handler) ChangeDevice(ctx context.Context, code, action string) error {
	if !reDeviceCode.MatchString(code) {
		return errors.New("device")
	}
	switch action {
	case "admin", "reviewer", "user", "ban", "unban":
	default:
		return errors.New("action")
	}
	return h.db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var role, status string
		err := tx.QueryRowContext(ctx, "SELECT role,status FROM devices WHERE device_code=?", code).Scan(&role, &status)
		if errors.Is(err, sql.ErrNoRows) {
			return errors.New("device")
		}
		if err != nil {
			return err
		}
		var activeAdmins int
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM devices WHERE role='admin' AND status='active'").Scan(&activeAdmins); err != nil {
			return err
		}
		var q string
		switch action {
		case "admin":
			q = "UPDATE devices SET role='admin',status='active' WHERE device_code=?"
		case "reviewer":
			q = "UPDATE devices SET role='reviewer',status='active' WHERE device_code=?"
		case "user":
			if role == "admin" && activeAdmins <= 1 {
				return errors.New("last admin")
			}
			q = "UPDATE devices SET role='user',status='active' WHERE device_code=?"
		case "ban":
			if role == "admin" && activeAdmins <= 1 {
				return errors.New("last admin")
			}
			q = "UPDATE devices SET status='blocked' WHERE device_code=?"
		case "unban":
			q = "UPDATE devices SET status='active' WHERE device_code=?"
		}
		_, err = tx.ExecContext(ctx, q, code)
		return err
	})
}

// HandleDevice processes POST /admin/device and returns the redirect location.
func (h *Handler) HandleDevice(ctx context.Context, form map[string][]string) string {
	q := first(form, "q")
	if len(q) > 24 {
		q = q[:24]
	}
	token, _ := NormalizeDeviceSearch(q)
	dest := "../admin/devices"
	if token != "" {
		dest += "?q=" + token
	}
	if !h.csrfOK(form) {
		return dest
	}
	_ = h.ChangeDevice(ctx, first(form, "code"), first(form, "action"))
	return dest
}
