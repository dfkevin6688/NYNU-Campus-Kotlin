package cn.nynu.campusdemo.feature.learning
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.weekRanges

internal fun lessonWeeks(rows: List<Occurrence>, row: Occurrence): String {
    val weeks = mutableSetOf<Int>()
    if (row.week in 1..24) weeks.add(row.week)

    for (candidate in rows) {
        if (
            candidate.name == row.name &&
            candidate.code.equals(row.code, ignoreCase = true) &&
            candidate.teacher == row.teacher &&
            candidate.room == row.room &&
            candidate.day == row.day &&
            candidate.start == row.start &&
            candidate.length == row.length &&
            candidate.week in 1..24
        ) {
            weeks.add(candidate.week)
        }
    }

    if (weeks.isEmpty()) return ""

    return "第 ${weekRanges(weeks)} 周"
}
