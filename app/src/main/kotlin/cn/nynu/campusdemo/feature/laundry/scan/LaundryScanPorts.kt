package cn.nynu.campusdemo.feature.laundry.scan

import org.json.JSONObject

/** 当前 U净 会话的只读事实（订单号/待核对标记/手机号掩码），不携带令牌。 */
internal data class LaundryScanSessionInfo(
    val orderId: String = "",
    val orderPending: Boolean = false,
    val phone: String = "",
)

/** 订单偏好编辑器的窄接口：生产环境委托 SharedPreferences.Editor，离线测试使用内存实现。 */
internal interface LaundryScanOrderEditor {
    fun putString(key: String, value: String): LaundryScanOrderEditor
    fun putInt(key: String, value: Int): LaundryScanOrderEditor
    fun putBoolean(key: String, value: Boolean): LaundryScanOrderEditor
    fun remove(key: String): LaundryScanOrderEditor
    fun removeOrder(): LaundryScanOrderEditor
    fun commit(): Boolean
}

internal interface LaundryScanSessionPort {
    fun revision(): Long
    fun current(expected: Long): Boolean
    fun token(expected: Long): String
    fun session(): LaundryScanSessionInfo
    fun writeOrder(
        expected: Long,
        token: String,
        orderId: String? = null,
        action: (LaundryScanOrderEditor) -> Boolean,
    ): Boolean
}

internal interface LaundryScanPrefsPort {
    fun getString(key: String, def: String): String
    fun saveUsage(account: String, orderId: String)
}

/** 扫码控制器使用的 U净 端点集合；生产实现直接转发 [cn.nynu.campusdemo.UjingApi]。 */
internal interface LaundryScanApiPort {
    fun scan(token: String, qrCode: String): JSONObject
    fun programs(token: String, deviceId: String): JSONObject
    fun createOrder(token: String, body: JSONObject): JSONObject
    fun orderDetail(token: String, orderId: String): JSONObject
    fun alipay(token: String, orderId: String, subject: String, deviceId: String): JSONObject
    fun lastPayStatus(token: String, orderId: String): JSONObject
    fun succeeded(reply: JSONObject): Boolean
}
