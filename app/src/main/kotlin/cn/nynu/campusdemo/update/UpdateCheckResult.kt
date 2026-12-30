package cn.nynu.campusdemo.update

import org.json.JSONObject

internal data class UpdateCheckResult(
    val available: Boolean,
    val targetVersion: String,
    val message: String,
)

/**
 * 把检查更新接口的返回分成四类可区分结果：未发布（404 / published=false）、
 * 已是最新、发现新版本、检查失败可重试。只有拿到可比较的版本号时才提示“已是最新”。
 */
internal fun updateCheckResult(data: JSONObject?, error: String?): UpdateCheckResult {
    if (!error.isNullOrEmpty()) {
        val message = if (error == "upgrade_required") "当前版本过低，请重新安装最新版" else "检查失败，可重试：$error"
        return UpdateCheckResult(false, "", message)
    }
    if (data == null) return UpdateCheckResult(false, "", "检查失败，可重试")
    if (!data.optBoolean("published", true)) return UpdateCheckResult(false, "", "暂未提供版本信息")
    if (!data.optBoolean("available", false)) return UpdateCheckResult(false, "", "当前已是最新版本")
    val version = data.optString("versionName")
    val suffix = if (data.optBoolean("required")) "（建议更新）" else ""
    return UpdateCheckResult(true, version, "发现新版本 $version$suffix")
}
