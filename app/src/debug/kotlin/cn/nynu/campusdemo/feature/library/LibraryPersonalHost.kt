package cn.nynu.campusdemo.feature.library

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import cn.nynu.campusdemo.LibraryLoanReadLoop
import cn.nynu.campusdemo.LibraryLoginActivity
import cn.nynu.campusdemo.LibraryRenewAttempt
import cn.nynu.campusdemo.LibrarySync
import android.app.Activity
import java.util.function.BooleanSupplier
import org.json.JSONArray
import org.json.JSONObject

/**
 * 「我的图书馆」真实宿主桥：把 [LibraryPersonalMachine] 接到现有官方 [LibrarySync] 会话，并供
 * `ServiceActivity` 用少量代码嵌入 [LibraryPersonalPage]。
 *
 * ## 复用的官方能力（不新增端点/权限/权限绕过）
 *  - 官方入口 `https://mfindnynu.libsp.cn/#/Home`、`LibrarySyncBoundary` 来源限制、CAS 自动登录与
 *    `library-submit.js`、SSO 回跳、Cookie 清空：全部沿用 [LibrarySync]；本类只新建 `LibrarySync(renew=false)`
 *    并替换页内读取轮询器。
 *  - 读取：`LibrarySync` → 宿主既有 `nativeLibraryLoanRead` 钩子 → [LibraryLoanReadLoop]
 *    （`LibraryLoanContract` 校验后的官方借阅快照）；宿主 `librarySilentResult` 回包在此映射为
 *    `LibraryReadReply.Observed/Failed`。
 *  - 续借：同一 `LibrarySync` 官方会话 + [LibraryPersonalRenewReadLoop] 注入
 *    [LibraryPersonalRenewScript]（前读 → 现有 `reNew` → 后读，请求与旧 `library-renew-reader.js` 完全一致）；
 *    `LibraryRenewAttempt` 一次性守卫在注入前消费，注入后不再注入/不自动重登/不重放；原始观察由
 *    `LibraryPersonalReplyMapper` + `LibraryPersonalContract` 在 Kotlin 侧判定逐本结果。
 *  - 登录/验证：`openOfficialLogin()`/`openOfficialVerification()` 默认启动既有
 *    [LibraryLoginActivity]（官方图书馆页，人工完成学校认证/验证码）；从该页返回后由
 *    [LibraryPersonalPage] 的 `ON_RESUME` 调 [onHostResume] → `machine.refresh()`。不新增桥/不绕过验证。
 *
 * ## ServiceActivity 最小接线（lead 串行落；本类不改宿主）
 * ```kotlin
 * // 字段（仅 module == "library" 创建）
 * private var libraryHost: LibraryPersonalHost? = null
 * // onCreate 的 module == "library" 分支：
 * libraryHost = LibraryPersonalHost(this, this, requireNotNull(root))
 * // 原生页内容：ServiceTheme { Surface(...) { LibraryPersonalPage(host, onBack = { finish() }) } }
 * // 两个薄 override（保持旧页/旧 JS 回退；非 library 模块不创建 host，自动走 super/旧实现）：
 * override fun librarySilentResult(id: String, renew: Boolean, data: JSONObject?, issue: String?) {
 *     if (libraryHost?.deliver(id, data, issue) == true) return
 *     super.librarySilentResult(id, renew, data, issue)
 * }
 * override fun nativeLibraryLoanRead(reader: String): LibrarySync.LoanReadLoop =
 *     libraryHost?.loanRead(reader) ?: LibraryLoanReadLoop(reader)
 * // 登出/切号/onDestroy：libraryHost?.reset() / libraryHost?.close()
 * ```
 * 注意：`libraryHost` 仅在 `module == "library"` 的 `ServiceActivity` 实例上创建；`librarySilentResult`/
 * `nativeLibraryLoanRead` 对旧页/其它模块仍委托 `super`/旧实现，可先并存再切入口。
 *
 * 线程：本类所有公开方法需在主线程调用（与 `LibrarySync`/WebView 一致；Compose 动作与宿主回调都在主线程），
 * `librarySilentResult` 由 `LibrarySync` 在主线程回填。`deliver`/超时/销毁均不持锁回调。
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
    private var pendingRenewIds: List<String>? = null
    private var renewAttempt: LibraryRenewAttempt? = null
    private var watchdog: Runnable? = null
    private var awaitingOfficialReturn = false
    private var closed = false

    // ------------------------------------------------------------ 宿主回填/轮询器入口

    /**
     * 供 `ServiceActivity.librarySilentResult` override 调用：匹配本页发起的 `lp-*` 请求并交给适配器；
     * 非本页请求返回 false（让旧 JS/其它路径走 `super`）；本页迟到/重复回包返回 true 并丢弃。
     */
    internal fun deliver(id: String, data: JSONObject?, issue: String?): Boolean {
        if (!id.startsWith(SESSION_PREFIX)) return false
        val callback: ((LibraryOfficialResult) -> Unit)?
        synchronized(this) {
            if (activeId != id) return true // 本页迟到/重复/已取消回包：吞掉，不能落到 JS 兼容槽。
            callback = activeCallback
            clearActiveLocked()
        }
        // LibrarySync.finish 已先 close；回调在锁外执行。
        callback?.invoke(LibraryOfficialResult(data, issue.orEmpty()))
        return true
    }

    /**
     * 供 `ServiceActivity.nativeLibraryLoanRead` override 调用：续借观察用 [LibraryPersonalRenewReadLoop]，
     * 普通读取仍用既有 [LibraryLoanReadLoop]（复用官方读取校验）。
     */
    internal fun loanRead(reader: String): LibrarySync.LoanReadLoop {
        val ids = synchronized(this) {
            val pending = pendingRenewIds
            pendingRenewIds = null
            pending
        }
        if (ids != null) {
            val attempt = synchronized(this) { renewAttempt } ?: LibraryRenewAttempt()
            return LibraryPersonalRenewReadLoop(ids, attempt)
        }
        return LibraryLoanReadLoop(reader)
    }

    // ------------------------------------------------------------ 官方登录/验证衔接

    /** 打开既有官方登录/验证入口（默认 [LibraryLoginActivity]）；返回页面后自动刷新。 */
    fun openOfficialLogin() = openOfficialFlow()

    /** 同上；学校验证码/人工验证与登录共用既有官方页，不新增验证/绕过路径。 */
    fun openOfficialVerification() = openOfficialFlow()

    private fun openOfficialFlow() {
        if (closed) return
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
        if (closed || !awaitingOfficialReturn) return
        awaitingOfficialReturn = false
        machine.refresh()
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
            start(requestId, renewIds = null, attempt = null, callback = callback)

        override fun renew(
            requestId: String,
            ids: List<String>,
            attempt: LibraryRenewAttempt,
            callback: (LibraryOfficialResult) -> Unit,
        ): Boolean = start(requestId, renewIds = ids, attempt = attempt, callback = callback)

        override fun cancel(requestId: String) = abort(requestId)
    }

    private fun start(
        requestId: String,
        renewIds: List<String>?,
        attempt: LibraryRenewAttempt?,
        callback: (LibraryOfficialResult) -> Unit,
    ): Boolean {
        synchronized(this) {
            if (closed || activeId != null || !current()) return false
            activeId = requestId
            activeCallback = callback
            renewAttempt = attempt
            pendingRenewIds = renewIds
        }
        val idsJson = renewIds?.let { JSONArray(it).toString() }.orEmpty()
        val sync = try {
            // renew=false：读取与续借观察都走同一 LibrarySync 官方会话/登录/边界；续借的页内行为由
            // loanRead 返回的 LibraryPersonalRenewReadLoop 接管。ids 仅用于日志/兼容，不触发旧 renew 脚本。
            LibrarySync(activity, callbacksHost, root, requestId, idsJson, false, BooleanSupplier { !closed && current() })
        } catch (_: Exception) {
            synchronized(this) { if (activeId == requestId) clearActiveLocked() }
            return false
        }
        val proceed = synchronized(this) {
            pendingRenewIds = null
            if (activeId == requestId) {
                activeSync = sync
                scheduleWatchdogLocked(requestId, if (renewIds != null) RENEW_TIMEOUT_MS else READ_TIMEOUT_MS)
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
        renewAttempt = null
        pendingRenewIds = null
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
            callback?.invoke(LibraryOfficialResult(null, "timeout"))
        }
        watchdog = task
        handler.postDelayed(task, delayMs)
    }

    private companion object {
        const val SESSION_PREFIX = "lp-"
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
