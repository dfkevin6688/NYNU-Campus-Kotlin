package admin

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"strings"

	"nynu-campus/server-go/internal/apierr"
)

// ---------------------------------------------------------------------------
// /admin/photos — 投稿与相册管理
// ---------------------------------------------------------------------------

func (h *Handler) renderPhotos(ctx context.Context, w http.ResponseWriter, r *http.Request) error {
	catFilter := strings.TrimSpace(r.URL.Query().Get("cat_id"))
	type prow struct {
		photoID, catID, catName, caption, status, createdAt, thumbRev string
	}
	fetch := func(tx *sql.Tx, where string, args ...any) ([]prow, error) {
		query := `SELECT p.photo_id, p.cat_id, COALESCE(c.name, p.cat_id), p.caption, p.status, p.created_at, p.thumb_revision
		          FROM cat_photos p LEFT JOIN cats c ON c.cat_id=p.cat_id ` + where
		res, err := tx.QueryContext(ctx, query, args...)
		if err != nil {
			return nil, err
		}
		defer res.Close()
		var out []prow
		for res.Next() {
			var p prow
			if err := res.Scan(&p.photoID, &p.catID, &p.catName, &p.caption, &p.status, &p.createdAt, &p.thumbRev); err != nil {
				return nil, err
			}
			out = append(out, p)
		}
		return out, res.Err()
	}
	var pending, approved, flagged, rejected []prow
	counts := map[string]int{}
	err := h.db.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var e error
		if catFilter != "" {
			// A photo belongs to a cat through the non-group primary owner or a
			// non-removed tag. Group photos never use a stale primary cat_id.
			const assoc = "((p.group_photo=0 AND p.cat_id=?) OR EXISTS(SELECT 1 FROM cat_photo_tags t WHERE t.photo_id=p.photo_id AND t.cat_id=? AND t.status<>'removed'))"
			pending, e = fetch(tx, "WHERE p.status='pending' AND "+assoc+" ORDER BY p.created_at DESC, p.photo_id DESC LIMIT 50", catFilter, catFilter)
			if e != nil {
				return e
			}
			approved, e = fetch(tx, "WHERE p.status='approved' AND "+assoc+" ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30", catFilter, catFilter)
			if e != nil {
				return e
			}
			flagged, e = fetch(tx, "WHERE p.status='pending' AND (p.group_photo=1 OR p.unknown_cats=1) AND "+assoc+" ORDER BY p.created_at DESC LIMIT 30", catFilter, catFilter)
			if e != nil {
				return e
			}
			if rejected, e = fetch(tx, "WHERE p.status='rejected' AND "+assoc+" ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30", catFilter, catFilter); e != nil {
				return e
			}
		} else {
			if pending, e = fetch(tx, "WHERE p.status='pending' ORDER BY p.created_at DESC, p.photo_id DESC LIMIT 50"); e != nil {
				return e
			}
			if approved, e = fetch(tx, "WHERE p.status='approved' ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30"); e != nil {
				return e
			}
			if flagged, e = fetch(tx, "WHERE p.status='pending' AND (p.group_photo=1 OR p.unknown_cats=1) ORDER BY p.created_at DESC LIMIT 30"); e != nil {
				return e
			}
			if rejected, e = fetch(tx, "WHERE p.status='rejected' ORDER BY p.reviewed_at DESC, p.photo_id DESC LIMIT 30"); e != nil {
				return e
			}
		}
		rows, e := tx.QueryContext(ctx, "SELECT status, COUNT(*) FROM cat_photos GROUP BY status")
		if e != nil {
			return e
		}
		defer rows.Close()
		for rows.Next() {
			var st string
			var n int
			if e := rows.Scan(&st, &n); e != nil {
				return e
			}
			counts[st] = n
		}
		return rows.Err()
	})
	if err != nil {
		return err
	}

	root := "../admin"
	photoForm := func(p prow, action, label, class, confirm string) string {
		attr := ""
		if confirm != "" {
			attr = ` data-confirm="` + esc(confirm) + `"`
		}
		return `<form method="post" action="` + root + `/photo" class="inline-form" data-photo-action` + attr + `>` +
			`<input type="hidden" name="csrf" value="` + esc(h.csrf) + `">` +
			`<input type="hidden" name="photo_id" value="` + esc(p.photoID) + `">` +
			`<input type="hidden" name="action" value="` + esc(action) + `">` +
			`<button type="submit" class="` + class + `">` + esc(label) + `</button></form>`
	}
	renderList := func(items []prow, empty string, actions func(p prow) string) string {
		var b strings.Builder
		hidden := ""
		if len(items) > 0 {
			hidden = " hidden"
		}
		b.WriteString(`<p class="empty" data-photo-empty` + hidden + `>` + esc(empty) + `</p><ul class="feedback-list" data-photo-list>`)
		for _, p := range items {
			b.WriteString(`<li class="feedback-entry cat-photo-row" data-photo-id="` + esc(p.photoID) + `">` +
				`<img class="thumb" src="` + root + `/media/thumb/` + esc(p.photoID) + `?v=` + esc(p.thumbRev) + `" alt="照片缩略图" loading="lazy">` +
				`<div class="cat-photo-content"><div data-photo-summary><div><strong>` + esc(p.catName) + `</strong> <small><code>` + esc(p.catID) + `</code></small></div>` +
				`<div class="sub" style="margin:2px 0">` + esc(shortTime(p.createdAt)) + ` · 照片 <code>` + esc(p.photoID) + `</code></div>` +
				`<div>` + esc(p.caption) + `</div></div><div class="actions">` + actions(p) + `</div>` +
				`<details data-photo-sighting><summary>目击信息与归属</summary><div data-photo-detail></div></details></div></li>`)
		}
		b.WriteString(`</ul>`)
		return b.String()
	}
	var b strings.Builder
	switch r.URL.Query().Get("photo_result") {
	case "ok":
		b.WriteString(`<p role="status">照片操作已完成，请核对下方列表。</p>`)
	case "conflict":
		b.WriteString(`<p role="alert">照片状态已变化或操作不适用，请核对最新状态。</p>`)
	case "failed":
		b.WriteString(`<p role="alert">照片操作未确认，请刷新核对后再操作。</p>`)
	}
	b.WriteString(`<div data-cats-admin data-admin-root="` + root + `" data-cat-filter="` + esc(catFilter) + `">
<section class="card wide" data-cat-upload hidden aria-labelledby="cat-upload-heading">
<h2 id="cat-upload-heading">批量上传照片</h2>
<form data-upload-form>
<fieldset data-upload-fields>
<div class="form-grid">
<label>照片（1–9 张）<input type="file" name="images" accept="image/*" multiple required></label>
<label>猫咪编号（多个用逗号分隔）<input type="text" name="cats" value="` + esc(catFilter) + `" aria-describedby="cat-upload-help"></label>
<label>拍摄区域<select name="region"><option value="">未知</option></select></label>
</div>
<p id="cat-upload-help" class="sub">每张最多 4 MiB。<a href="cats" target="_blank" rel="noopener">查看猫咪编号</a></p>
</fieldset>
<ol class="cat-upload-items" data-upload-items></ol>
<div class="actions cat-actions"><button type="submit" data-upload-send disabled>上传本批</button><button type="button" class="quiet" data-upload-clear disabled>清空本批</button></div>
</form>
<div class="cat-progress" data-upload-progress hidden><progress max="1" value="0" aria-label="批次处理进度"></progress></div>
<p class="sub" role="status" data-upload-status></p>
</section>
<section class="card wide" id="cat-sightings" data-cat-sightings hidden aria-labelledby="cat-sightings-heading">
<h2 id="cat-sightings-heading">猫咪目击记录</h2>
<p class="sub" data-sighting-cat></p>
<div class="actions cat-actions"><button type="button" class="quiet" data-sighting-open>查看目击记录</button><button type="button" class="quiet" data-sighting-more hidden>加载更多</button></div>
<p class="sub" role="status" data-sighting-status></p><ol class="feedback-list" data-sighting-list></ol>
</section>
<section class="card wide"><p class="sub" data-photo-counts>共 ` + fmt.Sprint(counts["pending"]) + ` 张待审 · ` + fmt.Sprint(counts["approved"]) + ` 张已公开 · ` +
		fmt.Sprint(counts["rejected"]) + ` 张驳回 · ` + fmt.Sprint(counts["cancelled"]) + ` 张已撤销` +
		` · 以下仅列最近 50 张待审、最近 30 张已公开与最近 30 张已驳回（可恢复）</p>` +
		`<form method="get" action="photos" class="device-search"><label>按猫咪筛选（cat_id）<input type="search" name="cat_id" value="` +
		esc(catFilter) + `" maxlength="64"></label><button type="submit">筛选</button><a class="button" href="photos">清除</a></form>
<div class="actions cat-actions" data-review-controls hidden><button type="button" class="quiet" data-photo-refresh>刷新照片列表</button><span role="status" data-photo-notice></span></div>
</section>`)
	b.WriteString(`<section class="card wide" data-photo-section="pending"><h2>待审核投稿</h2><p class="sub">通过后公开并发布派生图；驳回后不再展示，但可在下方“最近驳回”中恢复公开。多人合照与未知身份照片请先在客户端管理员端核对身份后再处理。</p><p class="sub">当前审核接口不接收意见，审核操作只提交通过或驳回。</p>` +
		renderList(pending, "没有待审核的投稿", func(p prow) string {
			return photoForm(p, "approve", "通过并公开", "", "") +
				photoForm(p, "reject", "驳回", "quiet", "确认驳回这张投稿？驳回后照片将不再展示，但可在“最近驳回”中恢复公开。")
		}) + `</section>`)
	b.WriteString(`<section class="card wide" data-photo-section="flagged"><h2>待核对的合照 / 未知身份</h2>` +
		renderList(flagged, "没有需要核对的合照投稿", func(p prow) string {
			return photoForm(p, "approve", "通过并公开", "", "") +
				photoForm(p, "reject", "驳回", "quiet", "确认驳回这张投稿？驳回后照片将不再展示，但可在“最近驳回”中恢复公开。")
		}) + `</section>`)
	b.WriteString(`<section class="card wide" data-photo-section="approved"><h2>最近公开照片</h2><p class="sub">“整张删除”会永久移除照片记录，并在后台清理原图、缩略图与派生图，<strong>无法恢复</strong>；仅需下架时请改用驳回或客户端管理员撤回。</p>` +
		renderList(approved, "暂无已公开照片", func(p prow) string {
			return photoForm(p, "delete", "整张删除（不可恢复）", "danger",
				"确认整张删除这张照片？原图、缩略图与派生图都会被永久清理，无法恢复。")
		}) + `</section>`)
	b.WriteString(`<section class="card wide" data-photo-section="rejected"><h2>最近驳回（可恢复）</h2><p class="sub">被驳回的投稿不会出现在公开相册；点击“恢复公开”可重新发布（派生图从待审目录发布为公开文件）。</p>` +
		renderList(rejected, "没有已驳回的投稿", func(p prow) string {
			return photoForm(p, "restore", "恢复公开", "", "确认恢复公开这张照片？")
		}) + `</section>`)
	b.WriteString(`</div>`)
	h.render(w, "/photos", "审核用户照片投稿、预览缩略图、删除违规照片", b.String())
	return nil
}

// HandlePhotoPost processes POST /admin/photo (approve/reject/delete).
func (h *Handler) HandlePhotoPost(ctx context.Context, form map[string][]string) string {
	const redirect = "../admin/photos?photo_result="
	if !h.csrfOK(form) {
		return redirect + "failed"
	}
	photoID := first(form, "photo_id")
	var err error
	switch first(form, "action") {
	case "approve":
		err = h.cats.AdminApprovePhoto(ctx, photoID)
	case "reject":
		err = h.cats.AdminRejectPhoto(ctx, photoID)
	case "delete":
		_, err = h.cats.DeletePhoto(ctx, "", photoID, false, nil, true)
	case "restore":
		err = h.cats.AdminRestoreRejectedPhoto(ctx, photoID)
	default:
		return redirect + "failed"
	}
	var domain *apierr.Error
	if errors.As(err, &domain) {
		return redirect + "conflict"
	}
	if err != nil {
		return redirect + "failed"
	}
	return redirect + "ok"
}
