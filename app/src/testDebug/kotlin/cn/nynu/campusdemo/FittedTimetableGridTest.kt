package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Test
import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.TimetableHeaderFonts
import cn.nynu.campusdemo.feature.timetable.timetableEdges
import cn.nynu.campusdemo.feature.timetable.timetableDays
import cn.nynu.campusdemo.feature.timetable.timetablePeriods
import cn.nynu.campusdemo.feature.timetable.timetableWeek
import cn.nynu.campusdemo.feature.timetable.timetablePosition
import cn.nynu.campusdemo.feature.timetable.inProgress
import cn.nynu.campusdemo.feature.timetable.roomLabel
import cn.nynu.campusdemo.feature.timetable.timetableMaxDayColumns
import cn.nynu.campusdemo.feature.timetable.timetableHeaderFonts

class FittedTimetableGridTest {
    private fun row(day: Int, first: Int = 1, length: Int = 1) =
        Occurrence(4, day, first, length, "测试课", "A205", "10:00–11:40")

    @Test fun exactViewportEdgesRetainTheLastDayAndPeriod() {
        for (count in listOf(5, 6, 7, 8, 9, 10)) for (size in listOf(301, 477, 719, 1365)) {
            val edges = timetableEdges(size, count)
            assertEquals(count + 1, edges.size)
            assertEquals(0, edges.first())
            assertEquals(size, edges.last())
            val widths = edges.zipWithNext { start, end -> end - start }
            assertEquals(size, widths.sum())
            assertTrue(widths.max() - widths.min() <= 1)
        }
    }

    @Test fun rangeIncludesOfficialSlotsAndLateClassesWithWeekendsOnlyWhenUsed() {
        val weekdays = listOf(row(1), row(5, 9, 2))
        assertEquals((1..5).toList(), timetableDays(weekdays))
        assertEquals(10, timetablePeriods(weekdays, 8))
        assertEquals(10, timetablePeriods(emptyList(), 10))
        assertEquals(8, timetablePeriods(emptyList(), 8))
        assertEquals(listOf(1, 2, 3, 4, 5, 7), timetableDays(weekdays + row(7, 10)))
        assertEquals((1..7).toList(), timetableDays(weekdays + listOf(row(6), row(7))))
    }

    @Test fun anAbnormalSlotCountOrSpanCannotExpandPastTheSchoolTenthPeriod() {
        assertEquals(10, timetablePeriods(emptyList(), 12))
        assertEquals(10, timetablePeriods(listOf(row(7, 10, 2)), 10))
    }

    @Test fun restoredWeekFallsBackWhenItIsNoLongerSelectable() {
        val weeks = listOf(1, 3, 6)
        assertEquals(6, timetableWeek(6, 3, weeks))
        assertEquals(3, timetableWeek(2, 3, weeks))
        assertEquals(3, timetableWeek(3, 3, weeks))
    }

    private val winter = LocalDate.of(2026, 12, 17)
    private fun bells(day: LocalDate, slots: List<String> = emptyList()) =
        (1..10).map { CampusClock.range(day, it, 1, slots) }

    @Test fun markerStaysOnTheBoundaryDuringBreaksAndHidesOutsideTheDay() {
        val ranges = bells(winter)
        fun at(time: String) = timetablePosition(ranges, LocalTime.parse(time))
        assertNull(at("07:59"))
        assertEquals(0f, at("08:00"))
        assertEquals(1f, at("08:51"))
        assertEquals(1f, at("08:55"))
        assertEquals(4f, at("14:17"))
        assertEquals(8f, at("18:58"))
        assertEquals(9f, at("19:45"))
        assertNull(at("20:30"))
        assertNull(timetablePosition(emptyList(), LocalTime.NOON))
    }

    @Test fun markerRespectsTheSeasonAndPortalSplit() {
        val summer = winter.withMonth(6)
        assertEquals(4f, timetablePosition(bells(summer), LocalTime.of(14, 50)))
        assertEquals(5f, timetablePosition(bells(summer), LocalTime.of(15, 45)))
        val slots = List(4) { "08:00–08:45" } + listOf("14:20–15:00", "15:00–15:50")
        val ranges = bells(winter, slots)
        assertEquals(4.5f, timetablePosition(ranges, LocalTime.of(14, 40)))
        assertEquals(5f, timetablePosition(ranges, LocalTime.of(15, 0)))
        assertEquals(5.5f, timetablePosition(ranges, LocalTime.of(15, 25)))
    }

    @Test fun highlightRequiresConfirmedTimeAndExcludesEnd() {
        val lesson = row(4, 5, 2).copy(time = CampusClock.range(winter, 5, 2, emptyList()))
        assertFalse(lesson.inProgress(LocalTime.of(14, 17)))
        assertTrue(lesson.inProgress(LocalTime.of(14, 20)))
        assertTrue(lesson.inProgress(LocalTime.of(15, 49)))
        assertFalse(lesson.inProgress(LocalTime.of(15, 50)))
        val uncertain = row(4, 5).copy(time = CampusClock.range(winter, 5, 1, emptyList()))
        assertFalse(uncertain.inProgress(LocalTime.of(14, 30)))
    }

    @Test fun classroomNumberStaysIntactOnNarrowCards() {
        fun label(room: String, width: Int, lines: Int = 2) =
            roomLabel(room, lines) { text, limit ->
                text.lines().size <= limit && text.lines().all { it.length <= width }
            }
        assertEquals("张衡教学楼 520", label("张衡教学楼 520", 12))
        assertEquals("张衡教学楼\n520", label("张衡教学楼 520", 5))
        assertEquals("张衡楼\n520", label("张衡教学楼 520", 4))
        assertEquals("A205", label("实验楼 A205", 5, 1))
        assertEquals("张衡121", roomLabel("张衡教学楼 121", 2, compact = true) { text, _ -> text.length <= 5 })
        assertEquals("东区田径场", label("东区田径场", 3))
        assertEquals("博睿楼201（二西南）", label("博睿楼201（二西南）", 20))
    }

    @Test fun headerWidthIsBasedOnTheBusiestSingleWeekend() {
        val weekdays = listOf(row(1), row(5))
        val saturday = row(6)
        val followingSunday = row(7).copy(week = 5)
        assertEquals(5, timetableMaxDayColumns(weekdays + row(6, 11)))
        assertEquals(6, timetableMaxDayColumns(weekdays + listOf(saturday, followingSunday)))
        assertEquals(7, timetableMaxDayColumns(weekdays + listOf(saturday, followingSunday.copy(week = 4))))
    }

    @Test fun headerCapsTheDateFontAtTheSingleLineWidth() {
        fun weekdayWidth(size: Float) = kotlin.math.ceil(size * 5).toInt()
        fun dateWidth(size: Float) = kotlin.math.ceil(size * 3).toInt()
        fun fonts(width: Int, requestedDate: Float) =
            timetableHeaderFonts(width, 4, 12f, requestedDate, ::weekdayWidth, ::dateWidth)

        assertEquals(TimetableHeaderFonts(12f, 18.75f), fonts(140, 18.75f))
        val capped = fonts(97, 15f)
        assertEquals(12f, capped.weekdaySp, 0f)
        assertEquals(11f, capped.dateSp, .05f)
        assertEquals(capped.dateSp, fonts(97, 18.75f).dateSp, .05f)
        assertTrue(weekdayWidth(capped.weekdaySp) + 4 + dateWidth(capped.dateSp) <= 97)

        val narrow = fonts(75, 18.75f)
        assertEquals(9f, narrow.dateSp, 0f)
        assertTrue(narrow.weekdaySp < 12f)
        assertTrue(weekdayWidth(narrow.weekdaySp) + 4 + dateWidth(narrow.dateSp) <= 75)
    }
}
