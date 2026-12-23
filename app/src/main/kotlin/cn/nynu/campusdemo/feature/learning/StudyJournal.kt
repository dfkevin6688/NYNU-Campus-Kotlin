package cn.nynu.campusdemo

import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val closedStatuses = setOf("已完成", "已提交", "已交", "已截止", "已批阅", "已过期")
private const val MINUTE_MS = 60_000L
private const val URGENT_MS = 180 * MINUTE_MS
private val journalTime = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
private val journalDate = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)

internal enum class JournalGroup(val label: String) {
    Soon("即将截止"), Today("今天截止"), Tomorrow("明天截止"), Later("近期及以后截止"), Undated("暂无截止时间")
}

internal enum class JournalFilter(val label: String) { All("全部"), Today("今天"), Recent("近期"), Other("其他") }

internal data class JournalAssignment(
    val index: Int, val title: String, val course: String, val status: String,
    val deadline: String, val dateLabel: String, val remaining: String,
    val group: JournalGroup, val days: Long?, val endAt: Long?, val previous: Boolean,
) {
    val shortTitle: String get() {
        if (course.isBlank() || !title.startsWith(course)) return title
        val tail = title.removePrefix(course)
        val separators = " ：:·—-_|｜　"
        if (tail.firstOrNull()?.let { it in separators } != true) return title
        return tail.trimStart { it in separators }.ifBlank { title }
    }
}

internal data class StudyJournal(val tasks: List<JournalAssignment>, val wakeAfterMillis: Long) {
    val today = tasks.count { it.days == 0L }
    val urgent = tasks.firstOrNull()?.group == JournalGroup.Soon

    // The urgent section can cross midnight; calendar filters and counts must not.
    fun visible(filter: JournalFilter) = when (filter) {
        JournalFilter.All -> tasks
        JournalFilter.Today -> tasks.filter { it.days == 0L }
        JournalFilter.Recent -> tasks.filter { it.days != null && it.days in 1L..3L }
        JournalFilter.Other -> tasks.filter { it.days == null || it.days > 3L }
    }
}

private fun remainingText(ms: Long, days: Long): String {
    val minutes = (ms - 1) / MINUTE_MS + 1
    return when {
        ms < MINUTE_MS -> "不足 1 分钟"
        minutes < 60 -> "剩余 $minutes 分钟"
        minutes < 24 * 60 -> {
            val rest = minutes % 60
            "剩余 ${minutes / 60} 小时" + if (rest == 0L) "" else " $rest 分"
        }
        days == 1L -> "明天截止"
        else -> "$days 天后"
    }
}

/** Only project the already scoped, rendered snapshot. Never delete rows or reinterpret relative labels. */
internal fun studyJournal(snapshot: JSONObject, now: Long): StudyJournal {
    val day = Instant.ofEpochMilli(now).atZone(campusZone).toLocalDate()
    val rows = snapshot.optJSONArray("items")
    val tasks = mutableListOf<JournalAssignment>()
    var wake = MINUTE_MS - now % MINUTE_MS
    if (snapshot.opt("connected") == true && snapshot.opt("ready") == true && rows != null) {
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            fun text(key: String) = (row.opt(key) as? String).orEmpty().trim()
            val title = text("title")
            if (title.isEmpty() || text("status") in closedStatuses) continue
            val end = (row.opt("endAt") as? Number)?.toLong()?.takeIf { it > 0 }
            if (end != null && end <= now) continue
            val left = end?.minus(now)
            val date = end?.let { Instant.ofEpochMilli(it).atZone(campusZone) }
            val days = date?.let { it.toLocalDate().toEpochDay() - day.toEpochDay() }
            val group = when {
                left != null && left <= URGENT_MS -> JournalGroup.Soon
                days == 0L -> JournalGroup.Today
                days == 1L -> JournalGroup.Tomorrow
                days != null -> JournalGroup.Later
                else -> JournalGroup.Undated
            }
            if (left != null) wake = minOf(wake, if (left > URGENT_MS) left - URGENT_MS else left)
            val due = date?.format(journalDate) ?: text("due").ifBlank { text("deadline").ifBlank { "暂无截止时间" } }
            val compact = when {
                date == null -> due
                days == 0L -> date.format(journalTime) + " 截止"
                days == 1L -> "明天 " + date.format(journalTime)
                else -> due
            }
            tasks += JournalAssignment(i, title, text("course"), text("status"),
                text("deadline").ifBlank { due }, compact,
                if (left != null && days != null) remainingText(left, days) else "",
                group, days, end, text("tag") == "上次查到")
        }
    }
    return StudyJournal(tasks.sortedWith(compareBy({ it.group }, { it.endAt ?: Long.MAX_VALUE })), wake)
}
