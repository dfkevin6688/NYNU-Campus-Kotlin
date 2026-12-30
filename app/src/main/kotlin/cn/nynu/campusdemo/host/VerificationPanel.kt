package cn.nynu.campusdemo.host

import cn.nynu.campusdemo.*

import android.app.Activity
import android.graphics.Color
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** The learning verification overlay. It owns only its views; AccountSync disposes them on close. */
internal class VerificationPanel(
    private val host: Activity,
    private val root: FrameLayout,
    private val events: AccountSync.Host,
    private val loginStarted: Long,
    private val onCancel: () -> Boolean
) {
    private var panel: LinearLayout? = null
    private var bar: LinearLayout? = null
    private var title: TextView? = null

    fun isVerifying(): Boolean = bar?.visibility == View.VISIBLE

    fun prepare(browser: WebView) {
        val panel = LinearLayout(host)
        this.panel = panel
        panel.orientation = LinearLayout.VERTICAL
        val bar = LinearLayout(host)
        this.bar = bar
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.visibility = View.GONE
        val light = host.getPreferences(Activity.MODE_PRIVATE).getBoolean("lightBars", true)
        bar.setBackgroundColor(if (light) 0xffe7edf7.toInt() else 0xff2b3036.toInt())
        val title = TextView(host)
        this.title = title
        title.text = "完成学习通验证"
        title.textSize = 18f
        title.setTextColor(if (light) 0xff192c41.toInt() else Color.WHITE)
        title.setPaddingRelative(Math.round(16 * host.resources.displayMetrics.density), 0, 0, 0)
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        val cancel = Button(host)
        cancel.text = "取消"
        cancel.setOnClickListener { onCancel() }
        bar.addView(cancel)
        panel.addView(bar, LinearLayout.LayoutParams(-1, -2))
        panel.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        browser.settings.apply {
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        root.addView(panel, 0, FrameLayout.LayoutParams(-1, -1))
    }

    fun show(browser: WebView) {
        bar?.visibility = View.VISIBLE
        updateTitle()
        panel?.bringToFront()
        events.showLearningVerification(true)
        browser.alpha = 1f
        browser.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        browser.isFocusableInTouchMode = true
    }

    fun hide(browser: WebView) {
        host.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(browser.windowToken, 0)
        bar?.visibility = View.GONE
        browser.alpha = 0f
        browser.isFocusable = false
        browser.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        events.showLearningVerification(false)
    }

    fun tick() {
        if (isVerifying()) updateTitle()
    }

    private fun updateTitle() {
        val elapsed = (SystemClock.elapsedRealtime() - loginStarted) / 1_000L
        title?.text = "完成学习通验证 · 已用 $elapsed 秒"
    }

    /** Removes the overlay after the coordinator has decided how to hide it. */
    fun detach(browser: WebView) {
        panel?.let {
            it.removeView(browser)
            root.removeView(it)
            panel = null
            bar = null
            title = null
        }
    }
}
