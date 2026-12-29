package cn.nynu.campusdemo.feature.water

import org.json.JSONObject
import java.util.Locale
import kotlin.math.floor

private fun JSONObject.numberOrNull(key: String): Double? {
    val value = opt(key)
    return if (value is Number) value.toDouble().takeIf { it.isFinite() } else null
}

private fun positiveIntOrNull(value: Any?): Int? {
    val number = when (value) {
        is Number -> value.toDouble()
        is String -> value.toDoubleOrNull()
        else -> null
    } ?: return null
    return if (number.isFinite() && number > 0 && number == floor(number) && number <= Int.MAX_VALUE) {
        number.toInt()
    } else null
}

private fun fixed(value: Double, digits: Int): String =
    String.format(Locale.US, "%.${digits}f", value)

internal fun waterDeviceState(input: JSONObject): JSONObject {
    val online = positiveIntOrNull(input.opt("online"))
    val reading = input.numberOrNull("out")?.takeIf { it >= 0 }
    val authorized = input.opt("authorized") as? Boolean ?: false
    val baseline = input.numberOrNull("baseline")
    val baselineBeforeStart = input.opt("baselineBeforeStart") as? Boolean ?: false
    val flowing = input.numberOrNull("flowing") ?: 0.0
    val now = input.numberOrNull("now") ?: 0.0
    val pollUntil = input.numberOrNull("pollUntil") ?: 0.0

    val flow = when {
        !authorized -> ""
        baseline == null -> "<p class=\"foot\">正在读取初始流量…</p>"
        flowing <= 0 -> "<p class=\"foot\">等待出水…</p>"
        !baselineBeforeStart -> "<p class=\"foot\">流量增量 ${fixed(flowing, 3)} · 授权后的部分读数</p>"
        else -> "<p class=\"water-flow\">已接 ${fixed(flowing, 2)} L</p>"
    }

    return JSONObject().apply {
        put("online", online ?: JSONObject.NULL)
        put("reading", reading ?: JSONObject.NULL)
        put("flow", flow)
        put("expired", pollUntil > 0 && now >= pollUntil)
    }
}
