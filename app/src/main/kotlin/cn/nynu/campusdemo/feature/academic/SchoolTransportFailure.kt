package cn.nynu.campusdemo.feature.academic

internal data class SchoolTransportFailure(val origin: String?, val http: Int = 0, val timeout: Boolean = false) {
    /** Present coarse phase only. Never echo URLs, query parameters or upstream body. */
    fun message(): String {
        val where = when (origin) {
            "authserver.nynu.edu.cn" -> "学校统一认证"
            "vpn.nynu.edu.cn" -> "学校 VPN 入口"
            "ehall.nynu.edu.cn" -> "学校门户"
            "nysyjw.nynu.edu.cn" -> "教务系统"
            else -> "学校页面"
        }
        return when {
            http == 403 -> "$where 拒绝了本次访问（HTTP 403）。这不能确认密码错误。"
            http == 401 -> "$where 未接受当前会话（HTTP 401），请检查登录状态。"
            http == 429 -> "$where 请求过于频繁（HTTP 429），请稍后再试。"
            http in 500..599 -> "$where 暂时异常（HTTP $http），请稍后再试。"
            http in 400..499 -> "$where 加载失败（HTTP $http），请稍后再试。"
            timeout -> "等待$where 响应超时，可保留本地记录并稍后重试。"
            else -> "未能连接$where，请检查网络后重试。"
        }
    }
}

internal fun schoolSyncMessage(dataPresent: Boolean, issue: String?, auth: Boolean, transport: SchoolTransportFailure?): String = when {
    dataPresent -> ""
    issue == "校园账号或密码有误，请重新输入" -> "校园账号或密码有误，请重新输入。"
    issue.orEmpty().contains("无法核对") -> "教务页未能确认学号，请重新登录。"
    issue == "官方登录页需要手动确认，已停止自动续登" ->
        "学校要求手动验证，请在「我的」登录后再试。"
    issue == "请先在「我的」登录一次校园账号" || issue == "请登录账号" ->
        "未能使用已保存的校园登录，请在「我的」登录后再试。"
    auth -> "学校会话不可用，请重新登录。"
    transport != null -> transport.message()
    issue.orEmpty().contains("校历") -> "当前学期缺少对应校历。"
    issue.orEmpty().contains("未返回有效排课") -> "教务系统未返回有效排课。"
    issue.orEmpty().contains("认证未完成") -> "认证未完成，请检查学校验证要求后重试。"
    else -> "同步未完成，请检查网络后重试。"
}
