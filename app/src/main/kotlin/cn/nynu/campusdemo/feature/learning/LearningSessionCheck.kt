package cn.nynu.campusdemo.feature.learning

import android.app.Activity
import android.os.SystemClock
import android.widget.FrameLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import kotlin.coroutines.resume
import cn.nynu.campusdemo.AccountSync
import cn.nynu.campusdemo.services

internal data class LearningSessionCheckResult(
    val connected: Boolean,
    val message: String,
    val authRequired: Boolean = false,
)

/**
 * 「刷新登录状态」：用现有官方 `AccountSync` 做一次轻量的学习通会话检查（`learning-cookie`，
 * 只确认能进入课程列表，不读作业）。已有会话有效则直接成功；开启自动续登且已保存密码时由官方流程自动续登；
 * 需要人工验证/重新登录或网络失败时返回失败与提示，不直接改缓存。
 */
internal suspend fun checkLearningSession(
    activity: Activity,
    root: FrameLayout,
    scopeKey: String,
    options: String,
    current: () -> Boolean,
): LearningSessionCheckResult {
    var reader: AccountSync? = null
    val prefs = activity.services()
    val lease = prefs.getString(LEARNING_IDENTITY_LEASE, null)
    if (scopeKey.isBlank() || prefs.getString("scope", null) != scopeKey || learningLoginPending(lease) ||
        lease.isNullOrBlank() || prefs.getString(LEARNING_PRINCIPAL, null).isNullOrBlank())
        return LearningSessionCheckResult(false, "请重新登录以确认当前学习通账号", authRequired = true)
    val vault = LearningVault(activity.applicationContext)
    val links = NativeLearningLinks.handle(activity.applicationContext, scopeKey)
    try {
        return suspendCancellableCoroutine { next ->
            fun finish(result: LearningSessionCheckResult) {
                if (next.isActive) next.resume(result)
            }
            val host = object : AccountSync.Host {
                override fun learningVault() = vault
                override fun learningWorkUrls() = links
                override fun schoolVault(): LearningVault = error("Not a school sync")
                override fun clearSchoolPassword() = false
                override fun syncStage(stage: String) = Unit
                override fun syncStep(detail: String) = Unit
                override fun syncAuthenticated(identity: JSONObject?) = Unit
                override fun showLearningVerification(visible: Boolean) {
                    // 轻量检查不进入官方验证面板：需要人工验证即按未连通处理。
                    if (visible) finish(LearningSessionCheckResult(false, "学习通需要完成安全验证，请重新登录", authRequired = true))
                }
                override fun syncRendererGone(sender: AccountSync, kind: String, message: String) {
                    finish(LearningSessionCheckResult(false, message.ifBlank { "学习通页面已中断，请重试" }))
                }
                override fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean) {
                    val text = issue?.trim().orEmpty()
                    val ok = !auth && text.isEmpty() && data?.optBoolean("session") == true
                    finish(when {
                        ok -> LearningSessionCheckResult(true, "学习通连接正常")
                        text.isNotEmpty() -> LearningSessionCheckResult(false, text, authRequired = auth)
                        auth -> LearningSessionCheckResult(false, "学习通登录状态已失效，请重新登录", authRequired = true)
                        else -> LearningSessionCheckResult(false, "学习通暂未返回登录状态，请稍后重试")
                    })
                }
            }
            check(current())
            val created = AccountSync(activity, root, host, "learning-cookie", "", "",
                SystemClock.elapsedRealtime(), options, false, false)
            reader = created
            created.start()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return LearningSessionCheckResult(false, "暂时无法核对学习通登录状态，请稍后重试")
    } finally {
        runCatching { reader?.close() }
    }
}
