package cn.nynu.campusdemo.feature.laundry

import org.json.JSONObject

internal fun laundryStatus(input: JSONObject): JSONObject {
    val status = when {
        isStopped(input.opt("stopped")) -> "已停用"
        reasonContains(input.opt("reason"), "不在使用时间") -> "暂停开放"
        else -> {
            val reason = input.opt("reason") as? String ?: ""
            val occupied = Regex("(?:设备|机器|洗衣机)(?:正在)?(?:使用中|运行中)|^洗衣中$").containsMatchIn(reason)
            val free = if (enabled(input.opt("createOrderEnabled")) && !truthy(input.opt("existingOrder"))) {
                1
            } else if (occupied) {
                0
            } else {
                null
            }
            washerStatus(free)
        }
    }
    return JSONObject().put("status", status)
}

private fun isStopped(value: Any?): Boolean = enabled(value)

private fun enabled(value: Any?): Boolean = when (value) {
    is Boolean -> value
    is Number -> value.toDouble() == 1.0
    is String -> value == "1" || value == "true"
    else -> false
}

private fun truthy(value: Any?): Boolean {
    if (value == null || value == JSONObject.NULL) return false
    return when (value) {
        is Boolean -> value
        is Number -> {
            val d = value.toDouble()
            !d.isNaN() && d != 0.0
        }
        is String -> value.isNotEmpty()
        else -> true
    }
}

private fun washerStatus(free: Int?): String = when (free) {
    1 -> "空闲"
    0 -> "占用"
    else -> "状态待确认"
}

private fun reasonContains(value: Any?, text: String): Boolean =
    value is String && value.contains(text)

/** Decode the already-authorized read-only reply before it reaches browser state. */
internal object LaundryWasherSnapshot {
    private val deviceIdPattern = Regex("[A-Za-z0-9_-]{1,128}")

    @JvmStatic fun from(payload: JSONObject, hasOrder: Boolean): JSONObject? {
        val id = when (val raw = payload.opt("deviceId")) {
            is String, is Number -> raw.toString()
            else -> return null
        }
        if (!deviceIdPattern.matches(id)) return null

        val projection = JSONObject().put("reason", payload.opt("reason") as? String)
            .put("createOrderEnabled", payload.opt("createOrderEnabled"))
            .put("existingOrder", hasOrder)
        return JSONObject().put("deviceId", id).put("hasOrder", hasOrder)
            .put("status", laundryStatus(projection).getString("status"))
    }
}

