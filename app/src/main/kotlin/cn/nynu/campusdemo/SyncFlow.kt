package cn.nynu.campusdemo

import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView

/**
 * One sync policy. AccountSync owns the hidden WebView and forwards browser callbacks here;
 * the active flow receives the shared [SyncContext] and never reaches into the coordinator.
 */
internal interface SyncFlow {
    fun start()
    fun onPageStarted(url: String)
    fun onPageFinished(url: String)
    fun onRead(uri: Uri, path: String, current: Int)

    /**
     * true = handled/blocked, false = let the WebView load it, null = blocked without a callback.
     * The coordinator turns anything except false into a blocked navigation.
     */
    fun onNavigate(target: Uri): Boolean?
    fun onHttpError(request: WebResourceRequest, status: Int)
    fun onReceivedError(request: WebResourceRequest, error: WebResourceError)

    /** Returns the user-facing renderer-gone message; the coordinator emits it after recovery. */
    fun onRendererGone(detail: RenderProcessGoneDetail): String

    /** Handles a due watchdog deadline. Returns true when this flow owns the expiry branch. */
    fun onExpired(browser: WebView, due: Long): Boolean
    fun onClosed()

    /** The shared read dispatch must return before touching the address when this is true. */
    fun readBlocked(): Boolean = false

    /** School/learning submission time used only by the shared finish() bookkeeping. */
    fun submittedForFinish(): Long = 0L
    fun isReadingHomework(): Boolean = false
}
