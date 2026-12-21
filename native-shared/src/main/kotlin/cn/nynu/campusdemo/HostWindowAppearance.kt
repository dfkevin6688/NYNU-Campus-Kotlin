package cn.nynu.campusdemo

import android.content.SharedPreferences
import android.content.res.Configuration
import android.view.View
import android.view.Window
import java.util.function.Supplier

/** App-owned system-bar appearance for the compatibility host. No page or access decisions. */
object HostWindowAppearance {
    private const val LIGHT_BARS = "lightBars"
    data class Bars(val color: Int, val visibility: Int)

    @JvmStatic
    fun systemDark(uiMode: Int): Boolean =
        (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    @JvmStatic
    @Suppress("DEPRECATION") // Retain the host's existing flags; not a design/API change.
    fun style(light: Boolean): Bars =
        if (light) Bars(
            0xffe7edf7.toInt(), View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR,
        ) else Bars(0xff2b3036.toInt(), 0)

    @JvmStatic
    fun restore(preferences: SharedPreferences, window: Supplier<Window>) {
        install(preferences.getBoolean(LIGHT_BARS, true), window)
    }

    @JvmStatic
    fun choose(light: Boolean, window: Supplier<Window>, preferences: Supplier<SharedPreferences>) {
        install(light, window)
        preferences.get().edit().putBoolean(LIGHT_BARS, light).apply()
    }

    @JvmStatic
    fun apply(light: Boolean, window: Supplier<Window>) {
        install(light, window)
    }

    @Suppress("DEPRECATION")
    private fun install(light: Boolean, window: Supplier<Window>) {
        val style = style(light)
        window.get().statusBarColor = style.color
        window.get().navigationBarColor = style.color
        window.get().decorView.systemUiVisibility = style.visibility
    }
}
