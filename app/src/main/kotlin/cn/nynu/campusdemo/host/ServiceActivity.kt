package cn.nynu.campusdemo

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.os.Bundle
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import java.util.UUID
import java.util.function.BooleanSupplier
import kotlinx.coroutines.*
import org.json.JSONObject

// The WebView owns the existing service controllers and their verification dialogs.
// Only scoped, allow-listed service fields cross into the native caches.
//
// The Activity now only keeps the base-class overrides, the boot/route coroutine, the ActivityResult
// launcher and the panel composition glue. The state machines live in the sibling hosts:
//  - PowerServiceHost: native electricity page, official reader, dorm picker, cold history, details;
//  - ServiceLegacyWebHost: the old local WebView page, `NativeCampus` JS bridge and 12s fallback;
//  - LibraryServiceHost / LaundryServiceHost / MimiServiceHost: library, water/ujing and Mimi;
//  - ServiceRouting / ServiceImages: shared service routes and image helpers;
//  - ServicePage: the Compose views (Mimi panel, header, power overview, panel dispatcher).
internal class ServiceActivity : NativeServiceHostActivity<LegacyServicePageBridge>() {
    override fun createHostedMainBridge() = LegacyServicePageBridge(this)
    override fun learningVault(): LearningVault = checkNotNull(hostedLearningVault())
    override fun schoolVault(): LearningVault = checkNotNull(hostedSchoolVault())

    override fun finish() {
        super.finish()
        suppressCampusCloseTransition()
    }

    override fun finishAfterTransition() {
        super.finishAfterTransition()
        suppressCampusCloseTransition()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The provider is only invoked when the shared policy decides to clear.
        CampusImageCaches.trim(level)
    }

    private val module by lazy { intent.getStringExtra("module").orEmpty() }
    private var web = false
    private val localToolLaunchGate = CompatibilityToolLaunch()
    private var verifying = false
    private var data by mutableStateOf<JSONObject?>(null)
    private var error by mutableStateOf(false)
    private var fallback = false
    private var epoch = ""
    private var scopeKey = "scope"
    private var serviceOwner = ""
    private var mimi by mutableStateOf<MimiServiceHost?>(null)
    private val mimiPhotoPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        mimi?.onPhotoResult(uri)
    }
    private var library by mutableStateOf<LibraryServiceHost?>(null)
    private var laundry by mutableStateOf<LaundryServiceHost?>(null)
    internal val utilityPresentation: UtilityPresentation
        get() = if (error) UtilityPresentation.Failed else if (laundry?.ready == true) UtilityPresentation.Ready else UtilityPresentation.Checking
    private val utilityExit = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if ((key == null || key == scopeKey || key == "pendingLogout") && laundry?.ready == true && !allowsServiceCallback()) {
            runOnUiThread {
                if (laundry?.ready == true && !allowsServiceCallback()) {
                    laundry?.invalidate()
                    finish()
                }
            }
        }
    }

    // Session facts and callbacks are read lazily, so both hosts observe the values assigned by the
    // boot coroutine and never keep a second copy of owner/epoch/web/error state.
    private val hostBridge = object : PowerServiceHost.Bridge, ServiceLegacyWebHost.Bridge {
        override fun activity(): Activity = this@ServiceActivity
        override fun appContext(): Context = applicationContext
        override fun root(): FrameLayout? = this@ServiceActivity.root
        override fun assets(): AssetManager = this@ServiceActivity.assets
        override fun scope(): CoroutineScope = this@ServiceActivity.lifecycleScope
        override fun module(): String = this@ServiceActivity.module
        override fun epoch(): String = this@ServiceActivity.epoch
        override fun scopeKey(): String = this@ServiceActivity.scopeKey
        override fun serviceOwner(): String = this@ServiceActivity.serviceOwner
        override fun services(): SharedPreferences = this@ServiceActivity.services()
        override fun identityPrefs(): SharedPreferences = this@ServiceActivity.identityPrefs()
        override fun web(): Boolean = this@ServiceActivity.web
        override fun setWeb(value: Boolean) { this@ServiceActivity.web = value }
        override fun verifying(): Boolean = this@ServiceActivity.verifying
        override fun setVerifying(value: Boolean) { this@ServiceActivity.verifying = value }
        override fun fallback(): Boolean = this@ServiceActivity.fallback
        override fun setFallback(value: Boolean) { this@ServiceActivity.fallback = value }
        override fun data(): JSONObject? = this@ServiceActivity.data
        override fun setData(value: JSONObject?) { this@ServiceActivity.data = value }
        override fun isAlive(): Boolean = !this@ServiceActivity.isFinishing && !this@ServiceActivity.isDestroyed
        override fun serviceView(): WebView? = this@ServiceActivity.serviceView()
        override fun allowsServiceCallback(): Boolean = this@ServiceActivity.allowsServiceCallback()
        override fun post(block: () -> Unit) = this@ServiceActivity.runOnUiThread(block)
        override fun setError(value: Boolean) { this@ServiceActivity.error = value }
        override fun act(action: String) { this@ServiceActivity.act(action) }
        override fun requestDormReading(id: String, params: String, owner: String) =
            this@ServiceActivity.requestDormReading(id, params, owner)
        override fun requestNativeDormRefresh(id: String, params: String, owner: String, owns: BooleanSupplier) =
            this@ServiceActivity.requestNativeDormRefresh(id, params, owner, owns)
        override fun headerHeight(): Int = this@ServiceActivity.headerHeight()
        override fun presentLayers() = this@ServiceActivity.presentNativeServiceLayers(
            this@ServiceActivity.web, this@ServiceActivity.verifying,
        )
        override fun compatibilityTools(): CompatibilityToolLaunch = localToolLaunchGate
        override fun lifecycle(): Lifecycle = this@ServiceActivity.lifecycle
        override fun openService(destination: String) { this@ServiceActivity.openService(destination) }
        override fun openCompatibilityTimetable(owner: String, epoch: String) =
            this@ServiceActivity.openCompatibilityTimetable(owner, epoch)
        override fun powerComplete(id: String, data: JSONObject?, issue: String?) =
            this@ServiceActivity.powerComplete(id, data, issue)
        override fun onOldPageRestarted() { this@ServiceActivity.laundry?.onOldPageRestarted() }
        override fun onOldPageReady() { this@ServiceActivity.laundry?.onOldPageReady() }
        override fun finishService() { this@ServiceActivity.finish() }
    }
    private val powerHost = PowerServiceHost(hostBridge)
    private val legacyWeb = ServiceLegacyWebHost(hostBridge, powerHost)
    private val panelHost = object : ServicePanelHost {
        override val module: String get() = this@ServiceActivity.module
        override val error: Boolean get() = this@ServiceActivity.error
        override val data: JSONObject? get() = this@ServiceActivity.data
        override val epoch: String get() = this@ServiceActivity.epoch
        override val scopeKey: String get() = this@ServiceActivity.scopeKey
        override val serviceOwner: String get() = this@ServiceActivity.serviceOwner
        override val mimi: MimiServiceHost? get() = this@ServiceActivity.mimi
        override val library: LibraryServiceHost? get() = this@ServiceActivity.library
        override val laundry: LaundryServiceHost? get() = this@ServiceActivity.laundry
        override val utilityPresentation: UtilityPresentation get() = this@ServiceActivity.utilityPresentation
        override val powerHost: PowerServiceHost get() = this@ServiceActivity.powerHost
        override fun goBack() { this@ServiceActivity.goBack() }
        override fun finishService() { this@ServiceActivity.finish() }
        override fun act(action: String) { this@ServiceActivity.act(action) }
        override fun currentView(): WebView? = this@ServiceActivity.serviceView()
        override fun openLaundryFavorite(key: FavoriteKey, revision: Int, capturedEpoch: String) {
            this@ServiceActivity.openLaundryFavorite(key, revision, capturedEpoch)
        }
        override fun useLaundryNearbyControl(
            action: String, stamp: String, capturedEpoch: String, capturedView: WebView?, capturedRevision: Long,
        ) {
            this@ServiceActivity.useLaundryNearbyControl(action, stamp, capturedEpoch, capturedView, capturedRevision)
        }
        override fun chooseLaundryNearbyFloor(floor: String, stamp: String, capturedEpoch: String) {
            this@ServiceActivity.chooseLaundryNearbyFloor(floor, stamp, capturedEpoch)
        }
        override fun openLaundryNearby(key: FavoriteKey, stamp: String, capturedEpoch: String) {
            this@ServiceActivity.openLaundryNearby(key, stamp, capturedEpoch)
        }
    }

    override fun nativeHost() = true

    private val readBacklog = NativeServiceReadBacklog()
    override fun usesNativeReadBacklog(module: String, operation: String) = scheduledCampusRead(module, operation)

    override fun allowsLibraryReadPrincipal(account: String?): Boolean =
        allowsServiceCallback() && ownsLibraryReadPrincipal(serviceOwner, account)

    override fun dispatchNativeRead(
        module: String, operation: String, source: java.util.function.BooleanSupplier, task: Runnable, busy: Runnable
    ): Boolean {
        if (!usesNativeReadBacklog(module, operation)) return false
        val originalEpoch = epoch
        val originalScope = scopeKey
        val revision = NativeExit.gate.revision
        readBacklog.submit({
            source.asBoolean && this.module == module && revision == NativeExit.gate.revision &&
                ownsServiceEpoch(originalEpoch, services().getString(originalScope, null), NativeExit.blocked(this))
        }, task, busy)
        return true
    }

    override fun onResume() {
        super.onResume()
        localToolLaunchGate.resume()
        laundry?.onResume()
    }

    override fun onDestroy() {
        if (module == "water" || module == "ujing") {
            identityPrefs().unregisterOnSharedPreferenceChangeListener(utilityExit)
            services().unregisterOnSharedPreferenceChangeListener(utilityExit)
        }
        if (module == "power") powerHost.unregisterExitListener()
        library?.onDestroy()
        library = null
        laundry?.onDestroy()
        laundry = null
        mimi?.onDestroy()
        mimi = null
        powerHost.releaseNativePower(markError = false)
        powerHost.clearNativePowerWindow()
        readBacklog.close()
        super.onDestroy()
    }

    override fun allowsServiceCallback() =
        ownsServiceEpoch(epoch, services().getString(scopeKey, null), NativeExit.blocked(this))
    override fun nativeLibraryLoanRead(reader: String): LibrarySync.LoanReadLoop =
        library?.loanRead(reader) ?: LibraryLoanReadLoop(reader)
    override fun librarySilentResult(id: String, renew: Boolean, data: JSONObject?, issue: String?) {
        if (library?.deliver(id, data, issue) == true) return
        super.librarySilentResult(id, renew, data, issue)
    }
    override fun nativeLibraryRenewAttempt(): java.util.function.BooleanSupplier =
        library?.renewAttempt() ?: LibraryRenewAttempt()

    override fun readDailyWaterSpend(session: String): JSONObject =
        waterDaily(java.time.LocalDate.now(campusZone)) { page -> IlifeReadApi.live.bills(session, page) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (campusServiceSurface(module) != CampusServiceSurface.FEATURE) { finish(); return }
        if (module == "library" && nativeLibraryLaunch(intent.getStringExtra("command")) != LibraryLaunchRoute.PERSONAL) {
            finish(); return
        }
        onBackPressedDispatcher.addCallback(this) { goBack() }
        val overlay = ComposeView(this).apply {
            isClickable = true
            setContent { ServiceTheme { Panel() } }
        }
        val webBack = ComposeView(this).apply {
            visibility = View.GONE
            setContent { ServiceTheme { Surface { ServiceHeader(module, false, false, { goBack() }, {}) } } }
        }
        attachNativeServiceLayers(overlay, webBack, headerHeight())
        if (module == "power") powerHost.registerExitListener()
        lifecycleScope.launch {
            try {
                val revision = NativeExit.gate.revision
                withContext(Dispatchers.IO) {
                    check(!NativeExit.blocked(this@ServiceActivity))
                    val store = RoomStore(applicationContext)
                    val owner = store.restore().owner
                    require(validOwner(owner) || owner.isEmpty() && module == "cats")
                    scopeKey = if (owner.isEmpty()) "guest_scope" else "scope"
                    serviceOwner = owner
                    val prefs = services()
                    check(NativeExit.gate.write({ identityPrefs().getBoolean("pendingLogout", false) }) {
                        if (revision != NativeExit.gate.revision) false else {
                            epoch = prefs.getString(scopeKey, null) ?: UUID.randomUUID().toString()
                            prefs.contains(scopeKey) || run {
                                prefs.edit().putString(scopeKey, epoch).apply()
                                true
                            }
                        }
                    })
                    if (module == "power") powerHost.loadDirectory()
                }
                check(revision == NativeExit.gate.revision && !NativeExit.blocked(this@ServiceActivity))
                if (module == "cats") {
                    val host = MimiServiceHost(
                        appContext = applicationContext,
                        scope = lifecycleScope,
                        bridge = object : MimiServiceHost.Bridge {
                            override fun currentEpoch(): String = this@ServiceActivity.epoch
                            override fun scopeKey(): String = this@ServiceActivity.scopeKey
                            override fun serviceOwner(): String = this@ServiceActivity.serviceOwner
                            override fun currentRevision(): Long = NativeExit.gate.revision
                            override fun allowsCallback(): Boolean = allowsServiceCallback()
                            override fun isAlive(): Boolean = !isFinishing && !isDestroyed
                            override fun pendingLogout(): Boolean = identityPrefs().getBoolean("pendingLogout", false)
                            override fun hostedNetwork(): CampusNetwork? = hostedCampusNetwork()
                            override fun postMain(block: () -> Unit) = runOnUiThread(block)
                            override fun finishIfAlive() {
                                if (!isFinishing && !isDestroyed) finish()
                            }
                            override fun launchPicker(): Boolean = runCatching { mimiPhotoPicker.launch("image/*") }.isSuccess
                            override fun toast(text: String) {
                                Toast.makeText(this@ServiceActivity, text, Toast.LENGTH_SHORT).show()
                            }
                            override fun readSeed(): String =
                                assets.open("cats-seed.json").bufferedReader().use { it.readText() }
                            override fun origin(): String = getString(R.string.campus_service_origin)
                            override fun filesDir(): java.io.File = this@ServiceActivity.filesDir
                            override fun servicePrefs(): SharedPreferences = services()
                        },
                    )
                    mimi = host
                    host.start(revision)
                } else {
                    if (module == "power") {
                        // Native first: the old page is not loaded on success. If the bundled directory
                        // or the official host cannot be prepared, keep the existing old-page path as the
                        // Legacy/compat fallback (its own gates and read ownership remain unchanged).
                        if (!setupNativePower(revision)) {
                            // Page/account already gone (back, logout, replacement): never open the old page.
                            if (isFinishing || isDestroyed || NativeExit.blocked(this@ServiceActivity) ||
                                revision != NativeExit.gate.revision) return@launch
                            powerHost.coldPowerHistory = withContext(Dispatchers.IO) {
                                preparePowerCompatibilityBoot()
                                powerHost.restoreColdPowerHistory(revision)
                            }
                            check(revision == NativeExit.gate.revision && !NativeExit.blocked(this@ServiceActivity))
                            openMainPage()
                        }
                    } else if (module == "library") {
                        val host = LibraryServiceHost(
                            activity = this@ServiceActivity,
                            hostCallbacks = this@ServiceActivity,
                            root = requireNotNull(root),
                            bridge = object : LibraryServiceHost.Bridge {
                                override fun scopeKey(): String = this@ServiceActivity.scopeKey
                                override fun stale(): Boolean =
                                    runCatching { identityPrefs().getBoolean("pendingLogout", false) }.getOrDefault(true) ||
                                        NativeExit.blocked(this@ServiceActivity) ||
                                        runCatching { services().getString(scopeKey, null) }.getOrNull() != epoch
                                override fun post(block: () -> Unit) = runOnUiThread(block)
                            },
                        )
                        library = host
                        host.start()
                    } else if (module == "water" || module == "ujing") {
                        check(!isFinishing && !isDestroyed && allowsServiceCallback())
                        val host = LaundryServiceHost(
                            applicationContext,
                            object : LaundryServiceHost.Bridge {
                                override fun legacyView(): WebView? = serviceView()
                                override fun entryUrl(): String = SERVICE_ENTRY_URL
                                override fun showLegacy(visible: Boolean): Boolean {
                                    if (serviceView() == null) return false
                                    web = visible
                                    presentNativeServiceLayers(web, verifying)
                                    return true
                                }
                            },
                        )
                        laundry = host
                        host.start(ujing = module == "ujing")
                        identityPrefs().registerOnSharedPreferenceChangeListener(utilityExit)
                        services().registerOnSharedPreferenceChangeListener(utilityExit)
                        if (!allowsServiceCallback()) finish()
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
        }
    }

    /** Only the existing electricity fallback opens the bundled local app document. */
    private fun preparePowerCompatibilityBoot() = legacyWeb.preparePowerCompatibilityBoot()

    private fun setupNativePower(revision: Long) = powerHost.setupNativePower(revision)

    private fun headerHeight() = (52 * resources.displayMetrics.density).toInt()

    override fun showLearningVerification(visible: Boolean) =
        presentNativeServiceVerification(visible, { web }) { verifying = it }

    override fun configureServiceView(view: WebView) = legacyWeb.configureServiceView(view)

    override fun serviceReady(view: WebView) = legacyWeb.serviceReady(view)

    override fun consumeNativeDormResult(id: String, data: JSONObject?, issue: String?): Boolean =
        powerHost.consumeNativeDormResult(id, data, issue)

    private fun openLaundryFavorite(key: FavoriteKey, revision: Int, capturedEpoch: String) {
        val view = serviceView() ?: return
        val snapshot = data ?: return
        if (module != "ujing" || !allowsServiceCallback() || view.url != SERVICE_ENTRY_URL ||
            !sameLaundryFavoriteSelection(epoch, capturedEpoch, snapshot.optString("stage"),
                snapshot.optBoolean("busy"), laundryFavoriteShelf(snapshot.optJSONObject("favoriteShelf")), revision, key))
            return
        view.evaluateJavascript("window.nynuOpenLaundryFavorite?.(" + JSONObject.quote(key.kind.wire) +
            "," + JSONObject.quote(key.id) + "," + revision + ")", null)
    }

    private fun useLaundryNearbyControl(
        action: String, stamp: String, capturedEpoch: String, capturedView: WebView?, capturedRevision: Long,
    ) {
        val view = serviceView() ?: return
        val current = data ?: return
        if (module != "ujing" || web || verifying || capturedView !== view || capturedRevision != NativeExit.gate.revision ||
            capturedEpoch != epoch || !allowsServiceCallback() || view.url != SERVICE_ENTRY_URL) return
        val browsing = current.optString("stage") == "nearby"
        val navigation = laundryNearbyNavigation(current.optJSONObject("nearbyShelf")?.optJSONObject("navigation"))
        if (!nearbyControlAllowed(navigation, stamp, action, browsing, current.optBoolean("busy"))) return
        view.evaluateJavascript("window.nynuChooseLaundryNearbyControl?.(" + JSONObject.quote(action) +
            "," + JSONObject.quote(stamp) + ")", null)
    }

    private fun chooseLaundryNearbyFloor(floor: String, stamp: String, capturedEpoch: String) {
        val view = serviceView() ?: return
        val current = data ?: return
        val busy = current.optBoolean("busy")
        if (module != "ujing" || capturedEpoch != epoch || !allowsServiceCallback() || view.url != SERVICE_ENTRY_URL ||
            !nearbyFloorAllowed(laundryNearbyShelf(current.optJSONObject("nearbyShelf"), busy),
                stamp, floor, current.optString("stage") == "nearby", busy))
            return
        view.evaluateJavascript("window.nynuChooseLaundryFloor?.(" + JSONObject.quote(floor) +
            "," + JSONObject.quote(stamp) + ")", null)
    }

    private fun openLaundryNearby(key: FavoriteKey, stamp: String, capturedEpoch: String) {
        val view = serviceView() ?: return
        val current = data ?: return
        if (module != "ujing" || capturedEpoch != epoch || !allowsServiceCallback() || view.url != SERVICE_ENTRY_URL ||
            current.optString("stage") != "nearby" || current.optBoolean("busy")) return
        val shelf = laundryNearbyShelf(current.optJSONObject("nearbyShelf"), false) ?: return
        if (shelf.stamp != stamp || shelf.rows.none { it.key == key }) return
        view.evaluateJavascript("window.nynuOpenLaundryNearby?.(" + JSONObject.quote(key.kind.wire) +
            "," + JSONObject.quote(key.id) + "," + JSONObject.quote(stamp) + ")", null)
    }

    private fun act(action: String) {
        val view = serviceView() ?: return
        if (view.url == SERVICE_ENTRY_URL)
            view.evaluateJavascript("window.nynuAction && window.nynuAction(" + JSONObject.quote(action) + ")", null)
    }

    private fun goBack() {
        if (module == "cats") {
            if (mimi?.back() != true) finish()
            return
        }
        val nativePower = powerHost.powerNativeFlow
        if (module == "power" && nativePower != null) {
            if (!nativePower.back()) finish()
            return
        }
        if (module == "ujing") {
            if (laundry?.onBack() == true) return
            finish()
            return
        }
        if (powerHost.dormPick != null) { if (!powerHost.dormPickBusy) powerHost.closeDormPick(); return }
        if (cancelServiceVerification()) return
        if (module == "power" && !web && powerHost.powerDetails) { powerHost.powerDetails = false; return }
        if (fallback) { finish(); return }
        if (web || data?.has("choices") == true || module == "ujing" && data?.optString("stage") in listOf("nearby","favorites","availability","scanned") || data?.has("sheet") == true)
            act("back")
        else finish()
    }

    @Composable
    private fun NativeMimiPanel(host: MimiNativeSession?) {
        ServiceMimiPanel(host, mimi, error, ::goBack, ::finish)
    }

    @Composable
    private fun Panel() {
        CampusServiceEntrance {
            if (module == "cats") {
                NativeMimiPanel(mimi?.nativeMimi)
            } else {
                ServicePanelContent(panelHost)
            }
        }
    }
}
