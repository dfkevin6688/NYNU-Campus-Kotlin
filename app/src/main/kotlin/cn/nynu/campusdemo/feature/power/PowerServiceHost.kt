package cn.nynu.campusdemo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.nynu.campusdemo.feature.power.BundledDormDirectory
import cn.nynu.campusdemo.feature.power.PowerNativeBindingStore
import cn.nynu.campusdemo.feature.power.PowerNativeFlow
import cn.nynu.campusdemo.feature.power.PowerNativeReadingStore
import cn.nynu.campusdemo.feature.power.PowerNativeState
import cn.nynu.campusdemo.feature.power.PowerOfficialReadHost
import cn.nynu.campusdemo.feature.power.powerHomeSummary
import java.util.function.BooleanSupplier
import kotlinx.coroutines.*
import org.json.JSONObject

/** The compatibility page signal paired with the exact page instance and exit revision. */
internal data class PowerPageCompatibility(
    val source: LegacyDisplayBridge, val revision: Long, val signal: NativeDormCompatibility,
)

/**
 * Owns the native electricity page, its official reader, the scoped binding/meter stores and the
 * old page's compatibility fallback state (directory, dorm picker, cold history, detail sheet).
 *
 * The Activity keeps only the base-class callbacks, the boot coroutine and the composition glue.
 * Everything Compose reads stays `mutableStateOf`, so the panel recomposes on every transition.
 */
internal class PowerServiceHost(private val bridge: Bridge) {
    internal interface Bridge {
        fun activity(): Activity
        fun appContext(): Context
        fun root(): FrameLayout?
        fun assets(): AssetManager
        fun scope(): CoroutineScope
        fun module(): String
        fun epoch(): String
        fun scopeKey(): String
        fun serviceOwner(): String
        fun services(): SharedPreferences
        fun identityPrefs(): SharedPreferences
        fun web(): Boolean
        fun verifying(): Boolean
        fun isAlive(): Boolean
        fun serviceView(): WebView?
        fun allowsServiceCallback(): Boolean
        fun post(block: () -> Unit)
        fun setError(value: Boolean)
        fun act(action: String)
        fun requestDormReading(id: String, params: String, owner: String)
        fun requestNativeDormRefresh(id: String, params: String, owner: String, owns: BooleanSupplier)
    }

    var dormDirectory: DormDirectory? = null
        private set
    var staticDormLevels: StaticDormLevels? = null
        private set
    private val dormFloorLookup = NativeDormFloorLookup<WebView>(android.os.SystemClock::elapsedRealtime)
    internal val legacyDormPicker = LegacyDormSelection<WebView>()
    var nativePowerPage by mutableStateOf<LegacyDisplayBridge?>(null)
    var powerCompatibility by mutableStateOf<PowerPageCompatibility?>(null)
    private var nativePowerTimeout: Job? = null
    var powerDisplay by mutableStateOf(NativeDormRefresh.Display())
        private set
    var coldPowerHistory by mutableStateOf<NativeDormLocalHistory?>(null)
    var powerDetails by mutableStateOf(false)
    var legacyPowerHint by mutableStateOf("")
    internal val nativePowerRefresh = NativeDormRefresh<LegacyDisplayBridge>(
        ::publishNativePower, android.os.SystemClock::elapsedRealtime,
    )
    var dormPick by mutableStateOf<NativeDormFloorLookup.Selection<WebView>?>(null)
        private set
    var dormPickBusy by mutableStateOf(false)
        private set
    var dormPickIssue by mutableStateOf("")
        private set

    // Debug native electricity page (task-15). On success the old page is never opened; the old
    // fields above stay for the compatibility fallback when the native directory/host cannot start.
    private var powerNativeHost: PowerOfficialReadHost? = null
    var powerNativeFlow by mutableStateOf<PowerNativeFlow?>(null)
        private set
    var powerNativeState by mutableStateOf(PowerNativeState())
        private set

    private val serviceOwner get() = bridge.serviceOwner()
    private val epoch get() = bridge.epoch()
    private val module get() = bridge.module()

    private val powerExitListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (module != "power" || powerNativeFlow == null) return@OnSharedPreferenceChangeListener
        if (key != null && key != "pendingLogout" && key != bridge.scopeKey()) return@OnSharedPreferenceChangeListener
        fun stale(): Boolean =
            runCatching { bridge.identityPrefs().getBoolean("pendingLogout", false) }.getOrDefault(true) ||
                NativeExit.blocked(bridge.activity()) ||
                runCatching { bridge.services().getString(bridge.scopeKey(), null) }.getOrNull() != epoch
        if (stale()) bridge.post {
            if (powerNativeFlow != null && stale()) releaseNativePower()
        }
    }

    fun registerExitListener() {
        bridge.identityPrefs().registerOnSharedPreferenceChangeListener(powerExitListener)
        bridge.services().registerOnSharedPreferenceChangeListener(powerExitListener)
    }

    fun unregisterExitListener() {
        runCatching { bridge.identityPrefs().unregisterOnSharedPreferenceChangeListener(powerExitListener) }
        runCatching { bridge.services().unregisterOnSharedPreferenceChangeListener(powerExitListener) }
    }

    /** Reads the bundled dormitory directory and its optional static floor metadata off the main thread. */
    fun loadDirectory() {
        val directory = runCatching {
            DormDirectory.parse(BundledCampusDirectories.read(bridge.assets(), BundledCampusDirectories.DORMITORY))
        }.getOrNull()
        dormDirectory = directory
        staticDormLevels = directory?.let { local ->
            runCatching {
                bridge.assets().open("power-static-floors.json").bufferedReader().use {
                    StaticDormLevels.parse(it.readText(), local)
                }
            }.getOrNull()
        }
    }

    fun staticLevels(building: DormBuilding): List<DormFloor>? = staticDormLevels?.forBuilding(building)

    fun restoreColdPowerHistory(revision: Long): NativeDormLocalHistory? =
        NativeExit.gate.use<NativeDormLocalHistory?>(revision, { bridge.identityPrefs().getBoolean("pendingLogout",false) }, null) {
            if (module != "power" || !bridge.allowsServiceCallback()) return@use null
            val prefs = bridge.services()
            // This early read has no writer at all. The live DisplayBridge retains its writer and exact gates.
            val bindings = NativeDormPreference(serviceOwner,epoch,{ prefs.getString(it,null) }) { _,_ -> false }
            val meters = MeterCache(epoch,{ prefs.getString(it,null) }) { _,_ -> false }
            prepareNativeDormLocalHistory(serviceOwner,epoch,revision,
                sourceCurrent = { bridge.allowsServiceCallback() }, currentBinding = bindings::load, meters = meters)
        }

    private fun mayShowColdPowerHistory(): Boolean {
        val preview = coldPowerHistory ?: return false
        val key = nativeDormScope(serviceOwner,epoch) ?: return false
        if (bridge.web() || bridge.verifying() || !bridge.isAlive() || !bridge.allowsServiceCallback()) return false
        val prefs = bridge.services()
        val binding = prefs.getString(key,null)?.let(NativeDormBinding::from)
        return preview.matches(serviceOwner,epoch,NativeExit.gate.revision,binding?.raw,
            prefs.getString(preview.storeKey,null))
    }

    fun closeDormPick() {
        dormFloorLookup.close(dormPick)
        dormPick = null
        dormPickBusy = false
        dormPickIssue = ""
    }

    private fun currentDormPick(pick: NativeDormFloorLookup.Selection<WebView>): Boolean =
        dormPick === pick && pick.source === bridge.serviceView() && pick.source.url == SERVICE_ENTRY_URL &&
            bridge.allowsServiceCallback() && pick.revision == NativeExit.gate.revision

    private fun publishNativePower(display: NativeDormRefresh.Display) {
        powerDisplay = display
        if (display.room == null) return
        legacyPowerHint = ""
        val page = nativePowerPage ?: return
        val revision = NativeExit.gate.revision
        if (!ownsNativePower(page, revision)) return
        val summary = display.ledger?.last?.let { powerAmount(it.power) }.orEmpty()
        NativeExit.gate.use(revision, { bridge.identityPrefs().getBoolean("pendingLogout", false) }, false) {
            if (!ownsNativePower(page, revision) || !page.selectionIsCurrent()) false
            else {
                val prefs = bridge.services()
                val key = nativeDormScope(serviceOwner, epoch)?.plus(".summary") ?: return@use false
                if (!display.busy && display.issue != null) {
                    val base = key.removeSuffix(".summary")
                    val selected = NativeDormBinding.from(prefs.getString(base, "").orEmpty())
                    prefs.edit().putLong("$base.failedAtSelection",
                        if (display.issue.isNotBlank()) selected?.selectedAt ?: 0L else 0L).apply()
                }
                if (prefs.getString(key, null) != summary) prefs.edit().putString(key, summary).apply()
                true
            }
        }
    }

    // ---------------------------------------------------------------- native electricity page

    /**
     * True only while this power page, its captured owner/epoch/revision and the process exit gate
     * still own the state. Used by the official read host and by binding/cache/summary writes.
     */
    private fun powerNativeCurrent(owner: String, scope: String, revision: Long): Boolean =
        module == "power" && bridge.isAlive() &&
            revision == NativeExit.gate.revision && serviceOwner == owner && epoch == scope &&
            bridge.allowsServiceCallback() &&
            runCatching { !bridge.identityPrefs().getBoolean("pendingLogout", false) }.getOrDefault(false)

    /**
     * Build the native power page after the boot coroutine resolved owner/epoch/directory.
     * Official workspace/school auth/renew stays in `PowerOfficialReadHost` (existing `AccountSync("power")`
     * + `power-reader.js`); preferences/cache keep the existing `NativeDormPreference`/`MeterCache` gates.
     * Returns false (caller opens the old page) when the directory/root is unavailable; no old page is
     * loaded on the success path.
     */
    fun setupNativePower(revision: Long): Boolean {
        val directory = dormDirectory ?: return false
        val hostRoot = bridge.root() ?: return false
        val owner = serviceOwner
        val scope = epoch
        if (!powerNativeCurrent(owner, scope, revision)) return false
        return try {
            val host = PowerOfficialReadHost(
                activity = bridge.activity(),
                root = hostRoot,
                schoolVault = LearningVault(bridge.appContext(), "school"),
                current = { powerNativeCurrent(owner, scope, revision) },
                schoolAccount = { owner },
            )
            powerNativeHost = host
            val preferences = NativeDormPreference(
                owner,
                scope,
                { key -> if (powerNativeCurrent(owner, scope, revision)) bridge.services().getString(key, null) else null },
                { key, body ->
                    NativeExit.gate.use(revision, { bridge.identityPrefs().getBoolean("pendingLogout", false) }, false) {
                        powerNativeCurrent(owner, scope, revision) && run {
                            bridge.services().edit().putString(key, body).apply()
                            true
                        }
                    }
                },
            )
            val meters = MeterCache(
                scope,
                { key -> if (powerNativeCurrent(owner, scope, revision)) bridge.services().getString(key, null) else null },
                { key, json ->
                    NativeExit.gate.write({ bridge.identityPrefs().getBoolean("pendingLogout", false) }) {
                        powerNativeCurrent(owner, scope, revision) &&
                            bridge.services().edit().putString(key, json).commit()
                    }
                },
            )
            val flow = PowerNativeFlow(
                directory = BundledDormDirectory(directory, staticDormLevels),
                gateway = host,
                bindings = PowerNativeBindingStore(preferences),
                readings = PowerNativeReadingStore(meters),
                ledgerDispatch = cn.nynu.campusdemo.feature.power.PowerLedgerDispatch { work, done ->
                    bridge.scope().launch {
                        val saved = withContext(Dispatchers.IO) {
                            if (powerNativeCurrent(owner, scope, revision)) work() else null
                        }
                        if (powerNativeCurrent(owner, scope, revision)) done(saved)
                    }
                },
                clock = { System.currentTimeMillis() },
                publish = ::publishPowerNative,
                entryRefreshLast = {
                    nativeDormScope(owner, scope)?.let { key ->
                        bridge.services().getLong("power.entryRefreshAt.$key", 0L)
                    } ?: 0L
                },
                entryRefreshMark = { at ->
                    nativeDormScope(owner, scope)?.let { key ->
                        bridge.services().edit().putLong("power.entryRefreshAt.$key", at).apply()
                    }
                },
            )
            // Start in the quiet entry state: the first composed frame must not show the
            // "尚未确认电费官方授权" card before flow.start()/cached restore runs.
            powerNativeState = flow.state.copy(entryRefreshPending = true)
            powerNativeFlow = flow
            true
        } catch (_: Exception) {
            runCatching { powerNativeHost?.close() }
            powerNativeHost = null
            powerNativeFlow = null
            powerNativeState = PowerNativeState()
            false
        }
    }

    /** State sink for [PowerNativePage]; also refreshes the existing scoped home summary on a reading. */
    private fun publishPowerNative(next: PowerNativeState) {
        val completed = powerNativeState.readingBusy && !next.readingBusy
        powerNativeState = next
        val entry = powerHomeSummary(
            serviceOwner,
            epoch,
            roomSelected = next.binding != null && next.roomLabel != null,
            ledger = next.ledger,
        ) ?: return
        val revision = NativeExit.gate.revision
        NativeExit.gate.use(revision, { bridge.identityPrefs().getBoolean("pendingLogout", false) }, false) {
            if (!powerNativeCurrent(serviceOwner, epoch, revision)) false
            else {
                val prefs = bridge.services()
                if (completed && next.binding != null) {
                    val base = entry.first.removeSuffix(".summary")
                    prefs.edit().putLong("$base.failedAtSelection",
                        if (next.issue.isNullOrBlank()) 0L else next.binding.selectedAt).apply()
                }
                if (prefs.getString(entry.first, null) != entry.second) {
                    prefs.edit().putString(entry.first, entry.second).apply()
                }
                true
            }
        }
    }

    /**
     * Release the native power page: reset the state machine (drop in-flight tickets), close the
     * hidden official WebView, and invalidate this page. On logout/account change the old page is
     * not revived; the caller sees the existing "return and retry" error surface.
     */
    fun releaseNativePower(markError: Boolean = true) {
        val flow = powerNativeFlow
        val host = powerNativeHost
        if (flow == null && host == null) return
        powerNativeFlow = null
        powerNativeHost = null
        powerNativeState = PowerNativeState()
        runCatching { flow?.reset() }
        runCatching { host?.close() }
        if (markError && module == "power" && bridge.isAlive()) bridge.setError(true)
    }

    /**
     * Existing official school-account login entry ("我的" in the native app). The page keeps its
     * LoginRequired state; no local credential or cache is treated as authorization. `CampusActivity`
     * is the app's singleTask launcher/profile host, so returning users reopen power (fresh authorized
     * read) or, if the page survived, tap "已重新登录，重新检查".
     */
    fun openOfficialSchoolLogin() {
        val activity = bridge.activity()
        Toast.makeText(activity, "请在「我的」重新登录学校账号，完成后重新打开宿舍电量", Toast.LENGTH_LONG).show()
        runCatching { activity.startActivity(Intent(activity, CampusActivity::class.java)) }
            .onFailure {
                Toast.makeText(activity, "无法打开校园登录入口，请返回首页进入「我的」", Toast.LENGTH_SHORT).show()
            }
    }

    fun clearNativePowerWindow() {
        legacyDormPicker.clear()
        legacyPowerHint = ""
        nativePowerTimeout?.cancel()
        nativePowerTimeout = null
        nativePowerPage = null
        powerCompatibility = null
        powerDetails = false
        if (module == "power") nativePowerRefresh.clear()
    }

    fun ownsNativePower(display: LegacyDisplayBridge, revision: Long): Boolean =
        nativePowerPage === display && revision == NativeExit.gate.revision && display.isCurrentPowerView()

    fun currentPowerCompatibility(): NativeDormCompatibility? = powerCompatibility
        ?.takeIf { ownsNativePower(it.source, it.revision) }?.signal

    fun displaysCurrentBinding(
        source: LegacyDisplayBridge, revision: Long, selected: (String) -> Boolean,
    ): Boolean = nativePowerRefresh.displaysCurrentBinding(source, revision, selected)

    private fun refreshNativePower() {
        val compatibility = currentPowerCompatibility() ?: return
        if (module != "power" || bridge.web() || !bridge.allowsServiceCallback() || nativePowerPage?.selectionIsCurrent() != true) return
        nativePowerRefresh.refresh(::ownsNativePower,
            compatibility.busy || dormPickBusy, powerSettling(System.currentTimeMillis()),
            { id, query ->
                bridge.requestNativeDormRefresh(id, query, serviceOwner) {
                    nativePowerRefresh.ownsPendingDispatch(id) { source, revision ->
                        ownsNativePower(source, revision) && source.selectionIsCurrent()
                    }
                }
            },
            { id ->
                nativePowerTimeout?.cancel()
                nativePowerTimeout = bridge.scope().launch {
                    delay(95_000)
                    nativePowerRefresh.expire(id, ::ownsNativePower)
                }
            },
        )
    }

    fun consumeNativeDormResult(id: String, data: JSONObject?, issue: String?): Boolean {
        if (dormFloorLookup.complete(id, data, issue, ::currentDormPick)) return true
        val wasBusy = powerDisplay.busy
        val consumed = nativePowerRefresh.complete(id, data, issue, ::ownsNativePower,
            LegacyDisplayBridge::recordNativePower)
        if (consumed && wasBusy && !powerDisplay.busy) {
            nativePowerTimeout?.cancel()
            nativePowerTimeout = null
        }
        return consumed
    }

    private fun powerAction(action: String) {
        if (action == "detail") {
            val nativeReady = nativePowerPage?.let { page ->
                powerDisplay.ledger?.last != null && ownsNativePower(page,NativeExit.gate.revision) &&
                    nativePowerRefresh.displaysCurrentBinding(page,NativeExit.gate.revision,page::displaysSelection)
            } == true
            if (module == "power" && !bridge.web() && !bridge.verifying() && bridge.allowsServiceCallback() &&
                (currentPowerCompatibility() != null || mayShowColdPowerHistory() || nativeReady)) powerDetails = true
            return
        }
        if (currentPowerCompatibility() == null) return
        if (action == "refresh") { refreshNativePower(); return }
        if (action != "pick") return
        if (dormDirectory == null) { openLegacyDormPicker(); return }
        val view = bridge.serviceView() ?: return
        if (module == "power" && !bridge.web() && view.url == SERVICE_ENTRY_URL && bridge.allowsServiceCallback())
            dormPick = NativeDormFloorLookup.Selection(view, NativeExit.gate.revision)
    }

    fun onPowerAction(action: String) = powerAction(action)

    private fun openLegacyDormPicker() {
        val view = bridge.serviceView() ?: return
        if (module != "power" || bridge.web() || view.url != SERVICE_ENTRY_URL || !bridge.allowsServiceCallback()) return
        nativePowerPage?.takeIf { it.source === view }?.armLegacyPicker(NativeExit.gate.revision) ?: return
        bridge.act("pick")
    }

    suspend fun loadNativeDormFloor(
        pick: NativeDormFloorLookup.Selection<WebView>, building: DormBuilding, floor: DormFloor,
    ): DormGroup? = dormFloorLookup.read(pick, building, floor, ::currentDormPick,
        { !bridge.web() && !powerDisplay.busy }, { staticDormLevels?.forBuilding(building)?.contains(floor) == true },
    ) { source, id, request, accepted ->
        source.evaluateJavascript(
            "window.nynuReadDormRoomChoices?.(" + JSONObject.quote(id) + "," + request + ")"
        ) { accepted(it == "true") }
    }

    private fun bindDormPick(pick: NativeDormFloorLookup.Selection<WebView>, choice: DormChoice) {
        if (!currentDormPick(pick)) { closeDormPick(); return }
        if (dormPickBusy || currentPowerCompatibility()?.busy == true || powerDisplay.busy) return
        val savedAt = System.currentTimeMillis()
        val selection = dormDirectory?.binding(choice, savedAt) ?: pick.floorRooms?.binding(choice, savedAt) ?: return
        val page = nativePowerPage ?: return
        dormPickBusy = true
        dormPickIssue = ""
        legacyDormPicker.clear()
        if (page.saveNativeBinding(pick.revision, selection)) {
            closeDormPick()
            refreshNativePower()
        } else {
            dormPickBusy = false
            dormPickIssue = "无法保存宿舍，请重试"
        }
    }

    fun onDormChoice(pick: NativeDormFloorLookup.Selection<WebView>, choice: DormChoice) = bindDormPick(pick, choice)

    fun fallbackDormPick(pick: NativeDormFloorLookup.Selection<WebView>) {
        val valid = currentDormPick(pick)
        closeDormPick()
        if (valid) openLegacyDormPicker()
    }
}
