package cn.nynu.campusdemo.feature.water

/** Legacy display-only approximation; never persist it or use it for receipts. */
internal fun estimatedWaterLiters(baseline: Double?, out: Double?, previous: Double?): Double? {
    val peak = previous?.takeIf { it.isFinite() && it > 0.0 }
    val delta = if (baseline != null && baseline.isFinite() && baseline >= 0 && out != null) {
        (out - baseline).takeIf { it.isFinite() && it > 0.0 }
    } else null
    return if (delta == null) peak else maxOf(delta, peak ?: 0.0)
}

internal enum class WaterMeterUnit(private val mlPerUnit: Int) {
    MILLILITRE(1), LITRE(1000);

    fun volumeMl(delta: Double): Int? {
        val ml = delta * mlPerUnit
        return ml.takeIf { it.isFinite() && it >= 1.0 && it <= Int.MAX_VALUE }
            ?.let { Math.round(it).toInt() }
    }
}

/** gene.out has not been calibrated for any device in the current provider contract.
 * Never use a billing unit or infer a physical unit from the size of a counter. */
private val calibratedDevices = emptyMap<String, WaterMeterUnit>()
internal fun verifiedWaterMeterUnit(did: String): WaterMeterUnit? = calibratedDevices[did]

/** Only continuous, monotonic measurements with an idle baseline and observed running-to-idle edge are saved. */
internal class WaterMeterObservation(
    private val did: String,
    private val unit: WaterMeterUnit,
    private val baseline: Double,
    private val startedAt: Long,
) {
    private var lastAt = startedAt
    private var previous = baseline
    private var seenRunning = false
    private var usable = baseline.isFinite() && baseline >= 0.0

    data class Sample(val volumeMl: Int?, val completed: WaterMeasuredPour?)

    fun observe(out: Double?, running: Int?, now: Long): Sample {
        if (!usable || now - lastAt !in 1..7_000L || now - startedAt !in 1..180_000L ||
            out == null || !out.isFinite() || out < previous || (running != 1 && running != 99)) {
            usable = false
            return Sample(null, null)
        }
        lastAt = now
        previous = out
        if (running == 1) {
            seenRunning = true
            return Sample(unit.volumeMl(out - baseline), null)
        }
        if (!seenRunning) {
            if (out != baseline) usable = false
            return Sample(null, null)
        }
        usable = false
        val ml = unit.volumeMl(out - baseline) ?: return Sample(null, null)
        return Sample(ml, WaterMeasuredPour(did, startedAt, now, ml))
    }
}

internal data class WaterMeasuredPour(val did: String, val startedAt: Long, val finishedAt: Long, val volumeMl: Int) {
    fun valid(): Boolean = did.matches(Regex("[A-Za-z0-9_-]{1,64}")) &&
        startedAt > 0L && finishedAt > startedAt && finishedAt - startedAt <= 180_000L && volumeMl > 0
}

/**
 * Match only exact device IDs and a unique pair in both directions. Never use amount, fuzzy
 * location strings, or guess past the oldest bill of a potentially truncated provider snapshot.
 * Caller has scoped both lists to the same verified signed-in session.
 */
internal fun matchWaterVolumes(bills: List<WaterBillRow>, pours: List<WaterMeasuredPour>): Map<String, Int> {
    val oldest = if (bills.size >= 3) bills.minOf { it.millis } else 0L
    val edges = pours.map { pour ->
        if (!pour.valid() || (bills.size >= 3 && (oldest <= 0L || oldest >= pour.startedAt))) return@map emptyList()
        bills.filter { bill ->
            bill.did == pour.did && bill.id.isNotBlank() && bill.id != "null" &&
                bill.millis >= pour.startedAt && bill.millis - pour.finishedAt <= 30_000L &&
                bill.msg.trim().startsWith("水控/直饮机设备") && bill.msg.trim().endsWith("消费")
        }.map { it.id }
    }
    val counts = edges.flatten().groupingBy { it }.eachCount()
    return edges.mapIndexedNotNull { index, ids ->
        ids.singleOrNull()?.takeIf { counts[it] == 1 }?.let { it to pours[index].volumeMl }
    }.toMap()
}
