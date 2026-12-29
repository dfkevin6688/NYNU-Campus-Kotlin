package cn.nynu.campusdemo.feature.water

import org.json.JSONObject
import cn.nynu.campusdemo.core.model.campusZone

private fun waterError(msg: String): JSONObject =
    JSONObject().put("code", -999).put("msg", msg)

internal fun waterDaily(day: java.time.LocalDate, fetch: (Int) -> JSONObject): JSONObject {
    val start = day.atStartOfDay(campusZone).toInstant().toEpochMilli()
    val end = day.plusDays(1).atStartOfDay(campusZone).toInstant().toEpochMilli()
    var cents = 0L
    var last: Long? = null
    val ids = HashSet<String>()
    var done = false

    for (page in 1..20) {
        val reply = fetch(page)
        if (!reply.has("code") || reply.isNull("code")) return waterError("账单响应异常")
        if (reply.optInt("code", -999) != 0) return reply
        val data = reply.optJSONArray("data") ?: return waterError("今日账单尚未读取完整")

        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: return waterError("账单时间异常")
            val id = if (item.isNull("id")) "" else item.optString("id", "")
            if (id.isNotBlank() && !ids.add(id)) continue
            val raw = item.optDouble("ctime", Double.NaN)
            if (!raw.isFinite() || raw <= 0.0) return waterError("账单时间异常")
            val t = if (raw < 1e11) Math.round(raw * 1000.0) else Math.round(raw)

            last?.let { if (t > it) return waterError("账单时间异常") }
            if (t >= end) return waterError("账单时间异常")
            last = t
            if (t < start) {
                done = true
                continue
            }

            val p = item.optDouble("payment", Double.NaN)
            if (!p.isFinite() || p < 0.0 || p >= 1e9) return waterError("账单金额不完整")

            cents += Math.round(p * 100.0)
        }

        if (done || data.length() < 3) {
            done = true
            break
        }
    }

    if (!done) return waterError("今日账单尚未读取完整")
    return JSONObject().put("code", 0).put("date", day.toString()).put("cents", cents)
}
