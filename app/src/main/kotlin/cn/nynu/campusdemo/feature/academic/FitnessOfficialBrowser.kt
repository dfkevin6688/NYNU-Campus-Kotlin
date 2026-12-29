package cn.nynu.campusdemo.feature.academic

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/** Opens the official sports entry using the default WebView profile for normal CAS redirects. */
internal class FitnessOfficialBrowser(private val allowSchoolVerification: Boolean) {
    private val handler = Handler(Looper.getMainLooper())
    private var view: WebView? = null
    private val attached = CompletableDeferred<WebView?>()
    private val opening = CompletableDeferred<FitnessResult.Failure?>()
    private val deadline = Runnable {
        val waitingForSchool = verificationStarted ||
            (schoolPageFinished && FitnessBrowserRules.login(view?.url.orEmpty()))
        failNavigation(if (waitingForSchool) FitnessResult.Failure.Login else FitnessResult.Failure.PageTimeout)
    }
    private var schoolPageFinished = false
    private var verificationStarted = false
    private var ready = false
    private var sequence = 0
    var showingVerification by mutableStateOf(false)
        private set

    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context): View {
        val browser = try {
            WebView(context)
        } catch (_: RuntimeException) {
            attached.complete(null)
            return View(context)
        }
        browser.isSaveEnabled = false
        browser.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        browser.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser, false)
        browser.webViewClient = Client()
        view = browser
        attached.complete(browser)
        return browser
    }

    fun release(browser: View) {
        if (browser !is WebView) return
        if (browser === view) {
            failNavigation(FitnessResult.Failure.Cancelled)
            view = null
        }
        browser.destroy()
    }

    fun display(browser: View, visible: Boolean) {
        browser.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    suspend fun read(request: FitnessRequestFence.Request): FitnessResult {
        val browser = attached.await() ?: return FitnessResult.Failure.WebViewUnavailable
        if (browser !== view) return FitnessResult.Failure.Network
        handler.postDelayed(deadline, 20_000L)
        browser.loadUrl(FitnessBrowserRules.ENTRY)
        opening.await()?.let { return it }
        return withTimeoutOrNull(20_000L) { readFromPage(browser, request) }
            ?: FitnessResult.Failure.Network
    }

    private fun isReady(browser: WebView) =
        browser === view && ready && FitnessBrowserRules.ready(browser.url.orEmpty())

    private suspend fun readFromPage(browser: WebView, request: FitnessRequestFence.Request): FitnessResult {
        val script = withContext(Dispatchers.IO) {
            browser.context.assets.open("fitness-student-score.js").bufferedReader().use { it.readText() }
        }
        if (!isReady(browser)) return FitnessResult.Failure.Login
        val id = ++sequence
        val path = JSONObject.quote(FitnessBrowserRules.SCORE_PATH)
        try {
            return readReply(browser, script, path, id, request)
        } finally {
            if (browser === view) browser.evaluateJavascript(
                """
                (() => {
                    const read = window.__nynuFitnessRead;
                    if (read?.request !== $id) return;
                    delete window.__nynuFitnessRead;
                    read.abort.abort();
                })()
                """.trimIndent(), null,
            )
        }
    }

    private suspend fun readReply(
        browser: WebView, script: String, path: String, id: Int, request: FitnessRequestFence.Request,
    ): FitnessResult {
        if (browser.evaluate("($script)($path, ${request.year}, $id)") != "true") {
            return FitnessResult.Failure.Format
        }
        while (isReady(browser)) {
            val wrapped = browser.evaluate(
                """
                (() => {
                    const read = window.__nynuFitnessRead;
                    if (!read || read.request !== $id || !read.reply) return null;
                    delete window.__nynuFitnessRead;
                    return JSON.stringify(read.reply);
                })()
                """.trimIndent()
            )
            if (!isReady(browser)) break
            if (wrapped != "null") {
                val json = JSONTokener(wrapped).nextValue() as? String ?: return FitnessResult.Failure.Format
                val reply = JSONObject(json)
                return when (reply.optString("kind")) {
                    "body" -> parseFitnessScores(reply.getString("body"), request.owner)
                    "login" -> FitnessResult.Failure.Login
                    "network" -> FitnessResult.Failure.Network
                    else -> FitnessResult.Failure.Format
                }
            }
            delay(200)
        }
        return FitnessResult.Failure.Login
    }

    private fun failNavigation(failure: FitnessResult.Failure) {
        handler.removeCallbacks(deadline)
        ready = false
        showingVerification = false
        opening.complete(failure)
        view?.stopLoading()
    }

    private fun showSchoolVerification() {
        if (!allowSchoolVerification) return
        showingVerification = true
        if (verificationStarted) return
        verificationStarted = true
        handler.removeCallbacks(deadline)
        handler.postDelayed(deadline, 180_000L)
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(browser: WebView, request: WebResourceRequest): Boolean {
            if (browser !== view) return true
            if (FitnessBrowserRules.allowed(request.url.toString())) return false
            if (request.isForMainFrame) failNavigation(FitnessResult.Failure.BlockedPage)
            return true
        }

        override fun shouldInterceptRequest(browser: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (FitnessBrowserRules.allowed(request.url.toString())) return null
            return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(),
                ByteArrayInputStream(byteArrayOf()))
        }

        override fun onPageStarted(browser: WebView, url: String, icon: android.graphics.Bitmap?) {
            if (browser !== view) return
            if (!FitnessBrowserRules.allowed(url)) {
                failNavigation(FitnessResult.Failure.BlockedPage)
                return
            }
            ready = false
            schoolPageFinished = false
            if (!FitnessBrowserRules.login(url)) showingVerification = false
        }

        override fun onPageCommitVisible(browser: WebView, url: String) {
            if (browser !== view || browser.url != url || opening.isCompleted) return
            if (FitnessBrowserRules.login(url)) showSchoolVerification()
        }

        override fun onPageFinished(browser: WebView, url: String) {
            if (browser !== view || browser.url != url || opening.isCompleted) return
            when {
                FitnessBrowserRules.ready(url) -> {
                    handler.removeCallbacks(deadline)
                    showingVerification = false
                    ready = true
                    opening.complete(null)
                }
                FitnessBrowserRules.login(url) -> {
                    schoolPageFinished = true
                    showSchoolVerification()
                }
                !FitnessBrowserRules.entry(url) -> failNavigation(FitnessResult.Failure.UnexpectedPage)
            }
        }

        override fun onReceivedError(browser: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (browser === view && request.isForMainFrame) failNavigation(FitnessResult.Failure.Network)
        }

        override fun onReceivedHttpError(browser: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (browser === view && request.isForMainFrame) {
                val failure = if (response.statusCode == 401 || response.statusCode == 403) FitnessResult.Failure.Login
                else FitnessResult.Failure.Network
                failNavigation(failure)
            }
        }

        override fun onReceivedSslError(browser: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            if (browser === view) failNavigation(FitnessResult.Failure.BlockedPage)
        }

        override fun onRenderProcessGone(browser: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (browser === view) {
                view = null
                failNavigation(FitnessResult.Failure.Network)
            }
            return true
        }
    }
}

private suspend fun WebView.evaluate(script: String): String = suspendCancellableCoroutine { continuation ->
    evaluateJavascript(script) { value ->
        if (continuation.isActive) continuation.resume(value ?: "null")
    }
}
