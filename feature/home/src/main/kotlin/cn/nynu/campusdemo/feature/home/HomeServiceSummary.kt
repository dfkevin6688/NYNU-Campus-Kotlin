package cn.nynu.campusdemo.feature.home

import org.json.JSONObject

private const val MILLIS_PER_MINUTE = 60_000
private const val MILLIS_PER_DAY = 24 * 60 * 60 * 1000

fun homeTaskSummaryInput(snapshot: JSONObject, total: Int, today: Int): String {
    if (snapshot.opt("connected") != true || snapshot.optBoolean("authRequired")) return "登录学习通"
    if (snapshot.opt("ready") != true || (snapshot.optInt("format") == 2 && snapshot.optLong("synced") <= 0L))
        return "待同步"
    if (total == 0) return "暂无待办"
    return "${total} 项 · 今日 ${today} 项"
}

fun washerCountdown(until: Long, now: Long): String? {
    if (until <= 0 || now <= 0) return null
    if (until <= now) return null

    val remaining = until - now
    if (remaining > MILLIS_PER_DAY.toLong()) return null

    val millisPerMinute = MILLIS_PER_MINUTE.toLong()
    val minutes = (remaining + millisPerMinute - 1) / millisPerMinute
    return "剩余 $minutes 分钟"
}

data class HomeWaterTotal(val ml: Long, val count: Int, val estimated: Boolean)

fun homeWaterTotals(day: java.time.LocalDate, measured: String, estimate: String): HomeWaterTotal? {
    fun read(raw: String, estimated: Boolean): HomeWaterTotal? {
        val parts = raw.split('|')
        if (parts.size != 3 || parts[0] != day.toString()) return null
        val ml = parts[1].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val count = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return HomeWaterTotal(ml, count, estimated)
    }
    val known = read(measured, false)
    val extra = read(estimate, true) ?: return known
    return HomeWaterTotal(extra.ml + (known?.ml ?: 0L), extra.count + (known?.count ?: 0), true)
}
