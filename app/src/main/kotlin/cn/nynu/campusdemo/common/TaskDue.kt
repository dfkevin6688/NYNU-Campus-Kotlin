package cn.nynu.campusdemo

import org.json.JSONObject
import java.text.Normalizer
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class TaskDue(
    val endAt: Long?,
    val label: String,
    val hot: Boolean,
    val tag: String
)

private val absoluteRe = Regex(
    "(?:截止(?:时间)?[：:]?\\s*)?(20\\d{2})[-/](\\d{1,2})[-/](\\d{1,2})\\s+(\\d{1,2}):(\\d{2})(?::(\\d{2}))?"
)
private val relativeCnRe = Regex(
    "剩余\\s*(?:(\\d{1,4})\\s*天)?\\s*(?:(\\d{1,4})\\s*小时)?\\s*(?:(\\d{1,4})\\s*分钟)?"
)
private val relativeEnRe = Regex(
    "(?:(\\d{1,4})\\s*days?\\s*)?(?:(\\d{1,4})\\s*hours?\\s*)?(?:(\\d{1,4})\\s*minutes?\\s*)?(?:left|remaining)",
    RegexOption.IGNORE_CASE
)
private val labelFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)

internal fun taskDue(
    due: String,
    deadline: String,
    status: String,
    readAt: Long?,
    synced: Long,
    day: LocalDate
): TaskDue {
    val base = readAt ?: synced
    val endAt = absolute(deadline)
        ?: absolute(due)
        ?: relative(due, base)
    val zoned = endAt?.let { Instant.ofEpochMilli(it).atZone(campusZone) }
    val hot = zoned?.toLocalDate() == day
    val trimmed = due.trim()
    val label = zoned?.toLocalDateTime()?.format(labelFormatter)
        ?: if (trimmed.isEmpty()) "未显示截止时间" else trimmed
    val tag = when {
        readAt != null && readAt != synced -> "上次查到"
        hot -> "今天截止"
        else -> status
    }
    return TaskDue(endAt, label, hot, tag)
}

private fun absolute(raw: String): Long? {
    val text = normalize(raw)
    val match = absoluteRe.matchEntire(text) ?: return null
    val g = match.groupValues
    return try {
        val date = LocalDate.of(g[1].toInt(), g[2].toInt(), g[3].toInt())
        val seconds = if (g[6].isEmpty()) 0 else g[6].toInt()
        val time = LocalTime.of(g[4].toInt(), g[5].toInt(), seconds)
        LocalDateTime.of(date, time).atZone(campusZone).toInstant().toEpochMilli()
    } catch (e: DateTimeException) {
        null
    }
}

private fun relative(raw: String, base: Long): Long? {
    val text = normalize(raw)
    val match = relativeCnRe.matchEntire(text)
        ?: relativeEnRe.matchEntire(text)
        ?: return null
    val g = match.groupValues
    if (g[1].isEmpty() && g[2].isEmpty() && g[3].isEmpty()) return null
    val days = g[1].toLongOrNull() ?: 0L
    val hours = g[2].toLongOrNull() ?: 0L
    val minutes = g[3].toLongOrNull() ?: 0L
    val totalMinutes = (days * 24L + hours) * 60L + minutes
    if (base <= 0L) return null
    return try {
        Math.addExact(base, totalMinutes * 60000L)
    } catch (e: ArithmeticException) {
        null
    }
}

private fun normalize(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).trim()

// Format 1 had only a precomputed endAt and tag. Do not reinterpret its formatted text.
internal fun renderTasks(raw: String, day: LocalDate): JSONObject =
    renderTaskDashboard(runCatching { JSONObject(raw) }.getOrDefault(JSONObject()), day)

internal fun renderTaskDashboard(result: JSONObject, day: LocalDate): JSONObject {
    val start = result.opt("start") as? String
    if (!start.isNullOrBlank() && runCatching { CampusClock.week(LocalDate.parse(start), day) }.getOrNull() == null) {
        return JSONObject().put("connected", result.optBoolean("connected")).put("ready", false)
            .put("items", org.json.JSONArray())
    }
    val rows = result.optJSONArray("items") ?: return result
    val current = result.optInt("format") == 2
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: continue
        if (current) {
            fun text(name: String) = row.opt(name) as? String ?: ""
            val due = taskDue(text("due"), text("deadline"), text("status"),
                (row.opt("readAt") as? Number)?.toLong(), result.optLong("synced"), day)
            row.put("due", due.label).put("hot", due.hot).put("tag", due.tag).put("endAt", due.endAt)
        } else {
            val end = row.optLong("endAt")
            if (end <= 0L) continue
            val date = Instant.ofEpochMilli(end).atZone(campusZone)
            val hot = date.toLocalDate() == day
            row.put("hot", hot).put("due", date.format(labelFormatter))
            if (row.optString("tag") != "上次查到") {
                if (hot) row.put("tag", "今天截止")
                else if (row.optString("tag") == "今天截止") row.put("tag", "")
            }
        }
    }
    return result
}
