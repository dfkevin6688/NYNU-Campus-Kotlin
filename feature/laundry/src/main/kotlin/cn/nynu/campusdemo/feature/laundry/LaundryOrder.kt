package cn.nynu.campusdemo.feature.laundry

import org.json.JSONObject

private val ORDER_STATUS = mapOf(
    10 to "待支付", 17 to "支付确认中", 20 to "已支付，待启动", 21 to "启动中",
    22 to "筒自洁启动中", 24 to "正在投放洗涤剂", 29 to "平台保护中，请查看官方 App",
    30 to "筒自洁中", 35 to "筒自洁完成", 40 to "洗衣中", 50 to "已完成",
    51 to "支付超时", 52 to "启动失败", 53 to "已取消", 54 to "超时未启动",
    60 to "设备故障", 61 to "设备故障"
)

private fun parseStatus(v: Any?): Int? = when (v) {
    is Number -> v.toDouble().let { if (it.isFinite() && it % 1.0 == 0.0) it.toInt() else null }
    is String -> v.toIntOrNull() ?: v.toDoubleOrNull()?.let {
        if (it.isFinite() && it % 1.0 == 0.0) it.toInt() else null
    }
    else -> null
}

private fun parseDouble(v: Any?): Double? = when (v) {
    is Number -> v.toDouble()
    is String -> v.toDoubleOrNull()
    else -> null
}

private fun parseLong(v: Any?): Long? = when (v) {
    is Number -> v.toLong()
    is String -> v.toLongOrNull() ?: v.toDoubleOrNull()?.let {
        if (it.isFinite() && it % 1.0 == 0.0) it.toLong() else null
    }
    else -> null
}

fun laundryOrder(input: JSONObject): JSONObject {
    val status = parseStatus(input.opt("status"))
    val confirmed = input.optBoolean("confirmed", false)
    val label = when {
        confirmed && (status == 10 || status == 17) -> "已支付，等待订单更新"
        status != null && ORDER_STATUS.containsKey(status) -> ORDER_STATUS.getValue(status)
        else -> "订单状态待确认"
    }

    var remainUntil = 0L
    if (status == 40) {
        val seconds = parseDouble(input.opt("remainTime"))
        val now = parseLong(input.opt("now"))
        if (seconds != null && seconds.isFinite() && seconds > 0.0 && now != null && now > 0L) {
            val millis = seconds * 1000.0
            if (millis.isFinite()) {
                val add = millis.toLong()
                if (add > 0L && now <= Long.MAX_VALUE - add) remainUntil = now + add
            }
        }
    }

    val stopCheck = status != null && ORDER_STATUS.containsKey(status) && status != 10 && status != 17
    return JSONObject()
        .put("label", label)
        .put("remainUntil", remainUntil)
        .put("stopCheck", stopCheck)
}

fun activeWasherUntil(orderId: String?, raw: String?): Long {
    if (orderId.isNullOrBlank() || raw.isNullOrBlank()) return 0L
    val summary = runCatching { JSONObject(raw) }.getOrNull() ?: return 0L
    // Only status 40 produces a deadline. A room being occupied says nothing about ownership.
    return if (summary.optString("id") == orderId) summary.optLong("remainUntil") else 0L
}
