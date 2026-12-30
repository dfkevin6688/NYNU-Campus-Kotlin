package cn.nynu.campusdemo.feature.power

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import cn.nynu.campusdemo.feature.power.POWER_USAGE_WINDOW_MS
import cn.nynu.campusdemo.feature.power.PowerLedger
import cn.nynu.campusdemo.feature.power.PowerLedgerView
import cn.nynu.campusdemo.feature.power.PowerPoint
import cn.nynu.campusdemo.feature.power.powerBalanceDays
import cn.nynu.campusdemo.feature.power.dormLightsOn
import cn.nynu.campusdemo.feature.power.recentPowerUsage
import cn.nynu.campusdemo.feature.power.powerUsageQueue

class PowerBalanceDaysTest {
    private fun at(time: String) = Instant.parse(time).toEpochMilli()
    private val now = at("2026-01-06T16:17:00Z")

    @Test fun lastReadingPerCampusDayRetainsZeroButNeverFillsGaps() {
        val first = PowerPoint(at("2025-12-31T16:00:00Z"), 8.5)
        val last = PowerPoint(now, 0.0)
        val window = powerBalanceDays(listOf(
            first.copy(at = first.at - 1), first, last, PowerPoint(now - 1, 2.0), PowerPoint(now + 1, 4.0)
        ), now, 7)
        assertEquals(7, window.size)
        assertEquals("2026-01-01", window.first().date.toString())
        assertSame(first, window.first().reading)
        assertSame(last, window.last().reading)
        assertEquals(2, window.count { it.reading != null })
    }

    @Test fun monthWindowShowsOlderReadingsAndNeverInterpolatesRecharges() {
        val point = PowerPoint(at("2025-12-16T17:11:00Z"), 6.0)
        val topUp = PowerPoint(now, 60.0)
        assertTrue(powerBalanceDays(listOf(point), now, 7).all { it.reading == null })
        val month = powerBalanceDays(listOf(point, topUp), now, 30)
        assertEquals(30, month.size)
        assertEquals(listOf(point, topUp), month.mapNotNull { it.reading })
    }

    @Test fun lightBoundariesUseCampusTimeNotDeviceTime() {
        assertTrue(dormLightsOn(at("2026-02-02T21:59:59Z")))
        assertFalse(dormLightsOn(at("2026-02-02T22:00:00Z")))
        assertFalse(dormLightsOn(at("2026-02-03T09:59:59Z")))
        assertTrue(dormLightsOn(at("2026-02-03T10:00:00Z")))
    }

    @Test fun staleOrSinglePointSamplesCannotForecastWhileCleanWindowQualifies() {
        val earliest = PowerPoint(now - 48 * 3_600_000L, 42.0)
        val latest = PowerPoint(now, 34.0)
        val sparse = PowerLedgerView(PowerLedger(latest, listOf(earliest, latest)))
        val sparseUsage = requireNotNull(recentPowerUsage(sparse, now))
        assertEquals(4.0, sparseUsage.daily, .001)
        assertEquals(8.5, sparseUsage.daysLeft!!, .001)

        val view = PowerLedgerView(PowerLedger(latest, listOf(earliest, PowerPoint(now - 24 * 3_600_000L, 38.0), latest)))
        val usage = requireNotNull(recentPowerUsage(view, now))
        assertEquals(4.0, usage.daily, .001)
        assertEquals(8.5, usage.daysLeft!!, .001)
        assertNull(recentPowerUsage(view, now + 48 * 3_600_000L + 1))
        assertNull(recentPowerUsage(view, now - 1))
        assertNull(recentPowerUsage(PowerLedgerView(PowerLedger(earliest, listOf(earliest))), now))
        assertNull(recentPowerUsage(PowerLedgerView(PowerLedger(latest, listOf(latest))), now))
    }

    @Test fun seasonTransitionReadingsStayValidInsideWindowButOldOnesLeaveQueue() {
        val spring = at("2026-03-02T04:00:00Z")
        val points = listOf(
            PowerPoint(at("2026-02-26T04:00:00Z"), 50.0),
            PowerPoint(at("2026-02-27T04:00:00Z"), 45.0),
            PowerPoint(at("2026-02-28T04:00:00Z"), 40.0),
            PowerPoint(at("2026-03-01T04:00:00Z"), 35.0),
            PowerPoint(spring, 30.0),
        )
        val view = PowerLedgerView(PowerLedger(points.last(), points))
        val usage = requireNotNull(recentPowerUsage(view, spring))
        assertEquals(5.0, usage.daily, .001)
        assertEquals(6.0, usage.daysLeft!!, .001)
        assertEquals(points, powerUsageQueue(points, spring))
        // Sixteen days later every old reading has left the 15-day FIFO window; it must not be reused.
        val later = at("2026-03-18T04:00:00Z")
        assertTrue(powerUsageQueue(points, later).isEmpty())
        assertNull(recentPowerUsage(view, later))
    }

    @Test fun queueDropsReadingsOlderThanWindowAndNeverAveragesThem() {
        val old = PowerPoint(now - POWER_USAGE_WINDOW_MS - 1, 100.0)
        val first = PowerPoint(now - 48 * 3_600_000L, 30.0)
        val latest = PowerPoint(now, 28.0)
        val view = PowerLedgerView(PowerLedger(latest, listOf(old, first, latest)))
        assertEquals(listOf(first, latest), powerUsageQueue(view.points, now))
        val usage = requireNotNull(recentPowerUsage(view, now))
        assertEquals(1.0, usage.daily, .001)
        assertEquals(28.0, usage.daysLeft!!, .001)
    }

    @Test fun balanceIncreasesDoNotQualifyAsUsageIntervals() {
        val first = PowerPoint(now - 72 * 3_600_000L, 5.0)
        val second = PowerPoint(now - 48 * 3_600_000L, 25.0)
        val third = PowerPoint(now - 24 * 3_600_000L, 12.0)
        val latest = PowerPoint(now, 70.0)
        val view = PowerLedgerView(PowerLedger(latest, listOf(first, second, third, latest)))
        assertNotNull(view.stats.daysLeft)
        assertNull(recentPowerUsage(view, now))
    }
}
