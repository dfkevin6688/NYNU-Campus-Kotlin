package cn.nynu.campusdemo.feature.learning

import org.json.JSONObject
import java.text.Normalizer
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import cn.nynu.campusdemo.core.model.campusZone

// Only an explicit completion state hides a row. "已截止"/"已过期" describe the clock, not
// the student's work, so an unfinished overdue assignment must stay visible.
private val completedStatuses = setOf("已完成", "已提交", "已交", "已批阅")
private val overdueCues = listOf("已截止", "已过期", "已逾期", "逾期未交", "过期未交", "逾期", "过期", "已结束")
private const val MINUTE_MS = 60_000L
private const val URGENT_MS = 180 * MINUTE_MS
private val journalTime = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
private val journalDate = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)
private val journalOverdueDate = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm", Locale.CHINA)

internal enum class JournalGroup(val label: String) {
    Overdue("已逾期"), Soon("即将截止"), Today("今天截止"), Tomorrow("明天截止"),
    Later("近期及以后截止"), Undated("暂无截止时间")
}

internal enum class JournalFilter(val label: String) { All("全部"), Today("今天"), Recent("近期"), Other("其他") }

internal data class JournalAssignment(
    val index: Int, val title: String, val course: String, val status: String,
    val deadline: String, val dateLabel: String, val remaining: String,
    val group: JournalGroup, val days: Long?, val endAt: Long?, val previous: Boolean,
    val overdue: Boolean = false,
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
    val today = tasks.count { !it.overdue && it.days == 0L }
    val urgent = tasks.any { it.group == JournalGroup.Soon }

    // The urgent section can cross midnight; calendar filters and counts must not.
    fun visible(filter: JournalFilter) = when (filter) {
        JournalFilter.All -> tasks
        JournalFilter.Today -> tasks.filter { !it.overdue && it.days == 0L }
        JournalFilter.Recent -> tasks.filter { !it.overdue && it.days != null && it.days in 1L..3L }
        JournalFilter.Other -> tasks.filter { it.overdue || it.days == null || it.days > 3L }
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

private fun overdueText(elapsed: Long): String {
    val minutes = elapsed.coerceAtLeast(0L) / MINUTE_MS
    return when {
        minutes < 1 -> "已逾期"
        minutes < 60 -> "已逾期 $minutes 分钟"
        minutes < 24 * 60 -> {
            val rest = minutes % 60
            "已逾期 ${minutes / 60} 小时" + if (rest == 0L) "" else " $rest 分"
        }
        else -> {
            val hours = (minutes % (24 * 60)) / 60
            "已逾期 ${minutes / (24 * 60)} 天" + if (hours == 0L) "" else " $hours 小时"
        }
    }
}

private fun statusKey(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).trim()

private fun overdueCue(value: String): Boolean {
    if (value.isEmpty() || value.contains("未过期") || value.contains("不过期")) return false
    return overdueCues.any { value.contains(it) }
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
            val status = text("status")
            val normalizedStatus = statusKey(status)
            if (title.isEmpty() || normalizedStatus in completedStatuses) continue
            val end = (row.opt("endAt") as? Number)?.toLong()?.takeIf { it > 0 }
            val rawDue = text("rawDue").ifBlank { text("due") }
            val rawDeadline = text("deadline")
            // A parsed timestamp wins. Without one, only an explicit overdue label from the
            // portal/status marks it overdue; an unparsed date itself is never guessed.
            val overdue = if (end != null) end <= now else overdueCue(normalizedStatus) || overdueCue(rawDue)
            val left = if (!overdue) end?.minus(now) else null
            val date = end?.let { Instant.ofEpochMilli(it).atZone(campusZone) }
            val days = date?.let { it.toLocalDate().toEpochDay() - day.toEpochDay() }
            val group = when {
                overdue -> JournalGroup.Overdue
                left != null && left <= URGENT_MS -> JournalGroup.Soon
                days == 0L -> JournalGroup.Today
                days == 1L -> JournalGroup.Tomorrow
                days != null -> JournalGroup.Later
                else -> JournalGroup.Undated
            }
            if (end != null && end > now) {
                val upcoming = end - now
                wake = minOf(wake, if (upcoming > URGENT_MS) upcoming - URGENT_MS else upcoming)
            }
            // Keep the supplied text when a timestamp is missing or could not be parsed. Only a
            // truly absent deadline becomes "暂无截止时间"; an unparsed one keeps its original text.
            val deadlineText = rawDeadline.takeUnless { it.isEmpty() || it == "未显示截止时间" || it == "暂无截止时间" }
            val dueText = rawDue.takeUnless { it.isEmpty() || it == "未显示截止时间" || it == "暂无截止时间" }
            val fallback = deadlineText ?: dueText ?: normalizedStatus.takeIf(::overdueCue) ?: "暂无截止时间"
            val dateLabel = when {
                overdue && date != null -> date.format(journalOverdueDate)
                overdue -> fallback
                date == null -> fallback
                days == 0L -> date.format(journalTime) + " 截止"
                days == 1L -> "明天 " + date.format(journalTime)
                else -> date.format(journalDate)
            }
            val remaining = when {
                overdue -> if (end != null) overdueText(now - end) else "已逾期"
                left != null && days != null -> remainingText(left, days)
                else -> ""
            }
            val detailDeadline = rawDeadline.ifBlank {
                when {
                    overdue -> dateLabel
                    date != null -> date.format(journalDate)
                    else -> fallback
                }
            }
            tasks += JournalAssignment(i, title, text("course"), status,
                detailDeadline, dateLabel, remaining,
                group, days, end, text("tag") == "上次查到", overdue)
        }
    }
    return StudyJournal(tasks.sortedWith(compareBy({ it.group }, { it.endAt ?: Long.MAX_VALUE })), wake)
}
