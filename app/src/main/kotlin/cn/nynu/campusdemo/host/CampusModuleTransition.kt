package cn.nynu.campusdemo.host

import android.app.Activity
import android.content.Intent

/**
 * Campus module hosts open/close without a system window transition so the only entrance
 * animation is the shared Compose [CampusServiceEntrance] — exactly what the in-activity
 * academic pages (e.g. 成绩查询) use. Without this, Activity-hosted pages (喝水/洗衣机/电费等)
 * played the system transition PLUS CampusServiceEntrance, so they looked different.
 */
internal fun Activity.openCampusModule(intent: Intent) {
    startActivity(intent)
    suppressCampusOpenTransition()
}

@Suppress("DEPRECATION")
private fun Activity.suppressCampusOpenTransition() {
    overridePendingTransition(0, 0)
}

@Suppress("DEPRECATION")
internal fun Activity.suppressCampusCloseTransition() {
    overridePendingTransition(0, 0)
}
