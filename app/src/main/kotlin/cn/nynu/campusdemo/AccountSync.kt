package cn.nynu.campusdemo

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONObject
import cn.nynu.campusdemo.common.CampusWindowTheme
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.host.WebViewSyncBase
import androidx.core.net.toUri

/**
 * Coordinator for one approved hidden-WebView sync. It owns the WebView, its generation and the
 * single active [SyncFlow]; shared state and actions live in [SyncContext].
 */
internal class AccountSync private constructor(
    host: Activity,
    root: FrameLayout,
    private val events: Host,
    private val kind: String,
    initialAccount: String,
    initialPassword: String,
    loginStarted: Long,
    scope: String?,
    remember: Boolean,
    manualSaved: Boolean,
    requestedPowerMode: String,
    requestedPowerParams: String,
    requestedPowerRequestId: String,
    nativeSchedule: Boolean
) : WebViewSyncBase<Activity>(host, root) {
    interface WorkUrls {
        fun get(id: String): String?
        fun put(id: String, url: String)
        fun remove(id: String)
        fun clear()
    }

    interface Host {
        fun learningWorkUrls(): WorkUrls? = null
        fun legacyPowerDiagnosticMode(): Boolean = false
        fun schoolTransportIssue(host: String?, httpStatus: Int, timeout: Boolean) = Unit
        fun schoolVault(): LearningVault
        fun clearSchoolPassword(): Boolean
        fun syncStage(stage: String)
        fun syncAuthenticated(identity: JSONObject?)
        fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean)
        fun syncRendererGone(sender: AccountSync, kind: String, message: String)
        fun learningVault(): LearningVault = throw UnsupportedOperationException()
        fun syncStep(detail: String): Unit = throw UnsupportedOperationException()
        fun showLearningVerification(visible: Boolean): Unit = throw UnsupportedOperationException()
        fun powerComplete(id: String, data: JSONObject?, issue: String?): Unit = throw UnsupportedOperationException()
    }

    @Throws(Exception::class)
    constructor(host: Activity, root: FrameLayout, events: Host, kind: String, account: String, password: String,
                loginStarted: Long, scope: String?, remember: Boolean, manualSaved: Boolean) :
        this(host, root, events, kind, account, password, loginStarted, scope, remember, manualSaved, "", "", "")

    @Throws(Exception::class)
    constructor(host: Activity, root: FrameLayout, events: Host, kind: String, account: String, password: String,
                loginStarted: Long, scope: String?, remember: Boolean, manualSaved: Boolean,
                powerMode: String, powerParams: String, powerRequestId: String) :
        this(host, root, events, kind, account, password, loginStarted, scope, remember, manualSaved,
            powerMode, powerParams, powerRequestId, false)

    private var activeFlow: SyncFlow? = null
    private val context = SyncContext(
        host = host,
        root = root,
        events = events,
        kind = kind,
        loginStarted = loginStarted,
        scope = scope,
        initialAccount = initialAccount,
        initialPassword = initialPassword,
        remember = remember,
        manualSaved = manualSaved,
        nativeSchedule = nativeSchedule,
        requestedPowerRequestId = requestedPowerRequestId,
        callbacks = callbacks,
        webNow = { web },
        generationNow = { generation },
        bumpGeneration = { generation++ },
        pollAction = { read() },
        closeSync = { close() },
        flowNow = { activeFlow }
    )

    init {
        activeFlow = when {
            context.power -> PowerSyncFlow(context, requestedPowerMode, requestedPowerParams)
            context.school -> SchoolSyncFlow(context)
            else -> LearningSyncFlow(context, scope)
        }
    }

    @Suppress("DEPRECATION")
    fun start() {
        context.debug("sync start kind=$kind school=${context.school} savedVault=${context.canUseSaved}")
        val browser = WebView(host)
        web = browser
        browser.setBackgroundColor(CampusWindowTheme.themeBackgroundColor(host))
        browser.alpha = 0f
        browser.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        browser.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        browser.isFocusable = false
        browser.settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = context.school
            domStorageEnabled = true
            // Avoid treating the old cached academic page as live session state.
            cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            allowContentAccess = false
            allowFileAccess = false
            saveFormData = false
            setSavePassword(false)
            userAgentString = context.userAgent
        }
        if (context.school || context.power) root.addView(browser, 0, FrameLayout.LayoutParams(-1, -1))
        else {
            context.verification.prepare(browser)
            context.timers.deadline = context.loginStarted + SyncContext.LOGIN_LIMIT
        }
        browser.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                context.debug("js " + message.messageLevel() + " @" + message.lineNumber())
                return true
            }
        }
        browser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (view !== web) return true
                if (!request.isForMainFrame) return false
                return activeFlow?.onNavigate(request.url) ?: true
            }

            override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
                if (view !== web) return
                generation++
                activeFlow?.onPageStarted(url)
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (view !== web || url != view.url) return
                if (context.school) (activeFlow as? SchoolSyncFlow)?.onPageCommitVisible(url)
                else context.schedule()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (view === web && url == view.url) activeFlow?.onPageFinished(url)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (view !== web || !request.isForMainFrame || context.expired()) return
                activeFlow?.onReceivedError(request, error)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (view !== web || !request.isForMainFrame || context.expired()) return
                activeFlow?.onHttpError(request, response.statusCode)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === web) {
                    android.util.Log.w("NYNU", if (detail.didCrash())
                        "Sync WebView renderer crashed" else "Sync WebView renderer exited")
                    releaseForRecovery()
                    val label = if (context.power) "电费" else if (context.school) "教务" else "学习通"
                    val message = activeFlow?.onRendererGone(detail) ?: (label + "页面已中断，请重试")
                    events.syncRendererGone(this@AccountSync, kind, message)
                }
                return true
            }
        }
        activeFlow?.start()
    }

    private fun read() {
        if (context.expired() || context.readBlocked()) return
        val browser = web ?: return
        val url = browser.url ?: return
        val uri = url.toUri()
        if (uri.toString() != context.lastLoggedUrl) {
            context.lastLoggedUrl = uri.toString()
            context.debug("url host=" + uri.host)
        }
        if (!context.allowed(uri)) {
            context.powerLog("blocked navigation")
            val issue = if (context.power) "官方服务暂不可用（" + uri.scheme + "://" + uri.host + "）" else "官方服务暂不可用"
            context.finish(null, issue, false)
            return
        }
        val current = generation
        val path = uri.path.orEmpty()
        activeFlow?.onRead(uri, path, current)
    }

    fun kind(): String = kind

    override fun close() = disposeWebView(true)

    fun releaseForRecovery() = disposeWebView(false)

    fun cancelVerification(): Boolean = context.cancelVerification()

    private fun disposeWebView(live: Boolean) {
        context.releaseCredentials()
        val browser = web
        if (browser != null) {
            if (live) context.hideVerification()
            else if (context.isVerifying()) events.showLearningVerification(false)
            context.verification.detach(browser)
        }
        super.close()
    }

    override fun onClosed() {
        activeFlow?.onClosed()
    }

    companion object {
        @JvmField @Volatile var debugLogging = false

        @JvmStatic
        fun debug(message: String) {
            if (debugLogging) android.util.Log.d("NYNU-SYNC", message)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun learning(activity: Activity, root: FrameLayout, events: Host, scope: String?): AccountSync =
            AccountSync(activity, root, events, "chaoxing", "", "", SystemClock.elapsedRealtime(),
                scope, false, false, "", "", "", false)

        @JvmStatic
        @Throws(Exception::class)
        fun timetable(activity: Activity, root: FrameLayout, events: Host, user: String,
                      secret: String, remember: Boolean): AccountSync =
            AccountSync(activity, root, events, "account", user, secret, SystemClock.elapsedRealtime(),
                "", remember, false, "", "", "", true)

        @JvmStatic
        @Throws(Exception::class)
        fun academic(activity: Activity, root: FrameLayout, events: Host, user: String,
                     kind: String, query: String?): AccountSync {
            require(kind in setOf("grades", "curriculum", "classroom", "school-cookie")) { "Unsupported academic reader" }
            return AccountSync(activity, root, events, kind, user, "", SystemClock.elapsedRealtime(),
                query, false, false, "", "", "", true)
        }

        internal inline fun legacyPowerDiagnosticsEnabled(power: Boolean, debug: () -> Boolean,
                                                          compatibility: () -> Boolean): Boolean =
            power && debug() && compatibility()

        @JvmStatic
        fun warmCampusProbe(context: Context) = SchoolSyncFlow.warmCampusProbe(context)

        @JvmStatic
        fun clearSchoolSession(complete: Runnable) = SchoolSyncFlow.clearSchoolSession(complete)

        @JvmStatic
        fun clearCampusSession(complete: Runnable) = SchoolSyncFlow.clearCampusSession(complete)
    }
}
