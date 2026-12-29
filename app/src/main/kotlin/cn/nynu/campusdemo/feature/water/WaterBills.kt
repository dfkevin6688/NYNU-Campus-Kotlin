package cn.nynu.campusdemo.feature.water

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal fun waterBills(input: JSONObject): JSONObject {
    val rows = JSONArray()
    val bills = input.opt("bills")
    if (bills is JSONArray) {
        for (i in 0 until bills.length()) {
            val bill = bills.opt(i)
            if (bill !is JSONObject) continue
            val discount = discount(bill)
            val payment = number(bill.opt("payment"))
            rows.put(JSONObject().apply {
                put("index", i)
                put("did", text(bill.opt("did")))
                put("location", location(bill))
                put("time", time(bill.opt("time")))
                put("payment", money(payment))
                put("discount", money(discount))
                put("tag", tag(payment, discount))
            })
        }
    }
    return JSONObject().put("rows", rows)
}

private fun number(v: Any?): Double? {
    if (v == null || v == JSONObject.NULL) return null
    val d = when {
        v is Number -> v.toDouble()
        v is String -> v.trim().toDoubleOrNull()
        else -> null
    } ?: return null
    if (!d.isFinite() || d < 0.0) return null
    return if (d == 0.0) 0.0 else d
}

private fun time(v: Any?): Long {
    val d = number(v) ?: return 0L
    if (d <= 0.0) return 0L
    return if (d < 1e11) (d * 1000.0).toLong() else d.toLong()
}

private fun money(d: Double?): String =
    if (d == null) "未提供" else String.format(Locale.US, "¥%.2f", d)

private fun discount(bill: JSONObject): Double? {
    val arr = bill.opt("scoreDiscount")
    if (arr !is JSONArray) return null
    var sum = 0.0
    for (i in 0 until arr.length()) number(arr.opt(i))?.let { sum += it }
    return sum
}

private fun location(bill: JSONObject): String {
    val v = bill.opt("msg")
    val msg = if (v == null || v == JSONObject.NULL) "" else v.toString()
    return Regex("""水控\s*[/／]\s*直饮机设备[（(]([^()（）]{1,60})[）)]""")
        .find(msg)?.groupValues?.getOrNull(1)?.trim() ?: ""
}

private fun text(v: Any?): String =
    if (v == null || v == JSONObject.NULL) "" else v.toString()

private fun tag(payment: Double?, discount: Double?): String = when {
    discount == null || discount <= 0.0 -> ""
    payment != null && payment == 0.0 -> "纯积分"
    else -> "积分抵扣 ${money(discount)}"
}
