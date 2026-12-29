package cn.nynu.campusdemo

import android.app.Application
import android.content.SharedPreferences
import cn.nynu.campusdemo.feature.power.PowerDailyRefreshScheduler
import cn.nynu.campusdemo.host.AppDependencies
import cn.nynu.campusdemo.common.CampusWindowTheme
import cn.nynu.campusdemo.feature.learning.LEARNING_CACHE
import cn.nynu.campusdemo.feature.learning.LEARNING_IDENTITY_LEASE
import cn.nynu.campusdemo.common.identityPrefs

/**
 * Keeps Android's per-app night mode (API 31+) in sync with the stored appearance preference so
 * the system starting window/splash and Activity resources match the in-app theme.
 */
class CampusApplication : Application() {
    /** Process-wide application graph; repositories are created lazily on first use. */
    internal val dependencies: AppDependencies by lazy { AppDependencies(this) }

    private val appearanceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == CampusWindowTheme.APPEARANCE_KEY) CampusWindowTheme.syncSystemNightMode(this)
    }

    private val widgetListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (prefs === getSharedPreferences("ujing", 0)) {
            if (key == null || key.startsWith("nativeFavorites") || key == "serviceSubjectId") {
                services().edit().remove("washerObservation").apply()
            } else if (key != "homeOrder" && key != "orderId") return@OnSharedPreferenceChangeListener
        } else if (key != null && key !in setOf("scope", LEARNING_CACHE, LEARNING_IDENTITY_LEASE, "washerObservation", "appearance") &&
            !key.startsWith("native.dorm.") && !key.startsWith("meter.") && !key.startsWith("water"))
            return@OnSharedPreferenceChangeListener
        CampusWidget.refreshSaved(this)
        if (key == null || key == "scope" || key.startsWith("native.dorm.v1.")) {
            PowerDailyRefreshScheduler.scheduleNext(this)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        CampusWidget.refreshSaved(this)
    }

    override fun onCreate() {
        super.onCreate()
        services().registerOnSharedPreferenceChangeListener(widgetListener)
        getSharedPreferences("ujing", 0).registerOnSharedPreferenceChangeListener(widgetListener)
        services().registerOnSharedPreferenceChangeListener(appearanceListener)
        CampusWindowTheme.syncSystemNightMode(this)
        val prefs = services()
        if (prefs.contains("scope") || prefs.contains("guest_scope")) {
            PowerDailyRefreshScheduler.scheduleNext(this)
        }
        if (identityPrefs().getBoolean("pendingLogout", false)) CampusWidget.refreshSaved(this)
    }
}
