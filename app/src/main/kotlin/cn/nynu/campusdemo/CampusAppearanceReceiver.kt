package cn.nynu.campusdemo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cn.nynu.campusdemo.common.CampusWindowTheme

/**
 * Seeds Android's persisted per-app night mode as soon as the app is replaced, so a user who
 * already chose a forced appearance in a previous version gets the matching splash/starting
 * window on the very first launch after an in-place update (before Application.onCreate runs).
 */
class CampusAppearanceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            CampusWindowTheme.syncSystemNightMode(context)
        }
    }
}
