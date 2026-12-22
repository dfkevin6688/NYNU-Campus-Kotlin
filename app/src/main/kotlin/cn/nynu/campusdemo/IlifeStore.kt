@file:Suppress("UseKtx")

package cn.nynu.campusdemo

import android.content.Context
import android.content.SharedPreferences

/**
 * 慧生活自己的会话持久化（仅短信会话；不再保存任何积分任务状态）。
 *
 * 短信会话沿用既有 `LearningVault("ilife")`。旧版本遗留的积分任务偏好
 * （uid / pointsProtocol / pointsFullDay / pointsAt）在初始化时清理，
 * 避免旧版本残留任务状态影响新版本。
 */
internal interface IlifeStore {
    /** 已保存的 (手机号, 会话) 对；调用方读完会把数组元素置空，与原实现一致。 */
    fun readSession(): Array<String?>?

    fun saveSession(phone: String, token: String)

    fun forgetSession()
}

internal class IlifePrefsStore(context: Context, private val vault: LearningVault?) : IlifeStore {
    private val prefs: SharedPreferences = context.getSharedPreferences("ilife", Context.MODE_PRIVATE)

    init {
        // Permanently retired points-earning feature: drop legacy task prefs.
        if (prefs.contains("uid") || prefs.contains("pointsProtocol") ||
            prefs.contains("pointsFullDay") || prefs.contains("pointsAt")) {
            prefs.edit().remove("uid").remove("pointsProtocol")
                .remove("pointsFullDay").remove("pointsAt").apply()
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun readSession(): Array<String?>? = vault?.read()?.let { it as Array<String?> }

    override fun saveSession(phone: String, token: String) {
        vault?.save(phone, token)
    }

    override fun forgetSession() {
        vault?.forget()
    }
}
