package cn.nynu.campusdemo

import org.json.JSONObject

/** Only the existing library read receipts shown inside the app; no login or action is initiated. */
internal object HostLibraryReadReply {
    @JvmStatic
    fun silentRead(id: String, data: JSONObject?, issue: String?): String {
        // Compatibility script distinguishes a null success error from a String.
        val rendered = if (data != null) "$data,null" else {
            val message = when (issue) {
                "login" -> "图书馆自动登录失败，请确认「我的」里保存的校园账号密码"
                "captcha" -> "学校登录需要验证码，请手动完成一次"
                "timeout" -> "图书馆响应超时，请稍后重试"
                "network" -> "无法连接图书馆，请检查网络"
                "blocked" -> "登录跳转被安全策略拦下，请稍后重试"
                else -> "未能读取馆藏数据，请稍后重试"
            }
            "null,${JSONObject.quote(message)}"
        }
        return "window.libraryPersonalResult?.(${JSONObject.quote(id)},$rendered)"
    }
}
