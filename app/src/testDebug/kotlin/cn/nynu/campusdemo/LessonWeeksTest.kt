package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.learning.lessonWeeks

class LessonWeeksTest {
    @Test
    fun outOfRangeWeekWithNoMatchesReturnsEmpty() {
        assertEquals("", lessonWeeks(emptyList(), occurrence(25)))
    }

    @Test
    fun lowerBoundWeekIsRendered() {
        assertEquals("第 1 周", lessonWeeks(emptyList(), occurrence(1)))
    }

    @Test
    fun upperBoundRangeIsCompressed() {
        val row = occurrence(24)
        val rows = listOf(occurrence(22), occurrence(23))
        assertEquals("第 22–24 周", lessonWeeks(rows, row))
    }

    @Test
    fun unionsSortsDeduplicatesAndCompresses() {
        val row = occurrence(2)
        val rows = listOf(
            occurrence(6),
            occurrence(1),
            occurrence(3),
            occurrence(3),
            occurrence(4, room = "R2")
        )
        assertEquals("第 1–3、6 周", lessonWeeks(rows, row))
    }

    @Test
    fun codeIgnoresCaseAndOddEvenIsNotInferred() {
        val row = occurrence(1, code = "A1", badge = "单")
        val rows = listOf(
            occurrence(3, code = "a1", badge = "单"),
            occurrence(2, code = "A2", badge = "单")
        )
        assertEquals("第 1、3 周", lessonWeeks(rows, row))
    }

    private fun occurrence(
        week: Int,
        name: String = "Math",
        code: String = "C1",
        teacher: String = "T",
        room: String = "R",
        day: Int = 1,
        start: Int = 1,
        length: Int = 2,
        badge: String = ""
    ): Occurrence = Occurrence(
        week = week,
        day = day,
        start = start,
        length = length,
        name = name,
        room = room,
        time = "t",
        method = "",
        badge = badge,
        teacher = teacher,
        code = code
    )
}
