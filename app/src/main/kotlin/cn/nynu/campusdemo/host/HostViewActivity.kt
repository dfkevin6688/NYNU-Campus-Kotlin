package cn.nynu.campusdemo

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebSettings
import android.widget.FrameLayout
import java.util.concurrent.ExecutorService
import org.json.JSONObject
import java.util.function.BiPredicate
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import cn.nynu.campusdemo.common.CampusWindowTheme
import cn.nynu.campusdemo.host.HostAccountReadLifetime
import cn.nynu.campusdemo.host.HostServiceLayers
import cn.nynu.campusdemo.host.HostServiceTransportLifetime
import cn.nynu.campusdemo.host.HostMainCallbacks
import cn.nynu.campusdemo.host.HostPickerCallbacks

/**
 * Owns the app's Android host view lifecycle in both variants. Variant ServiceBase still provides
 * the platform Activity; MainActivity retains all origin policies, bridge registration and services.
 */
internal abstract class HostViewActivity<Bridge : Any> : ServiceBase() {
    @JvmField protected var root: FrameLayout? = null
    @JvmField @Volatile protected var screen: WebView? = null
    @JvmField @Volatile protected var mainBridge: Bridge? = null
    @JvmField protected val pageRecovery = HostPageRecovery()
    private val accountRead = HostAccountReadLifetime(AccountSync::start, AccountSync::close)
    private val filePicker = HostPickerCallbacks<WebView, Array<Uri>>()
    private val campusTransport = HostServiceTransportLifetime<CampusNetwork>(CampusNetwork::close)
    private val serviceLayers = HostServiceLayers<View>(
        allowPageAccessibility = { page, enabled ->
            page.importantForAccessibility = if (enabled) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        },
        setLayerVisible = { layer, visible -> layer.visibility = if (visible) View.VISIBLE else View.GONE },
        raise = View::bringToFront,
    )

    // This local lease still synchronizes on the concrete Activity instance.
    @JvmField protected val homeworkForeground = LegacyHomeworkForegroundWindow(this)

    protected abstract fun nativeHost(): Boolean
    protected abstract fun allowsServiceCallback(): Boolean
    protected abstract fun cancelServiceVerification(): Boolean

    // MainActivity continues to define its approved page and camera result/URI policy.
    protected abstract fun ownsPickerPage(origin: WebView): Boolean
    protected abstract fun resolveApprovedCameraFallback(): Array<Uri>?

    @Suppress("DEPRECATION")
    protected fun localPickerChrome(authorizedCapture: Supplier<Intent>): WebChromeClient =
        HostBrowserUi.chrome(filePicker, ::ownsPickerPage, authorizedCapture,
            HostPickerCallbacks.ACTIVITY_REQUEST_CODE, ::startActivityForResult)

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    protected override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        filePicker.completeActivityResult(requestCode, resultCode == Activity.RESULT_OK, ::ownsPickerPage,
            Supplier { data?.data?.let { arrayOf(it) } }, ::resolveApprovedCameraFallback)
    }

    protected fun startHostedCampusNetwork(reply: CampusNetwork.Reply) =
        campusTransport.start(nativeHost()) { CampusNetwork(this, reply) }

    protected fun hostedCampusNetwork(): CampusNetwork? = campusTransport.open()

    protected fun existingHostedCampusNetwork(): CampusNetwork? = campusTransport.existing()

    protected fun closeHostedCampusNetwork() = campusTransport.close()

    protected fun serviceView(): WebView? = screen

    protected fun attachNativeServiceLayers(content: View, back: View, headerHeight: Int) {
        val parent = requireNotNull(root)
        serviceLayers.mount(content, back,
            { parent.addView(it, FrameLayout.LayoutParams(-1, -1)) },
            { parent.addView(it, FrameLayout.LayoutParams(-1, headerHeight)) })
    }

    protected fun presentNativeServiceLayers(web: Boolean, verifying: Boolean) =
        serviceLayers.present(screen, web, verifying)

    protected fun showHostedVerification(visible: Boolean) =
        HostViewPresentation.showUnderlay(screen, visible)

    protected fun presentNativeServiceVerification(visible: Boolean, web: () -> Boolean, publish: (Boolean) -> Unit) =
        serviceLayers.presentVerification(visible, { screen }, web, HostViewPresentation::showUnderlay, publish)

    protected fun startHostedAccountRead(reader: AccountSync) = accountRead.start(reader)
    protected fun hasHostedAccountRead() = accountRead.current != null
    protected fun ownsHostedAccountRead(reader: AccountSync) = accountRead.current === reader
    protected fun hostedAccountReadKind(): String? = accountRead.current?.kind()
    protected fun cancelHostedAccountVerification() = accountRead.current?.cancelVerification() ?: false
    protected fun clearHostedAccountRead() = accountRead.clear()
    protected fun closeHostedAccountRead() = accountRead.close()
    protected fun closeAndClearHostedAccountRead() = accountRead.closeAndClear()
    protected fun releaseInterruptedHostedAccountRead(clearTrajectory: Runnable) =
        accountRead.releaseForRecovery(pageRecovery, clearTrajectory, AccountSync::releaseForRecovery)

    private fun accountPageSink(): Consumer<String>? {
        val page = screen ?: return null
        return Consumer { script -> page.evaluateJavascript(script, null) }
    }

    protected fun finishHostedAccount(release: Runnable, data: JSONObject?, issue: String?, auth: Boolean) =
        HostMainCallbacks.accountFinished(release,
            BooleanSupplier { allowsServiceCallback() && screen != null && !isDestroyed && !isFinishing },
            Supplier(::accountPageSink), data, issue, auth)

    protected fun showHostedAccountStage(stage: String?) =
        HostMainCallbacks.accountStage(Supplier(::accountPageSink), stage)

    protected fun showHostedAccountStep(detail: String?) =
        HostMainCallbacks.accountStep(Supplier(::accountPageSink), detail)

    protected fun publishHostedAccountIdentity(identity: JSONObject?) {
        if (!allowsServiceCallback()) return
        val account = identity?.optString("schoolAccount")
        if (account != null && hostedSchoolAccount.matches(account)) {
            getPreferences(MODE_PRIVATE).edit().putString("confirmedSchoolAccount", account).apply()
        }
        HostMainCallbacks.accountIdentity(Supplier(::accountPageSink), identity)
    }

    protected fun mountLocalHost(openPage: Runnable) =
        HostActivityStartup.mount(this, BooleanSupplier { nativeHost() }, Consumer { root = it }, openPage)

    protected open fun onHostConfigurationChanged() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onHostConfigurationChanged()
        HostLocalPageEvents.systemTheme(screen)
    }

    override fun onStart() =
        foregroundStart({ super.onStart() }, System::currentTimeMillis, homeworkForeground::mark)

    override fun onStop() =
        foregroundStop(homeworkForeground::mark) { super.onStop() }

    override fun onResume() {
        super.onResume()
        HostLocalPageEvents.onResume(Supplier { screen }, BooleanSupplier { allowsServiceCallback() })
    }

    override fun onNewIntent(intent: Intent) =
        routeSystemIntent(intent, { super.onNewIntent(it) }, { this.intent = it }, ::openLocalWidgetIntent)

    @Suppress("DEPRECATION")
    override fun onBackPressed() =
        HostLocalPageEvents.onBack(BooleanSupplier { nativeHost() },
            BooleanSupplier { cancelServiceVerification() }, Supplier { screen }, Runnable { super.onBackPressed() })

    private fun openLocalWidgetIntent(incoming: Intent?) =
        HostWidgetEvents.openLocalIntent(screen, incoming, CampusWidget.OPEN)

    /** The legacy application page has one fixed URL and one bridge registration. */
    protected fun openHostedMainPage(
        bridgeFactory: Supplier<Bridge>,
        markReady: Consumer<WebView>,
        restore: RendererExit,
        configureVariant: Runnable,
    ) = HostPageAssembly.open(this, Supplier { root!! }, Supplier { screen!! }, Consumer { screen = it },
        Runnable { prepareHostedMainPage(markReady, restore) },
        Runnable {
            val bridge = bridgeFactory.get()
            mainBridge = bridge
            checkNotNull(screen).addJavascriptInterface(bridge, MAIN_PAGE_BRIDGE)
        },
        configureVariant,
        Runnable { checkNotNull(screen).loadUrl(MAIN_PAGE) })

    /** Configures the existing local workspace, not official reader WebViews. */
    protected fun isHostedMainPage(page: WebView?): Boolean = page?.url == MAIN_PAGE

    private fun prepareHostedMainPage(
        markReady: Consumer<WebView>,
        restore: RendererExit,
    ) {
        val page = checkNotNull(screen)
        page.setBackgroundColor(CampusWindowTheme.themeBackgroundColor(this))
        page.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
            allowContentAccess = false
        }
        page.webChromeClient = localPickerChrome(Supplier { HostExternalIntents.cameraCaptureIntent(this) })
        page.webViewClient = localPageClient(
            BiPredicate { _, url -> url == MAIN_PAGE }, markReady, restore,
        )
    }

    protected fun localPageClient(
        approvedPage: BiPredicate<WebView, String?>,
        markReady: Consumer<WebView>,
        restore: RendererExit,
    ): WebViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String?) {
            forwardPageReady(view, { screen }, { candidate -> approvedPage.test(candidate, url) }) {
                HostLocalPageEvents.onPageReady(it, true, BooleanSupplier { nativeHost() },
                    Runnable { markReady.accept(it) }, Supplier { pageRecovery.consumePageReady() },
                    Runnable { openLocalWidgetIntent(intent) })
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            restore.exited(view, detail.didCrash())
            return true
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
    }

    fun interface RendererExit {
        fun exited(page: WebView, crashed: Boolean)
    }

    protected fun recoverSiblingRenderer(
        ownsInterruptedRead: BooleanSupplier,
        kind: String,
        preserveHint: Boolean,
        notifyFailure: Runnable,
        hasActiveRead: BooleanSupplier,
    ) = pageRecovery.siblingRendererExited(ownsInterruptedRead, kind, preserveHint, notifyFailure,
        hasActiveRead) { callback, delay -> root!!.postDelayed(callback, delay) }

    private fun canReopenHostedView(): Boolean = !isFinishing && !isDestroyed && screen == null

    protected fun restoreLocalHost(
        page: WebView,
        crashed: Boolean,
        pendingKind: Supplier<String?>,
        releaseInterruptedReads: Runnable,
        reopen: Runnable,
    ) = pageRecovery.rendererExited(BooleanSupplier { screen === page }, Runnable {
        mainBridge = null
        screen = null
    }, pendingKind, Runnable {
        removeHostedView(page, beforeDetach = {})
    }, Runnable {
        Log.w("NYNU", if (crashed) "Main WebView renderer crashed" else "Main WebView renderer exited")
    }, Consumer { root!!.post(it) }, ::canReopenHostedView, releaseInterruptedReads,
        SystemClock::elapsedRealtime, reopen, Consumer { retry ->
            HostLocalPresentation.showRendererRetry(this, root!!,
                { !isDestroyed && !isFinishing && screen == null }, retry)
        })

    protected fun disposeLocalHost(
        closeInbox: Runnable,
        reportWorker: ExecutorService,
        closeServices: Runnable,
    ) {
        filePicker.forget()
        HostOwnedShutdown.run(closeInbox, Runnable { mainBridge = null }, reportWorker, closeServices, Supplier { takePublishedView({ screen }, { screen = null }) },
            Consumer { page -> removeHostedView(page) { it.removeJavascriptInterface(MAIN_PAGE_BRIDGE) } })
        serviceLayers.forget()
    }

    private fun removeHostedView(page: WebView, beforeDetach: (WebView) -> Unit) =
        detachInOrder(page, beforeDetach, { root!!.removeView(it) }, WebView::destroy)

    companion object {
        private const val MAIN_PAGE = "file:///android_asset/index.html"
        private const val MAIN_PAGE_BRIDGE = "CampusAccount"
        private val hostedSchoolAccount = Regex("[A-Za-z0-9-]{4,40}")

        internal inline fun foregroundStart(platform: () -> Unit, clock: () -> Long, publish: (Long) -> Unit) {
            platform()
            publish(clock())
        }

        internal inline fun foregroundStop(publish: (Long) -> Unit, platform: () -> Unit) {
            publish(0)
            platform()
        }

        internal inline fun <Value : Any> routeSystemIntent(
            incoming: Value, platform: (Value) -> Unit, store: (Value) -> Unit, route: (Value) -> Unit,
        ) {
            platform(incoming)
            store(incoming)
            route(incoming)
        }

        internal fun <Page : Any> forwardPageReady(
            candidate: Page,
            published: () -> Page?,
            approved: (Page) -> Boolean,
            ready: (Page) -> Unit,
        ) {
            if (candidate === published() && approved(candidate)) ready(candidate)
        }

        internal fun <Page : Any> takePublishedView(published: () -> Page?, clear: () -> Unit): Page? {
            val page = published() ?: return null
            clear()
            return page
        }

        internal fun <Page : Any> detachInOrder(
            page: Page,
            unregister: (Page) -> Unit,
            detach: (Page) -> Unit,
            destroy: (Page) -> Unit,
        ) {
            unregister(page)
            detach(page)
            destroy(page)
        }
    }
}
