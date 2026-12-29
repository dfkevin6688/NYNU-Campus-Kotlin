package cn.nynu.campusdemo.feature.laundry


import android.content.Context
import android.content.SharedPreferences
import android.annotation.SuppressLint
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.feature.home.activeWasherUntil
import cn.nynu.campusdemo.common.identityPrefs
import java.security.MessageDigest
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.nynu.campusdemo.feature.learning.LearningVault
import java.time.ZoneId
import java.util.Arrays
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal const val UJING_ORDER_OWNER = "orderSession"

internal fun currentLaundryOrder(session: String, currentSession: String, order: String, currentOrder: String): Boolean =
    session.isNotEmpty() && session == currentSession && order.isNotEmpty() && order == currentOrder

internal fun SharedPreferences.Editor.removeLaundryOrder(): SharedPreferences.Editor {
    for (key in UjingSessionRules.ORDER_KEYS) remove(key)
    return remove("homeOrder").remove(UJING_ORDER_OWNER)
}

@SuppressLint("UseKtx")
internal fun clearLaundrySessionPrefs(context: Context): Boolean =
    context.getSharedPreferences(UjingSessionRules.PREFS, Context.MODE_PRIVATE)
        .edit().removeLaundryOrder().remove("serviceSubjectId").commit()

/** Persisted order fields are accepted only with proof of the current U净 session. */
@SuppressLint("UseKtx")
internal class UjingVaultSessionBackend(
    context: Context,
    private val checkoutEnabled: () -> Boolean = { true },
) : LaundrySessionBackend {
    private val app = context.applicationContext
    private val vault = LearningVault(app, UjingSessionRules.PREFS)
    private val prefs = app.getSharedPreferences(UjingSessionRules.PREFS, Context.MODE_PRIVATE)
    private val exitRevision = NativeExit.gate.revision

    private fun <T> guarded(fallback: T, action: () -> T): T =
        NativeExit.gate.use(exitRevision, { app.identityPrefs().getBoolean("pendingLogout", false) }, fallback, action)

    fun revision() = vault.revision()
    fun current(expected: Long) = guarded(false) { expected == revision() }

    override fun session(): LaundryHostSession = guarded(UjingSessionRules.session("", "", false, "", false)) {
        withPair { phone, token ->
            val bound = ownsOrder(token)
            UjingSessionRules.session(phone, token, checkoutEnabled(),
                if (bound) prefs.getString("orderId", "").orEmpty() else "",
                bound && prefs.getBoolean("orderPending", false))
        }
    }

    fun activeOrderUntil(): Long = guarded(0L) {
        val token = token()
        if (!ownsOrder(token)) 0L else activeWasherUntil(prefs.getString("orderId", null), prefs.getString("homeOrder", null))
    }

    override fun token(): String = withPair { _, token -> token }
    fun token(expected: Long): String = guarded("") { if (revision() == expected) token() else "" }

    fun saveSession(expected: Long, phone: String, token: String, subject: String): Boolean = guarded(false) {
        if (revision() != expected || !clearLaundrySessionPrefs(app) || !vault.save(phone, token)) return@guarded false
        if (prefs.edit().putString("serviceSubjectId", subject).commit()) return@guarded true
        vault.forget()
        false
    }

    override fun signOut(): Boolean = guarded(false) {
        clearLaundrySessionPrefs(app) && vault.forget()
    }

    override fun expire(token: String): Boolean = guarded(false) {
        UjingSessionRules.tokenMatches(token(), token) && signOut()
    }

    fun writeOrder(expected: Long, token: String, orderId: String? = null,
                   action: (SharedPreferences.Editor) -> Boolean): Boolean = guarded(false) {
        if (revision() != expected || !UjingSessionRules.tokenMatches(token(), token)) return@guarded false
        val owner = orderOwner(token)
        val bound = prefs.getString(UJING_ORDER_OWNER, "") == owner
        if (orderId != null && !currentLaundryOrder(owner, prefs.getString(UJING_ORDER_OWNER, "").orEmpty(),
                orderId, prefs.getString("orderId", "").orEmpty())) return@guarded false
        val editor = prefs.edit()
        if (!bound) editor.removeLaundryOrder()
        action(editor.putString(UJING_ORDER_OWNER, owner))
    }

    private fun ownsOrder(token: String): Boolean =
        token.isNotEmpty() && prefs.getString(UJING_ORDER_OWNER, null) == orderOwner(token)

    private fun orderOwner(token: String): String = MessageDigest.getInstance("SHA-256")
        .digest(("ujing-order/v1:" + token).toByteArray()).joinToString("") { "%02x".format(it) }

    private inline fun <T> withPair(block: (String, String) -> T): T {
        val pair = vault.read() ?: return block("", "")
        return try {
            block(pair.getOrNull(0).orEmpty(), pair.getOrNull(1).orEmpty())
        } finally {
            Arrays.fill(pair, null)
        }
    }
}

/**
 * U净第一片的宿主入口组件（ServiceActivity 嵌入只需极少代码；精确步骤见 `LAUNDRY-SLICE-WIRING.md`）。
 *
 * 职责：把状态机 [machine] 接到真实 `LearningVault("ujing")` + `ujing` prefs（[UjingVaultSessionBackend]）、
 * 真实 `UjingApi` 读取（[UjingApiReader]）与旧页逃生口（[WebViewLaundryLegacyControl] + 宿主提供的
 * [LaundryLegacyChannel]）；持有 Compose 可观察的 [state] 与旧页显隐 [legacyVisible]；提供返回/生命周期入口。
 *
 * 宿主接线约定：
 *  - `module == "ujing"` 时在 `onCreate` 调 [create]；`Panel()` 渲染 `LaundrySliceScreen(host.state, host.machine)`；
 *  - `goBack()` 先 `if (laundryHost.onBack()) return`；`onResume()` 调 `laundryHost.onResume()`；
 *  - `onDestroy()` 调 `laundryHost.onDestroy()`；`configureServiceView` 调 `laundryHost.onOldPageRestarted()`；
 *  - `serviceReady` 调 `laundryHost.onOldPageReady()`；
 *  - 对 `module == "ujing"`，`web`/overlay 显隐只由 [legacyVisible] 决定（`update()` 忽略旧页 `web` 标记），
 *    “完整功能”改为 `laundryHost.showOldPage()`（显示旧页当前阶段，不进入旧 `full` 模式，避免旧页状态残留）。
 *
 * 线程：`machine` 读取在内部单线程执行器上运行，`onState` 经主线程 Handler 回投；[state] 只在主线程写入。
 * 旧页 `evaluateJavascript`/显隐回调必须由 [LaundryLegacyChannel] 在宿主主线程执行（ServiceActivity 现有做法）。
 */
internal class LaundrySliceHost private constructor(
    private val channel: LaundryLegacyChannel,
    private val scheduler: ExecutorService,
    val machine: LaundrySliceMachine,
) {
    /** Compose 可观察状态；由 `machine.onState` 在主线程更新。 */
    var state by mutableStateOf(machine.state)
        private set

    /**
     * 旧页是否正在显示（由 `channel.showLegacy` 维护）。宿主 `update()` 对 `module == "ujing"` 用
     * `web = laundryHost.legacyVisible` 决定旧页/原生层显隐；为 true 时 [LaundrySliceScreen] 不会显示在顶层。
     */
    @Volatile
    var legacyVisible: Boolean = false
        private set

    /** 回前台：旧页显示中不打扰；原生页显示时重读会话（发现外部退出/订单变化）。 */
    fun onResume() {
        if (!legacyVisible) machine.refreshSession()
    }

    /** 旧页 WebView 重建（`configureServiceView`）：回到原生并重读会话；旧页在途读取/状态作废。 */
    fun onOldPageRestarted() {
        legacyVisible = false
        machine.reset()
    }

    /**
     * 旧页首次就绪/重载完成（`serviceReady`）：若用户已停在收藏页且此前因旧页未就绪读取失败，重试一次真实读取；
     * 其他状态不主动发请求（不改变“进入才读”的语义）。
     */
    fun onOldPageReady() {
        val current = machine.state
        if (current.gate is LaundryGate.Ready && current.screen == LaundryScreen.FAVORITES &&
            !current.favorites.loading && current.favorites.issue != null
        ) {
            machine.refreshFavorites()
        }
    }

    /**
     * 顶部返回/系统返回：旧页显示中 → 隐藏旧页并重读会话（返回原生）；官方登录进行中且旧页未显示 → 尝试取消；
     * 其余交状态机返回上一级。返回 false 表示状态机/旧页都未消费，宿主可 `finish()`。
     */
    fun onBack(): Boolean {
        if (legacyVisible) {
            onLegacyReturned()
            return true
        }
        if (machine.state.gate is LaundryGate.Authorizing && machine.cancelSignIn().accepted) return true
        return machine.back()
    }

    /** 从旧页回到原生：隐藏旧页并重读会话（官方登录完成 → Ready；未完成 → 未登录+提示；订单未清 → 仍不可用）。 */
    fun onLegacyReturned() {
        if (legacyVisible) {
            runCatching { channel.showLegacy(false) }
            legacyVisible = false
        }
        machine.refreshSession()
    }

    /**
     * “完整功能”旧页逃生口：显示旧页当前阶段（旧页本身就是完整 U净旧流程：扫码/设备/订单/支付/收藏均可继续），
     * 不再触发旧 `full` 模式，避免旧页 `full=true` 残留导致后续旧页动作被 `nynuAction` 忽略。
     * 同时调用旧页 `OPEN_SIGN_IN`（含 `ujing.init()`）让旧页按当前 Vault/订单状态重新对齐（原生退出/登录后
     * 旧页后台状态可能过期）；旧页已在官方登录表单时保持不动。
     */
    fun showOldPage(): Boolean = try {
        val shown = channel.showLegacy(true)
        if (shown) {
            legacyVisible = true
            runCatching { channel.evaluate(LaundryLegacyScripts.OPEN_SIGN_IN) { } }
        }
        shown
    } catch (_: Exception) {
        false
    }

    /** 宿主 scope/epoch 变更等场景：只重置状态机（旧页显隐由宿主已处理的 `web`/层负责）。 */
    fun reset() {
        machine.reset()
    }

    /** 销毁：丢弃在途回包、关闭读取线程；旧页显隐由 Activity 销毁自然结束。 */
    fun onDestroy() {
        machine.close()
        scheduler.shutdownNow()
        legacyVisible = false
    }

    companion object {
        /**
         * 创建真实宿主组件并开始读取会话。`channel` 由 `ServiceActivity` 用现有 WebView 实现（约 10 行，见接线清单）。
         * 会话读取与后续上游读取均在内部单线程执行器上运行，结果经主线程回填 [state]。
         */
        fun create(
            context: Context,
            channel: LaundryLegacyChannel,
            checkoutEnabled: () -> Boolean = { true },
            now: () -> Long = System::currentTimeMillis,
            zone: ZoneId = LaundryServiceWindow.zone,
        ): LaundrySliceHost {
            val app = context.applicationContext
            val main = Handler(Looper.getMainLooper())
            val scheduler = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "ujing-slice-read").apply { isDaemon = true }
            }
            val post: (() -> Unit) -> Unit = { action ->
                if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
            }
            lateinit var host: LaundrySliceHost
            val tracked = object : LaundryLegacyChannel {
                override fun evaluate(script: String, callback: (String?) -> Unit): Boolean =
                    channel.evaluate(script, callback)

                override fun showLegacy(visible: Boolean): Boolean {
                    val shown = channel.showLegacy(visible)
                    if (shown) host.legacyVisible = visible
                    return shown
                }
            }
            val legacy = WebViewLaundryLegacyControl(tracked)
            val session = UjingVaultSessionBackend(app, checkoutEnabled)
            val port = UjingHostPort(session, legacy)
            val revision = cn.nynu.campusdemo.common.NativeExit.gate.revision
            val reads = UjingReadGateway(session, UjingApiReader, legacy, scheduler, PrefsLaundryFavoritesBackend(app)) {
                storeId, type, reply -> observeFavoriteRoom(app, revision, storeId, type, reply, session.session())
            }
            val machine = LaundrySliceMachine(
                host = port,
                reads = reads,
                clock = now,
                zone = zone,
                onState = { next -> post { host.state = next } },
            )
            host = LaundrySliceHost(tracked, scheduler, machine)
            // 会话读取（Vault 解密）放到读取线程，避免占用主线程；首帧显示“正在读取登录状态…”。
            try {
                scheduler.execute { host.machine.start() }
            } catch (_: Exception) {
                host.machine.start()
            }
            return host
        }
    }
}

/** Host creation already starts the session read. Only subsequent foreground returns refresh it. */
internal class LaundryResumeGate {
    private var seen = false
    fun onResume(refresh: () -> Unit) { if (seen) refresh() else seen=true }
}
