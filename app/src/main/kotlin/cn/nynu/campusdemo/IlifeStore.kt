@file:Suppress("UseKtx")

package cn.nynu.campusdemo

import android.content.Context
import android.content.SharedPreferences
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.identityPrefs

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

    fun sessionRevision(): Long
    fun saveSession(phone: String, token: String, expected: Long): Boolean
    fun forgetSession(expected: Long): Boolean
}

internal class IlifePrefsStore(context: Context, private val vault: LearningVault?) : IlifeStore {
    private val app = context.applicationContext
    private val revision = NativeExit.gate.revision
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

    override fun sessionRevision(): Long = vault?.revision() ?: -1L

    // Clear the old projections durably before changing credentials. A process death between
    // these writes can lose a summary, but cannot attach that summary to a different session.
    private fun changeSession(expected: Long, action: (LearningVault) -> Boolean): Boolean =
        NativeExit.gate.use(revision, { app.identityPrefs().getBoolean("pendingLogout", false) }, false) {
            val active = vault ?: return@use false
            if (active.revision() != expected) return@use false
            val cleared = app.services().edit()
                .remove("waterBillIssue").remove("waterToday").remove("waterCost")
                .remove("waterPours").remove("waterEstimatedPours").commit()
            cleared && action(active)
        }

    override fun saveSession(phone: String, token: String, expected: Long) =
        changeSession(expected) { it.save(phone, token) }

    override fun forgetSession(expected: Long) = changeSession(expected) { it.forget() }
}
