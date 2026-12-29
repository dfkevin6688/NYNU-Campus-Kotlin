package cn.nynu.campusdemo.feature.water

import org.json.JSONObject

private fun JSONObject.numOrNull(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val v = opt(key)
    if (v !is Number) return null
    val d = v.toDouble()
    return if (d.isFinite()) d else null
}

private fun JSONObject.num(key: String, def: Double = 0.0): Double = numOrNull(key) ?: def

internal fun waterFlow(input: JSONObject): JSONObject {
    var baseline = input.numOrNull("baseline")
    var reading = input.numOrNull("reading")
    if (reading != null && reading < 0.0) reading = null
    var flowing = input.num("flowing")
    var peak = input.num("peak")
    var recordedPeak = input.num("recordedPeak")
    var lastChange = input.optLong("lastChange", 0L)
    val now = input.optLong("now", 0L)
    val authorized = input.optBoolean("authorized", false)
    val targetMl = input.optInt("targetMl", 0)
    val targetNotified = input.optBoolean("targetNotified", false)

    if (reading != null && baseline == null) baseline = reading
    var increment = 0.0
    val previousSample = input.optLong("lastSampleAt")
    var quietSince = input.optLong("quietSince")
    val comparable = authorized && reading != null && baseline != null && reading >= baseline && now > 0
    if (comparable) {
        // Absence, clock changes and long gaps are not evidence that the physical meter stopped.
        if (previousSample !in 1..now || now - previousSample > 6000L || quietSince !in 1..previousSample)
            quietSince = now
        flowing = requireNotNull(reading) - requireNotNull(baseline)
        if (flowing > peak + 0.005) {
            peak = flowing
            lastChange = now
            quietSince = now
        }
        if (peak > recordedPeak) {
            increment = peak - recordedPeak
            recordedPeak = peak
        }
    } else quietSince = 0L

    val notify = comparable && targetMl > 0 && !targetNotified && flowing * 1000.0 >= targetMl.toDouble()
    val settled = comparable && peak > 0.0 && quietSince > 0L && now - quietSince > 8000L

    return JSONObject().apply {
        put("baseline", baseline ?: JSONObject.NULL)
        put("flowing", flowing)
        put("peak", peak)
        put("recordedPeak", recordedPeak)
        put("lastChange", lastChange)
        put("lastSampleAt", if (comparable) now else 0L)
        put("quietSince", quietSince)
        put("increment", increment)
        put("notify", notify)
        put("settled", settled)
    }
}
