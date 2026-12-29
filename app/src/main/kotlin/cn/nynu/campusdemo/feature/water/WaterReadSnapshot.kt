package cn.nynu.campusdemo.feature.water

import org.json.JSONArray
import org.json.JSONObject

/** Read-only app response shape; no credentials, payment, devices or official URL handling. */
internal object WaterReadSnapshot {
    @JvmStatic fun device(data: JSONObject?): JSONObject = JSONObject().apply {
        data?.optJSONObject("device")?.let { device ->
            put("name", device.optString("name"))
            put("unit", device.optJSONObject("bm")?.optString("unit").orEmpty())
            device.optJSONObject("addr")?.let { addr ->
                put("address", addr.optString("city") + addr.optString("dist") + " " + addr.optString("detail"))
            }
            device.optJSONObject("gene")?.let { put("status", it.optInt("status", -1)) }
        }
        data?.optJSONObject("wallet")?.let {
            put("cash", finite(it, "olCash"))
            put("gift", finite(it, "ofGift"))
        }
    }

    @JvmStatic fun detail(bill: JSONObject): JSONObject = JSONObject().apply {
        put("id", bill.optString("id"))
        put("payment", finite(bill, "payment"))
        put("discount", finite(bill, "discount"))
        put("msg", bill.optString("msg"))
        put("oid", bill.optString("oid"))
        put("ctime", bill.optLong("ctime", 0L))
        bill.optJSONObject("dev")?.let { device ->
            put("deviceName", device.optString("name"))
            val model = device.optJSONObject("bm")
            put("deviceModel", model?.optString("model").orEmpty())
            put("deviceBrand", model?.optString("brand").orEmpty())
        }
    }

    @JvmStatic fun bills(rows: JSONArray?): JSONObject? {
        if (rows == null) return null
        val output = JSONArray()
        for (i in 0 until minOf(rows.length(), 3)) {
            val bill = rows.optJSONObject(i) ?: return null
            val payment = bill.optDouble("payment")
            val promotions = JSONArray()
            val entries = bill.optJSONArray("promo")
            for (j in 0 until (entries?.length() ?: 0)) {
                val promo = entries?.optJSONObject(j) ?: continue
                val discount = promo.optDouble("discount")
                if (promo.optInt("type") == 4 && discount.isFinite() && discount >= 0) promotions.put(discount)
            }
            output.put(JSONObject().put("id", bill.optString("id").takeUnless { bill.isNull("id") })
                .put("msg", bill.optString("msg", bill.optString("message")))
                .put("did", bill.optString("did", bill.optString("deviceId")))
                .put("payment", if (payment.isFinite() && payment >= 0) payment else JSONObject.NULL)
                .put("scoreDiscount", promotions)
                .put("time", bill.optLong("ctime")))
        }
        return JSONObject().put("bills", output)
    }


    @JvmStatic fun status(data: JSONObject?): JSONObject {
        val device = data?.optJSONObject("device")
        val meter = device?.optJSONObject("gene")
        val reading = meter?.optDouble("out")?.takeIf { it.isFinite() && it >= 0.0 }
        return JSONObject()
            .put("online", whole(device?.opt("status"), 0) ?: JSONObject.NULL)
            .put("running", whole(meter?.opt("status"), 0) ?: JSONObject.NULL)
            .put("out", reading ?: JSONObject.NULL)
            .put("prepay", data?.optBoolean("prepay") == true)
    }

    @JvmStatic fun score(data: JSONObject?): Int? = whole(data?.optJSONObject("accScoreRsp")?.opt("score"), 0)

    private fun whole(value: Any?, minimum: Int): Int? {
        if (value is Int) return value.takeIf { it >= minimum }
        if (value !is Number && value !is String) return null
        val number = value.toString().takeIf { it.length <= 40 }?.toBigDecimalOrNull() ?: return null
        if (number.scale() !in -20..20) return null
        return runCatching { number.intValueExact() }.getOrNull()?.takeIf { it >= minimum }
    }

    private fun finite(value: JSONObject, key: String): Any =
        value.optDouble(key).takeIf(Double::isFinite) ?: JSONObject.NULL
}
