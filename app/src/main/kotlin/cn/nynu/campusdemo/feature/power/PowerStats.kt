package cn.nynu.campusdemo

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalTime

internal data class PowerPoint(val at: Long, val power: Double)
internal data class PowerStats(
    val consumed: Double,
    val daily: Double?,
    val daysLeft: Double?,
    val charges: List<PowerPoint>,
    val sampledIntervals: Int,
    val sampledMillis: Long,
)

private const val TWO_DAYS_MS = 48L * 60L * 60L * 1000L
private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
private const val SIX_HOURS_MS = 6L * 60L * 60L * 1000L
private const val MINUTE_MS = 60_000L
private const val MAX_POINTS = 2000
private const val MILLIS_PER_DAY = 86_400_000.0

private val SETTLING_START = LocalTime.of(22, 40)
private val SETTLING_END = LocalTime.of(2, 30)

private fun round2(value: Double): Double =
    if (value.isFinite()) {
        BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).toDouble()
    } else {
        value
    }

internal fun powerDelta(previous: PowerPoint, current: PowerPoint): Double =
    round2(BigDecimal.valueOf(current.power).subtract(BigDecimal.valueOf(previous.power)).toDouble())

internal fun powerStats(points: List<PowerPoint>): PowerStats {
    var consumed = 0.0
    var totalMs = 0L
    var sampledIntervals = 0
    val charges = ArrayList<PowerPoint>()

    for (i in 1 until points.size) {
        val previous = points[i - 1]
        val current = points[i]
        val interval = current.at - previous.at
        if (interval <= 0L) continue

        val delta = powerDelta(previous, current)
        if (delta > 0.0) {
            charges += PowerPoint(current.at, delta)
        } else if (interval >= SIX_HOURS_MS) {
            consumed += -delta
            totalMs += interval
            sampledIntervals++
        }
    }

    val daily = if (totalMs > 0L) {
        round2(consumed) / (totalMs / MILLIS_PER_DAY)
    } else {
        null
    }

    val latestPower = points.lastOrNull()?.power
    val daysLeft = if (daily != null && daily > 0.0 && latestPower != null) {
        latestPower / daily
    } else {
        null
    }

    return PowerStats(
        consumed = round2(consumed),
        daily = daily,
        daysLeft = daysLeft,
        charges = charges,
        sampledIntervals = sampledIntervals,
        sampledMillis = totalMs,
    )
}

internal data class RecentPowerUsage(val daily: Double, val daysLeft: Double?)

// A forecast shown to students needs more than the minimum for the underlying math.
// Use two or more eligible intervals covering at least 48h, and a current (not stale) reading.
// Reuse the existing estimator's interval/recharge rules; never change the raw ledger.
internal fun recentPowerUsage(model: PowerLedgerView, now: Long): RecentPowerUsage? {
    val latest = model.current ?: return null
    if (latest != model.points.lastOrNull() || latest.at !in (now - TWO_DAYS_MS)..now) return null
    val stats = powerStats(model.points.filter { it.at in (now - SEVEN_DAYS_MS)..now })
    if (stats.sampledIntervals < 2 || stats.sampledMillis < TWO_DAYS_MS) return null
    val daily = stats.daily?.takeIf { it.isFinite() } ?: return null
    return RecentPowerUsage(daily, stats.daysLeft?.takeIf { it.isFinite() })
}

internal fun addReading(points: List<PowerPoint>, next: PowerPoint): List<PowerPoint> {
    if (next.at <= 0L || next.power < 0.0 || !next.power.isFinite()) return points
    if (points.isEmpty()) return listOf(next)

    val last = points.last()
    if (next.at < last.at) return points

    val result = if (next.at == last.at) {
        points.dropLast(1) + next
    } else {
        val interval = next.at - last.at
        if (next.power == last.power && interval < MINUTE_MS) {
            points.dropLast(1) + last.copy(at = next.at)
        } else {
            points + next
        }
    }

    return if (result.size > MAX_POINTS) result.takeLast(MAX_POINTS) else result
}

internal fun powerSettling(at: Long): Boolean {
    val time = Instant.ofEpochMilli(at).atZone(campusZone).toLocalTime()
    return !time.isBefore(SETTLING_START) || time.isBefore(SETTLING_END)
}
