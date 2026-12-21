package cn.nynu.campusdemo

import android.app.Activity
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import java.util.function.BooleanSupplier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The single fixed local document opened only by the existing electricity compatibility fallback. */
internal const val SERVICE_ENTRY_URL = "file:///android_asset/index.html"

/**
 * Owns the legacy local WebView compatibility surface: the electricity fallback boot seed, the
 * `NativeCampus` display bridge, the 12s page timeout and the old-page regression hooks. The
 * native hosts (power, library, laundry, Mimi) never route through it on their success paths.
 *
 * The Activity keeps only the base-class overrides (`configureServiceView` / `serviceReady`) and
 * forwards them here, so ordering and texts stay byte-for-byte identical to the original host.
 */
internal class ServiceLegacyWebHost(
    internal val bridge: Bridge,
    internal val power: PowerServiceHost,
) {
    internal interface Bridge {
        fun activity(): Activity
        fun module(): String
        fun epoch(): String
        fun scopeKey(): String
        fun serviceOwner(): String
        fun services(): SharedPreferences
        fun identityPrefs(): SharedPreferences
        fun assets(): AssetManager
        fun scope(): CoroutineScope
        fun serviceView(): WebView?
        fun allowsServiceCallback(): Boolean
        fun isAlive(): Boolean
        fun web(): Boolean
        fun setWeb(value: Boolean)
        fun verifying(): Boolean
        fun setVerifying(value: Boolean)
        fun fallback(): Boolean
        fun setFallback(value: Boolean)
        fun data(): JSONObject?
        fun setData(value: JSONObject?)
        fun setError(value: Boolean)
        fun post(block: () -> Unit)
        fun headerHeight(): Int
        fun presentLayers()
        fun compatibilityTools(): CompatibilityToolLaunch
        fun lifecycle(): Lifecycle
        fun openService(destination: String)
        fun openCompatibilityTimetable(owner: String, epoch: String)
        fun requestDormReading(id: String, params: String, owner: String)
        fun powerComplete(id: String, data: JSONObject?, issue: String?)
        fun onOldPageRestarted()
        fun onOldPageReady()
        fun finishService()
        fun act(action: String)
    }

    internal var bootData = ""
    internal var controller = ""
    internal var timeout: Job? = null
    internal var lastNotice = ""

    /** Only the existing electricity fallback opens the bundled local app document. */
    internal fun preparePowerCompatibilityBoot() {
        check(bridge.module() == "power" && bridge.allowsServiceCallback())
        val prefs = bridge.services()
        bootData = JSONObject().put("module", "power").put("page", "power")
            .put("owner", bridge.serviceOwner()).put("scope", bridge.epoch())
            .put("auto", prefs.getString("auto", null)?.toBooleanStrictOrNull())
            .put("stats", prefs.getString("stats", null)?.toBooleanStrictOrNull())
            .put("theme", when (prefs.getString("appearance","")) {
                "浅色" -> "light"
                "深色" -> "dark"
                else -> "system"
            }).put("scale", prefs.getString("scale", "100")?.toIntOrNull() ?: 100)
            .toString()
        controller = bridge.assets().open("native-services.js").bufferedReader().use { it.readText() }
    }

    fun configureServiceView(view: WebView) {
        power.closeDormPick()
        bridge.setWeb(false)
        bridge.onOldPageRestarted()
        bridge.setFallback(false)
        bridge.setVerifying(false)
        bridge.setData(null)
        bridge.setError(false)
        view.layoutParams = FrameLayout.LayoutParams(-1, -1).apply { topMargin = bridge.headerHeight() }
        view.setBackgroundColor(CampusWindowTheme.themeBackgroundColor(view.context))
        val display = LegacyDisplayBridge(this, view, bootData)
        if (bridge.module() == "power") {
            power.clearNativePowerWindow()
            power.nativePowerPage = display
        }
        view.addJavascriptInterface(display, "NativeCampus")
        bridge.presentLayers()
        timeout?.cancel()
        timeout = bridge.scope().launch {
            delay(12000)
            if (bridge.module() != "ujing" && if (bridge.module() == "power") power.powerCompatibility == null else bridge.data() == null) {
                bridge.setError(true)
            }
        }
    }

    fun serviceReady(view: WebView) {
        if (view === bridge.serviceView() && view.url == SERVICE_ENTRY_URL) {
            if (bridge.module() == "power")
                power.nativePowerPage?.takeIf { it.source === view }?.restoreNativePower()
            view.evaluateJavascript(controller, null)
            bridge.onOldPageReady()
        }
    }
}

/**
 * The existing local-page JavaScript bridge. Every method keeps its original scope/ownership gate
 * (`allowsServiceCallback`, page identity, exit revision, pending logout) and wire format.
 */
internal class LegacyDisplayBridge(
    private val host: ServiceLegacyWebHost,
    val source: WebView,
    private val seed: String,
) {
    private val bridge = host.bridge
    private val power = host.power
    private val serviceOwner get() = bridge.serviceOwner()
    private val lifecycle get() = bridge.lifecycle()

    private val seedWithDirectories by lazy {
        BundledCampusDirectories.powerCompatibilityBoot(seed) {
            BundledCampusDirectories.read(bridge.assets(), BundledCampusDirectories.DORMITORY)
        }
    }

    @JavascriptInterface fun boot(): String {
        if (!activeScope()) return "{}"
        val data = seedWithDirectories
        return if (activeScope()) data else "{}"
    }

    /** Fixed in-app destination only. No route, query, external URL or identity crosses the bridge. */
    @JavascriptInterface fun openPublicCatalogue() = openNativeTool(CompatibilityToolTarget.PUBLIC_CATALOGUE)
    @JavascriptInterface fun openClimateRemote() = openNativeTool(CompatibilityToolTarget.CLIMATE)
    @JavascriptInterface fun openTimetable() = openNativeTool(CompatibilityToolTarget.TIMETABLE)

    private fun openNativeTool(target: CompatibilityToolTarget) = bridge.post {
        bridge.compatibilityTools().open(
            target,
            current = {
                currentView() && source.isShown && validOwner(serviceOwner) &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            },
            launch = { destination ->
                if (target == CompatibilityToolTarget.TIMETABLE) {
                    bridge.openCompatibilityTimetable(serviceOwner, bridge.epoch())
                } else bridge.openService(destination)
            },
        )
    }

    private fun activeScope() = bridge.allowsServiceCallback()

    private fun deliver(block: () -> Unit) = bridge.post {
        if (currentView()) block()
    }
    private fun currentView() = bridge.module() == "power" && bridge.isAlive() && source === bridge.serviceView() &&
        source.url == SERVICE_ENTRY_URL && activeScope()

    // Block the actual mutation even if the worker checked scope before sign-out began.
    private fun activeMeter() = bridge.module() == "power" && activeScope()

    private val meters = MeterCache(bridge.epoch(), { key -> bridge.services().getString(key, null) }) { key, json ->
        NativeExit.gate.write({ bridge.identityPrefs().getBoolean("pendingLogout", false) }) {
            activeMeter() && selectionIsCurrent() && run {
                bridge.services().edit().putString(key, json).apply()
                true
            }
        }
    }

    @Volatile private var binding: NativeDormBinding? = null
    private val bindings = NativeDormPreference(bridge.serviceOwner(), bridge.epoch(), { key -> bridge.services().getString(key, null) }) { key, body ->
        bridge.services().edit().putString(key, body).apply(); true
    }

    fun restoreNativePower() {
        if (!isCurrentPowerView()) return
        val revision = NativeExit.gate.revision
        val saved = NativeExit.gate.use(revision, { bridge.identityPrefs().getBoolean("pendingLogout", false) }, null) {
            if (isCurrentPowerView()) bindings.load() else null
        }
        if (saved != null) applyBinding(revision, saved)
    }

    private fun applyBinding(revision: Long, saved: NativeDormBinding) {
        if (!power.ownsNativePower(this, revision)) return
        binding = saved
        val snapshot = meters.currentSnapshot(saved.raw)
        if (snapshot != null) power.nativePowerRefresh.acceptCache(this, revision, saved.raw, "load", snapshot)
        else power.nativePowerRefresh.clear()
    }

    fun armLegacyPicker(revision: Long) {
        if (power.ownsNativePower(this, revision))
            power.legacyDormPicker.arm(source, revision, System.currentTimeMillis(), bindings.load()?.raw)
    }

    fun selectionIsCurrent(): Boolean = binding?.raw?.let { it == bindings.load()?.raw } == true

    fun displaysSelection(raw: String): Boolean = binding?.raw == raw && selectionIsCurrent()

    private fun ownsNativePower(display: LegacyDisplayBridge, revision: Long): Boolean =
        power.ownsNativePower(display, revision)

    fun saveNativeBinding(revision: Long, choice: NativeDormBinding, fromFallback: Boolean = false): Boolean {
        val result = NativeExit.gate.use(revision, { bridge.identityPrefs().getBoolean("pendingLogout", false) }, false) {
            if (!ownsNativePower(this, revision)) false
            else if (fromFallback && !power.legacyDormPicker.accept(source, revision, choice, bindings.load()?.raw)) false
            else bindings.choose(choice)
        }
        if (result) applyBinding(revision, choice)
        return result
    }

    @JavascriptInterface fun dormCache(op: String, room: String, payload: String): String {
        if (!activeMeter() || room.length > 4096 || payload.length > 240_000) return ""
        val revision = NativeExit.gate.revision
        val held = binding
        if (op == "load" && payload == "{}") {
            // The existing first-party picker emits this empty load only just after saving a freshly chosen room.
            // Never treat a startup load, its old reading payload, or the current login as proof of old ownership.
            deliver {
                if (!ownsNativePower(this, revision)) return@deliver
                val choice = NativeDormBinding.from(room)
                if (choice != null && power.legacyDormPicker.pending(source, revision, choice)) {
                    if (!saveNativeBinding(revision, choice, fromFallback = true)) {
                        Toast.makeText(bridge.activity(), "无法保存宿舍，请重新选择", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        if (held == null || !held.matches(room)) {
            // Let the original picker proceed without exposing an unscoped room cache.
            if (op == "load") {
                if (held == null && payload != "{}") deliver {
                    if (power.ownsNativePower(this, revision) && power.powerDisplay.room == null)
                        power.legacyPowerHint = "无法确认旧宿舍设置的保存账号，请重新选择宿舍"
                }
                return EMPTY_DORM_LEDGER
            }
            return ""
        }
        val result = meters.updateSnapshot(op, held.raw, if (op == "load") "{}" else payload) ?: return ""
        if (op != "load") deliver {
            if (power.ownsNativePower(this, revision) && binding === held)
                power.nativePowerRefresh.acceptCache(this, revision, held.raw, op, result)
        }
        return result.encoded
    }

    fun isCurrentPowerView(): Boolean = bridge.module() == "power" && currentView()

    fun recordNativePower(room: String, reading: JSONObject): MeterCache.Snapshot? =
        if (isCurrentPowerView() && binding?.raw == room && selectionIsCurrent())
            meters.updateSnapshot("record", room, reading.toString()) else null

    private fun requestDormReading(id: String, params: String, owner: String) =
        bridge.requestDormReading(id, params, owner)

    @JavascriptInterface fun readDorm(id: String, room: String) {
        if (!activeMeter() || !id.matches(Regex("power-[0-9]+-[0-9]+"))) return
        val meter = runCatching { require(room.length <= 4096); DormMeter.from(JSONObject(room)) }.getOrNull()
        deliver {
            when {
                meter == null || binding?.matches(room) != true || !selectionIsCurrent() -> bridge.powerComplete(id, null, "room_missing")
                powerSettling(System.currentTimeMillis()) -> bridge.powerComplete(id, null, "settling")
                else -> requestDormReading(id, meter.query(), serviceOwner)
            }
        }
    }

    @JavascriptInterface fun close() = deliver { bridge.finishService() }
    @JavascriptInterface fun update(raw: String) {
        val powerRevision = NativeExit.gate.revision
        val result = if (raw.length > 1500000) null else runCatching { JSONObject(raw) }.getOrNull()
        deliver {
            if (result == null) {
                host.timeout?.cancel()
                bridge.setFallback(true)
                bridge.setWeb(true)
                bridge.presentLayers()
                return@deliver
            }
            val snapshot = result.optJSONObject("data") ?: return@deliver
            host.timeout?.cancel()
            if (!ownsNativePower(this, powerRevision)) return@deliver
            power.powerCompatibility = PowerPageCompatibility(this, powerRevision, NativeDormCompatibility.from(snapshot))
            bridge.setError(false)
            val wasWeb = bridge.web()
            bridge.setWeb(result.optBoolean("web"))
            if (wasWeb && !bridge.web()) power.legacyDormPicker.clear()
            bridge.presentLayers()
            val notice = result.optString("toast").take(140)
            if (!bridge.web() && notice.isNotBlank() && host.lastNotice != notice)
                Toast.makeText(bridge.activity(), notice, Toast.LENGTH_SHORT).show()
            host.lastNotice = notice
            val store = bridge.services()
            store.edit {
                for (key in listOf("auto","stats")) {
                    if (result.opt(key) is Boolean && store.getString(key, null) != result.getBoolean(key).toString())
                        putString(key, result.getBoolean(key).toString())
                }
                result.optJSONArray("timings")?.let {
                    if (it.length() == 0) remove("timings")
                    if (it.length() in 1..6 && it.toString().length < 12000)
                        putString("timings", it.toString())
                }
            }
        }
    }
}
