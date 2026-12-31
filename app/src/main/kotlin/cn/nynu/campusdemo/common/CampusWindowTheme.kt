package cn.nynu.campusdemo.common

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import cn.nynu.campusdemo.campusServiceDarkMode
import cn.nynu.campusdemo.services

/**
 * App-wide window/theme bridge for the stored appearance preference.
 *
 * Compose already resolves the effective palette from `appearance`, but Android resolves the
 * starting window, Activity theme, system bars and WebView defaults from the Activity resources.
 * This helper keeps those two paths aligned:
 *  - `themedContext` applies a forced appearance to Activity resources from `attachBaseContext`;
 *  - `syncSystemNightMode` mirrors the choice into the per-app night mode on Android 12+ so the
 *    system splash/starting window matches even when the system mode differs from the app mode.
 */
internal object CampusWindowTheme {
    const val APPEARANCE_KEY = "appearance"
    private const val SYNCED_NIGHT_MODE_KEY = "systemNightModeSynced"

    private const val DARK_WINDOW = 0xFF102338.toInt()
    private const val LIGHT_WINDOW = 0xFFFFFFFF.toInt()
    private const val LIGHT_LAUNCH_WINDOW = 0xFFF4F2E8.toInt()

    private fun appContext(context: Context): Context = context.applicationContext ?: context

    private fun prefs(context: Context) = appContext(context).services()

    fun appearance(context: Context): String =
        prefs(context).getString(APPEARANCE_KEY, "").orEmpty()

    fun systemDark(configuration: Configuration): Boolean =
        configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    fun isDark(context: Context): Boolean =
        campusServiceDarkMode(appearance(context), systemDark(context.resources.configuration))

    /**
     * Applies the resolved app appearance to Activity resources before the Activity creates its
     * theme/window. Follow-system keeps the system configuration untouched.
     */
    fun themedContext(base: Context): Context {
        val dark = campusServiceDarkMode(
            prefs(base).getString(APPEARANCE_KEY, "").orEmpty(),
            systemDark(base.resources.configuration),
        )
        val config = base.resources.configuration
        val wanted = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val current = config.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (current == wanted) return base
        val override = Configuration(config)
        override.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or wanted
        return base.createConfigurationContext(override)
    }

    internal fun desiredSystemNightMode(appearance: String): Int = when (appearance) {
        "深色" -> UiModeManager.MODE_NIGHT_YES
        "浅色" -> UiModeManager.MODE_NIGHT_NO
        else -> UiModeManager.MODE_NIGHT_AUTO
    }

    /**
     * Tells Android 12+ the app-local night mode so the next starting window/splash and the
     * Activity configuration are resolved consistently (including forced dark on a light system).
     * Follow-system resets any persisted per-app override. Skipped when already synced to avoid
     * redundant configuration changes on every cold start.
     */
    fun syncSystemNightMode(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val app = appContext(context)
        val prefs = app.services()
        val mode = desiredSystemNightMode(prefs.getString(APPEARANCE_KEY, "").orEmpty())
        if (prefs.getInt(SYNCED_NIGHT_MODE_KEY, Int.MIN_VALUE) == mode) return
        val manager = app.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager ?: return
        runCatching { manager.setApplicationNightMode(mode) }.onSuccess {
            prefs.edit().putInt(SYNCED_NIGHT_MODE_KEY, mode).apply()
        }
    }

    fun windowBackgroundColor(dark: Boolean, launch: Boolean = false): Int = when {
        dark -> DARK_WINDOW
        launch -> LIGHT_LAUNCH_WINDOW
        else -> LIGHT_WINDOW
    }

    fun themeBackgroundColor(context: Context): Int =
        windowBackgroundColor(isDark(context), launch = false)

    fun applyWindowBackground(window: Window, dark: Boolean, launch: Boolean = false) {
        window.setBackgroundDrawable(ColorDrawable(windowBackgroundColor(dark, launch)))
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    /**
     * Keeps edge-to-edge system bar icons and the window background in step with the Compose
     * theme, including runtime appearance changes without Activity recreation.
     */
    @Suppress("DEPRECATION") // The quiz host also supports the decor-owned bar on older Android versions.
    @Composable
    fun SystemBars(dark: Boolean, launchBackground: Boolean = false, statusBarColor: Int? = null) {
        val view = LocalView.current
        if (view.isInEditMode) return
        SideEffect {
            val activity = view.context.findActivity() ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(activity.window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
            if (statusBarColor != null && activity.window.statusBarColor != statusBarColor) {
                activity.window.statusBarColor = statusBarColor
            }
            applyWindowBackground(activity.window, dark, launchBackground)
        }
    }
}
