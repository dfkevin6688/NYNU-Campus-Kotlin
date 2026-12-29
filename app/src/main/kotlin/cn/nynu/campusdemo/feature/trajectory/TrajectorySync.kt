package cn.nynu.campusdemo.feature.trajectory

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.net.toUri
import java.io.IOException
import java.util.function.BiConsumer
import org.json.JSONException
import org.json.JSONObject
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.feature.academic.WebViewSyncBase

// The service host passes the existing Activity and school vault separately.
internal class TrajectorySync @Throws(IOException::class) constructor(
    host: Activity, root: FrameLayout, schoolVault: LearningVault?, account: String, completion: BiConsumer<String?, String?>,
) {
    private val reader = TrajectoryReader(host, root, schoolVault, account, completion)
    fun start() = reader.start()
    fun close() = reader.close()
}

/** Reads the user's portal timeline, preferring the existing account-bound trajectory API. */
internal class TrajectoryReader @Throws(IOException::class) constructor(
    host: Activity,
    root: FrameLayout,
    private val school: LearningVault?,
    private val account: String,
    private val completion: BiConsumer<String?, String?>
) : WebViewSyncBase<Activity>(host, root) {

    private val reader = script("trajectory-reader.js") + "(" + JSONObject.quote(account) + ")"
    private val submit = asset("account-submit.js")
    private var loginGeneration = -1
    private var loginSubmitted = false
    private var submitting = false
    private var apiGeneration = -1

    fun start() {
        callbacks.postDelayed({ finish(null, "读取轨迹超时，请重试") }, 42_000)
        TrajectoryApi.fetch(account) { rows, mismatch ->
            if (isClosed()) return@fetch
            when (trajectoryApiDecision(rows, mismatch)) {
                TimelineDecision.Mismatch -> finish(null, OWNER_MISMATCH)
                TimelineDecision.Rows -> finish(rows, null)
                else -> openPortal()
            }
        }
    }

    private fun openPortal() {
        val timeline = createWebView(DESKTOP_UA)
        web = timeline
        // The populated timeline is served by the portal's desktop template.
        timeline.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                generation++
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url != view.url) return
                if (isCampusLogin(url.toUri())) signIn(generation, 12)
                else if (isPortal()) {
                    val ready = generation
                    callbacks.postDelayed({ if (ready == generation) readViaApi(ready) }, 1200)
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame || allowed(request.url)) return false
                callbacks.post { finish(null, "学校门户跳转异常，请重试") }
                return true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) callbacks.post { finish(null, "暂时无法连接学校门户，请重试") }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                if (request.isForMainFrame) callbacks.post {
                    finish(null, "学校门户暂时无法访问（HTTP " + error.statusCode + "）")
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                finish(null, "读取中断，请重试")
                return true
            }
        }
        attach(timeline)
        timeline.loadUrl(PORTAL)
    }

    private fun signIn(currentGeneration: Int, remaining: Int) {
        val browser = web ?: return
        val url = browser.url ?: return
        if (currentGeneration != generation || !isCampusLogin(url.toUri()) || submitting) return
        if (loginSubmitted) {
            if (currentGeneration != loginGeneration) finish(null, "统一认证未完成，请在「我的」检查校园登录")
            return
        }
        loginGeneration = currentGeneration
        val saved = school?.takeIf { it.status() and 2 != 0 }?.read()
        if (saved == null) {
            finish(null, "请在「我的」保存校园密码并开启自动续登")
            return
        }
        try {
            if (!account.equals(saved[0], ignoreCase = true) || saved[1].isNullOrEmpty()) {
                finish(null, "请在「我的」更新当前校园账号的登录信息")
                return
            }
            val args = JSONObject().put("kind", "account").put("account", account)
                .put("password", saved[1]).put("fromVault", true)
            submitting = true
            browser.evaluateJavascript(
                "(() => location.origin === " + JSONObject.quote(AUTH_ORIGIN) + " && (" + submit + ")(" + args + "))()"
            ) { submitted ->
                submitting = false
                if (submitted == "true") {
                    loginSubmitted = true
                    val currentUrl = web?.url
                    if (generation != currentGeneration && currentUrl != null && isCampusLogin(currentUrl.toUri())) {
                        signIn(generation, remaining)
                    }
                    return@evaluateJavascript
                }
                if (web == null || currentGeneration != generation) return@evaluateJavascript
                if (remaining > 0) callbacks.postDelayed({ signIn(currentGeneration, remaining - 1) }, 350)
                else finish(null, "需要重新登录或完成学校验证，请在「我的」检查校园登录")
            }
        } catch (_: JSONException) {
            finish(null, "未能准备学校登录，请重试")
        } finally {
            java.util.Arrays.fill(saved, null)
        }
    }

    private fun isPortal(): Boolean {
        val page = web?.url?.toUri() ?: return false
        return allowed(page) && page.host == "ehall.nynu.edu.cn" && page.path == "/dz2/index.html"
    }

    private fun readViaApi(currentGeneration: Int) {
        if (currentGeneration != generation || currentGeneration == apiGeneration || !isPortal()) return
        apiGeneration = currentGeneration
        TrajectoryApi.fetch(account) { rows, mismatch ->
            if (currentGeneration != generation || !isPortal()) return@fetch
            when (trajectoryApiDecision(rows, mismatch)) {
                TimelineDecision.Mismatch -> finish(null, OWNER_MISMATCH)
                TimelineDecision.Rows -> finish(rows, null)
                TimelineDecision.Empty -> readDomTimeline(currentGeneration, 30, true)
                TimelineDecision.Retry -> readDomTimeline(currentGeneration, 30, false)
            }
        }
    }

    private fun readDomTimeline(currentGeneration: Int, retries: Int, apiEmpty: Boolean) {
        if (currentGeneration != generation || !isPortal()) return
        web?.evaluateJavascript(reader) { value ->
            if (currentGeneration != generation || !isPortal()) return@evaluateJavascript
            val data = decodeTrajectoryDom(value, apiEmpty)
            when (data.decision) {
                TimelineDecision.Mismatch -> finish(null, OWNER_MISMATCH)
                TimelineDecision.Empty -> finish("[]", null)
                TimelineDecision.Rows -> finish(requireNotNull(data.rows), null)
                TimelineDecision.Retry -> if (retries > 0) {
                    callbacks.postDelayed({ readDomTimeline(currentGeneration, retries - 1, apiEmpty) }, 600)
                } else finish(null, "学校门户暂未返回轨迹记录，请稍后重试")
            }
        }
    }

    private fun finish(rows: String?, error: String?) {
        if (isClosed()) return
        if (rows != null) CookieManager.getInstance().flush()
        close()
        completion.accept(rows, error)
    }

    private companion object {
        const val PORTAL = "https://ehall.nynu.edu.cn/dz2/index.html#/"
        const val AUTH_ORIGIN = "https://authserver.nynu.edu.cn"
        const val OWNER_MISMATCH = "门户登录的账号与当前校园账号不一致"

        fun allowed(url: Uri): Boolean {
            if (url.scheme != "https" || url.userInfo != null || (url.port != -1 && url.port != 443)) return false
            return url.host == "ehall.nynu.edu.cn" || url.host == "authserver.nynu.edu.cn"
        }

        fun isCampusLogin(url: Uri): Boolean {
            if (!allowed(url) || url.host != "authserver.nynu.edu.cn" || url.path != "/authserver/login") return false
            val target = (url.getQueryParameter("service") ?: return false).toUri()
            return allowed(target) && target.host == "ehall.nynu.edu.cn"
        }
    }
}

internal enum class TimelineDecision { Mismatch, Rows, Empty, Retry }

internal fun trajectoryApiDecision(rows: String?, mismatch: Boolean): TimelineDecision = when {
    mismatch -> TimelineDecision.Mismatch
    rows == null -> TimelineDecision.Retry
    rows == "[]" -> TimelineDecision.Empty
    else -> TimelineDecision.Rows
}
