package cn.nynu.campusdemo.feature.power

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalTime
import cn.nynu.campusdemo.core.model.campusZone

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
private const val SIX_HOURS_MS = 6L * 60L * 60L * 1000L
private const val MINUTE_MS = 60_000L
private const val MAX_POINTS = 2000
private const val MILLIS_PER_DAY = 86_400_000.0

/** Forecast queue window: only readings inside this sliding window are effective evidence. */
internal const val POWER_USAGE_WINDOW_MS = 15L * 24L * 60L * 60L * 1000L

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

/**
 * Effective forecast data behaves like a FIFO queue, not an ever-growing history: only
 * chronological readings inside the 15-day sliding window ending at [now] survive, and older
 * readings leave the queue by age. Seasons are never hard-cut: readings near a season
 * transition remain valid as long as they are still inside the window, while data older than
 * the window is no longer averaged into the estimate.
 * The raw ledger stays untouched for the history list and charts.
 */
internal fun powerUsageQueue(points: List<PowerPoint>, now: Long): List<PowerPoint> {
    val from = now - POWER_USAGE_WINDOW_MS
    val queue = sortedMapOf<Long, PowerPoint>()
    for (point in points) {
        if (point.at !in from..now || !point.power.isFinite() || point.power < 0.0) continue
        queue[point.at] = point
    }
    return queue.values.toList()
}

/**
 * Consumption is measured over maximal recharge-free epochs: every positive (recharge) step
 * closes the previous epoch, and any <6h epoch is ignored as noise. Within an epoch only the
 * first and last readings are used, so frequent short checks merge into one long clean span
 * instead of being discarded one by one. The recharge gap itself has no trustworthy
 * consumption and is excluded. `sampledIntervals` counts eligible epochs and `sampledMillis`
 * is their total clean duration.
 */
internal fun powerStats(points: List<PowerPoint>): PowerStats {
    val ordered = sortedMapOf<Long, PowerPoint>()
    for (point in points) {
        if (point.at > 0L && point.power.isFinite() && point.power >= 0.0) ordered[point.at] = point
    }
    val list = ordered.values.toList()

    var consumed = 0.0
    var totalMs = 0L
    var sampledIntervals = 0
    val charges = ArrayList<PowerPoint>()

    fun closeEpoch(start: PowerPoint, end: PowerPoint) {
        val span = end.at - start.at
        if (span < SIX_HOURS_MS) return
        val drop = round2(start.power - end.power)
        if (drop < 0.0) return
        consumed += drop
        totalMs += span
        sampledIntervals++
    }

    var epochStart: PowerPoint? = null
    for (i in 1 until list.size) {
        val previous = list[i - 1]
        val current = list[i]
        val delta = powerDelta(previous, current)
        if (delta > 0.0) {
            charges += PowerPoint(current.at, delta)
            epochStart?.let { closeEpoch(it, previous) }
            epochStart = current
        } else if (epochStart == null) {
            epochStart = previous
        }
    }
    epochStart?.let { closeEpoch(it, list.last()) }

    val daily = if (totalMs > 0L) {
        round2(consumed) / (totalMs / MILLIS_PER_DAY)
    } else {
        null
    }

    val latestPower = list.lastOrNull()?.power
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

// Forecast gate: use only the sliding-window FIFO queue, require the displayed balance to be
// its newest reading and fresh (<=48h), and require at least 48h of clean recharge-free
// observation. Frequent short polls no longer destroy the evidence because adjacent short
// readings merge into the same epoch inside powerStats().
internal fun recentPowerUsage(model: PowerLedgerView, now: Long): RecentPowerUsage? {
    val current = model.current ?: return null
    val queue = powerUsageQueue(model.points, now)
    val latest = queue.lastOrNull() ?: return null
    if (latest != current || current.at !in (now - TWO_DAYS_MS)..now) return null
    val stats = powerStats(queue)
    if (stats.sampledIntervals < 1 || stats.sampledMillis < TWO_DAYS_MS) return null
    val daily = stats.daily?.takeIf { it.isFinite() && it > 0.0 } ?: return null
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
