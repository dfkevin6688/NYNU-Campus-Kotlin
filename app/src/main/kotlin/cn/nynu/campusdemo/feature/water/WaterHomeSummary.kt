package cn.nynu.campusdemo.feature.water

import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.core.model.campusZone

private val waterPreviewTime = DateTimeFormatter.ofPattern("M/d HH:mm", Locale.ROOT).withZone(campusZone)

internal fun waterHomeSummary(input: JSONObject): JSONObject {
    val bills = input.optJSONArray("bills")
    val recent = waterBills(JSONObject().put("bills", bills)).getJSONArray("rows")
    val transactions = (0 until minOf(recent.length(),2)).map { index ->
        val row = recent.getJSONObject(index)
        val payment = if (row.optString("tag") == "纯积分") "纯积分" else row.optString("payment")
        val time = row.optLong("time").takeIf { it in 1L..8_640_000_000_000_000L }
            ?.let { waterPreviewTime.format(Instant.ofEpochMilli(it)) }
        listOfNotNull(payment, time, row.optString("location").ifBlank { "饮水消费" }).joinToString(" · ")
    }
    val favorites = waterFavoriteShelf(input).getJSONArray("rows")
    val current = input.optString("current")
    val bookmarks = (0 until favorites.length()).map(favorites::getJSONObject)
    val highlighted = bookmarks.firstOrNull { it.optString("id") == current }
    val featured = if (highlighted != null) listOf(highlighted) + bookmarks.filterNot { it === highlighted } else bookmarks
    fun row(label: String, action: String, detail: String) =
        JSONObject().put("label",label).put("action",action).put("detail",detail)
    val overview = JSONArray()
        .put(row("近期消费","water-recent-list",transactions.joinToString("\n").ifBlank {
            if (bills == null) "尚未读取" else if (bills.length() == 0) "暂无记录" else "账单格式异常，请刷新"
        }))
        .put(row("我的收藏","water-favorites-list",featured.take(2).joinToString("\n") {
            it.getString("label") + if (it === highlighted) " · 当前设备" else ""
        }.ifBlank { "暂无收藏" }))
    return JSONObject().put("rows",overview)
}
