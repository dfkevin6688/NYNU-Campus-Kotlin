package cn.nynu.campusdemo.widget

import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.json.JSONObject
import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.home.lessonMinutes

internal data class WidgetLesson(
    val date: LocalDate, val from: Int, val to: Int, val name: String,
    val room: String, val time: String, val start: Long, val end: Long = 0
)

internal enum class WidgetAvailability {
    UNAVAILABLE, OUTSIDE_TERM, PENDING_WEEK, KNOWN_EMPTY, HAS_LESSONS;

    fun emptyMessage(weekly: Boolean): String = when (this) {
        UNAVAILABLE -> if (weekly) "登录学校账号并同步课表" else "同步课表后查看今日课程"
        OUTSIDE_TERM -> "当前不在课表学期内"
        PENDING_WEEK -> "本周课表待同步"
        KNOWN_EMPTY -> if (weekly) "本周工作日暂无课程" else "今天没课了"
        HAS_LESSONS -> "" // The empty view is hidden.
    }
}

internal data class WidgetWindow(
    val week: Int?, val availability: WidgetAvailability,
    val lessons: List<WidgetLesson>, val refresh: Long
)

internal fun widgetWindow(data: JSONObject, weekly: Boolean, now: Long): WidgetWindow {
    val today = Instant.ofEpochMilli(now).atZone(campusZone).toLocalDate()
    val first = if (weekly) today.minusDays(today.dayOfWeek.value - 1L) else today
    val last = if (weekly) first.plusDays(4) else today
    val term = runCatching { LocalDate.parse(data.optString("term")) }.getOrNull()
    val weeks = data.optJSONArray("covered")
    val coverage = buildSet {
        if (weeks != null) for (i in 0 until weeks.length()) {
            val week = weeks.opt(i) as? Int ?: continue
            if (week in 1..24) add(week)
        }
    }
    var refresh = today.plusDays(1).atStartOfDay(campusZone).toInstant().toEpochMilli()
    val rows = data.optJSONArray("lessons")
    if (data.opt("school") != true || term == null || coverage.isEmpty() || rows == null)
        return WidgetWindow(null, WidgetAvailability.UNAVAILABLE, emptyList(), refresh)

    // Follow the app calendar, but keep historical extended weeks only when the
    // imported snapshot explicitly covers them. Don't infer a week from old data.
    val week = CampusClock.week(term, today) ?: ChronoUnit.DAYS.between(term, today)
        .takeIf { it in 0L until 24L * 7L }
        ?.let { (it / 7).toInt() + 1 }?.takeIf { it in coverage }
    if (week == null) return WidgetWindow(null, WidgetAvailability.OUTSIDE_TERM, emptyList(), refresh)
    if (week !in coverage) return WidgetWindow(week, WidgetAvailability.PENDING_WEEK, emptyList(), refresh)

    val lessons = mutableListOf<WidgetLesson>()
    val earliest = first.toString()
    val latest = last.toString()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val raw = row.optString("date")
        if (raw < earliest || raw > latest) continue
        val start = row.optLong("start")
        val from = row.optInt("from")
        val to = row.optInt("to")
        val name = (row.opt("name") as? String)?.trim().orEmpty()
        if (from !in 1..24 || to !in from..24 || name.isBlank()) continue
        val date = runCatching { LocalDate.parse(raw) }.getOrNull() ?: continue
        val time = row.optString("time")
        val span = lessonMinutes(time)
        val midnight = date.atStartOfDay(campusZone).toInstant().toEpochMilli()
        val end = span?.let { midnight + (it.last + 1) * 60000L } ?: 0L
        val begins = if (span != null) midnight + span.first * 60000L else start
        if (!weekly && (if (span == null) start > 0 && start <= now && !time.contains("所属时段") else end <= now)) continue
        lessons += WidgetLesson(date, from, to, name, row.optString("room"), time, begins, end)
        if (end > now && end < refresh) refresh = end + 1000L
        if (date == today && begins > now && begins < refresh && !time.contains("所属时段"))
            refresh = minOf(refresh, begins + 1000L)
    }
    lessons.sortWith(if (weekly) compareBy<WidgetLesson> { it.date }.thenBy { it.from }
        else compareBy<WidgetLesson> { it.start }.thenBy { it.from })
    return WidgetWindow(week, if (lessons.isEmpty()) WidgetAvailability.KNOWN_EMPTY
        else WidgetAvailability.HAS_LESSONS, lessons, refresh)
}
