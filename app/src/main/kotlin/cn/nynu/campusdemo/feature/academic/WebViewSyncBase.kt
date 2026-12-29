package cn.nynu.campusdemo.feature.academic

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import java.io.IOException
import java.io.Reader
import cn.nynu.campusdemo.common.CampusWindowTheme

/** Owns the hidden reader WebView, script assembly, and navigation cleanup. */
internal abstract class WebViewSyncBase<H : Activity>(
    @JvmField protected val host: H,
    @JvmField protected val root: FrameLayout
) {
    @JvmField protected val callbacks = Handler(Looper.getMainLooper())
    @JvmField protected var web: WebView? = null
    @JvmField protected var generation = 0
    private var closed = false

    companion object {
        const val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val MOBILE_UA = "Mozilla/5.0 (Linux; Android 13; Pixel 6) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        @JvmStatic
        @Throws(IOException::class)
        fun readAsset(context: Context, name: String): String =
            readSyncAsset(context.assets.open(name).reader(Charsets.UTF_8))

        @JvmStatic
        fun body(source: String?): String {
            fun String.javaTrim() = trim { it <= ' ' }
            var text = source.orEmpty().javaTrim()
            while (text.endsWith(';')) text = text.dropLast(1).javaTrim()
            return text
        }
    }

    @Throws(IOException::class)
    protected open fun asset(name: String): String = readAsset(host, name)

    @Throws(IOException::class)
    protected open fun script(name: String): String = standalonePageReader(asset(name))

    @Suppress("DEPRECATION")
    protected open fun createWebView(userAgent: String?): WebView = WebView(host).apply {
        setBackgroundColor(CampusWindowTheme.themeBackgroundColor(host))
        alpha = 0f
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
            allowFileAccess = false
            allowContentAccess = false
            setSavePassword(false)
            saveFormData = false
            if (userAgent != null) userAgentString = userAgent
        }
    }

    protected open fun attach(view: WebView) {
        root.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
    }

    protected open fun isClosed(): Boolean = closed

    open fun close() {
        closed = true
        generation++
        callbacks.removeCallbacksAndMessages(null)
        val old = web
        web = null
        if (old != null) disposeSyncView(old, WebView::stopLoading, { root.removeView(it) }, WebView::destroy)
        onClosed()
    }

    protected open fun onClosed() = Unit
}

internal fun readSyncAsset(source: Reader): String =
    source.buffered().use { reader -> buildString { reader.lineSequence().forEach { append(it).append('\n') } } }

/** The three standalone official readers use DOM/XHR only; academic parsers are injected separately by AccountSync. */
internal fun standalonePageReader(reader: String): String = "(" + WebViewSyncBase.body(reader) + "\n)"

internal inline fun <T> disposeSyncView(view: T, stop: (T) -> Unit, detach: (T) -> Unit, destroy: (T) -> Unit) {
    try {
        stop(view)
    } catch (_: RuntimeException) {
        // A dead renderer may reject stopLoading; it still must be detached and destroyed.
    }
    detach(view)
    destroy(view)
}
