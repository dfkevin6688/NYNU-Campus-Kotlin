package cn.nynu.campusdemo

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import java.net.URLEncoder
import java.util.Arrays
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import org.json.JSONObject
import org.json.JSONTokener
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.feature.library.LibraryLoanReadLoop
import cn.nynu.campusdemo.feature.library.LibraryLoanReadPort
import cn.nynu.campusdemo.host.WebViewSyncBase
import androidx.core.net.toUri

/** Reads loans and retains the existing one-shot renewal handoff in the official WebView. */
internal class LibrarySync @Throws(Exception::class) constructor(
    activity: Activity,
    private val callbacksHost: Host,
    root: FrameLayout,
    private val readSource: BooleanSupplier,
    loanRead: LoanReadLoop?,
    private val onResult: (JSONObject?, String) -> Unit,
) : WebViewSyncBase<Activity>(activity, root) {

    /** The caller supplies the official login vault and current account checks. */
    interface Host {
        fun allowsLibraryReadPrincipal(account: String?): Boolean
        fun allowsServiceCallback(): Boolean
        fun schoolVault(): LearningVault?
    }

    interface LoanReadLoop {
        val writeHandedOff: Boolean get() = false
        fun navigating()
        fun ready(address: String)
        fun step(address: String, port: LoanReadPort)
    }

    interface LoanReadPort : LibraryLoanReadPort

    private val librarySubmit = asset("library-submit.js")
    private val loanRead: LoanReadLoop = loanRead ?: object : LoanReadLoop {
        private val reader = LibraryLoanReadLoop(script("library-loan-reader.js"))

        override fun navigating() = reader.navigating()
        override fun ready(address: String) = reader.ready(address)
        override fun step(address: String, port: LoanReadPort) = reader.step(address, port)
    }
    private var loginAttempted = false
    private var submitting = false
    private var submitted = false
    private var completingSso = false
    private var submitTries = 0
    private var ssoTries = 0
    private var deadline = 0L
    private var loginDeadline = 0L
    private var pendingAccount: String? = null
    private var pendingPassword: String? = null

    private fun ownsRead(): Boolean = readSource.asBoolean && callbacksHost.allowsServiceCallback()

    private fun currentPersonalRead(): Boolean {
        if (ownsRead()) return true
        close()
        return false
    }

    private fun matchingSavedPrincipal(account: String): Boolean =
        callbacksHost.allowsLibraryReadPrincipal(account)

    fun start() {
        if (!currentPersonalRead()) return
        AccountSync.debug("library start")
        val view = createWebView(WebViewSyncBase.MOBILE_UA)
        web = view
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (view !== web) return true
                if (!ownsRead()) {
                    callbacks.post { if (view === web) currentPersonalRead() }
                    return true
                }
                val url = request.url
                val page = pageOf(url)
                val mainFrame = request.isForMainFrame
                if (LibrarySyncBoundary.navigation(page, url.scheme, mainFrame, request.method, loanRead.writeHandedOff)) return false
                if (mainFrame) callbacks.post {
                    if (view === web) finish(if (loanRead.writeHandedOff) "response" else "blocked")
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (view === web) loanRead.navigating()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (view !== web || url != view.url || !currentPersonalRead()) return
                val uri = url.toUri()
                val page = pageOf(uri)
                // Do not record a URL which can carry a ticket.
                AccountSync.debug("library page " + uri.host)
                if (loanRead.writeHandedOff && page != LibrarySyncBoundary.Page.Library) {
                    finish("response")
                } else if (page == LibrarySyncBoundary.Page.Blocked) {
                    finish("blocked")
                } else if (page == LibrarySyncBoundary.Page.Library) {
                    loanRead.ready(url)
                    schedule(250L)
                } else if (page == LibrarySyncBoundary.Page.Cas) {
                    if (!submitted) submitCredentials()
                } else if (page == LibrarySyncBoundary.Page.Return) {
                    completeSso()
                } else {
                    schedule(600L)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) callbacks.post { if (view === web) finish("network") }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === web) {
                    AccountSync.debug("library reader renderer gone crashed=" + detail.didCrash())
                    finish("renderer")
                }
                return true
            }
        }
        attach(view)
        deadline = SystemClock.elapsedRealtime() + LIMIT
        view.loadUrl(LibrarySyncBoundary.ENTRY)
        callbacks.postDelayed(watchdog, 1_000L)
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (web == null || !currentPersonalRead()) return
            if (SystemClock.elapsedRealtime() > deadline) { finish("timeout"); return }
            callbacks.postDelayed(this, 800L)
        }
    }

    private val poll = Runnable(::read)
    private fun schedule(delay: Long) {
        callbacks.removeCallbacks(poll)
        callbacks.postDelayed(poll, delay)
    }

    private fun read() {
        val source = web ?: return
        if (!currentPersonalRead()) return
        val url = source.url
        if (url == null) { schedule(300L); return }
        if (pageOf(url.toUri()) != LibrarySyncBoundary.Page.Library) {
            if (loanRead.writeHandedOff) finish("response")
            else if (loginAttempted && SystemClock.elapsedRealtime() > loginDeadline) finish("login")
            else schedule(400L)
            return
        }
        loanRead.step(url, object : LoanReadPort {
            override fun active() = web === source && url == source.url && ownsRead()
            override fun evaluate(script: String, callback: Consumer<String?>) {
                source.evaluateJavascript(script, callback::accept)
            }
            override fun wake(ms: Long) = schedule(ms)
            override fun officialLogin() = startLogin()
            override fun error(code: String) = finish(code)
            override fun done(data: JSONObject) = finish(data)
        })
    }

    private fun startLogin() {
        val source = web ?: return
        if (!currentPersonalRead()) return
        if (loginAttempted) { finish("login"); return }
        loginAttempted = true
        val vault = callbacksHost.schoolVault()
        if (vault == null || (vault.status() and 2) == 0) { finish("login"); return }
        val pair = vault.read()
        val account = pair?.getOrNull(0)
        val password = pair?.getOrNull(1)
        if (pair != null) Arrays.fill(pair, null)
        if (account == null || password == null || !matchingSavedPrincipal(account)) {
            finish("login")
            return
        }
        source.settings.userAgentString = WebViewSyncBase.DESKTOP_UA
        loginDeadline = SystemClock.elapsedRealtime() + 45_000L
        source.loadUrl(LibrarySyncBoundary.CAS_LOGIN)
        pendingAccount = account
        pendingPassword = password
    }

    private fun submitCredentials() {
        val source = web ?: return
        if (submitting || submitted || !currentPersonalRead()) return
        val uri = source.url?.let(Uri::parse) ?: return
        if (!LibrarySyncBoundary.credentialPage(pageOf(uri), uri.encodedPath)) return
        val account = pendingAccount
        val password = pendingPassword
        if (account == null || password == null || !matchingSavedPrincipal(account)) {
            finish("login")
            return
        }
        submitting = true
        try {
            val args = JSONObject().put("account", account).put("password", password)
            source.evaluateJavascript("($librarySubmit)($args)") { value ->
                if (source !== web) return@evaluateJavascript
                submitting = false
                if (!currentPersonalRead()) return@evaluateJavascript
                val result = LibrarySyncBoundary.parseObject(value)
                if (result?.optBoolean("submitted") == true) {
                    submitted = true
                    clearPending()
                    schedule(1_500L)
                    return@evaluateJavascript
                }
                val issue = result?.optString("error").orEmpty()
                if (issue == "captcha") {
                    clearPending()
                    finish("captcha")
                    return@evaluateJavascript
                }
                if ((issue == "form" || issue == "origin") && submitTries++ < 3) {
                    callbacks.postDelayed(::submitCredentials, 500L)
                    return@evaluateJavascript
                }
                clearPending()
                finish("login")
            }
        } catch (_: Exception) {
            clearPending()
            submitting = false
            finish("login")
        }
    }

    /** Use only the existing SSO handoff from the approved callback page. */
    private fun completeSso() {
        val source = web ?: return
        if (completingSso || !currentPersonalRead()) return
        val address = source.url ?: return
        if (pageOf(address.toUri()) != LibrarySyncBoundary.Page.Return) return
        completingSso = true
        source.evaluateJavascript("(() => { const h=document.documentElement.innerHTML;" + "const g=k=>(h.match(new RegExp(k + \"[: ]*'([^']*)'\"))||[])[1]||\"\";" + "return JSON.stringify({data:g(\"data\"),time:g(\"time\"),enc:g(\"enc\")}); })()") { value ->
            if (source !== web) return@evaluateJavascript
            completingSso = false
            if (!currentPersonalRead() || source.url != address) return@evaluateJavascript
            try {
                val data = LibrarySyncBoundary.parseObject(value)
                if (data != null) {
                    val ticketData = data.optString("data")
                    val time = data.optString("time")
                    val enc = data.optString("enc")
                    if (ticketData.isNotEmpty() && time.isNotEmpty() && enc.isNotEmpty()) {
                        source.loadUrl(LibrarySyncBoundary.SSO + Uri.encode(ticketData) +
                            "&time=" + Uri.encode(time) + "&enc=" + Uri.encode(enc))
                        return@evaluateJavascript
                    }
                }
            } catch (_: Exception) { }
            if (ssoTries++ < 10) callbacks.postDelayed(::completeSso, 350L)
            else finish("login")
        }
    }

    private fun finish(issue: String) {
        if (web == null || !currentPersonalRead()) return
        AccountSync.debug("library finish issue=$issue")
        close()
        onResult(null, issue)
    }

    private fun finish(data: JSONObject) {
        if (web == null || !currentPersonalRead()) return
        AccountSync.debug("library finish ok bytes=" + data.toString().length)
        try { CookieManager.getInstance().flush() } catch (_: Exception) { }
        close()
        onResult(data, "")
    }

    private fun clearPending() {
        pendingAccount = null
        pendingPassword = null
    }

    override fun onClosed() {
        loanRead.navigating()
        clearPending()
        completingSso = false
    }

    private fun pageOf(uri: Uri) =
        LibrarySyncBoundary.page(uri.scheme, uri.host, uri.port, uri.encodedUserInfo, uri.encodedPath)

    private companion object {
        const val LIMIT = 60_000L
    }
}

/** Exact origins of the existing silent reader. This classifier grants no session access. */
internal object LibrarySyncBoundary {
    const val LIBRARY = "mfindnynu.libsp.cn"
    const val SCHOOL = "authserver.nynu.edu.cn"
    const val CALLBACK = "lsp-s.chaoxing.com"
    const val RETURN_PATH = "/login_auth/cas/nysfxy/index"
    private const val CAS_PATH = "/authserver/login"
    private const val ORIGIN = "https://mfindnynu.libsp.cn"
    private const val SERVICE = "http://$CALLBACK$RETURN_PATH"
    const val ENTRY = "$ORIGIN/#/Home"
    val CAS_LOGIN = "https://$SCHOOL$CAS_PATH?service=" + URLEncoder.encode(SERVICE, "UTF-8")
    const val SSO = "https://mfindnynu.libsp.cn/find/sso/login/nynu/1?data="

    enum class Page { Library, Cas, Return, ReturnOther, Blocked }

    fun page(scheme: String?, host: String?, port: Int, userInfo: String?, path: String?): Page {
        if (host == null || userInfo != null) return Page.Blocked
        val tls = scheme.equals("https", ignoreCase = true) && (port == -1 || port == 443)
        val clear = scheme.equals("http", ignoreCase = true) && (port == -1 || port == 80)
        return when {
            tls && host.equals(LIBRARY, ignoreCase = true) -> Page.Library
            tls && host.equals(SCHOOL, ignoreCase = true) -> Page.Cas
            (tls || clear) && host.equals(CALLBACK, ignoreCase = true) && path == RETURN_PATH -> Page.Return
            tls && host.equals(CALLBACK, ignoreCase = true) -> Page.ReturnOther
            else -> Page.Blocked
        }
    }

    fun navigation(page: Page, scheme: String?, mainFrame: Boolean, method: String, writeHandedOff: Boolean = false) =
        page != Page.Blocked && (!mainFrame || !writeHandedOff || page == Page.Library) &&
            (!scheme.equals("http", ignoreCase = true) || mainFrame && method == "GET")

    fun credentialPage(page: Page, path: String?) = page == Page.Cas && path == CAS_PATH

    fun parseObject(value: String?): JSONObject? = try {
        when (val parsed = JSONTokener(value ?: "{}").nextValue()) {
            is JSONObject -> parsed
            is String -> JSONObject(parsed)
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}
