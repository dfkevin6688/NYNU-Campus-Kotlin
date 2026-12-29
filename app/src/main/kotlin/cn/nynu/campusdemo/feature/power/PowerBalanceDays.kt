package cn.nynu.campusdemo.feature.power

import java.time.Instant
import java.time.LocalDate
import cn.nynu.campusdemo.core.model.campusZone

internal data class PowerBalanceDay(val date: LocalDate, val reading: PowerPoint?)

// This is a sampled balance, NOT consumption: gaps are missing values, including after recharges.
internal fun powerBalanceDays(points: List<PowerPoint>, now: Long, window: Int): List<PowerBalanceDay> {
    require(window == 7 || window == 30)
    val first = Instant.ofEpochMilli(now).atZone(campusZone).toLocalDate().minusDays(window - 1L)
    val start = first.atStartOfDay(campusZone).toInstant().toEpochMilli()
    val latest = arrayOfNulls<PowerPoint>(window)
    for (point in points) {
        if (point.at !in start..now) continue
        val day = Instant.ofEpochMilli(point.at).atZone(campusZone).toLocalDate()
        val index = (day.toEpochDay() - first.toEpochDay()).toInt()
        if ((latest[index]?.at ?: Long.MIN_VALUE) < point.at) latest[index] = point
    }
    return List(window) { PowerBalanceDay(first.plusDays(it.toLong()), latest[it]) }
}

internal fun dormLightsOn(now: Long): Boolean =
    Instant.ofEpochMilli(now).atZone(campusZone).hour !in 6..17
