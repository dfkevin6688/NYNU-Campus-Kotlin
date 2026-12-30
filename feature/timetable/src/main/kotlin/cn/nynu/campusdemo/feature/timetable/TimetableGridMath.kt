package cn.nynu.campusdemo.feature.timetable

import java.time.LocalTime
import cn.nynu.campusdemo.core.model.Occurrence

fun timetableWeek(requested: Int, current: Int, weeks: List<Int>): Int =
    requested.takeIf { it in weeks } ?: current

const val TIMETABLE_MAX_PERIODS = 10

fun timetableDays(rows: List<Occurrence>) =
    (1..7).filter { day -> day <= 5 || rows.any { it.day == day } }

fun timetableMaxDayColumns(rows: List<Occurrence>): Int =
    rows.filter { it.day in 6..7 && it.start in 1..TIMETABLE_MAX_PERIODS }
        .groupBy(Occurrence::week)
        .values.maxOfOrNull { timetableDays(it).size } ?: 5

fun timetablePeriods(rows: List<Occurrence>, slotCount: Int) =
    maxOf(8, slotCount, rows.maxOfOrNull { it.start + it.length - 1 } ?: 0).coerceAtMost(TIMETABLE_MAX_PERIODS)

// Using common pixel edges avoids rounding each row independently; even the last slot
// and weekend column end exactly at the measured viewport edge, not behind the nav bar.
fun timetableEdges(size: Int, count: Int): List<Int> =
    (0..count).map { i -> (size.toLong() * i / count).toInt() }

// CampusClock can return the same 90-minute range for both halves of a pair.
// Interpolate across that whole span. Breaks occupy no rows in the fitted grid.
fun timetablePosition(bells: List<String>, time: LocalTime): Float? {
    val minute = time.hour * 60 + time.minute
    var index = 0
    while (index < bells.size) {
        val range = bells[index]
        if (range.isEmpty()) return null
        val start = LocalTime.parse(range.take(5)).toSecondOfDay() / 60
        val end = LocalTime.parse(range.substring(6, 11)).toSecondOfDay() / 60
        if (minute < start) return if (index == 0) null else index.toFloat()
        val span = if ("所属时段" in range && bells.getOrNull(index + 1) == range) 2 else 1
        if (minute < end) return index + span * (minute - start).toFloat() / (end - start)
        index += span
    }
    return null
}

/** Reveal order for timetable lessons: grid shell, first half of cards, then all cards. */
enum class TimetableRevealStage { Shell, FirstBatch, All }

/** Number of lesson cards to compose for a reveal stage; kept pure for unit testing. */
fun timetableRevealCount(total: Int, stage: TimetableRevealStage): Int = when (stage) {
    TimetableRevealStage.Shell -> 0
    TimetableRevealStage.FirstBatch -> (total + 1) / 2
    TimetableRevealStage.All -> total
}
