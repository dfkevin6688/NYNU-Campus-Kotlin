package cn.nynu.campusdemo

import android.content.Context

/** Unsigned non-debuggable proof variants deliberately have no simulator fixture destination. */
internal fun simulatorFlowsVisible(context: Context) = false
internal fun Context.openSimulatedService(module: String) = false
