package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/** Snapshot of [MimiNativeSightings] state consumed by the session JSON projection. */
internal data class MimiSightingsProjection(
    val available: Boolean,
    val detailLoading: Boolean,
    val detailFailed: Boolean,
    val latestPhotoArea: MimiSightingsArea?,
    val latestSighting: MimiPublicSighting?,
    val sightings: List<MimiPublicSighting>,
    val loading: Boolean,
    val pageFailed: Boolean,
    val hasMore: Boolean,
)

internal fun mimiPanelCat(row: CatSummary, description: String): MimiPanelCat =
    MimiPanelCat(row.id, row.name, row.status, description, photoKey = row.photoKey, aliases = row.aliases)

internal fun mimiSessionListData(catRows: List<CatSummary>): JSONObject =
    JSONObject().put("list", true).put("items", JSONArray().apply {
        catRows.forEach { item -> put(JSONObject().put("id", item.id).put("name", item.name)
            .put("aliases", item.aliases).put("status", item.status).put("label", item.label)
            .put("photoKey", item.photoKey).put("followed", item.followed).put("added", item.added)
            .put("shortAlias", item.nickname).put("count", item.photoCount)) }
    })

private fun mimiDetailControl(action: String, label: String) =
    JSONObject().put("action", action).put("text", label)

private fun mimiSessionStatusLabel(row: CatSummary): String = row.label.ifBlank {
    when (row.status) {
        "adopted" -> "已领养"; "missing" -> "失踪"; "deceased" -> "已离世"; "pending" -> "待确认"; else -> "在校"
    }
}

internal fun mimiSessionDetailPage(
    row: CatSummary,
    visit: String,
    body: String,
    photoTotal: Long,
    isAdmin: Boolean,
    followsBusy: Boolean,
    actionsEnabled: Boolean,
    followFeedback: String,
    foot: String,
): JSONObject {
    fun detailControl(wire: String, label: String) = mimiDetailControl("$wire|$visit", label)
    val controls = JSONArray().apply {
        if (row.status == "campus") put(detailControl("native-vote", "投 票"))
        put(detailControl("native-upload", "上传照片"))
        put(detailControl("native-note", "建议修改"))
        put(detailControl("native-appeal", "信息有误"))
        if (isAdmin) put(detailControl("native-admin", "管理"))
    }
    val status = mimiSessionStatusLabel(row)
    return JSONObject().put("kind", "detail").put("title", row.name)
        .put("album", row.id).put("visit", visit).put("key", row.photoKey).put("body", body)
        .put("text", "$status · $photoTotal 张照片").put("controls", controls)
        .put("follow", detailControl(MimiActionTokens.followAction(row.followed),
            if (row.followed) "取消关注" else "关注")).put("before", row.followed)
        .put("busy", followsBusy)
        .put("enabled", actionsEnabled)
        .put("feedback", followFeedback)
        .put("foot", foot)
}

internal fun mimiSessionWithSightings(page: JSONObject, state: MimiSightingsProjection): JSONObject {
    page.put("sightings_available", state.available)
        .put("sightings_detail_loading", state.detailLoading)
        .put("sightings_detail_failed", state.detailFailed)
        .put("latest_photo_area", state.latestPhotoArea?.wire ?: JSONObject.NULL)
        .put("latest_sighting", state.latestSighting?.toJson() ?: JSONObject.NULL)
        .put("sightings", JSONArray().apply { state.sightings.forEach { put(it.toJson()) } })
        .put("sightings_loading", state.loading)
        .put("sightings_page_failed", state.pageFailed)
        .put("sightings_has_more", state.hasMore)
    return page
}
