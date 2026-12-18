package cn.nynu.campusdemo

import java.net.HttpURLConnection
import java.security.MessageDigest
import org.json.JSONObject

/**
 * 慧生活798 的直饮水接口。
 *
 * 只做三件事：短信登录、设备授权、查询状态与账单。
 * 出水和结算必须在饮水机上手动完成，这里不做任何自动放水。
 *
 * 签名（登录盐、领分候选协议、30 秒时间桶）沿用既有实现原样迁入本文件；
 * 现有资料里没有服务方公开的接口规范或 SDK，本轮没有重建或猜测任何签名、认证规则。
 */
internal object IlifeApi : IlifeGateway {
    const val BASE = "https://i.ilife798.com/api/v1"
    private const val UA = "Android_ilife798_3.1.9"
    private const val VERSION = "3.1.9"
    private const val SALT = "AbCdEfGhIjKlMnOpQrStUvWxYz12345"

    /** 旧版 10 秒通用签名盐；作为领分签名回退候选。 */
    private const val LEGACY_SCORE_SALT = "aslkdvcniu34h9tgufh278wv2"

    /** 服务端 Date 头与本地时钟的差值，用于 App 端 30 秒签名桶。 */
    @Volatile
    private var serverOffsetMillis = 0L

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
        val date = connection.date
        if (date > 0) serverOffsetMillis = date - System.currentTimeMillis()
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

    @Throws(Exception::class)
    override fun missions(token: String): JSONObject = get("/acc/score/mission-lst", null, token)

    @Throws(Exception::class)
    override fun accScore(token: String): JSONObject = get("/acc/score/acc-score", null, token)

    /** uid：/acc/view-info 的 data.id，App 登录与领分都用这个值。 */
    override fun uidOf(token: String): String = try {
        val reply = get("/acc/view-info", null, token)
        reply.optJSONObject("data")?.optString("id") ?: ""
    } catch (_: Exception) {
        ""
    }

    @Throws(Exception::class)
    override fun scoreLedger(token: String): JSONObject = IlifeReadApi.live.scoreLedger(token)

    private fun tail(value: String?): String {
        if (value == null) return ""
        return if (value.length <= 8) value else value.substring(value.length - 8)
    }

    /**
     * 领一次分。
     *
     * 0：App 3.1.9，30 秒时间桶，盐与 App 登录相同，s=1（life-798 v5.5.0 的实现）。
     * 1：App 3.1.9，30 秒时间桶，指南里的旧领分盐，s=1。
     * 2：旧版 10 秒时间桶，旧领分盐，s=0（指南原文）。
     *
     * 只有验签失败才切换候选；业务错误不重试。
     */
    @Throws(Exception::class)
    override fun scoreSend(
        token: String, uid: String, adId: String,
        signIn: Boolean, weekday: Int, score: Int, candidate: Int,
    ): JSONObject {
        val query = LinkedHashMap<String, String>()
        query["sign"] = scoreSign(candidate, adId, token, uid)
        query["s"] = if (candidate == 2) "0" else "1"
        val body = JSONObject().put("adId", adId).put("addScore", score)
        if (signIn) {
            // 现行 App 签到不带 type；旧版 10 秒协议按指南带 type=101。
            if (candidate == 2) body.put("type", 101)
            body.put("weekday", weekday).put("addScoreType", 1)
        } else {
            body.put("type", 101)
            body.put("addScoreType", if ("1705776998" == adId) 2 else 4)
        }
        return post("/acc/score/score-send", query, body, token)
    }

    /** 接口返回是否明确指向签名/验签问题。 */
    override fun isSignatureFailure(response: JSONObject?): Boolean {
        if (response == null) return false
        val message = response.optString("msg", "")
        return message.contains("验签") || message.contains("签名")
    }

    private fun scoreSign(candidate: Int, adId: String, token: String, uid: String): String {
        val now = System.currentTimeMillis() + serverOffsetMillis
        val bucketSeconds = if (candidate == 2) 10 else 30
        val n = bucketSeconds * (now / (bucketSeconds * 1000L))
        val salt = if (candidate == 0) SALT else LEGACY_SCORE_SALT
        return md5(adId + n + tail(token) + tail(uid) + salt)
    }
}
