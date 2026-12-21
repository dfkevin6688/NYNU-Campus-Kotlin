package cn.nynu.campusdemo

import android.app.Application
import android.content.SharedPreferences

/**
 * Keeps Android's per-app night mode (API 31+) in sync with the stored appearance preference so
 * the system starting window/splash and Activity resources match the in-app theme.
 */
class CampusApplication : Application() {
    private val appearanceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == CampusWindowTheme.APPEARANCE_KEY) CampusWindowTheme.syncSystemNightMode(this)
    }

    override fun onCreate() {
        super.onCreate()
        services().registerOnSharedPreferenceChangeListener(appearanceListener)
        CampusWindowTheme.syncSystemNightMode(this)
    }
}
