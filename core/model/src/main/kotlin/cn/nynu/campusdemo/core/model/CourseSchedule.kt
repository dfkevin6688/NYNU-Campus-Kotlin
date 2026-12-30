package cn.nynu.campusdemo.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

data class Occurrence(
    val week: Int, val day: Int, val start: Int, val length: Int,
    val name: String, val room: String, val time: String,
    val method: String = "", val badge: String = "", val teacher: String = "", val code: String = "",
    val meta: AssessmentMeta = AssessmentMeta()
)

data class Schedule(
    val owner: String, val termStart: LocalDate, val synced: Instant,
    val covered: Set<Int>, val rows: List<Occurrence>, val slots: List<String> = emptyList()
) {
    fun weekAt(day: LocalDate) = CampusClock.week(termStart, day)
    fun outdated(at: Instant) = at < synced || at >= synced.plus(7, ChronoUnit.DAYS) ||
        weekAt(at.atZone(campusZone).toLocalDate()) !in covered
}

