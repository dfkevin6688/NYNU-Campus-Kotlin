package cn.nynu.campusdemo.feature.water

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.core.model.campusZone

private val waterBillClock = DateTimeFormatter.ofPattern("yyyy/M/d HH:mm:ss", Locale.ROOT).withZone(campusZone)

private fun billNumber(raw: Any?): Double? {
    val value = when (raw) {
        is Number -> raw.toDouble()
        is String -> raw.trim().toDoubleOrNull()
        else -> null
    } ?: return null
    return value.takeIf { it.isFinite() && it >= 0.0 }
}

private fun billAmount(raw: Any?) = billNumber(raw)?.takeIf { it <= 1_000_000_000.0 }
private fun fixedBillNumber(value: Double) =
    BigDecimal(value).setScale(2, RoundingMode.HALF_UP).toPlainString()
private fun billMoney(value: Double?) = value?.let { "¥" + fixedBillNumber(it) } ?: "未提供"

private fun waterBillTime(raw: Any?): String {
    val stamp = billNumber(raw)?.takeIf { it > 0.0 } ?: return "时间未提供"
    val millis = if (stamp < 1e11) stamp * 1000 else stamp
    if (millis > 8_640_000_000_000_000.0) return "时间未提供"
    return waterBillClock.format(Instant.ofEpochMilli(millis.toLong()))
}

private fun billText(raw: Any?): String = (raw as? String)?.trim()?.take(180).orEmpty()
private fun waterBillDiscount(parts: JSONArray?): Double? {
    if (parts == null || parts.length() !in 1..200) return null
    var amount = 0.0
    var accepted = false
    for (i in 0 until parts.length()) {
        val entry = billAmount(parts.opt(i)) ?: continue
        accepted = true
        amount += entry
    }
    return if (accepted) billAmount(amount) else null
}

internal fun waterBillDetail(input: JSONObject): JSONObject? {
    val bill = input.optJSONObject("bill") ?: return null
    val detail = input.optJSONObject("detail")
    val date = waterBillTime(bill.opt("time"))
    val location = billText(bill.opt("location"))
    val liters = billNumber(input.opt("liters"))?.takeIf { it <= 1000.0 }
        ?.let { fixedBillNumber(it) + " L" } ?: "本机未记录"
    val rows = JSONArray()
    fun add(label: String, value: String) { rows.put(JSONObject().put("label", label).put("value", value)) }
    if (detail != null) {
        val paid = billAmount(detail.opt("payment"))
        val discount = billAmount(detail.opt("discount"))
        val original = if (paid != null && discount != null) billAmount(paid + discount) else null
        val name = billText(detail.opt("deviceName")).ifBlank { location.ifBlank { "未提供" } }
        val model = listOf(detail.opt("brand"), detail.opt("model")).map(::billText)
            .filter(String::isNotEmpty).joinToString(" ").ifBlank { "未提供" }
        add("时间", date)
        add("设备", name)
        add("型号", model)
        add("本次接水量", liters)
        add("原价", billMoney(original))
        add("优惠", billMoney(discount))
        add("实付", billMoney(paid))
        billText(detail.opt("reference")).takeIf(String::isNotEmpty)?.let { add("支付单号", it) }
    } else {
        val paid = billAmount(bill.opt("payment"))
        val discount = waterBillDiscount(bill.optJSONArray("scoreDiscount"))
        val original = if (paid != null && discount != null) billAmount(paid + discount) else null
        add("账单时间", date)
        add("设备位置", location.ifBlank { "未提供" })
        add("本次接水量", liters)
        add("原价", original?.let(::billMoney) ?: "明细暂未提供")
        add("积分抵扣", billMoney(discount))
        add("账单实付", billMoney(paid))
    }
    val note = when {
        detail != null -> "金额以支付记录为准。"
        input.optBoolean("failed") -> "未能读取详情，显示已有账单记录。"
        else -> "扣款金额以支付记录为准。"
    }
    return JSONObject().put("rows", rows).put("note", note)
}
