package cn.nynu.campusdemo.feature.laundry

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONObject

internal data class LaundryAvailabilityView(
    val title: String, val place: String, val status: String, val lines: List<String>,
)

private val washerDisplayStatuses = setOf("空闲", "占用", "状态待确认", "暂停开放", "已停用")
private val refreshTime = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

/** Pure projection of already-authorized local display fields; no identities or device commands enter it. */
internal fun laundryAvailabilityView(
    input: JSONObject?,
    zone: ZoneId = ZoneId.systemDefault(),
): LaundryAvailabilityView? {
    val data = input ?: return null
    fun text(row: JSONObject, key: String): String = (row.opt(key) as? String).orEmpty()
        .take(160).filterNot(Char::isISOControl)
    fun count(row: JSONObject, key: String): Int? = (row.opt(key) as? Number)?.let {
        val value = it.toDouble()
        if (value.isFinite() && value in 0.0..Int.MAX_VALUE.toDouble() && value % 1.0 == 0.0)
            value.toInt() else null
    }
    val lines = mutableListOf<String>()
    val status = when (data.optString("mode")) {
        "closed" -> "已停用".also { lines += "每日 22:30 至次日 06:00 停止服务" }
        "nearbySingle" -> {
            val hint = text(data, "singleStatus")
            val status = if (hint.isNotEmpty()) hint.takeIf(washerDisplayStatuses::contains) ?: "状态待确认"
                else nearbyAvailability(count(data, "singleFree"), 1)
            if (status == "占用") lines += "U净未提供剩余时间"
            status
        }
        "store" -> {
            val rows = data.optJSONArray("rows") ?: return null
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val free = count(row, "free")
                val total = count(row, "total")
                val wait = count(row, "wait")
                val prefix = if (row.optBoolean("group") && text(row, "name").isNotBlank())
                    text(row, "name") + " · " else ""
                val estimate = if (free == 0 && wait != null && wait > 0) " · 预计等 " + wait + " 分钟" else ""
                lines += prefix + nearbyAvailability(free, total) + estimate
            }
            "洗衣房"
        }
        else -> return null
    }
    val stamp = (data.opt("updatedAt") as? Number)?.toDouble()
    if (stamp != null && stamp in 1.0..8_640_000_000_000_000.0 && stamp % 1.0 == 0.0)
        lines += "上次刷新 " + refreshTime.format(Instant.ofEpochMilli(stamp.toLong()).atZone(zone))
    return LaundryAvailabilityView(text(data, "title").ifBlank { "设备状态" }, text(data, "place"), status, lines)
}
