package cn.nynu.campusdemo

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.feature.timetable.termSummary

class ScheduleCoverageTest {
    @Test fun summaryAndTimetableAgreeAcrossCalendarBoundaries() {
        for (start in listOf(LocalDate.of(2024,1,1), LocalDate.of(2024,9,2), LocalDate.of(2025,2,24))) {
            for (offset in -30..150) {
                val today = start.plusDays(offset.toLong())
                val week = CampusClock.week(start, today)
                val label = when {
                    today < start -> "尚未开学"
                    week == null -> "已超出校历范围"
                    else -> "当前第 $week 周"
                }
                assertEquals(today.toString(), label, termSummary(start, (1..20).toSet(), today).last())
                assertEquals(if (offset in 0..139) offset / 7 + 1 else null, week)
            }
        }
    }
}
