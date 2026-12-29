package cn.nynu.campusdemo

import java.net.HttpURLConnection
import java.security.MessageDigest
import org.json.JSONObject
import cn.nynu.campusdemo.core.network.Http

/**
 * 慧生活798 的直饮水接口。
 *
 * 只做三件事：短信登录、设备授权、查询状态与账单。
 * 出水和结算必须在饮水机上手动完成，这里不做任何自动放水。
 * 刷积分/领分接口（/acc/score/score-send、/acc/score/acc-score、/acc/score/score-lst、
 * /acc/view-info）已永久移除；正常积分余额查询由 [IlifeReadApi] 负责。
 */
internal object IlifeApi : IlifeGateway {
    const val BASE = "https://i.ilife798.com/api/v1"
    private const val UA = "Android_ilife798_3.1.9"
    private const val VERSION = "3.1.9"
    private const val SALT = "AbCdEfGhIjKlMnOpQrStUvWxYz12345"

    fun md5(text: String): String = digest("MD5", text)

    private fun digest(algorithm: String, text: String): String = try {
        val bytes = MessageDigest.getInstance(algorithm).digest(text.toByteArray(Charsets.UTF_8))
        buildString(bytes.size * 2) {
            for (byte in bytes) {
                val value = byte.toInt() and 0xff
                append("0123456789abcdef"[value ushr 4])
                append("0123456789abcdef"[value and 0x0f])
            }
        }
    } catch (_: Exception) {
        ""
    }

    /** 登录签名：md5("authCode=<短信码>&un=<手机号><盐>") */
    fun loginSign(phone: String, sms: String): String =
        md5("authCode=" + sms + "&un=" + phone + SALT)

    @Throws(Exception::class)
    private fun open(path: String, query: Map<String, String>?, token: String): HttpURLConnection {
        val url = StringBuilder(BASE).append(path).append(IlifeStandardHttp.querySuffix(path, query))
        val headers = LinkedHashMap<String, String>()
        headers["user-agent"] = UA
        headers["VersionCode"] = VERSION
        headers["ApplicationType"] = "1,1"
        headers["Accept"] = "application/json"
        headers["Accept-Language"] = "zh-Hans-CN;q=1"
        if (token.isNotEmpty()) headers["Authorization"] = token
        return Http.open("GET", url.toString(), 15000, 20000, headers)
    }

    @Throws(Exception::class)
    private fun read(connection: HttpURLConnection): JSONObject {
        connection.responseCode
        return IlifeJsonEnvelope.decode(Http.text(connection))
    }

    @Throws(Exception::class)
    fun get(path: String, query: Map<String, String>?, token: String): JSONObject {
        val connection = open(path, query, token)
        return IlifeStandardHttp.receive(connection) { it -> read(it) }
    }

    @Throws(Exception::class)
    fun post(path: String, query: Map<String, String>?, body: JSONObject, token: String): JSONObject {
        val connection = open(path, query, token)
        return IlifeStandardHttp.sendJson(connection, body) { it -> read(it) }
    }

    // ---- 具体接口 ----

    @Throws(Exception::class)
    override fun sendCode(phone: String, captcha: String, seed: String): JSONObject {
        val body = JSONObject().put("un", phone).put("authCode", captcha).put("s", seed.toDouble())
        return post("/acc/login/code", null, body, "")
    }

    @Throws(Exception::class)
    override fun login(phone: String, sms: String): JSONObject {
        val query = LinkedHashMap<String, String>()
        query["sign"] = loginSign(phone, sms)
        val body = JSONObject().put("un", phone).put("authCode", sms)
        return post("/acc/login", query, body, "")
    }

    fun captchaUrl(seed: String, ts: Long): String =
        BASE + "/captcha/?s=" + seed + "&r=" + ts

    /** 账户级积分抵扣开关：结算时优先扣积分。 */
    @Throws(Exception::class)
    override fun setUseScore(token: String, value: Int): JSONObject {
        val body = JSONObject().put("useScore", value)
        return post("/acc/upt", null, body, token)
    }

    @Throws(Exception::class)
    override fun start(did: String, token: String): JSONObject {
        val query = LinkedHashMap<String, String>()
        query["did"] = did
        query["upgrade"] = "true"
        query["ptype"] = "91"
        query["rcp"] = "false"
        return get("/dev/start", query, token)
    }

    @Throws(Exception::class)
    override fun end(did: String, token: String): JSONObject {
        val query = LinkedHashMap<String, String>()
        query["did"] = did
        query["rcp"] = "false"
        return get("/dev/end", query, token)
    }
}
