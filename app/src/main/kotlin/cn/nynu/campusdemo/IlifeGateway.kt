package cn.nynu.campusdemo

import org.json.JSONObject

/**
 * 慧生活上游边界：短信登录、设备授权与积分操作的可替换接口。
 *
 * 生产实现是 [IlifeApi]（沿用既有签名、传输和端点）；单元测试用假实现覆盖
 * 会话失效、重复点击、切页后迟到回包和错误处理，不访问真实服务。
 */
internal interface IlifeGateway {
    @Throws(Exception::class)
    fun sendCode(phone: String, captcha: String, seed: String): JSONObject

    @Throws(Exception::class)
    fun login(phone: String, sms: String): JSONObject

    @Throws(Exception::class)
    fun setUseScore(token: String, value: Int): JSONObject

    @Throws(Exception::class)
    fun start(did: String, token: String): JSONObject

    @Throws(Exception::class)
    fun end(did: String, token: String): JSONObject

    @Throws(Exception::class)
    fun missions(token: String): JSONObject

    @Throws(Exception::class)
    fun accScore(token: String): JSONObject

    /** 读取 /acc/view-info 的 data.id；失败时返回空串，与原实现一致。 */
    @Throws(Exception::class)
    fun uidOf(token: String): String

    @Throws(Exception::class)
    fun scoreSend(
        token: String, uid: String, adId: String,
        signIn: Boolean, weekday: Int, score: Int, candidate: Int,
    ): JSONObject

    /** 领分流水；用于跟任务上限对账。 */
    @Throws(Exception::class)
    fun scoreLedger(token: String): JSONObject

    /** 接口返回是否明确指向签名/验签问题。 */
    fun isSignatureFailure(response: JSONObject?): Boolean
}
