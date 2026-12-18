package cn.nynu.campusdemo

import android.content.Context

/** Release-grade perf build deliberately has no simulator fixture destination or dev preview page. */
internal fun simulatorFlowsVisible(context: Context) = false
internal fun Context.openSimulatedService(module: String) = false
