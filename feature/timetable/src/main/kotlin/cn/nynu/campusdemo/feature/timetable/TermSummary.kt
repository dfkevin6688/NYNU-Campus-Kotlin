package cn.nynu.campusdemo.feature.timetable

import cn.nynu.campusdemo.core.model.CampusClock

import java.time.LocalDate

fun termSummary(start: LocalDate, weeks: Set<Int>, today: LocalDate): List<String> {
    return listOf(
        semesterText(start),
        "开学日期 $start",
        weekRanges(weeks).let { if (it.isEmpty()) "尚未缓存课程周次" else "已缓存第 $it 周" },
        currentWeekText(start, today)
    )
}

private fun semesterText(start: LocalDate): String {
    return if (start.monthValue >= 8) {
        "${start.year}–${start.year + 1}学年 第一学期"
    } else {
        "${start.year - 1}–${start.year}学年 第二学期"
    }
}

fun weekRanges(weeks: Set<Int>) = cn.nynu.campusdemo.core.model.weekRanges(weeks)

private fun currentWeekText(start: LocalDate, today: LocalDate): String {
    if (today < start) return "尚未开学"
    val week = CampusClock.week(start, today) ?: return "已超出校历范围"
    return "当前第 $week 周"
}

fun weekBadge(weeks: Set<Int>) = when {
    weeks.isEmpty() -> ""
    weeks.size == 1 -> "第" + weeks.first() + "周"
    weeks.all { it % 2 == 1 } -> "单周"
    weeks.all { it % 2 == 0 } -> "双周"
    else -> ""
}
