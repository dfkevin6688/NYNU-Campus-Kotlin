package cn.nynu.campusdemo.feature.learning

import android.app.Activity
import android.os.SystemClock
import android.widget.FrameLayout
import cn.nynu.campusdemo.AccountSync
import cn.nynu.campusdemo.LearningVault
import cn.nynu.campusdemo.NativeLearningLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** `LearningCredentialStore` ← `LearningVault`（同一个 AES/GCM + Keystore 凭据库，不新增存储）。 */
internal class LearningVaultCredentialStore(
    private val vault: LearningVault,
) : LearningCredentialStore {
    override fun load(): LearningCredentials = learningCredentialsFromStatus(vault.status())
    override fun enableRemember(): Boolean = vault.enableRemember()
    override fun setAutoRenew(enabled: Boolean): Boolean = vault.setAuto(enabled)
    override fun forgetPassword(): Boolean = vault.forgetPassword()
    override fun clear(): Boolean = vault.forget()
}

/**
 * `LearningAuthGateway` ← 现有官方 `AccountSync` + 隐藏官方 WebView/验证面板。
 *
 * 只负责把原生登录页的显式凭据交给官方登录流程，并把官方结果/验证状态回填给模块：
 *  - 超星官方登录页、密码提交、验证码/风控验证、Cookie、验证超时/取消仍由 `AccountSync` 完成；
 *  - 登录使用 catalog scope（只读课程目录/确认登录，不读作业），成功后的 native 缓存标记由
 *    宿主的 `onConnected` 完成；作业读取与合并继续由现有任务同步流程持有；
 *  - 验证面板显示时由宿主隐藏 Compose 覆盖层，让官方可见 WebView 与官方「取消」按钮接管；
 *  - 宿主的 `syncComplete(data, issue, auth)` 经 [learningAccountOutcome] 归类后调用 sink。
 *
 * 线程：`AccountSync`/WebView 回调都在主线程；`start`/`cancel`/`close` 也只在主线程调用。
 * `coroutineScope` 由宿主 Activity 提供（生命周期取消）；`closed` 后不再回调模块。
 */
internal class LearningAccountHost(
    private val activity: Activity,
    private val root: FrameLayout,
    private val scopeKey: () -> String,
    private val options: () -> String,
    private val current: () -> Boolean,
    private val coroutineScope: CoroutineScope,
    private val onVerification: (Boolean) -> Unit,
    private val onProgress: (String) -> Unit,
    private val onConnected: suspend () -> Boolean,
    private val onChanged: () -> Unit,
) : LearningAuthGateway {
    private var reader: AccountSync? = null
    private var closed = false

    override fun start(request: LearningLoginRequest, sink: LearningAuthSink): Boolean {
        if (closed || !current() || reader != null) return false
        val vault = LearningVault(activity.applicationContext)
        val links = NativeLearningLinks.handle(activity.applicationContext, scopeKey())
        val watched = object : LearningAuthSink {
            override fun verification(visible: Boolean) {
                if (closed) return
                sink.verification(visible)
                onChanged()
            }

            override fun complete(outcome: LearningAuthOutcome) {
                if (closed) return
                sink.complete(outcome)
                onChanged()
            }
        }
        var sync: AccountSync? = null
        val host = object : AccountSync.Host {
            override fun learningVault(): LearningVault = vault
            override fun learningWorkUrls() = links
            override fun schoolVault(): LearningVault = error("Not a school sync")
            override fun clearSchoolPassword(): Boolean = false
            override fun syncStage(stage: String) = Unit
            override fun syncStep(detail: String) {
                if (!closed && current()) onProgress(detail)
            }

            override fun syncAuthenticated(identity: JSONObject?) = Unit

            override fun showLearningVerification(visible: Boolean) {
                if (closed || !current()) return
                onVerification(visible)
                watched.verification(visible)
            }

            override fun syncRendererGone(sender: AccountSync, kind: String, message: String) {
                if (closed) return
                reader = null
                onProgress("")
                watched.complete(
                    LearningAuthOutcome.Failed(message.ifBlank { "学习通页面已中断，请重试" }, reauthRequired = false),
                )
            }

            override fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean) {
                if (closed) return
                reader = null
                val outcome = learningAccountOutcome(data, issue, auth)
                if (outcome is LearningAuthOutcome.Success) {
                    onProgress("正在保存登录状态…")
                    coroutineScope.launch {
                        try {
                            onConnected()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 登录凭据已经由官方层确认；缓存标记失败不把登录改判为失败，返回待办后同步仍会重试。
                        }
                        if (!closed) {
                            onProgress("")
                            watched.complete(outcome)
                        }
                    }
                } else {
                    onProgress("")
                    watched.complete(outcome)
                }
            }
        }
        return try {
            check(current())
            val created = AccountSync(
                activity, root, host, "chaoxing",
                request.phone, request.password, SystemClock.elapsedRealtime(),
                options(), request.remember, false,
            )
            sync = created
            reader = created
            created.start()
            true
        } catch (_: Exception) {
            runCatching { sync?.close() }
            reader = null
            onProgress("")
            false
        }
    }

    override fun cancel(): Boolean {
        if (closed) return false
        val sync = reader ?: return false
        return try {
            sync.cancelVerification()
        } catch (_: Exception) {
            false
        }
    }

    /** 关闭/返回时释放官方 WebView；未完成的登录不会被当作成功。 */
    fun close() {
        if (closed) return
        closed = true
        val sync = reader
        reader = null
        onProgress("")
        runCatching { sync?.close() }
    }
}
