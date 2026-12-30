package cn.nynu.campusdemo

import cn.nynu.campusdemo.host.ownsServiceEpoch

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.core.model.validOwner

private const val OWNER = "compatibilityTimetableOwner"
private const val SCOPE = "compatibilityTimetableScope"

internal fun Activity.openCompatibilityTimetable(owner: String, epoch: String) {
    if (!validOwner(owner) || !ownsServiceEpoch(epoch, services().getString("scope", null), NativeExit.blocked(this))) return
    // Do not open the exported singleTask launcher: it would clear the calling service Activity.
    startActivity(Intent(this, CompatibilityTimetableActivity::class.java)
        .putExtra(OWNER, owner).putExtra(SCOPE, epoch))
}

/** Same Kotlin screen and repository, separate private back-stack entry, no secondary WebView UI. */
internal class CompatibilityTimetableActivity : CampusActivity() {
    private val owner by lazy { intent.getStringExtra(OWNER).orEmpty() }
    private val epoch by lazy { intent.getStringExtra(SCOPE).orEmpty() }
    private val exit = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "scope" || key == "pendingLogout") {
            runOnUiThread { if (!hasLocalScope()) finish() }
        }
    }

    internal fun hasLocalScope(): Boolean =
        validOwner(owner) && ownsServiceEpoch(epoch, services().getString("scope", null), NativeExit.blocked(this))

    internal fun displays(state: CampusState): Boolean =
        hasLocalScope() && (state.session.owner.equals(owner, ignoreCase = true) ||
            state.session.owner.isEmpty() && state.login in setOf(LoginState.Restoring, LoginState.ReadFailure))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isFinishing) {
            identityPrefs().registerOnSharedPreferenceChangeListener(exit)
            services().registerOnSharedPreferenceChangeListener(exit)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!hasLocalScope()) finish()
    }

    override fun onDestroy() {
        identityPrefs().unregisterOnSharedPreferenceChangeListener(exit)
        services().unregisterOnSharedPreferenceChangeListener(exit)
        super.onDestroy()
    }
}
