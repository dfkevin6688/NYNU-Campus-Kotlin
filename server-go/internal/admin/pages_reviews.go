package admin

import (
	"context"
	"database/sql"
	"fmt"
	"net/http"
	"strings"
)

func (h *Handler) renderReviews(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	pendingOnly := r.URL.Query().Get("status") == "pending"
	where := " WHERE (t.target_type!='tag' OR t.status!='pending' OR EXISTS (SELECT 1 FROM cat_photo_tags rt WHERE rt.tag_id=t.target_id AND rt.status='pending'))"
	if pendingOnly {
		where += " AND t.status='pending'"
	}
	headers := []string{"类型 / 猫", "对象", "结果", "票数", "门槛", "决定时间", "创建时间"}
	var rows [][]string
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		res, err := tx.QueryContext(ctx,
			"SELECT t.task_id,t.target_type,t.target_id,t.claimed_cat_id,t.status,"+
				"t.votes_for,t.votes_against,t.votes_skip,t.quorum,t.created_at,t.decided_at,"+
				"COALESCE(c.name,'') FROM review_tasks t LEFT JOIN cats c ON c.cat_id=t.claimed_cat_id "+
				where+" ORDER BY t.created_at DESC LIMIT 300")
		if err != nil {
			return err
		}
		defer res.Close()
		names := map[string]string{"photo": "照片归属", "note": "介绍修改", "appeal": "信息纠错"}
		states := map[string]string{"pending": "待审", "approved": "通过", "rejected": "拒绝", "superseded": "已取代"}
		for res.Next() {
			var taskID, targetType, targetID, catID, state, created, catName string
			var decided sql.NullString
			var yes, no, skip, quorum int
			if err := res.Scan(&taskID, &targetType, &targetID, &catID, &state, &yes, &no, &skip, &quorum, &created, &decided, &catName); err != nil {
				return err
			}
			typeLabel := names[targetType]
			if typeLabel == "" {
				typeLabel = targetType
			}
			catLabel := catName
			if catLabel == "" {
				catLabel = catID
			}
			stateLabel := states[state]
			if stateLabel == "" {
				stateLabel = state
			}
			obj := targetID
			if len(obj) > 10 {
				obj = obj[:10]
			}
			rows = append(rows, []string{
				typeLabel + "\n" + catLabel, obj + "…", stateLabel,
				fmt.Sprintf("%d / %d / %d", yes, no, skip), fmt.Sprint(quorum),
				shortTime(decided.String), shortTime(created),
			})
		}
		return res.Err()
	})
	if err != nil {
		return err
	}
	// Render the type/cat cell with a line break.
	for i := range rows {
		parts := strings.SplitN(rows[i][0], "\n", 2)
		rows[i][0] = "<strong>" + esc(parts[0]) + "</strong><br><small>" + esc(parts[1]) + "</small>"
	}
	filters := `<nav class="chips" aria-label="按处理状态筛选">` +
		chipHref("?", "全部", !pendingOnly) + chipHref("?status=pending", "仅待公审", pendingOnly) + `</nav>`
	body := `<section class="card wide">` + filters +
		`<p class="sub">最多 300 条公审任务 · 票数顺序为 确认 / 否定 / 不确定 · 最多 5 票</p>` +
		tableRaw(headers, rows, "公审记录明细", "暂无公审记录") + `</section>`
	h.render(w, "/reviews", "查看照片归属、介绍修改和信息纠错的投票结果", body)
	return nil
}

func chipHref(href, label string, active bool) string {
	cls := "chip"
	if active {
		cls += " active"
	}
	return `<a class="` + cls + `" href="` + esc(href) + `">` + esc(label) + `</a>`
}

// ---------------------------------------------------------------------------
// /admin/appeals
// ---------------------------------------------------------------------------

func (h *Handler) renderAppeals(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	pendingOnly := r.URL.Query().Get("status") == "pending"
	where := ""
	if pendingOnly {
		where = " WHERE a.status='pending'"
	}
	headers := []string{"猫", "问题", "说明 / 建议", "状态", "提交时间", "处理时间", "操作"}
	reasons := map[string]string{"name": "名字有误", "photo": "照片不是这只猫", "status": "状态有误",
		"duplicate": "重复档案", "copyright": "侵权或不想展示", "other": "其他"}
	states := map[string]string{"pending": "待公审", "approved": "已通过", "rejected": "未通过", "cancelled": "已撤销"}
	var rows [][]string
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		res, err := tx.QueryContext(ctx,
			"SELECT a.appeal_id,a.target_type,a.target_id,a.reason_type,a.detail,"+
				"a.suggest_name,a.suggest_status,a.status,a.created_at,a.resolved_at,"+
				"COALESCE((SELECT c.name FROM cats c JOIN cat_photos p ON p.cat_id=c.cat_id WHERE p.photo_id=a.target_id),"+
				"(SELECT c.name FROM cats c JOIN cat_note_revisions r ON r.cat_id=c.cat_id WHERE r.revision_id=a.target_id),"+
				"(SELECT c.name FROM cats c WHERE c.cat_id=a.target_id),a.target_id) "+
				"FROM appeals a"+where+" ORDER BY a.created_at DESC LIMIT 500")
		if err != nil {
			return err
		}
		defer res.Close()
		for res.Next() {
			var appealID, targetType, targetID, reason, detail, suggestName, suggestStatus, state, created, name string
			var resolved sql.NullString
			if err := res.Scan(&appealID, &targetType, &targetID, &reason, &detail, &suggestName, &suggestStatus, &state, &created, &resolved, &name); err != nil {
				return err
			}
			reasonLabel := reasons[reason]
			if reasonLabel == "" {
				reasonLabel = reason
			}
			stateLabel := states[state]
			if stateLabel == "" {
				stateLabel = state
			}
			desc := detail
			if desc == "" {
				desc = "—"
			}
			if suggestName != "" {
				desc += "\n名字 → " + suggestName
			}
			if suggestStatus != "" {
				desc += "\n状态 → " + suggestStatus
			}
			action := "—"
			if state == "pending" {
				action = `<div class="actions">` +
					`<form method="post" action="../admin/appeals/reject" class="inline-form" data-confirm="确认驳回该纠错申请？驳回后保留记录与投票历史。"><input type="hidden" name="csrf" value="` + esc(h.csrf) +
					`"><input type="hidden" name="id" value="` + esc(appealID) + `"><button class="quiet" name="decision" value="reject">驳回纠错</button></form>` +
					`<form method="post" action="../admin/appeals/cancel" class="inline-form" data-confirm="确认撤销该纠错记录？"><input type="hidden" name="csrf" value="` + esc(h.csrf) +
					`"><input type="hidden" name="id" value="` + esc(appealID) + `"><button name="decision" value="cancel">撤销纠错</button></form></div>`
			}
			rows = append(rows, []string{
				"<strong>" + esc(name) + "</strong><br><small>" + esc(appealID) + "</small>",
				esc(reasonLabel), strings.ReplaceAll(esc(desc), "\n", "<br>"), esc(stateLabel),
				esc(shortTime(created)), esc(shortTime(resolved.String)), action,
			})
		}
		return res.Err()
	})
	if err != nil {
		return err
	}
	filters := `<nav class="chips" aria-label="按处理状态筛选">` +
		chipHref("?", "全部", !pendingOnly) + chipHref("?status=pending", "仅待公审", pendingOnly) + `</nav>`
	body := `<section class="card wide">` + filters +
		`<p class="sub">最多 500 条纠错 · 待公审的记录可以由管理员驳回或撤销 · 驳回保留投票历史，撤销关闭关联任务并保留记录</p>` +
		`<p class="actions"><a class="button" href="changes">查看变更记录</a></p>` +
		tableRaw(headers, rows, "纠错记录明细", "暂无纠错记录") + `</section>`
	h.render(w, "/appeals", "查看纠错公审状态和自动修改建议；待公审的纠错可在这里驳回或撤销", body)
	return nil
}

// HandleAppealCancel processes POST /admin/appeals/cancel.
func (h *Handler) HandleAppealCancel(ctx context.Context, form map[string][]string) {
	if !h.csrfOK(form) {
		return
	}
	_ = h.cats.AdminCancelAppeal(ctx, first(form, "id"))
}

// HandleAppealReject processes POST /admin/appeals/reject.
func (h *Handler) HandleAppealReject(ctx context.Context, form map[string][]string) {
	if !h.csrfOK(form) {
		return
	}
	_ = h.cats.AdminRejectAppeal(ctx, first(form, "id"))
}
