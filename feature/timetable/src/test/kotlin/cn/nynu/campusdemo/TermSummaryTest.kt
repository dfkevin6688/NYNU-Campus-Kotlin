package cn.nynu.campusdemo

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.timetable.termSummary

class TermSummaryTest {

    @Test
    fun firstSemesterOpeningAndRanges() {
        val start = LocalDate.of(2026, 9, 7)
        assertEquals(
            listOf(
                "2026–2027学年 第一学期",
                "开学日期 2026-09-07",
                "已缓存第 1–3、5 周",
                "当前第 1 周"
            ),
            termSummary(start, setOf(1, 2, 3, 5), start)
        )
    }

    @Test
    fun secondSemesterBeforeStartAndNoWeeks() {
        val start = LocalDate.of(2027, 2, 22)
        assertEquals(
            listOf(
                "2026–2027学年 第二学期",
                "开学日期 2027-02-22",
                "尚未缓存课程周次",
                "尚未开学"
            ),
            termSummary(start, emptySet(), start.minusDays(1))
        )
    }

    @Test
    fun cachedWeeksFilterDeduplicateAndMerge() {
        val start = LocalDate.of(2026, 9, 7)
        assertEquals(
            listOf(
                "2026–2027学年 第一学期",
                "开学日期 2026-09-07",
                "已缓存第 1–3、5、24 周",
                "当前第 2 周"
            ),
            termSummary(start, setOf(0, 1, 2, 3, 5, 24, 25, 25), start.plusDays(13))
        )
    }

    @Test
    fun twentiethWeekLastDayIsValid() {
        val start = LocalDate.of(2026, 9, 7)
        assertEquals(
            listOf(
                "2026–2027学年 第一学期",
                "开学日期 2026-09-07",
                "已缓存第 24 周",
                "当前第 20 周"
            ),
            termSummary(start, setOf(24), start.plusDays(139))
        )
    }

    @Test
    fun beyondTwentyWeeksIsOutOfCalendar() {
        val start = LocalDate.of(2026, 9, 7)
        assertEquals(
            listOf(
                "2026–2027学年 第一学期",
                "开学日期 2026-09-07",
                "已缓存第 1、24 周",
                "已超出校历范围"
            ),
            termSummary(start, setOf(1, 24), start.plusDays(140))
        )
    }
}
