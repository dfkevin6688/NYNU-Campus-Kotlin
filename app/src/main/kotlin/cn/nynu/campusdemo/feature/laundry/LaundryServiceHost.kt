package cn.nynu.campusdemo.feature.laundry

import android.content.Context
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.nynu.campusdemo.feature.laundry.LaundryLegacyChannel
import cn.nynu.campusdemo.feature.laundry.LaundryResumeGate
import cn.nynu.campusdemo.feature.laundry.LaundrySliceHost

/**
 * Owns the native U净 slice host and the utility (water/ujing) readiness + resume gate.
 * The Activity keeps only the legacy WebView bridge (JavaScript evaluation / layer switching).
 */
internal class LaundryServiceHost(
    private val appContext: Context,
    private val bridge: Bridge,
) {
    internal interface Bridge {
        fun legacyView(): WebView?
        fun entryUrl(): String
        fun showLegacy(visible: Boolean): Boolean
    }

    var host by mutableStateOf<LaundrySliceHost?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    private val resume = LaundryResumeGate()
    private var started = false

    fun start(ujing: Boolean) {
        if (started) return
        started = true
        if (ujing) {
            host = LaundrySliceHost.create(
                appContext,
                channel = object : LaundryLegacyChannel {
                    override fun evaluate(script: String, callback: (String?) -> Unit): Boolean {
                        val view = bridge.legacyView() ?: return false
                        if (view.url != bridge.entryUrl()) return false
                        view.evaluateJavascript(script) { callback(it) }
                        return true
                    }

                    override fun showLegacy(visible: Boolean): Boolean = bridge.showLegacy(visible)
                },
            )
        }
        ready = true
    }

    fun onResume() {
        // Initial U净 machine.start already loads the session. Only returns are additional refreshes.
        resume.onResume { host?.onResume() }
    }

    fun onOldPageRestarted() {
        host?.onOldPageRestarted()
    }

    fun onOldPageReady() {
        host?.onOldPageReady()
    }

    fun onBack(): Boolean = host?.onBack() == true

    fun invalidate() {
        ready = false
    }

    fun onDestroy() {
        host?.onDestroy()
        host = null
        ready = false
    }
}
