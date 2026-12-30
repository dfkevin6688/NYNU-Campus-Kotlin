package cn.nynu.campusdemo.feature.home

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import cn.nynu.campusdemo.core.model.*

data class DailyPlan(
    val date: LocalDate, val week: Int?, val today: List<Occurrence>,
    val featured: Occurrence?, val status: String, val available: Boolean
)

fun plan(schedule: Schedule?, now: Instant): DailyPlan {
    val clock = now.atZone(campusZone)
    val day = clock.toLocalDate()
    val minute = clock.hour * 60 + clock.minute
    val week = schedule?.weekAt(day)
    if (schedule == null || week == null || week !in schedule.covered)
        return DailyPlan(day, week, emptyList(), null, "本机暂无本周课表", false)
    val rows = agenda(schedule.rows, week, day.dayOfWeek.value)
    val timed = rows.mapNotNull { row -> lessonMinutes(row.time)?.let { row to it } }
    val next = timed.filter { minute <= it.second.last }.minByOrNull { it.second.first }
    if (next != null) return DailyPlan(day, week, rows, next.first,
        courseCountdown(next.second.first - minute), true)
    if (timed.size != rows.size)
        return DailyPlan(day, week, rows, null, "今天有课程时间待确认", true)
    val upcoming = schedule.rows.filter {
        (it.week > week || (it.week == week && it.day > day.dayOfWeek.value)) &&
            (week..it.week).all { w -> w in schedule.covered }
    }
        .minWithOrNull(compareBy(Occurrence::week, Occurrence::day, Occurrence::start))
    val label = if (upcoming == null) "暂无后续课程" else {
        val date = schedule.termStart.plusWeeks(upcoming.week - 1L).plusDays(upcoming.day - 1L)
        "下一节  ·  " + (if (date == day.plusDays(1)) "明天" else date.format(DateTimeFormatter.ofPattern("M月d日")))
    }
    return DailyPlan(day, week, rows, upcoming, label, true)
}
