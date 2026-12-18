package cn.nynu.campusdemo

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build

internal fun simulatorFlowsVisible(context: Context): Boolean =
    context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
        Build.HARDWARE in setOf("ranchu", "goldfish")

// Normal service entry points select the local fixture before any real service host is created.
internal fun Context.openSimulatedService(module: String): Boolean {
    if (!simulatorFlowsVisible(this)) return false
    val demo = when (module) {
        "water" -> "water-service"
        "ujing" -> "laundry-service"
        else -> return false
    }
    startActivity(Intent(this, NativePreviewActivity::class.java).putExtra("demo", demo))
    return true
}
