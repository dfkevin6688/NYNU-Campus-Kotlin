package cn.nynu.campusdemo.feature.power

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import cn.nynu.campusdemo.feature.power.PowerLedger
import cn.nynu.campusdemo.feature.power.PowerLedgerView
import cn.nynu.campusdemo.feature.power.PowerPoint
import cn.nynu.campusdemo.feature.power.powerAmount
import cn.nynu.campusdemo.feature.power.powerTime
import cn.nynu.campusdemo.feature.power.powerStats

class PowerLedgerViewTest {
    @Test fun emptyCurrentNeverGuessesFromHistoricalData() {
        val points = listOf(PowerPoint(42L, 5.0))
        val model = PowerLedgerView(PowerLedger(null, points))
        assertNull(model.current)
        assertSame(points, model.points)
        assertEquals(0, model.rowCount(false))
        assertEquals(1, model.rowCount(true))
        assertNull(PowerLedgerView(null).current)
    }

    @Test fun amountsAndShanghaiTimeUseCommonDisplayRules() {
        assertEquals("1.01", powerAmount(1.005))
        assertEquals("13.50", powerAmount(13.5))
        assertEquals("01-02 00:03", powerTime(Instant.parse("2026-01-01T16:03:00Z").toEpochMilli()))
    }

    @Test fun historyCollapsesAndExpandsAllRowsNewestFirst() {
        val points = (1L..25L).map { PowerPoint(it, (25L - it).toDouble()) }
        val model = PowerLedgerView(PowerLedger(points.last(), points))
        assertEquals(0, model.rowCount(false))
        assertEquals(25, model.rowCount(true))
        assertSame(points.last(), model.row(0))
        assertSame(points[5], model.row(19))
        assertSame(points.first(), model.row(24))
    }

    @Test fun detailChartUsesTheTrueRollingSevenDaysAndCapsFutureSamples() {
        val day = 24L * 60L * 60L * 1000L
        val now = day * 10
        val points = listOf(
            PowerPoint(now - 7 * day - 1, 12.0), PowerPoint(now - 7 * day, 11.0),
            PowerPoint(now, 10.0), PowerPoint(now + 1, 9.0),
        )
        val model = PowerLedgerView(PowerLedger(points[2], points))
        assertSame(points, model.chart(false, now))
        assertEquals(points.subList(1, 3), model.chart(true, now))
        assertEquals(4, model.rowCount(true))
    }

    @Test fun comparisonsAndBalanceIncreaseNotesUseExistingPowerMath() {
        val hour = 3_600_000L
        val points = listOf(
            PowerPoint(hour, 5.1), PowerPoint(hour * 7, 4.1),
            PowerPoint(hour * 13, 4.1), PowerPoint(hour * 19, 8.1),
        )
        val model = PowerLedgerView(PowerLedger(points.last(), points))
        assertEquals(4.0, requireNotNull(model.change(0)), 0.0)
        assertNull(model.change(1))
        assertEquals(-1.0, requireNotNull(model.change(2)), 0.0)
        assertNull(model.change(3))
        assertEquals(powerStats(points), model.stats)
        assertEquals(listOf(PowerPoint(hour * 19, 4.0)), model.stats.charges)
    }
}
