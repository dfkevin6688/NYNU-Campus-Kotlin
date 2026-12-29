package cn.nynu.campusdemo.feature.power

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.nynu.campusdemo.feature.power.BundledDormDirectory
import cn.nynu.campusdemo.feature.power.PowerDailyRefreshKeys
import cn.nynu.campusdemo.feature.power.PowerNativeBindingStore
import cn.nynu.campusdemo.feature.power.PowerNativeFlow
import cn.nynu.campusdemo.feature.power.PowerNativeReadingStore
import cn.nynu.campusdemo.feature.power.PowerNativeState
import cn.nynu.campusdemo.feature.power.PowerOfficialReadHost
import cn.nynu.campusdemo.feature.power.powerHomeSummary
import kotlinx.coroutines.*
import cn.nynu.campusdemo.BundledCampusDirectories
import cn.nynu.campusdemo.CampusActivity
import cn.nynu.campusdemo.common.DormDirectory
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.services
import cn.nynu.campusdemo.show

/** Native electricity page, official reads and scoped binding/ledger storage. */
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
        fun isAlive(): Boolean
        fun allowsServiceCallback(): Boolean
        fun post(block: () -> Unit)
        fun setError(value: Boolean)
    }

    private var dormDirectory: DormDirectory? = null
    private var staticDormLevels: StaticDormLevels? = null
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
                ?.takeIf { local -> local.areas.any { local.buildings(it).isNotEmpty() } }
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

    private fun powerNativeCurrent(owner: String, scope: String, revision: Long): Boolean =
        module == "power" && bridge.isAlive() &&
            revision == NativeExit.gate.revision && serviceOwner == owner && epoch == scope &&
            bridge.allowsServiceCallback() &&
            runCatching { !bridge.identityPrefs().getBoolean("pendingLogout", false) }.getOrDefault(false)

    /**
     * Build the native power page after the boot coroutine resolved owner/epoch/directory.
     * Official workspace/school auth/renew stays in `PowerOfficialReadHost` (existing `AccountSync("power")`
     * + `power-reader.js`); preferences/cache keep the existing `NativeDormPreference`/`MeterCache` gates.
     * If the asset is unavailable, the same authorization read supplies the in-memory directory.
     */
    fun setupNativePower(revision: Long): Boolean {
        val directory = dormDirectory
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
                checkFallbackVersion = directory == null,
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
                directory = directory?.let { BundledDormDirectory(it, staticDormLevels) },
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
                publish = { next ->
                    if (powerNativeCurrent(owner, scope, revision)) publishPowerNative(next, owner, scope, revision)
                },
                entryRefreshLast = {
                    preferences.load()?.let { binding ->
                        PowerDailyRefreshKeys.forBinding(owner, scope, binding)?.let { key ->
                            bridge.services().getLong(PowerDailyRefreshKeys.attempt(key), 0L)
                        }
                    } ?: 0L
                },
                entryRefreshMark = { at ->
                    NativeExit.gate.use(revision, { bridge.identityPrefs().getBoolean("pendingLogout", false) }, false) {
                        if (!powerNativeCurrent(owner, scope, revision)) false
                        else preferences.load()?.let { binding ->
                            PowerDailyRefreshKeys.forBinding(owner, scope, binding)?.let { key ->
                                val lastReadingAt = powerNativeState.ledger?.last?.at ?: 0L
                                PowerDailyRefreshKeys.claimAutomaticAttempt(
                                    prefs = bridge.services(),
                                    key = key,
                                    now = at,
                                    lastReadingAt = lastReadingAt,
                                ) { claimedAt ->
                                    bridge.services().edit()
                                        .putLong(PowerDailyRefreshKeys.attempt(key), claimedAt)
                                        .commit()
                                }
                            }
                        } ?: false
                    }
                },
                entryRefreshSuccessfulAt = {
                    preferences.load()?.let { binding ->
                        PowerDailyRefreshKeys.forBinding(owner, scope, binding)?.let { key ->
                            bridge.services().getLong(PowerDailyRefreshKeys.success(key), 0L)
                        }
                    } ?: 0L
                },
                entryRefreshSuccess = { at ->
                    NativeExit.gate.use(revision, { bridge.identityPrefs().getBoolean("pendingLogout", false) }, false) {
                        if (!powerNativeCurrent(owner, scope, revision)) false
                        else preferences.load()?.let { binding ->
                            PowerDailyRefreshKeys.forBinding(owner, scope, binding)?.let { key ->
                                bridge.services().edit()
                                    .putLong(PowerDailyRefreshKeys.success(key), at)
                                    .putString(PowerDailyRefreshKeys.successSource(key), "foreground_auto")
                                    .apply()
                                true
                            }
                        } ?: false
                    }
                },
            )
            // Start in the quiet entry state while the cached binding/reading is restored.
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
    private fun publishPowerNative(next: PowerNativeState, owner: String, scope: String, revision: Long) {
        val completed = powerNativeState.readingBusy && !next.readingBusy
        powerNativeState = next
        val entry = powerHomeSummary(
            owner,
            scope,
            roomSelected = next.binding != null && next.roomLabel != null,
            ledger = next.ledger,
        ) ?: return
        NativeExit.gate.use(revision, { bridge.identityPrefs().getBoolean("pendingLogout", false) }, false) {
            if (!powerNativeCurrent(owner, scope, revision)) false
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
}
