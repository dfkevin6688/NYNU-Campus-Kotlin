package cn.nynu.campusdemo

import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.trajectory.TraceHistory
import cn.nynu.campusdemo.feature.trajectory.TracePeriod
import cn.nynu.campusdemo.feature.trajectory.TracePlaceKind
import cn.nynu.campusdemo.feature.trajectory.TraceRow
import cn.nynu.campusdemo.feature.trajectory.tracePlaceKind

class TraceHistoryTest {
    private val today = LocalDate.of(2026, 12, 17)
    private fun row(day: String, time: String = "09:00:00") =
        TraceRow("$day $time", "西区图书馆", "", "")

    @Test fun cachedSummaryAndOrderComeOnlyFromRecords() {
        val history = TraceHistory(listOf(row("2026-11-10"), row("2026-12-17"), row("2026-12-17", "10:00:00")))
        assertEquals(2, history.days.size)
        assertEquals(3, history.total)
        assertEquals(today, history.lastDate)
        assertEquals(LocalDate.of(2026, 11, 10), history.firstDate)
        val grouped = history.visible(TracePeriod.All, today, null)
        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2026, 11)), grouped.keys.toList())
        assertEquals(listOf(row("2026-12-17", "10:00:00"), row("2026-12-17")), grouped.values.first()[0].records)
    }

    @Test fun recentWindowsIncludeTodayAndWorkAcrossMonthBoundary() {
        val history = TraceHistory(listOf("2026-12-18", "2026-12-17", "2026-12-11", "2026-12-10",
            "2026-11-18", "2026-11-17").map { row(it) })
        assertEquals(2, history.visible(TracePeriod.Week, today, null).values.sumOf { it.size })
        assertEquals(4, history.visible(TracePeriod.Month, today, null).values.sumOf { it.size })
        assertEquals(today, history.visible(TracePeriod.Date, today, today).values.single().single().day)
        assertTrue(history.visible(TracePeriod.Date, today, today.minusDays(1)).isEmpty())
    }

    @Test fun classificationIsOnlyAPlaceIconWithGenericFallback() {
        assertEquals(TracePlaceKind.Library, tracePlaceKind("西区图书馆入口"))
        assertEquals(TracePlaceKind.Place, tracePlaceKind("西子湖"))
        assertEquals(TracePlaceKind.Dining, tracePlaceKind("东区食堂"))
    }
}
