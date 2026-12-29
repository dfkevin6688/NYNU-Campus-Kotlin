package cn.nynu.campusdemo.feature.timetable

import cn.nynu.campusdemo.core.model.CampusClock

import java.time.LocalDate

internal fun termSummary(start: LocalDate, weeks: Set<Int>, today: LocalDate): List<String> {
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

internal fun weekRanges(weeks: Set<Int>): String {
    val valid = weeks.filter { it in 1..24 }.sorted()
    if (valid.isEmpty()) return ""

    val ranges = mutableListOf<IntRange>()
    var rangeStart = valid.first()
    var previous = valid.first()

    for (index in 1 until valid.size) {
        val current = valid[index]
        if (current == previous + 1) {
            previous = current
        } else {
            ranges += rangeStart..previous
            rangeStart = current
            previous = current
        }
    }
    ranges += rangeStart..previous

    val text = ranges.joinToString("、") { range ->
        if (range.first == range.last) {
            range.first.toString()
        } else {
            "${range.first}–${range.last}"
        }
    }
    return text
}

private fun currentWeekText(start: LocalDate, today: LocalDate): String {
    if (today < start) return "尚未开学"
    val week = CampusClock.week(start, today) ?: return "已超出校历范围"
    return "当前第 $week 周"
}
