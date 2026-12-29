package cn.nynu.campusdemo.feature.learning

import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import cn.nynu.campusdemo.feature.learning.LearningAccountHost
import cn.nynu.campusdemo.feature.learning.LearningAccountMachine
import cn.nynu.campusdemo.feature.learning.LearningAccountResult
import cn.nynu.campusdemo.feature.learning.LearningAccountScreenActions
import cn.nynu.campusdemo.feature.learning.LearningAccountState
import cn.nynu.campusdemo.feature.learning.LearningVaultCredentialStore
import cn.nynu.campusdemo.feature.learning.learningAccountConnectedState
import cn.nynu.campusdemo.feature.learning.learningAccountLoginOptions
import cn.nynu.campusdemo.feature.learning.learningAccountSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID
import cn.nynu.campusdemo.CampusActivity
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.services
import cn.nynu.campusdemo.core.model.campusDay

/**
 * 「我的 → 学习通账号」底部菜单的宿主控制器。
 *
 * 与独立窗口（`LearningTaskActivity` 的账号页）复用同一套 `LearningAccountMachine` + `LearningAccountHost`：
 * 页面状态在底部菜单里展示；官方登录/验证 WebView 由 `AccountSync` 挂到 Activity 根布局，显示时隐藏
 * Compose 覆盖层并把底部菜单收起，结束后恢复覆盖层并重新显示菜单。控制器由 `CampusActivity` 持有，
 * 不随底部菜单的组合/销毁丢失进行中的登录。
 */
internal class CampusLearningAccount(
    private val activity: CampusActivity,
    private val root: FrameLayout,
    private val overlay: ComposeView,
) {
    var state by mutableStateOf(LearningAccountState())
        private set
    var progress by mutableStateOf("")
        private set
    var feedback by mutableStateOf<String?>(null)
        private set
    /** 官方验证面板正在显示：底部菜单与 Compose 覆盖层让位给 WebView。 */
    var verifying by mutableStateOf(false)
        private set
    /** 「刷新登录状态」进行中。 */
    var checking by mutableStateOf(false)
        private set

    private var host: LearningAccountHost? = null
    private var machine: LearningAccountMachine? = null
    private var jobs: CoroutineScope? = null
    private var scope = ""
    private var revision = 0L
    private var opened = false

    private val prefs get() = activity.services()

    val actions: LearningAccountScreenActions by lazy {
        LearningAccountScreenActions(
            back = { dismiss() },
            editPhone = { value -> feedback = null; act { it.editPhone(value) } },
            editPassword = { value -> feedback = null; act { it.editPassword(value) } },
            setFormRemember = { enabled -> feedback = null; act { it.setFormRemember(enabled) } },
            submit = { act { it.submit() } },
            cancelVerification = { act { it.cancelVerification() } },
            setRemember = { enabled -> act { it.setRemember(enabled) } },
            setAutoRenew = { enabled -> act { it.setAutoRenew(enabled) } },
            forgetPassword = { act { it.forgetPassword() } },
            clearCredentials = { act { it.clearCredentials() } },
            dismissError = { act { it.dismissError() } },
            dismissNotice = { act { it.dismissNotice() } },
            dismissFeedback = { feedback = null },
            refreshStatus = { refreshStatus() },
        )
    }

    /** 与「学校统一认证」的刷新按钮对应：轻量核对学习通会话是否仍连通，不读作业。 */
    fun refreshStatus() {
        val active = machine ?: return
        val coroutineScope = jobs ?: return
        if (checking || !opened || active.state.busy) return
        val identity = prefs.getString(LEARNING_IDENTITY_LEASE, null)
        if (learningLoginPending(identity)) { feedback = "请重新登录以确认当前学习通账号"; return }
        val cached = scopedLearningState(prefs.getString(LEARNING_CACHE, null), scope)
        if (!learningCachePrincipalMatches(cached, prefs.getString(LEARNING_PRINCIPAL, null))) {
            feedback = "请重新登录以确认当前学习通账号"
            return
        }
        checking = true
        progress = "正在核对学习通登录状态…"
        feedback = null
        coroutineScope.launch {
            try {
                val result = checkLearningSession(activity, root, scope,
                    learningAccountLoginOptions(campusDay())) {
                    current() && prefs.getString(LEARNING_IDENTITY_LEASE, null) == identity
                }
                if (!opened || machine !== active || prefs.getString(LEARNING_IDENTITY_LEASE, null) != identity) return@launch
                if (result.connected) {
                    markAccountConnected(identity)
                    active.updateSession(learningAccountSession(
                        scopedLearningState(prefs.getString(LEARNING_CACHE, null), scope)))
                    active.showNotice(result.message)
                } else {
                    if (result.authRequired) {
                        markAccountAuthRequired(identity)
                        active.updateSession(active.state.session.copy(reauthRequired = true))
                    }
                    feedback = result.message
                }
                state = active.state
            } finally {
                if (opened && machine === active) {
                    checking = false
                    progress = ""
                    state = active.state
                }
            }
        }
    }

    /** 打开/恢复底部菜单；重复调用幂等（保留进行中的登录与提示）。 */
    fun open() {
        if (opened) return
        val stored = prefs.getString("scope", null)?.takeIf { it.isNotBlank() }
        val scopeKey = stored ?: UUID.randomUUID().toString().also { created ->
            if (!prefs.edit().putString("scope", created).commit()) {
                feedback = "暂时无法打开学习通账号，请稍后重试"
                return
            }
        }
        scope = scopeKey
        revision = NativeExit.gate.revision
        val coroutineScope = CoroutineScope(activity.lifecycleScope.coroutineContext +
            SupervisorJob(activity.lifecycleScope.coroutineContext[Job]))
        jobs = coroutineScope
        val accountHost = LearningAccountHost(
            activity = activity,
            root = root,
            scopeKey = { scope },
            options = { learningAccountLoginOptions(campusDay()) },
            current = ::current,
            coroutineScope = coroutineScope,
            onVerification = { visible ->
                verifying = visible
                overlay.visibility = if (visible) View.INVISIBLE else View.VISIBLE
            },
            onProgress = { step -> if (opened) progress = step },
            onChanged = {
                if (opened) {
                    feedback = null
                    state = machine?.state ?: state
                }
            },
        )
        host = accountHost
        val created = LearningAccountMachine(
            accountHost,
            LearningVaultCredentialStore(LearningVault(activity.applicationContext)),
            learningAccountSession(scopedLearningState(prefs.getString(LEARNING_CACHE, null), scope)),
        )
        machine = created
        state = created.state
        progress = ""
        feedback = null
        verifying = false
        opened = true
    }

    /**
     * 底部菜单被关闭（下滑/返回键/点外部）。官方验证进行中时先请求取消并保持流程；
     * 其余情况释放官方 WebView 并结束本次会话（与独立账号页返回一致）。
     * @return true 表示菜单应保持打开（验证取消结果尚未回来）。
     */
    fun dismiss(): Boolean {
        val active = host ?: return false
        if (verifying) {
            val cancelled = runCatching { active.cancel() }.getOrDefault(false)
            if (cancelled) return true
        }
        close()
        return false
    }

    /** 释放官方 WebView/状态机并恢复 Compose 覆盖层；Activity 销毁或离开「我的」时调用。 */
    fun close() {
        if (!opened) return
        opened = false
        val active = host
        host = null
        machine = null
        verifying = false
        checking = false
        progress = ""
        feedback = null
        state = LearningAccountState()
        overlay.visibility = View.VISIBLE
        runCatching { active?.close() }
        jobs?.cancel()
        jobs = null
    }

    private fun current(): Boolean = opened && !activity.isFinishing && !activity.isDestroyed &&
        scope.isNotEmpty() && revision == NativeExit.gate.revision &&
        prefs.getString("scope", null) == scope && !NativeExit.blocked(activity)

    private fun act(run: (LearningAccountMachine) -> LearningAccountResult) {
        val active = machine ?: return
        val result = run(active)
        feedback = (result as? LearningAccountResult.Rejected)?.message
        state = active.state
    }

    /**
     * 登录成功后把当前 scope 的 native 学习缓存标为 connected/authRequired=false（与独立账号页一致）；
     * 保留已有 homework/pick，返回待办后由现有同步流程刷新。失败重试一次，仍失败不改判登录失败。
     */
    private suspend fun markAccountConnected(identity: String?): Boolean {
        repeat(2) {
            if (!current()) return false
            val lease = LearningCacheLease(scope, revision, prefs.getString(LEARNING_CACHE, null), identity)
            val next = learningAccountConnectedState(scopedLearningState(lease.raw, lease.scope), scope)
            val rawNext = next.toString()
            if (activity.publishLearningCache(lease, "scope", rawNext, null)) return true
        }
        return false
    }

    /** 刷新登录状态时发现会话已失效：把当前 scope 的缓存标为需要重新登录（保留已有缓存数据）。 */
    private suspend fun markAccountAuthRequired(identity: String?): Boolean {
        repeat(2) {
            if (!current()) return false
            val lease = LearningCacheLease(scope, revision, prefs.getString(LEARNING_CACHE, null), identity)
            val next = markManualLearningLoginRequired(scopedLearningState(lease.raw, lease.scope), scope)
            val rawNext = next.toString()
            if (activity.publishLearningCache(lease, "scope", rawNext, null)) return true
        }
        return false
    }
}
