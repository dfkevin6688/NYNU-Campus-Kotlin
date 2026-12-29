package cn.nynu.campusdemo

import java.net.URLEncoder
import org.json.JSONException
import org.json.JSONObject
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.feature.laundry.LaundryAvailability
import cn.nynu.campusdemo.feature.laundry.LaundryCatalogue

/** Existing laundry-service client. Credentials, user consent and payment handoff stay with callers. */
internal object UjingApi {
    const val BASE = "https://phoenix.ujing.online"
    private const val LOGIN_APP = "BO"
    private const val LOGIN_VER = "1.1.0"
    private const val APP = "ZA"
    private const val VER = "2.4.18"

    private fun exchange(path: String, query: Map<String, String>?, token: String?,
                         appCode: String, appVersion: String, body: JSONObject?): JSONObject {
        val headers = linkedMapOf("x-app-code" to appCode, "x-app-version" to appVersion, "Accept" to "application/json")
        if (!token.isNullOrEmpty()) headers["Authorization"] = "Bearer $token"
        val url = BASE + "/api/v1/" + path + UjingResponseBoundary.querySuffix(path, query)
        val connection = Http.open("GET", url, 15_000, 20_000, headers)
        try {
            if (body == null) {
                connection.requestMethod = "GET"
            } else {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            return UjingResponseBoundary.decode(connection.responseCode) { Http.text(connection) }
        } finally {
            connection.disconnect()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun getLogin(path: String, query: Map<String, String>?): JSONObject =
        exchange(path, query, "", LOGIN_APP, LOGIN_VER, null)

    @JvmStatic
    @Throws(Exception::class)
    fun postLogin(path: String, body: JSONObject): JSONObject =
        exchange(path, null, "", LOGIN_APP, LOGIN_VER, body)

    @JvmStatic
    @Throws(Exception::class)
    fun getBus(path: String, query: Map<String, String>?, token: String?): JSONObject =
        exchange(path, query, token, APP, VER, null)

    @JvmStatic
    @Throws(Exception::class)
    fun postBus(path: String, body: JSONObject, token: String?): JSONObject =
        exchange(path, null, token, APP, VER, body)

    @JvmStatic
    @Throws(Exception::class)
    fun sendCaptcha(mobile: String): JSONObject =
        getLogin("v1/captcha", linkedMapOf("mobile" to mobile, "type" to "1"))

    @JvmStatic
    @Throws(Exception::class)
    fun login(mobile: String, captcha: String): JSONObject =
        postLogin("login", JSONObject().put("mobile", mobile).put("captcha", captcha))

    @JvmStatic
    @Throws(Exception::class)
    fun scan(token: String, qrCode: String): JSONObject =
        postBus("devices/scanWasherCode", JSONObject().put("qrCode", qrCode), token)

    @JvmStatic
    @Throws(Exception::class)
    fun programs(token: String, deviceId: String): JSONObject =
        getBus("app/washer/devices/program/info", mapOf("deviceId" to deviceId), token)

    @JvmStatic
    @Throws(Exception::class)
    fun buildingStores(token: String, keyword: String?): JSONObject =
        nearbyStores(token, "32.9778", "112.4871", "2000", keyword)

    @JvmStatic
    @Throws(Exception::class)
    fun eastNearbyStores(token: String): JSONObject =
        nearbyStores(token, "32.97221", "112.48954", "450", null)

    private fun nearbyStores(token: String, lat: String, longitude: String, scope: String, keyword: String?): JSONObject =
        getBus("stores/near", LaundryCatalogue.nearbyQuery(lat, longitude, scope, keyword), token)

    @JvmStatic
    @Throws(Exception::class)
    fun storeAvailability(token: String, storeId: String, deviceTypeId: Int, keyword: String?): JSONObject =
        LaundryAvailability.storeAvailability(token, storeId, deviceTypeId, keyword)

    @JvmStatic
    @Throws(Exception::class)
    fun orderDetail(token: String, orderId: String): JSONObject =
        getBus("orders/$orderId/detail", mapOf("additional" to "price"), token)

    @JvmStatic
    @Throws(Exception::class)
    fun createOrder(token: String, body: JSONObject): JSONObject = postBus("orders/create", body, token)

    @JvmStatic
    @Throws(Exception::class)
    fun alipay(token: String, orderId: String, subjectId: String, deviceId: String): JSONObject {
        val query = linkedMapOf("orderId" to orderId, "serviceSubjectId" to subjectId, "deviceId" to deviceId)
        val methods = getBus("payment/methods", query, token)
        return UjingResponseBoundary.paymentArguments(methods, orderId) { args ->
            getBus("payment/arguments", args, token)
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun lastPayStatus(token: String, orderId: String): JSONObject =
        getBus("app/payment/$orderId/lastPayStatus", null, token)

    @JvmStatic
    fun succeeded(result: JSONObject): Boolean = UjingResponseBoundary.succeeded(result)
}

internal object UjingResponseBoundary {
    fun querySuffix(path: String, query: Map<String, String>?): String {
        if (query.isNullOrEmpty()) return ""
        return query.entries.joinToString(separator = "&", prefix = if (path.contains('?')) "&" else "?") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }
    }

    fun decode(status: Int, body: () -> String): JSONObject {
        if (status == 401 || status in 300..399) return JSONObject().put("code", status)
        val raw = body()
        val malformed = if (status >= 400) status else -999
        if (raw.isEmpty()) return JSONObject().put("code", malformed)
        val result = try { JSONObject(raw) }
        catch (_: JSONException) { return JSONObject().put("code", malformed) }
        if (status >= 400 && (succeeded(result) || !result.has("code"))) result.put("code", status)
        return result
    }

    fun paymentArguments(methods: JSONObject, orderId: String,
                         lookup: (Map<String, String>) -> JSONObject): JSONObject {
        if (!succeeded(methods)) return methods
        val channels = methods.optJSONObject("data")?.optJSONArray("channels")
        var fallback: JSONObject? = null
        for (i in 0 until (channels?.length() ?: 0)) {
            val option = channels?.optJSONObject(i) ?: continue
            if (option.isNull("branchType")) continue
            val channel = option.optString("channel")
            if (channel != "alipayF2F" && channel != "alipay") continue
            val args = linkedMapOf(
                "orderId" to orderId, "channel" to channel, "branchType" to option.optString("branchType"),
                "couponId" to "", "isUseRedPacket" to "false", "redPacketId" to "0",
                "alipayF2FNoAds" to "false", "jumpToAliMini" to "false", "payVersion" to "1"
            )
            val result = lookup(args)
            if (!succeeded(result)) {
                if (result.optInt("code", -999) == 401) return result
                continue
            }
            val data = result.optJSONObject("data") ?: continue
            val info = data.optJSONObject("payInfo") ?: data
            val url = info.optString("url")
            val orderInfo = info.optString("orderInfo")
            val queryPay = data.optBoolean("skipPay", false) || data.optBoolean("jumpToQuery", false)
            if (url.isNotEmpty() || queryPay) {
                data.put("channel", channel)
                return result
            }
            if (orderInfo.isNotEmpty() && fallback == null) {
                data.put("channel", channel)
                data.put("hasOrderInfo", true)
                fallback = result
            }
        }
        return fallback ?: JSONObject().put("code", -998).put("msg", "此订单没有可拉起的支付宝渠道")
    }

    fun succeeded(result: JSONObject): Boolean {
        val code = result.optInt("code", -999)
        return code == 0 || code == 200
    }
}
