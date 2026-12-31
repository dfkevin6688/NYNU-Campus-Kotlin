package cn.nynu.campusdemo

import cn.nynu.campusdemo.host.ownsServiceEpoch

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
import androidx.lifecycle.lifecycleScope
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject
import cn.nynu.campusdemo.common.CampusImageCaches
import cn.nynu.campusdemo.host.appDependencies
import cn.nynu.campusdemo.feature.hot.HotNativePanel
import cn.nynu.campusdemo.feature.laundry.LaundryServiceHost
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.feature.library.LibraryLaunchRoute
import cn.nynu.campusdemo.feature.library.LibraryServiceHost
import cn.nynu.campusdemo.feature.cats.MimiNativeSession
import cn.nynu.campusdemo.feature.cats.MimiServiceHost
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.NativeServiceReadBacklog
import cn.nynu.campusdemo.feature.power.PowerServiceHost
import cn.nynu.campusdemo.designsystem.ServiceTheme
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.common.ownsLibraryReadPrincipal
import cn.nynu.campusdemo.common.scheduledCampusRead
import cn.nynu.campusdemo.feature.water.waterDaily
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.library.nativeLibraryLaunch
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.host.suppressCampusCloseTransition

private const val SERVICE_ENTRY_URL = "file:///android_asset/index.html"

internal class ServiceActivity : NativeServiceHostActivity<LegacyServicePageBridge>(), LibrarySync.Host {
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
    private val descriptor get() = ServiceRegistry.find(module)
    private var web = false
    private var verifying = false
    private var error by mutableStateOf(false)
    private var powerBootRevision: Long? = null
    private var libraryBootRevision: Long? = null
    private var epoch = ""
    private var scopeKey = "scope"
    private var serviceOwner = ""
    private var quizScopeOwner by mutableStateOf<String?>(null)
    private var mimi by mutableStateOf<MimiServiceHost?>(null)
    private val mimiPhotoPicker = registerForActivityResult(PickGalleryImage()) { uri ->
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

    private val hostBridge = object : PowerServiceHost.Bridge {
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
        override fun isAlive(): Boolean = !this@ServiceActivity.isFinishing && !this@ServiceActivity.isDestroyed
        override fun allowsServiceCallback(): Boolean = this@ServiceActivity.allowsServiceCallback()
        override fun post(block: () -> Unit) = this@ServiceActivity.runOnUiThread(block)
        override fun setError(value: Boolean) { this@ServiceActivity.error = value }
    }
    private val powerHost = PowerServiceHost(hostBridge)

    private val panelHost = object : ServicePanelHost {
        override val module: String get() = this@ServiceActivity.module
        override val error: Boolean get() = this@ServiceActivity.error
        override val mimi: MimiServiceHost? get() = this@ServiceActivity.mimi
        override val library: LibraryServiceHost? get() = this@ServiceActivity.library
        override val laundry: LaundryServiceHost? get() = this@ServiceActivity.laundry
        override val utilityPresentation: UtilityPresentation get() = this@ServiceActivity.utilityPresentation
        override val powerHost: PowerServiceHost get() = this@ServiceActivity.powerHost
        override fun goBack() { this@ServiceActivity.goBack() }
        override fun finishService() { this@ServiceActivity.finish() }
        override val quizOwner: String? get() = this@ServiceActivity.quizScopeOwner
        override fun quizAllowed(): Boolean = this@ServiceActivity.allowsServiceCallback()
        override fun retryPower() { setupNativePower() }
        override val canRetryPower: Boolean
            get() = powerBootRevision == NativeExit.gate.revision && allowsServiceCallback()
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
        laundry?.onResume()
    }

    override fun onDestroy() {
        val kind = descriptor?.kind
        if (kind == ServiceKind.WATER || kind == ServiceKind.LAUNDRY) {
            identityPrefs().unregisterOnSharedPreferenceChangeListener(utilityExit)
            services().unregisterOnSharedPreferenceChangeListener(utilityExit)
        }
        if (kind == ServiceKind.POWER) powerHost.unregisterExitListener()
        library?.onDestroy()
        library = null
        laundry?.onDestroy()
        laundry = null
        mimi?.onDestroy()
        mimi = null
        powerHost.releaseNativePower(markError = false)
        readBacklog.close()
        super.onDestroy()
    }

    override fun allowsServiceCallback() =
        (descriptor?.kind != ServiceKind.LIBRARY || libraryBootRevision == NativeExit.gate.revision) &&
            ownsServiceEpoch(epoch, services().getString(scopeKey, null), NativeExit.blocked(this))

    override fun readDailyWaterSpend(session: String): JSONObject =
        waterDaily(java.time.LocalDate.now(campusZone)) { page -> IlifeReadApi.live.bills(session, page) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (campusServiceSurface(module) != CampusServiceSurface.FEATURE) { finish(); return }
        val service = descriptor ?: run { finish(); return }
        val command = intent.getStringExtra("command").orEmpty()
        if (!service.allowsCommand(command)) { finish(); return }
        if (service.kind == ServiceKind.LIBRARY && nativeLibraryLaunch(command) != LibraryLaunchRoute.PERSONAL) {
            finish(); return
        }
        onBackPressedDispatcher.addCallback(this) { goBack() }
        val overlay = ComposeView(this).apply {
            isClickable = true
            setContent { ServiceTheme { Panel() } }
        }
        val webBack = ComposeView(this).apply {
            visibility = View.GONE
            setContent { ServiceTheme { Surface { ServiceHeader(module, ::goBack) } } }
        }
        attachNativeServiceLayers(overlay, webBack, headerHeight())
        if (service.kind == ServiceKind.POWER) powerHost.registerExitListener()
        lifecycleScope.launch {
            try {
                val revision = NativeExit.gate.revision
                withContext(Dispatchers.IO) {
                    check(!NativeExit.blocked(this@ServiceActivity))
                    val store = RoomStore(applicationContext)
                    val owner = store.restore().owner
                    require(validOwner(owner) || owner.isEmpty() && service.guestAllowed)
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
                    if (service.kind == ServiceKind.POWER) powerHost.loadDirectory()
                }
                check(revision == NativeExit.gate.revision && !NativeExit.blocked(this@ServiceActivity))
                quizScopeOwner = serviceOwner
                when (service.init) {
                ServiceInit.MIMI -> {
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
                            override fun launchPicker(): Boolean = runCatching { mimiPhotoPicker.launch(Unit) }.isSuccess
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
                }
                ServiceInit.POWER -> {
                    powerBootRevision = revision
                    setupNativePower()
                }
                ServiceInit.LIBRARY -> {
                        libraryBootRevision = revision
                        val host = LibraryServiceHost(
                            activity = this@ServiceActivity,
                            hostCallbacks = this@ServiceActivity,
                            root = requireNotNull(root),
                            bridge = object : LibraryServiceHost.Bridge {
                                override fun scopeKey(): String = this@ServiceActivity.scopeKey
                                override fun stale(): Boolean =
                                    runCatching { !allowsServiceCallback() }.getOrDefault(true)
                                override fun post(block: () -> Unit) = runOnUiThread(block)
                            },
                        )
                        library = host
                        host.start()
                }
                ServiceInit.UTILITY -> {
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
                        host.start(ujing = service.kind == ServiceKind.LAUNDRY)
                        identityPrefs().registerOnSharedPreferenceChangeListener(utilityExit)
                        services().registerOnSharedPreferenceChangeListener(utilityExit)
                        if (!allowsServiceCallback()) finish()
                }
                ServiceInit.HOT, ServiceInit.NONE -> Unit
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
        }
    }

    private fun setupNativePower() {
        val revision = powerBootRevision ?: return
        if (powerHost.powerNativeFlow == null) error = !powerHost.setupNativePower(revision)
    }

    private fun headerHeight() = (52 * resources.displayMetrics.density).toInt()

    override fun showLearningVerification(visible: Boolean) =
        presentNativeServiceVerification(visible, { web }) { verifying = it }

    private fun goBack() {
        when (descriptor?.kind) {
            ServiceKind.CATS -> {
                if (mimi?.back() != true) finish()
                return
            }
            ServiceKind.POWER -> {
                if (powerHost.powerNativeFlow?.back() != true) finish()
                return
            }
            ServiceKind.LAUNDRY -> {
                if (laundry?.onBack() == true) return
                finish()
                return
            }
            else -> Unit
        }
        if (cancelServiceVerification()) return
        finish()
    }

    @Composable
    private fun NativeMimiPanel(host: MimiNativeSession?) {
        ServiceMimiPanel(host, mimi, error, ::goBack, ::finish)
    }

    @Composable
    private fun Panel() {
        CampusServiceEntrance {
            when (descriptor?.init) {
                ServiceInit.HOT -> HotNativePanel(onExit = ::finish, environment = appDependencies.hotEnvironment())
                ServiceInit.MIMI -> NativeMimiPanel(mimi?.nativeMimi)
                else -> ServicePanelContent(panelHost)
            }
        }
    }
}
