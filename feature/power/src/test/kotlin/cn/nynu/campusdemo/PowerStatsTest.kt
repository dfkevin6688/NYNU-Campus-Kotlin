package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import cn.nynu.campusdemo.feature.power.PowerPoint
import cn.nynu.campusdemo.feature.power.powerStats
import cn.nynu.campusdemo.feature.power.addReading
import cn.nynu.campusdemo.feature.power.powerSettling

private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

class PowerStatsTest {
    private val base = 1_700_000_000_000L

    @Test
    fun powerStatsConsumptionChargeZeroIntervalAndShortSkip() {
        val p0 = PowerPoint(base, 100.0)
        val p1 = PowerPoint(base + DAY_MS, 90.0)
        val p2 = PowerPoint(p1.at + 12 * HOUR_MS, 110.0)
        val p3 = PowerPoint(p2.at + 6 * HOUR_MS, 110.0)
        val p4 = PowerPoint(p3.at + 3 * HOUR_MS, 105.0)

        val stats = powerStats(listOf(p0, p1, p2, p3, p4))

        // 24h clean epoch + 9h clean epoch after the recharge; the 3h tail merges into the 6h span.
        assertEquals(15.0, stats.consumed, 1e-9)
        assertEquals(15.0 * 24.0 / 33.0, stats.daily!!, 1e-9)
        assertEquals(105.0 / (15.0 * 24.0 / 33.0), stats.daysLeft!!, 1e-9)
        assertEquals(2, stats.sampledIntervals)
        assertEquals(33 * HOUR_MS, stats.sampledMillis)
        assertEquals(listOf(PowerPoint(p2.at, 20.0)), stats.charges)
    }

    @Test
    fun powerStatsMergesFrequentShortReadingsIntoOneCleanEpoch() {
        val points = (0..25).map { i -> PowerPoint(base + i * 2 * HOUR_MS, 50.0 - i * 0.4) }
        val stats = powerStats(points)
        assertEquals(10.0, stats.consumed, 1e-9)
        assertEquals(10.0 * 24.0 / 50.0, stats.daily!!, 1e-9)
        assertEquals(40.0 / (10.0 * 24.0 / 50.0), stats.daysLeft!!, 1e-9)
        assertEquals(1, stats.sampledIntervals)
        assertEquals(50 * HOUR_MS, stats.sampledMillis)
        assertTrue(stats.charges.isEmpty())
    }

    @Test
    fun powerStatsSplitsOnlyAtRechargeGapAndKeepsOtherShortIntervals() {
        val points = (0..32).map { i ->
            val power = if (i <= 15) 40.0 - i * 0.25 else 60.0 - (i - 16) * 0.25
            PowerPoint(base + i * 3 * HOUR_MS, power)
        }
        val stats = powerStats(points)
        assertEquals(7.75, stats.consumed, 1e-9)
        assertEquals(2.0, stats.daily!!, 1e-9)
        assertEquals(56.0 / 2.0, stats.daysLeft!!, 1e-9)
        assertEquals(2, stats.sampledIntervals)
        assertEquals(93 * HOUR_MS, stats.sampledMillis)
        assertEquals(listOf(PowerPoint(base + 48 * HOUR_MS, 23.75)), stats.charges)
    }

    @Test
    fun powerStatsSkipsNonPositiveIntervalAndHandlesNoIncludedIntervals() {
        val p0 = PowerPoint(base, 100.0)
        val sameTime = powerStats(listOf(p0, PowerPoint(base, 120.0)))
        assertEquals(0.0, sameTime.consumed, 1e-9)
        assertTrue(sameTime.charges.isEmpty())
        assertNull(sameTime.daily)
        assertNull(sameTime.daysLeft)

        val single = powerStats(listOf(p0))
        assertEquals(0.0, single.consumed, 1e-9)
        assertNull(single.daily)
        assertNull(single.daysLeft)
        assertTrue(single.charges.isEmpty())

        val shortPositive = powerStats(listOf(p0, PowerPoint(base + HOUR_MS, 120.0)))
        assertEquals(0.0, shortPositive.consumed, 1e-9)
        assertEquals(listOf(PowerPoint(base + HOUR_MS, 20.0)), shortPositive.charges)
        assertNull(shortPositive.daily)
        assertNull(shortPositive.daysLeft)
    }

    @Test
    fun powerStatsRoundsDiffToTwoDecimals() {
        val p0 = PowerPoint(base, 10.0)
        val p1 = PowerPoint(base + 6 * HOUR_MS, 11.126)
        val p2 = PowerPoint(p1.at + 6 * HOUR_MS, 10.0)

        val stats = powerStats(listOf(p0, p1, p2))

        assertEquals(1.13, stats.consumed, 1e-9)
        assertEquals(listOf(PowerPoint(p1.at, 1.13)), stats.charges)
        assertEquals(4.52, stats.daily!!, 1e-9)
        assertEquals(10.0 / 4.52, stats.daysLeft!!, 1e-9)
    }

    @Test
    fun addReadingRejectsInvalidAndDoesNotMutate() {
        val original = listOf(PowerPoint(base, 10.0))
        val invalid = listOf(
            PowerPoint(base, -1.0),
            PowerPoint(base, Double.NaN),
            PowerPoint(base, Double.POSITIVE_INFINITY),
            PowerPoint(0, 5.0),
            PowerPoint(base - 1, 5.0)
        )
        for (next in invalid) {
            assertEquals(original, addReading(original, next))
            assertEquals(listOf(PowerPoint(base, 10.0)), original)
        }
        assertEquals(emptyList<PowerPoint>(), addReading(emptyList(), PowerPoint(0, 1.0)))
    }

    @Test
    fun addReadingSameTimestampLaterWins() {
        val p0 = PowerPoint(base, 10.0)
        val p1 = PowerPoint(base + 10_000, 20.0)
        val original = listOf(p0, p1)

        val result = addReading(original, PowerPoint(p1.at, 25.0))

        assertEquals(listOf(p0, PowerPoint(p1.at, 25.0)), result)
        assertEquals(listOf(p0, p1), original)
    }

    @Test
    fun addReadingUpdatesLastTimeForSameValueWithinMinuteAndAppendsAtBoundary() {
        val p0 = PowerPoint(base, 10.0)
        val p1 = PowerPoint(base + 10_000, 20.0)
        val original = listOf(p0, p1)

        val updateTime = p1.at + 59_999
        assertEquals(
            listOf(p0, PowerPoint(updateTime, 20.0)),
            addReading(original, PowerPoint(updateTime, 20.0))
        )

        val boundary = p1.at + 60_000
        assertEquals(
            listOf(p0, p1, PowerPoint(boundary, 20.0)),
            addReading(original, PowerPoint(boundary, 20.0))
        )
        assertEquals(listOf(p0, p1), original)
    }

    @Test
    fun addReadingKeepsLatest2000() {
        val many = List(2000) { PowerPoint(base + it * 60_000L, it.toDouble()) }
        val next = PowerPoint(base + 2000 * 60_000L, 2000.0)

        val result = addReading(many, next)

        assertEquals(2000, result.size)
        assertEquals(many[1], result.first())
        assertEquals(next, result.last())
    }

    @Test
    fun powerSettlingShanghaiBoundaries() {
        val zone = ZoneId.of("Asia/Shanghai")
        fun at(y: Int, m: Int, d: Int, h: Int, min: Int): Long =
            ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()

        assertTrue(powerSettling(at(2024, 1, 2, 22, 40)))
        assertTrue(powerSettling(at(2024, 1, 3, 0, 0)))
        assertTrue(powerSettling(at(2024, 1, 3, 2, 29)))
        assertFalse(powerSettling(at(2024, 1, 3, 2, 30)))
        assertFalse(powerSettling(at(2024, 1, 3, 22, 39)))
        assertFalse(powerSettling(at(2024, 1, 3, 12, 0)))
    }
}
