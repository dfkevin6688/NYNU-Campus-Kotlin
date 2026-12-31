package cn.nynu.campusdemo.feature.laundry.scan

import cn.nynu.campusdemo.CampusServiceMessages
import org.json.JSONObject

/** 扫码下单/订单面板的纯格式与解析辅助（设备标签、订单标题、错误文案、开关字段）。 */

internal fun laundryScanDeviceLabel(payload: JSONObject): String =
    laundryScanDeviceLabelFrom(payload, payload, "")

internal fun laundryScanDeviceLabelFrom(data: JSONObject, payload: JSONObject, fallback: String): String {
    val store = data.optString("storeName", payload.optString("storeName", "")).trim()
    val deviceNo = data.optString("deviceNo", payload.optString("deviceNo", "")).trim()
    val name = data.optString("deviceName", payload.optString("deviceName", "")).trim()
    val label = listOf(store, deviceNo.ifEmpty { name }).filter { it.isNotEmpty() }.joinToString(" · ")
    return label.ifEmpty { fallback }
}

internal fun laundryScanOrderTitle(payload: JSONObject): String {
    val store = payload.optString("storeName").trim()
    val deviceNo = payload.optString("deviceNo").trim()
    val model = payload.optJSONObject("deviceWashModel")?.optString("workModelName").orEmpty().trim()
    return listOf(store, deviceNo, model).filter { it.isNotEmpty() }.joinToString(" · ")
}

internal fun laundryScanIssue(reply: JSONObject?): String? {
    if (reply == null) return null
    val code = reply.optInt("code", -999)
    val msg = reply.optString("msg")
    val text = CampusServiceMessages.laundry(code, msg)
    return text.ifBlank { null }
}

internal fun laundryScanEnabled(value: Any?): Boolean = when (value) {
    null, JSONObject.NULL -> false
    is Boolean -> value
    is Number -> value.toDouble() != 0.0
    is String -> value == "1" || value.equals("true", ignoreCase = true)
    else -> false
}
