package cn.nynu.campusdemo.feature.library

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import cn.nynu.campusdemo.LibraryLoginActivity
import cn.nynu.campusdemo.LibraryRenewAttempt
import cn.nynu.campusdemo.LibrarySync
import java.util.function.BooleanSupplier
import org.json.JSONObject

/**
 * 将 [LibraryPersonalMachine] 接到 [LibrarySync] 的官方会话。普通读取使用借阅轮询器，
 * 续借使用 [LibraryPersonalRenewReadLoop] 在提交前后读取官方到期日。
 * 手动登录与验证使用 [LibraryLoginActivity]，从官方页返回时刷新。
 *
 * 宿主与 WebView 在主线程运行，结果与超时回调在锁外执行。
 */
internal class LibraryPersonalHost(
    private val activity: Activity,
    private val callbacksHost: LibrarySync.Host,
    private val root: FrameLayout,
    private val current: () -> Boolean = { !activity.isDestroyed && !activity.isFinishing },
    private val openOfficial: (() -> Unit)? = null,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val adapter = LibraryPersonalAdapter(Session())
    val machine: LibraryPersonalMachine = LibraryPersonalMachine(adapter)

    private var activeId: String? = null
    private var activeCallback: ((LibraryOfficialResult) -> Unit)? = null
    private var activeSync: LibrarySync? = null
    private var watchdog: Runnable? = null
    private var awaitingOfficialReturn = false
    private var closed = false

    private fun ownsSession() = !closed && current() && callbacksHost.allowsServiceCallback()

    private fun deliver(id: String, data: JSONObject?, issue: String) {
        val callback: ((LibraryOfficialResult) -> Unit)?
        synchronized(this) {
            if (activeId != id) return
            callback = activeCallback
            clearActiveLocked()
        }
        // LibrarySync.finish 已先 close；回调在锁外执行。
        if (ownsSession()) callback?.invoke(LibraryOfficialResult(data, issue))
    }

    // ------------------------------------------------------------ 官方登录/验证衔接

    /** 打开既有官方登录/验证入口（默认 [LibraryLoginActivity]）；返回页面后自动刷新。 */
    fun openOfficialLogin() = openOfficialFlow()

    /** 同上；学校验证码/人工验证与登录共用既有官方页，不新增验证/绕过路径。 */
    fun openOfficialVerification() = openOfficialFlow()

    private fun openOfficialFlow() {
        if (!ownsSession() || awaitingOfficialReturn) return
        awaitingOfficialReturn = true
        try {
            val custom = openOfficial
            if (custom != null) {
                custom()
            } else {
                activity.startActivity(Intent(activity, LibraryLoginActivity::class.java))
            }
        } catch (_: Exception) {
            awaitingOfficialReturn = false
        }
    }

    /** [LibraryPersonalPage] 的 `ON_RESUME` 调用：只有刚从官方登录/验证页返回时才自动刷新，首屏仍由页面 autoLoad 控制。 */
    fun onHostResume() {
        if (!awaitingOfficialReturn) return
        awaitingOfficialReturn = false
        if (ownsSession()) machine.refresh()
    }

    // ------------------------------------------------------------ 生命周期

    /** 登出/切换账号/作用域失效：释放在途官方会话并清空页面状态（旧回包由适配器/票据丢弃）。 */
    fun reset() {
        awaitingOfficialReturn = false
        machine.reset()
        adapter.close()
    }

    /** 页面销毁：与 [reset] 相同且不再接受新请求。 */
    fun close() {
        if (closed) return
        closed = true
        awaitingOfficialReturn = false
        machine.reset()
        adapter.close()
    }

    // ------------------------------------------------------------ 官方会话实现（薄）

    private inner class Session : LibraryPersonalOfficialSession {
        override fun read(requestId: String, callback: (LibraryOfficialResult) -> Unit): Boolean =
            start(requestId, renewRead = null, callback = callback)

        override fun renew(
            requestId: String,
            ids: List<String>,
            dueDates: Map<String, String>,
            attempt: LibraryRenewAttempt,
            callback: (LibraryOfficialResult) -> Unit,
        ): Boolean = start(requestId, LibraryPersonalRenewReadLoop(ids, attempt, dueDates), callback)

        override fun cancel(requestId: String) = abort(requestId)
    }

    private fun start(
        requestId: String,
        renewRead: LibraryPersonalRenewReadLoop?,
        callback: (LibraryOfficialResult) -> Unit,
    ): Boolean {
        synchronized(this) {
            if (activeId != null || !ownsSession()) return false
            activeId = requestId
            activeCallback = callback
        }
        val sync = try {
            LibrarySync(activity, callbacksHost, root, BooleanSupplier { !closed && current() }, renewRead) { data, issue ->
                deliver(requestId, data, issue)
            }
        } catch (_: Exception) {
            synchronized(this) { if (activeId == requestId) clearActiveLocked() }
            return false
        }
        val proceed = synchronized(this) {
            if (activeId == requestId) {
                activeSync = sync
                scheduleWatchdogLocked(requestId, if (renewRead != null) RENEW_TIMEOUT_MS else READ_TIMEOUT_MS)
                true
            } else {
                false
            }
        }
        if (!proceed) {
            // 构造期间已被取消/重置：不得启动官方页面或留下看门狗。
            runCatching { sync.close() }
            return false
        }
        return try {
            sync.start()
            true
        } catch (_: Exception) {
            synchronized(this) { if (activeId == requestId) clearActiveLocked() }
            runCatching { sync.close() }
            false
        }
    }

    private fun abort(requestId: String) {
        val sync: LibrarySync?
        synchronized(this) {
            if (activeId != requestId) return
            sync = activeSync
            clearActiveLocked()
        }
        runCatching { sync?.close() }
    }

    private fun clearActiveLocked() {
        activeId = null
        activeCallback = null
        activeSync = null
        watchdog?.let { handler.removeCallbacks(it) }
        watchdog = null
    }

    /**
     * 兜底超时：`LibrarySync` 自身 60s 超时通常在 current() 仍有效时回填；若页面存活校验中途失效导致
     * LibrarySync 静默放弃，本看门狗保证状态机不会永久加载。续借请求给足 90s（前读+提交+后读）。
     */
    private fun scheduleWatchdogLocked(requestId: String, delayMs: Long) {
        val task = Runnable {
            val callback: ((LibraryOfficialResult) -> Unit)?
            val sync: LibrarySync?
            synchronized(this) {
                if (activeId != requestId) return@Runnable
                callback = activeCallback
                sync = activeSync
                clearActiveLocked()
            }
            runCatching { sync?.close() }
            if (ownsSession()) callback?.invoke(LibraryOfficialResult(null, "timeout"))
        }
        watchdog = task
        handler.postDelayed(task, delayMs)
    }

    private companion object {
        const val READ_TIMEOUT_MS = 75_000L
        const val RENEW_TIMEOUT_MS = 90_000L
    }
}

/**
 * 供 `ServiceActivity` 直接嵌入的入口：渲染 [LibraryPersonalScreen] 并接好返回、官方登录/验证、
 * 从官方页返回后的刷新；销毁/登出由宿主调用 [LibraryPersonalHost.close]/[LibraryPersonalHost.reset]。
 */
@Composable
internal fun LibraryPersonalPage(
    host: LibraryPersonalHost,
    onBack: () -> Unit,
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    showTopBar: Boolean = true,
    autoLoad: Boolean = true,
) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { host.onHostResume() }
    LibraryPersonalScreen(
        machine = host.machine,
        onBack = onBack,
        onOpenOfficialLogin = host::openOfficialLogin,
        onOpenOfficialVerification = host::openOfficialVerification,
        modifier = modifier,
        showTopBar = showTopBar,
        autoLoad = autoLoad,
    )
}
