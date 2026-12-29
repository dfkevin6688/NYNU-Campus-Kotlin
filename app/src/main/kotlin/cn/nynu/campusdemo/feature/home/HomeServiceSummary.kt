package cn.nynu.campusdemo.feature.home

import org.json.JSONObject
import cn.nynu.campusdemo.feature.learning.StudyJournal
import cn.nynu.campusdemo.feature.learning.studyJournal

private const val MILLIS_PER_MINUTE = 60_000
private const val MILLIS_PER_DAY = 24 * 60 * 60 * 1000

internal fun homeTaskSummary(
    snapshot: JSONObject, journal: StudyJournal = studyJournal(snapshot, System.currentTimeMillis())
): String {
    if (snapshot.opt("connected") != true || snapshot.optBoolean("authRequired")) return "登录学习通"
    if (snapshot.opt("ready") != true || (snapshot.optInt("format") == 2 && snapshot.optLong("synced") <= 0L))
        return "待同步"
    if (journal.tasks.isEmpty()) return "暂无待办"
    return "${journal.tasks.size} 项 · 今日 ${journal.today} 项"
}

internal fun washerCountdown(until: Long, now: Long): String? {
    if (until <= 0 || now <= 0) return null
    if (until <= now) return null

    val remaining = until - now
    if (remaining > MILLIS_PER_DAY.toLong()) return null

    val millisPerMinute = MILLIS_PER_MINUTE.toLong()
    val minutes = (remaining + millisPerMinute - 1) / millisPerMinute
    return "剩余 $minutes 分钟"
}

internal fun activeWasherUntil(orderId: String?, raw: String?): Long {
    if (orderId.isNullOrBlank() || raw.isNullOrBlank()) return 0L
    val summary = runCatching { JSONObject(raw) }.getOrNull() ?: return 0L
    // Only status 40 produces a deadline. A room being occupied says nothing about ownership.
    return if (summary.optString("id") == orderId) summary.optLong("remainUntil") else 0L
}

internal data class HomeWaterTotal(val ml: Long, val count: Int, val estimated: Boolean)

internal fun homeWaterTotals(day: java.time.LocalDate, measured: String, estimate: String): HomeWaterTotal? {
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
