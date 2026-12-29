package cn.nynu.campusdemo

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.net.toUri
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.feature.library.LibraryBrowserAddress
import cn.nynu.campusdemo.feature.library.LibraryBrowserRules
import cn.nynu.campusdemo.feature.library.readLibraryResource

/** Manual school verification only. The existing dedicated controller owns loan sync and renew. */
internal class LibraryLoginActivity : Activity() {
    private var web: WebView? = null
    private lateinit var official: LinearLayout
    private lateinit var overlay: FrameLayout
    private lateinit var status: TextView
    private var blocked = false

    @Suppress("DEPRECATION") // Keep the pre-existing explicit no-password/no-form-data settings.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = FrameLayout(this)
        official = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF7F8FA.toInt())
            addView(Button(this@LibraryLoginActivity).apply {
                text = "取消同步"
                setOnClickListener { finish() }
            })
        }
        root.addView(official, FrameLayout.LayoutParams(-1, -1))
        overlay = makeBlockedMessage()
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        val browser = WebView(this).apply {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                setSavePassword(false)
                saveFormData = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = client()
        }
        web = browser
        official.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        browser.loadUrl("https://${LibraryBrowserRules.LIBRARY}/#/Home")
    }

    private fun makeBlockedMessage(): FrameLayout {
        val box = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(0x55000000)
            isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(12))
            background = GradientDrawable().apply {
                setColor(0xFFF7F8FA.toInt())
                cornerRadius = dp(24).toFloat()
            }
        }
        box.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { setMargins(dp(32), 0, dp(32), 0) })
        card.addView(TextView(this).apply {
            text = "同步图书馆"
            textSize = 20f
            setTextColor(0xFF192B3D.toInt())
        })
        status = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFF384C60.toInt())
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(8), 0, dp(8))
        }
        card.addView(status)
        card.addView(Button(this).apply {
            text = "返回我的图书馆"
            setOnClickListener { finish() }
        })
        return box
    }

    private fun client(): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val target = request.url
            val address = target.browserAddress()
            if (LibraryBrowserRules.upgradeInit(address, request.isForMainFrame, request.method)) {
                view.loadUrl(target.buildUpon().scheme("https").encodedAuthority(LibraryBrowserRules.CALLBACK).build().toString())
                return true
            }
            val allowed = if (address.scheme.equals("http", ignoreCase = true))
                LibraryBrowserRules.cleartextMainFrame(address, request.isForMainFrame, request.method)
            else LibraryBrowserRules.navigation(address)
            if (allowed) return false
            if (request.isForMainFrame) block(view, "已拦截超出图书馆登录范围的跳转。")
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val address = request.url.browserAddress()
            if (!address.scheme.equals("http", ignoreCase = true) ||
                LibraryBrowserRules.cleartextMainFrame(address, request.isForMainFrame, request.method)) return null
            return resource(request, address)
        }

        override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
            if (blocked) { view.stopLoading(); return }
            if (!LibraryBrowserRules.navigation(url.toUri().browserAddress()))
                block(view, "已拦截不安全的登录跳转。")
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            block(view, "证书校验失败，已停止登录。")
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame && !blocked) block(view, "无法打开学校认证或图书馆回跳页面。")
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (view === web) {
                if (!blocked && !isFinishing && !isDestroyed) {
                    blocked = true
                    official.visibility = View.INVISIBLE
                    status.text = "登录页面已中断，请重试。"
                    overlay.visibility = View.VISIBLE
                }
                web = null
                runCatching {
                    (view.parent as? ViewGroup)?.removeView(view)
                    view.destroy()
                }
            }
            return true
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun block(view: WebView, message: String) {
        if (blocked || isFinishing || isDestroyed) return
        blocked = true
        view.stopLoading()
        official.visibility = View.INVISIBLE
        status.text = message
        overlay.visibility = View.VISIBLE
    }

    override fun onDestroy() {
        web?.let { browser ->
            (browser.parent as? ViewGroup)?.removeView(browser)
            browser.destroy()
        }
        web = null
        super.onDestroy()
    }
}

private fun Uri.browserAddress() = LibraryBrowserAddress(scheme, host, port, userInfo, encodedPath)

private fun blockedResource() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)

private fun resource(request: WebResourceRequest, address: LibraryBrowserAddress): WebResourceResponse {
    val query = request.url.encodedQuery
    val kind = LibraryBrowserRules.resource(address, request.isForMainFrame, request.method, !query.isNullOrEmpty())
    if (kind == LibraryBrowserRules.Resource.Block) return blockedResource()
    val confirmation = kind == LibraryBrowserRules.Resource.Confirm
    val secureUrl = "https://${LibraryBrowserRules.CALLBACK}" + address.path
    val headers = linkedMapOf<String, String>()
    var connection: HttpsURLConnection? = null
    try {
        if (confirmation) {
            Http.cookiesFor(secureUrl)?.let { headers["Cookie"] = it }
            headers["Accept"] = "application/json"
            headers["X-Requested-With"] = "XMLHttpRequest"
        }
        val active = Http.openPlain("GET", secureUrl + if (confirmation) "?" + query else "", 5000, 5000, headers) as HttpsURLConnection
        connection = active
        if (active.responseCode != 200) return blockedResource()
        if (!confirmation && active.contentType?.lowercase(Locale.ROOT)?.contains("javascript") != true) return blockedResource()
        val bytes = active.inputStream.use(::readLibraryResource) ?: return blockedResource()
        if (confirmation) {
            for ((name, values) in active.headerFields) {
                if ("Set-Cookie".equals(name, ignoreCase = true)) values.forEach {
                    CookieManager.getInstance().setCookie(secureUrl, it, null)
                }
            }
        }
        return WebResourceResponse(if (confirmation) "application/json" else "text/javascript", "UTF-8", ByteArrayInputStream(bytes))
    } catch (_: IOException) {
        return blockedResource()
    } finally {
        connection?.disconnect()
    }
}
