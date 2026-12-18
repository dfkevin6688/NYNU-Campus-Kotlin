@file:Suppress("UseKtx")

package cn.nynu.campusdemo

import android.content.Context
import android.content.SharedPreferences

/**
 * 慧生活自己的会话与积分持久化。
 *
 * 短信会话沿用既有 `LearningVault("ilife")`；积分状态沿用既有 `SharedPreferences("ilife")`，
 * 键名（uid / pointsProtocol / pointsFullDay / pointsAt）保持不变。
 */
internal interface IlifeStore {
    /** 已保存的 (手机号, 会话) 对；调用方读完会把数组元素置空，与原实现一致。 */
    fun readSession(): Array<String?>?

    fun saveSession(phone: String, token: String)

    fun forgetSession()

    fun uid(): String

    fun saveUid(uid: String)

    fun pointsProtocol(): Int

    fun savePointsProtocol(candidate: Int)

    fun pointsFullDay(): String

    fun savePointsFullDay(day: String)

    fun pointsAt(): Long

    fun savePointsAt(millis: Long)
}

internal class IlifePrefsStore(context: Context, private val vault: LearningVault?) : IlifeStore {
    private val prefs: SharedPreferences = context.getSharedPreferences("ilife", Context.MODE_PRIVATE)

    @Suppress("UNCHECKED_CAST")
    override fun readSession(): Array<String?>? = vault?.read()?.let { it as Array<String?> }

    override fun saveSession(phone: String, token: String) {
        vault?.save(phone, token)
    }

    override fun forgetSession() {
        vault?.forget()
    }

    override fun uid(): String = prefs.getString("uid", "") ?: ""

    override fun saveUid(uid: String) {
        prefs.edit().putString("uid", uid).apply()
    }

    override fun pointsProtocol(): Int = prefs.getInt("pointsProtocol", 0)

    override fun savePointsProtocol(candidate: Int) {
        prefs.edit().putInt("pointsProtocol", candidate).apply()
    }

    override fun pointsFullDay(): String = prefs.getString("pointsFullDay", "") ?: ""

    override fun savePointsFullDay(day: String) {
        prefs.edit().putString("pointsFullDay", day).apply()
    }

    override fun pointsAt(): Long = prefs.getLong("pointsAt", 0L)

    override fun savePointsAt(millis: Long) {
        prefs.edit().putLong("pointsAt", millis).apply()
    }
}
