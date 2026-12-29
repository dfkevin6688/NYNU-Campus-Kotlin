package cn.nynu.campusdemo.feature.power

import java.math.RoundingMode
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import cn.nynu.campusdemo.core.model.campusZone

private val powerTimestamp = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)
private const val SEVEN_DAYS = 7L * 24L * 60L * 60L * 1000L

internal fun powerAmount(value: Double): String =
    value.toBigDecimal().setScale(2, RoundingMode.HALF_UP).toPlainString()

internal fun powerTime(at: Long): String = powerTimestamp.format(Instant.ofEpochMilli(at).atZone(campusZone))

// Both Compose routes use the same accepted ledger. This projection owns no I/O or storage.
internal class PowerLedgerView(ledger: PowerLedger?) {
    val current = ledger?.last
    val points = ledger?.points.orEmpty()
    val stats = powerStats(points)

    fun chart(detail: Boolean, now: Long): List<PowerPoint> = if (!detail) points else
        points.filter { it.at >= now - SEVEN_DAYS && it.at <= now }

    fun rowCount(expanded: Boolean): Int = if (expanded) points.size else 0

    fun row(index: Int): PowerPoint = points[points.lastIndex - index]

    fun change(index: Int): Double? {
        val sourceIndex = points.lastIndex - index
        val previous = points.getOrNull(sourceIndex - 1) ?: return null
        return powerDelta(previous, points[sourceIndex]).takeUnless { it == 0.0 }
    }
}
