package cn.nynu.campusdemo

import org.json.JSONObject

/**
 * 慧生活上游边界：短信登录、设备授权与饮水服务操作的可替换接口。
 *
 * 生产实现是 [IlifeApi]（沿用既有签名、传输和端点）；单元测试用假实现覆盖
 * 会话失效、重复点击、切页后迟到回包和错误处理，不访问真实服务。
 */
internal interface IlifeGateway {
    @Throws(Exception::class)
    fun sendCode(phone: String, captcha: String, seed: String): JSONObject

    @Throws(Exception::class)
    fun login(phone: String, sms: String): JSONObject

    /** 账户级积分抵扣开关：结算时使用账户已有积分，不产生任何领分/刷分请求。 */
    @Throws(Exception::class)
    fun setUseScore(token: String, value: Int): JSONObject

    @Throws(Exception::class)
    fun start(did: String, token: String): JSONObject

    @Throws(Exception::class)
    fun end(did: String, token: String): JSONObject
}
