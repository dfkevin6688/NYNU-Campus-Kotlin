package cn.nynu.campusdemo

import android.app.Activity
import android.content.SharedPreferences
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.nynu.campusdemo.feature.library.LibraryPersonalHost

/**
 * Owns the 图书馆 native host and its logout/epoch exit listener. The Activity supplies only
 * the session facts (scope key / stale check / main-thread post) through [Bridge].
 */
internal class LibraryServiceHost(
    private val activity: Activity,
    private val hostCallbacks: LibrarySync.Host,
    private val root: FrameLayout,
    private val bridge: Bridge,
) {
    internal interface Bridge {
        fun scopeKey(): String
        fun stale(): Boolean
        fun post(block: () -> Unit)
    }

    var host by mutableStateOf<LibraryPersonalHost?>(null)
        private set

    private val exitListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (host == null) return@OnSharedPreferenceChangeListener
        if (key != null && key != "pendingLogout" && key != bridge.scopeKey()) return@OnSharedPreferenceChangeListener
        if (bridge.stale()) {
            bridge.post { if (host != null && bridge.stale()) host?.reset() }
        }
    }

    fun start() {
        if (host != null) return
        host = LibraryPersonalHost(activity, hostCallbacks, root)
        activity.identityPrefs().registerOnSharedPreferenceChangeListener(exitListener)
        activity.services().registerOnSharedPreferenceChangeListener(exitListener)
    }

    fun loanRead(reader: String): LibrarySync.LoanReadLoop =
        host?.loanRead(reader) ?: LibraryLoanReadLoop(reader)

    fun deliver(id: String, data: org.json.JSONObject?, issue: String?): Boolean =
        host?.deliver(id, data, issue) == true

    fun renewAttempt(): java.util.function.BooleanSupplier = LibraryRenewAttempt()

    fun onDestroy() {
        runCatching {
            activity.identityPrefs().unregisterOnSharedPreferenceChangeListener(exitListener)
            activity.services().unregisterOnSharedPreferenceChangeListener(exitListener)
        }
        host?.close()
        host = null
    }
}
