package cn.nynu.campusdemo.feature.home

import java.time.Instant
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.timetable.conflicts

internal fun courseCountdown(minutes: Int): String {
    if (minutes <= 0) return "正在上课"
    val parts = listOfNotNull(
        (minutes / 60).takeIf { it > 0 }?.let { "$it 小时" },
        (minutes % 60).takeIf { it > 0 }?.let { "$it 分钟" }
    )
    return parts.joinToString(" ") + "后上课"
}

// 仅额外接受门户生成器明确标注来源的精确区间后缀“（门户）”；其他括号后缀（如“所属时段”）保持原保守规则。
private val bellRange = Regex("""([01]\d|2[0-3]):([0-5]\d)\s*[–~-]\s*([01]\d|2[0-3]):([0-5]\d)(?:（门户）)?""")

internal fun lessonMinutes(time: String): IntRange? {
    val (a, b, c, d) = bellRange.matchEntire(time.trim())?.destructured ?: return null
    val start = a.toInt() * 60 + b.toInt()
    val end = c.toInt() * 60 + d.toInt()
    return (start until end).takeUnless { it.isEmpty() }
}

internal fun Occurrence.periodLabel() = if (lessonMinutes(time) == null) "第 $start 节 · 时间待确认" else time

internal fun DailyPlan.remaining(now: Instant): List<Occurrence> {
    val minute = now.atZone(campusZone).toLocalTime().toSecondOfDay() / 60
    return today.filter { (lessonMinutes(it.time)?.last ?: Int.MAX_VALUE) >= minute }
}

internal data class AgendaSummary(val hint: String, val title: String, val course: Occurrence? = null)

internal fun DailyPlan.strip(now: Instant): AgendaSummary {
    if (!available) return AgendaSummary("", "待同步课表")
    if (today.isEmpty()) return AgendaSummary("", "今天没有课程")
    val total = "共 ${today.size} 节"
    val pending = remaining(now).toMutableList()
    if (pending.isEmpty()) return AgendaSummary(total, "今日课程已结束")
    // plan selects an element of today. Remove only that occurrence, even for identical names.
    val index = pending.indexOfFirst { it === featured }
    val head = if (index >= 0) pending.removeAt(index) else null
    if (pending.isEmpty()) return AgendaSummary(total, "今天最后一节课，之后暂无课程")
    val known = pending.mapNotNull { row -> lessonMinutes(row.time)?.let { row to it } }
    val next = known.minByOrNull { it.second.first }?.first ?: pending.first()
    val hint = when {
        head != null && conflicts(listOf(next), head) -> "时间冲突 · 另有 ${pending.size} 节"
        known.size != pending.size -> "时间待确认 ${pending.size - known.size} 节"
        else -> "之后还有 ${pending.size} 节"
    }
    return AgendaSummary(hint, next.name, next)
}
