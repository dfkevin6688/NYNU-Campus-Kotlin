package cn.nynu.campusdemo.feature.learning

import android.app.Activity
import android.os.SystemClock
import android.widget.FrameLayout
import cn.nynu.campusdemo.AccountSync
import cn.nynu.campusdemo.LearningLoginCredentialGate
import cn.nynu.campusdemo.LearningVault
import cn.nynu.campusdemo.CampusWidget
import cn.nynu.campusdemo.appLearningReads
import cn.nynu.campusdemo.beginLearningLogin
import cn.nynu.campusdemo.finishLearningLogin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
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

/** Login coordinator bridge to the same learning vault; never exposes the password. */
internal class LearningVaultLoginCredentialGate(
    private val vault: LearningVault,
) : LearningLoginCredentialGate {
    override fun savedOwner(): String? = vault.readOwner()
    override fun forgetSaved(): Boolean = vault.forget()
    override fun disableAutoRenew(): Boolean = vault.setAuto(false)
}

/**
 * `LearningAuthGateway` ← 现有官方 `AccountSync` + 隐藏官方 WebView/验证面板。
 *
 * 只负责把原生登录页的显式凭据交给官方登录流程，并把官方结果/验证状态回填给模块：
 *  - 超星官方登录页、密码提交、验证码/风控验证、Cookie、验证超时/取消仍由 `AccountSync` 完成；
 *  - 登录只确认官方课程目录，并在切换会话前隐藏旧缓存和作业组件；作业仍由任务同步读取。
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
    private val onChanged: () -> Unit,
) : LearningAuthGateway {
    private var reader: AccountSync? = null
    private var closed = false

    private var loginJob: Job? = null

    override fun start(request: LearningLoginRequest, sink: LearningAuthSink): Boolean {
        if (closed || !current() || loginJob?.isActive == true) return false
        loginJob = coroutineScope.launch {
            try {
                appLearningReads.manual {
                    if (closed || !current()) return@manual
                    val lease = withContext(Dispatchers.IO) { activity.beginLearningLogin(scopeKey()) }
                    checkNotNull(lease)
                    check(CampusWidget.revokeSensitiveViews(activity, homeworkOnly = true))
                    if (closed || !current()) return@manual
                    val vault = LearningVault(activity.applicationContext)
                    val outcome = authenticate(request, sink, vault)
                    val settled = if (outcome is LearningAuthOutcome.Success) {
                        onProgress("正在保存登录状态…")
                        if (withContext(Dispatchers.IO) {
                                activity.finishLearningLogin(lease, request.phone, request.remember,
                                    LearningVaultLoginCredentialGate(vault))
                            }
                        ) outcome
                        else LearningAuthOutcome.Failed("登录状态未能安全保存，请重新登录", reauthRequired = true)
                    } else outcome
                    complete(sink, settled)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                complete(sink, LearningAuthOutcome.Failed("未能安全切换学习通账号，请重试", reauthRequired = true))
            }
        }
        return true
    }

    private fun complete(sink: LearningAuthSink, result: LearningAuthOutcome) {
        if (closed || !current()) return
        onProgress("")
        sink.complete(result)
        onChanged()
    }

    private suspend fun authenticate(
        request: LearningLoginRequest,
        sink: LearningAuthSink,
        vault: LearningVault,
    ): LearningAuthOutcome {
        val result = CompletableDeferred<LearningAuthOutcome>()
        val host = object : AccountSync.Host {
            override fun learningVault(): LearningVault = vault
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
                sink.verification(visible)
                onChanged()
            }

            override fun syncRendererGone(sender: AccountSync, kind: String, message: String) {
                result.complete(LearningAuthOutcome.Failed(
                    message.ifBlank { "学习通页面已中断，请重试" }, reauthRequired = false))
            }

            override fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean) {
                result.complete(learningAccountOutcome(data, issue, auth))
            }
        }
        val sync = AccountSync(activity, root, host, "chaoxing", request.phone, request.password,
            SystemClock.elapsedRealtime(), options(), request.remember, false)
        reader = sync
        try {
            sync.start()
            return result.await()
        } finally {
            if (reader === sync) reader = null
            sync.close()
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
        loginJob?.cancel()
        val sync = reader
        reader = null
        onProgress("")
        runCatching { sync?.close() }
    }
}
