package cn.nynu.campusdemo

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

internal enum class UtilityPresentation { Checking, Failed, Ready }

internal fun Context.services() = getSharedPreferences("native_services", Context.MODE_PRIVATE)

@Composable
internal fun serviceValue(key: String, default: String = ""): String {
    val prefs = LocalContext.current.services()
    var value by remember(key) { mutableStateOf(prefs.getString(key, default) ?: default) }
    DisposableEffect(key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, k ->
            if (k == null || k == key) value = p.getString(key, default) ?: default
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}
