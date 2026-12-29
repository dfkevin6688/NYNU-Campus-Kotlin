package cn.nynu.campusdemo.common

import org.json.JSONObject
import java.text.Normalizer
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.core.model.campusZone

internal data class TaskDue(
    val endAt: Long?,
    val label: String,
    val hot: Boolean,
    val tag: String
)

// The sync reader supplies a display string (due) and usually a full timestamp in title (deadline).
// Accept the date shapes seen in the portal and in copied notices without guessing a deadline
// from arbitrary prose: numeric / Chinese dates, optional year, ISO 'T', offsets and trailing weekday.
private val numericAbsoluteRe = Regex(
    "^(20\\d{2})\\s*[-/.]\\s*(\\d{1,2})\\s*[-/.]\\s*(\\d{1,2})\\s*日?" +
        "(?:(?:\\s+|\\s*T\\s*)(\\d{1,2})\\s*[:时点]\\s*(\\d{1,2})\\s*分?" +
        "(?:\\s*[:分]\\s*(\\d{1,2})(?:\\.\\d{1,9})?\\s*秒?)?)?" +
        "\\s*(Z|[+-]\\d{2}:?\\d{2})?$"
)
private val chineseAbsoluteRe = Regex(
    "^(20\\d{2})\\s*年\\s*(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日?" +
        "(?:\\s*(\\d{1,2})\\s*[:时点]\\s*(\\d{1,2})\\s*分?" +
        "(?:\\s*[:分]\\s*(\\d{1,2})\\s*秒?)?)?" +
        "\\s*(Z|[+-]\\d{2}:?\\d{2})?$"
)
private val monthDayAbsoluteRe = Regex(
    "^(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?\\s*(\\d{1,2})\\s*[:时点]\\s*(\\d{1,2})\\s*分?" +
        "(?:\\s*[:分]\\s*(\\d{1,2})\\s*秒?)?\\s*(Z|[+-]\\d{2}:?\\d{2})?$"
)
private val relativeCnRe = Regex(
    "^(?:剩余|还有|距(?:离)?截止(?:时间)?还有)\\s*" +
        "(?:(\\d{1,4})\\s*(?:天|日))?\\s*" +
        "(?:(\\d{1,4})\\s*(?:小时|时))?\\s*" +
        "(?:(\\d{1,4})\\s*(?:分钟|分))?$"
)
private val relativeDeadlineRe = Regex(
    "^(?:(\\d{1,4})\\s*(?:天|日))?\\s*" +
        "(?:(\\d{1,4})\\s*(?:小时|时))?\\s*" +
        "(?:(\\d{1,4})\\s*(?:分钟|分))?\\s*" +
        "(?:后|之后|以后)\\s*截止$"
)
private val relativeEnRe = Regex(
    "^(?:(\\d{1,4})\\s*days?\\s*)?(?:(\\d{1,4})\\s*hours?\\s*)?(?:(\\d{1,4})\\s*minutes?\\s*)?(?:left|remaining)$",
    RegexOption.IGNORE_CASE
)
private val relativeDayRe = Regex("^(今天|明天|后天)\\s*截止$")
private val deadlinePrefix = Regex("^(?:截止(?:时间|日期)?\\s*:?\\s*)")
private val weekdaySuffix = Regex("\\s*(?:周|星期)[一二三四五六日天]\\s*$")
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
    val referenceDay = if (base > 0L) Instant.ofEpochMilli(base).atZone(campusZone).toLocalDate() else day
    val endAt = absolute(deadline, referenceDay)
        ?: absolute(due, referenceDay)
        ?: relative(due, base)
        ?: relativeDay(due, base)
    val zoned = endAt?.let { Instant.ofEpochMilli(it).atZone(campusZone) }
    val hot = zoned?.toLocalDate() == day
    val rawDeadline = deadline.trim()
    val rawDue = due.trim()
    // Never collapse an unreadable supplied deadline to the same string as "no deadline at all".
    val label = zoned?.toLocalDateTime()?.format(labelFormatter)
        ?: rawDeadline.ifBlank { rawDue }.ifBlank { "未显示截止时间" }
    val tag = when {
        readAt != null && readAt != synced -> "上次查到"
        hot -> "今天截止"
        else -> status
    }
    return TaskDue(endAt, label, hot, tag)
}

private fun cleaned(raw: String): String =
    deadlinePrefix.replace(weekdaySuffix.replace(normalize(raw), ""), "").trim()

private fun normalize(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).trim()

private fun instantOf(date: LocalDate, time: LocalTime, zone: String?): Long {
    val local = LocalDateTime.of(date, time)
    val instant = if (zone.isNullOrEmpty()) {
        local.atZone(campusZone).toInstant()
    } else {
        val offset = if (zone == "Z") ZoneOffset.UTC else ZoneOffset.of(zone)
        local.atOffset(offset).toInstant()
    }
    return instant.toEpochMilli()
}

private fun absoluteFromGroups(groups: List<String>, yearKnown: Boolean, reference: LocalDate): Long? {
    val offset = if (yearKnown) 1 else 0
    return try {
        val month = groups[offset + 1].toInt()
        val day = groups[offset + 2].toInt()
        val hasTime = groups.getOrNull(offset + 3).orEmpty().isNotEmpty()
        val hour = if (hasTime) groups[offset + 3].toInt() else 23
        val minute = if (hasTime) groups[offset + 4].toInt() else 59
        val second = groups.getOrNull(offset + 5).orEmpty().toIntOrNull() ?: 0
        val zone = groups.getOrNull(offset + 6).orEmpty().ifEmpty { null }
        val time = LocalTime.of(hour, minute, second)
        if (yearKnown) {
            val year = groups[1].toInt()
            instantOf(LocalDate.of(year, month, day), time, zone)
        } else {
            // A notice without a year belongs to the nearest year around the sync/render date.
            (reference.year - 1..reference.year + 1).mapNotNull { year ->
                runCatching { LocalDate.of(year, month, day) }.getOrNull()?.let { date ->
                    instantOf(date, time, zone) to date.toEpochDay()
                }
            }.minByOrNull { abs(it.second - reference.toEpochDay()) }?.first
        }
    } catch (_: DateTimeException) {
        null
    } catch (_: NumberFormatException) {
        null
    }
}

private fun absolute(raw: String, reference: LocalDate): Long? {
    val text = cleaned(raw)
    if (text.isEmpty()) return null
    numericAbsoluteRe.matchEntire(text)?.let { match ->
        return absoluteFromGroups(match.groupValues, yearKnown = true, reference = reference)
    }
    chineseAbsoluteRe.matchEntire(text)?.let { match ->
        return absoluteFromGroups(match.groupValues, yearKnown = true, reference = reference)
    }
    monthDayAbsoluteRe.matchEntire(text)?.let { match ->
        return absoluteFromGroups(match.groupValues, yearKnown = false, reference = reference)
    }
    return null
}

private fun relativeOffset(groups: List<String>, base: Long): Long? {
    if (groups[1].isEmpty() && groups[2].isEmpty() && groups[3].isEmpty()) return null
    if (base <= 0L) return null
    val days = groups[1].toLongOrNull() ?: 0L
    val hours = groups[2].toLongOrNull() ?: 0L
    val minutes = groups[3].toLongOrNull() ?: 0L
    val totalMinutes = (days * 24L + hours) * 60L + minutes
    return try {
        Math.addExact(base, Math.multiplyExact(totalMinutes, 60_000L))
    } catch (_: ArithmeticException) {
        null
    }
}

private fun relative(raw: String, base: Long): Long? {
    val text = cleaned(raw)
    if (text.isEmpty()) return null
    for (pattern in listOf(relativeCnRe, relativeDeadlineRe, relativeEnRe)) {
        pattern.matchEntire(text)?.let { match -> return relativeOffset(match.groupValues, base) }
    }
    return null
}

private fun relativeDay(raw: String, base: Long): Long? {
    if (base <= 0L) return null
    val match = relativeDayRe.matchEntire(cleaned(raw)) ?: return null
    // Relative-day labels are anchored to the reliable collection/read time, never to
    // the render day, so "明天截止" cannot drift forward every midnight.
    val reference = Instant.ofEpochMilli(base).atZone(campusZone).toLocalDate()
    val offset = when (match.groupValues[1]) {
        "今天" -> 0L
        "明天" -> 1L
        else -> 2L
    }
    return reference.plusDays(offset).atTime(LocalTime.of(23, 59)).atZone(campusZone).toInstant().toEpochMilli()
}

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
            val rawDue = text("due")
            val due = taskDue(rawDue, text("deadline"), text("status"),
                (row.opt("readAt") as? Number)?.toLong(), result.optLong("synced"), day)
            row.put("due", due.label).put("hot", due.hot).put("tag", due.tag).put("endAt", due.endAt)
            // Keep the original portal text so StudyJournal can still recognise "已截止" and
            // display an unparsed deadline instead of mistaking it for a missing one.
            if (rawDue.isNotEmpty() && rawDue != due.label) row.put("rawDue", rawDue)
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
