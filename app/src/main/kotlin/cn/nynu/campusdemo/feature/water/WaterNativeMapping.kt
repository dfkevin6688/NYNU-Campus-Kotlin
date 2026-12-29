package cn.nynu.campusdemo.feature.water

import cn.nynu.campusdemo.core.network.Http
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONObject

/** Bounded HTTPS download for the login captcha image (timeouts + size cap, never cleartext). */
internal fun waterCaptchaBytes(url: String, open: (String, String, Int, Int, Map<String, String?>?) -> java.net.HttpURLConnection =
    { method, target, connectMs, readMs, headers -> Http.openPlain(method, target, connectMs, readMs, headers) },
): ByteArray? {
    if (!url.startsWith("https://")) return null
    return runCatching {
        val connection = open("GET", url, 8_000, 15_000, mapOf("Accept" to "image/*"))
        try {
            if (connection.responseCode !in 200..299) null else Http.bytes(connection, 2 * 1024 * 1024)
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}

/** Pure bill/detail mapping and time formatting extracted from the water controller. */
internal fun waterYuanText(value: Double?, missing: String): String =
    if (value != null) "¥" + String.format(Locale.ROOT, "%.2f", value) else missing

/** Local date-aware bill timestamp (`HH:mm` today, `MM-dd HH:mm` otherwise); empty for non-positive. */
internal fun waterBillTime(millis: Long, nowMillis: Long, zone: ZoneId): String {
    if (millis <= 0L) return ""
    val time = Instant.ofEpochMilli(millis).atZone(zone)
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val pattern = if (time.toLocalDate() == today) "HH:mm" else "MM-dd HH:mm"
    return DateTimeFormatter.ofPattern(pattern).format(time)
}

/** Maps one `/bill/list` row array into display rows (unsorted; caller sorts and attaches volumes). */
internal fun waterBillRows(
    data: JSONObject,
    formatTime: (Long) -> String,
): List<WaterBillRow> {
    val rows = data.optJSONArray("bills") ?: return emptyList()
    val out = ArrayList<WaterBillRow>(rows.length())
    for (i in 0 until rows.length()) {
        val bill = rows.optJSONObject(i) ?: continue
        val payment = bill.opt("payment")?.toString()?.toDoubleOrNull()
        val millis = bill.optLong("time", 0L)
        out += WaterBillRow(
            id = bill.optString("id"),
            amount = waterYuanText(payment, "金额未提供"),
            time = formatTime(millis),
            msg = bill.optString("msg"),
            millis = millis,
            did = bill.optString("did").trim(),
        )
    }
    return out
}

/** Maps one `/bill/view-full` payload into [WaterBillDetail] (payment/discount formatting rules). */
internal fun waterBillDetail(id: String, data: JSONObject, formatTime: (Long) -> String): WaterBillDetail {
    val payment = data.opt("payment")?.toString()?.toDoubleOrNull()
    val discount = data.opt("discount")?.toString()?.toDoubleOrNull()
    return WaterBillDetail(
        id = data.optString("id").ifBlank { id },
        amount = waterYuanText(payment, "未提供"),
        discount = discount?.takeIf { it > 0.0 }?.let { waterYuanText(it, "") } ?: "",
        msg = data.optString("msg"),
        deviceName = data.optString("deviceName"),
        time = formatTime(data.optLong("ctime", 0L)),
    )
}
