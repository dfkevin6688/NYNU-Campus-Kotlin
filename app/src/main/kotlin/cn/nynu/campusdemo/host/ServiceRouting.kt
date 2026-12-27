package cn.nynu.campusdemo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

internal enum class UtilityPresentation { Checking, Failed, Ready }

internal val serviceNames = mapOf("power" to "宿舍电量", "ujing" to "U净洗衣机", "water" to "喝水",
    "catalogue" to "图书馆", "guestCatalogue" to "图书馆", "library" to "图书馆", "ac" to "空调遥控", "cats" to "咪咪", "tasks" to "学习通",
    "feedback" to "意见反馈", "settings" to "服务设置", "hot" to "今日热点")

internal enum class CampusServiceSurface { FEATURE, LEARNING, TOOL }

internal fun campusServiceSurface(module: String): CampusServiceSurface? = when {
    module !in serviceNames -> null
    module == "tasks" -> CampusServiceSurface.LEARNING
    module in toolModules -> CampusServiceSurface.TOOL
    else -> CampusServiceSurface.FEATURE
}

internal fun Context.services() = getSharedPreferences("native_services", Context.MODE_PRIVATE)

internal fun Context.openService(module: String, command: String = "") {
    if (module !in serviceNames) return
    val target = if (module == "library") nativeLibraryLaunch(command)?.module ?: return else module
    if (openSimulatedService(target)) return
    val host = when (campusServiceSurface(target)) {
        CampusServiceSurface.LEARNING -> LearningTaskActivity::class.java
        CampusServiceSurface.TOOL -> ToolsActivity::class.java
        CampusServiceSurface.FEATURE -> ServiceActivity::class.java
        null -> return
    }
    val intent = Intent(this, host).putExtra("module", target).putExtra("command", command)
    val activity = this as? Activity
    if (activity != null) activity.openCampusModule(intent) else startActivity(intent)
}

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
