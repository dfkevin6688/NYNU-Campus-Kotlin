package cn.nynu.campusdemo

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.net.toUri
import java.util.function.Consumer
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val LIST_URL = "https://notice.chaoxing.com/pc/notice/myNotice"

internal fun inboxPageAllowed(
    detail: Boolean, scheme: String?, host: String?, path: String?, userInfo: String?, port: Int
): Boolean {
    if (scheme != "https" || host == null || userInfo != null || (port != -1 && port != 443)) return false
    return if (detail) host.endsWith(".chaoxing.com")
        else host == "notice.chaoxing.com" && path == "/pc/notice/myNotice"
}

private fun Uri.allowed(detail: Boolean) = inboxPageAllowed(detail, scheme, host, path, userInfo, port)

/** One ticket per navigation. Late timeout, renderer and JS callbacks cannot advance the next row. */
internal class InboxRun(
    private val seen: Set<String>,
    private val allowedDetail: (String) -> Boolean
) {
    class Ticket(val href: String, val row: JSONObject? = null) {
        val detail get() = row != null
    }

    var current: Ticket? = Ticket(LIST_URL)
        private set
    private val pending = ArrayDeque<Ticket>()
    var result: String = "null"
        private set
    private var publications: JSONArray? = null

    fun cancel() {
        current = null
        pending.clear()
        publications = null
    }

    fun acceptOfficialPage(ticket: Ticket, raw: String?): Boolean {
        if (current !== ticket) return false
        return accept(ticket, if (ticket.detail) raw else InboxPublicationFields.normalize(raw))
    }

    fun accept(ticket: Ticket, raw: String?): Boolean {
        if (current !== ticket) return false
        val data = try { raw?.let { JSONObject(it) } } catch (_: JSONException) { null }
        val row = ticket.row
        if (row == null) {
            val rows = data?.optJSONArray("publications")
            if (rows == null) {
                cancel()
                return true
            }
            publications = rows
            for (i in 0 until rows.length()) {
                val item = rows.optJSONObject(i) ?: continue
                if (item.optString("id") in seen || item.optString("kind") != "deadline") continue
                if (item.optString("course").isNotEmpty() || item.optString("courseId").isNotEmpty() ||
                    item.optString("workId").isNotEmpty()) continue
                val href = item.optString("href")
                if (href.isNotEmpty() && allowedDetail(href)) pending.add(Ticket(href, item))
                if (pending.size == 2) break
            }
            if (pending.isEmpty()) {
                result = data.toString()
                cancel()
                return true
            }
        } else if (data != null) {
            InboxDetailFields.merge(row, data)
        }
        current = pending.removeFirstOrNull()
        if (current == null) {
            result = JSONObject().put("publications", publications).toString()
            cancel()
        }
        return true
    }
}

internal class LearningInbox(host: Activity, root: FrameLayout) : WebViewSyncBase<Activity>(host, root) {
    private var callback: Consumer<String>? = null
    private var session: InboxRun? = null
    private val reader by lazy { asset("learning-inbox-reader.js") }
    private val detailReader by lazy { InboxDetailFields.script(asset("learning-inbox-detail-reader.js")) }

    fun read(result: Consumer<String>, knownIds: Set<String>?) {
        if (callback != null) {
            result.accept("null")
            return
        }
        callback = result
        val run = InboxRun(knownIds.orEmpty().toSet()) { it.toUri().allowed(true) }
        session = run
        advance(run)
    }

    private fun advance(run: InboxRun) {
        if (session !== run) return
        val ticket = run.current
        if (ticket == null) {
            finish(run.result)
            return
        }
        // At most one WebView alive. A new client/view per detail also isolates late page errors
        // and redirects, which Android cannot associate with a particular loadUrl call.
        try {
            val script = if (ticket.detail) detailReader else reader
            val view = createWebView(DESKTOP_UA)
            web = view
            fun active() = session === run && run.current === ticket && web === view
            fun settle(raw: String?) {
                if (!active()) return
                try {
                    if (!run.acceptOfficialPage(ticket, raw)) return
                } catch (_: Exception) {
                    finish("null")
                    return
                }
                // Only the accepted ticket may clear this reader's watchdog.
                callbacks.removeCallbacksAndMessages(null)
                callbacks.post {
                    if (session !== run || web !== view) return@post
                    detach()
                    advance(run)
                }
            }
            val poll = object : Runnable {
                override fun run() {
                    if (!active()) return
                    val url = view.url ?: return
                    if (!url.toUri().allowed(ticket.detail)) return
                    view.evaluateJavascript(script) { raw ->
                        if (!active() || view.url != url) return@evaluateJavascript
                        if (!ticket.detail && (raw == null || raw == "null")) {
                            callbacks.removeCallbacks(this)
                            callbacks.postDelayed(this, 300)
                        } else settle(raw)
                    }
                }
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame || request.url.allowed(ticket.detail)) return false
                    settle(null)
                    return true
                }

                override fun onPageStarted(v: WebView, url: String, icon: Bitmap?) {
                    if (!url.toUri().allowed(ticket.detail)) settle(null)
                }

                override fun onPageFinished(v: WebView, url: String) {
                    if (active() && url == v.url && url.toUri().allowed(ticket.detail)) poll.run()
                }

                override fun onReceivedError(v: WebView, req: WebResourceRequest, error: WebResourceError) {
                    if (req.isForMainFrame) settle(null)
                }

                override fun onReceivedHttpError(v: WebView, req: WebResourceRequest, error: WebResourceResponse) {
                    if (req.isForMainFrame) settle(null)
                }

                override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (web === v) {
                        detach(rendererGone = true)
                        finish("null")
                    }
                    return true
                }
            }
            attach(view)
            callbacks.postDelayed({ settle(null) }, if (ticket.detail) 3_000L else 8_000L)
            view.loadUrl(ticket.href)
        } catch (_: Exception) {
            finish("null")
        }
    }

    private fun detach(rendererGone: Boolean = false) {
        val view = web ?: return
        web = null
        if (!rendererGone) try { view.stopLoading() } catch (_: RuntimeException) { }
        root.removeView(view)
        view.destroy()
    }

    private fun finish(result: String) {
        val deliver = callback
        close()
        deliver?.accept(result)
    }

    public override fun close() {
        callback = null
        session?.cancel()
        session = null
        super.close()
    }
}
