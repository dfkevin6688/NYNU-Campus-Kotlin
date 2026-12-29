package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject

internal fun laundryModels(input: JSONObject): JSONObject {
    val rows = JSONArray()
    val devices = input.optJSONArray("devices")
    if (devices != null) {
        for (i in 0 until devices.length()) {
            val entry = devices.optJSONObject(i) ?: continue
            val device = entry.optJSONObject("device") ?: continue
            val name = device.optString("deviceTypeName", "")
            if (name.isEmpty() ||
                name.contains("烘干机") ||
                name.contains("干衣机") ||
                name.contains("洗鞋") ||
                name.contains("吹风")
            ) continue

            rows.put(
                JSONObject()
                    .put("name", name)
                    .put("free", asCount(device.opt("free")) ?: JSONObject.NULL)
                    .put("total", asCount(device.opt("total")) ?: JSONObject.NULL)
                    .put("wait", asCount(device.opt("waitTime")) ?: JSONObject.NULL)
            )
        }
    }
    return JSONObject().put("rows", rows)
}

private fun asCount(value: Any?): Long? {
    if (value == null || value == JSONObject.NULL) return null
    val number = when (value) {
        is Number -> value.toDouble()
        is String -> {
            val text = value.trim()
            if (text.isEmpty()) return null
            text.toDoubleOrNull() ?: return null
        }
        else -> return null
    }
    if (!number.isFinite() || number !in 0.0..Int.MAX_VALUE.toDouble() || number % 1.0 != 0.0) return null
    return number.toLong()
}
