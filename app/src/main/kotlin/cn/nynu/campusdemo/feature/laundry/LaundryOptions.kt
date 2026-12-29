package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject

internal fun laundryOptions(input: JSONObject): JSONObject {
    val rows = JSONArray()
    val models = input.optJSONArray("models") ?: JSONArray()
    var picked = -1
    for (i in 0 until models.length()) {
        val model = models.optJSONObject(i) ?: continue
        if ((model.opt("workModelName") as? String).isNullOrBlank() || enabled(model.opt("hide"))) continue
        val promotion = model.opt("promotionPrice")
        val rawPrice = if (jsNumber(promotion) > 0.0) promotion else model.opt("basePrice")
        if (isNullish(rawPrice) || rawPrice is String && rawPrice.isEmpty()) continue
        val cents = jsNumber(rawPrice)
        if (!isSafeInteger(cents) || cents < 0.0) continue
        val time = model.opt("time")
        if (isNullish(time) || time is String && time.isEmpty()) continue
        val minutes = jsNumber(time)
        if (!minutes.isFinite() || minutes < 0.0) continue
        val rowIndex = rows.length()
        rows.put(JSONObject().put("index", i).put("cents", cents.toLong()))
        if (picked == -1 && enabled(model.opt("isDefault"))) picked = rowIndex
    }
    return JSONObject().put("rows", rows).put("picked", picked)
}

private fun isNullish(value: Any?): Boolean = value == null || value === JSONObject.NULL

private fun enabled(value: Any?): Boolean = when {
    value is Boolean -> value
    value is Number -> value.toDouble() == 1.0
    value is String -> value == "1" || value == "true"
    else -> false
}

private fun isSafeInteger(value: Double): Boolean =
    value.isFinite() && value % 1.0 == 0.0 &&
        value >= -9_007_199_254_740_991.0 && value <= 9_007_199_254_740_991.0

private fun jsNumber(value: Any?): Double = when (value) {
    is Number -> value.toDouble()
    is String -> value.trim().toDoubleOrNull() ?: Double.NaN
    else -> Double.NaN
}
