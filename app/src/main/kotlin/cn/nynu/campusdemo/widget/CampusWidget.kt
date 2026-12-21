package cn.nynu.campusdemo

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.content.edit
import java.time.Instant
import org.json.JSONObject

// Keep provider names and snapshot keys stable for launchers across upgrades.
abstract class CampusWidget : AppWidgetProvider() {
    class Week : CampusWidget()
    class Next : CampusWidget()
    class Homework : CampusWidget()

    companion object {
        const val OPEN = "cn.nynu.campusdemo.OPEN_WIDGET"
        private const val REFRESH = "cn.nynu.campusdemo.WIDGET_REFRESH"
        private const val PREFS = "campus_widget"
        private const val SNAPSHOT = "timetable_snapshot"

        @JvmStatic fun save(context: Context, json: String?) {
            if (json == null || json.length > 4_000_000) return
            val data = runCatching { JSONObject(json) }.getOrNull() ?: return
            if (data.optJSONArray("lessons") == null || data.optJSONArray("covered") == null) return
            val prefs = context.getSharedPreferences(PREFS, 0)
            if (json == prefs.getString(SNAPSHOT, null)) return
            prefs.edit {
                remove("snapshot")
                putString(SNAPSHOT, json)
            }
            refreshSaved(context)
        }

        internal fun clear(context: Context) {
            val cleared = context.getSharedPreferences(PREFS, 0).edit()
                .remove(SNAPSHOT).remove("snapshot").commit()
            check(cleared) { "Unable to clear the launcher timetable snapshot" }
            refreshSaved(context)
        }

        internal fun refreshSaved(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            for (provider in listOf(Week(), Next())) {
                val ids = manager.getAppWidgetIds(ComponentName(context, provider.javaClass))
                provider.onUpdate(context, manager, ids)
            }
        }

        @JvmStatic fun requestPin(context: Context, kind: String?): Boolean {
            val type = when (kind) {
                "today" -> Next::class.java
                "week" -> Week::class.java
                else -> return false
            }
            val manager = AppWidgetManager.getInstance(context)
            return manager.isRequestPinAppWidgetSupported &&
                manager.requestPinAppWidget(ComponentName(context, type), null, null)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) CampusWindowTheme.syncSystemNightMode(context)
        when (intent.action) {
            REFRESH, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val manager = AppWidgetManager.getInstance(context)
                onUpdate(context, manager, manager.getAppWidgetIds(ComponentName(context, javaClass)))
            }
        }
    }

    private fun alarm(context: Context) = PendingIntent.getBroadcast(context, 0,
        Intent(context, javaClass).setAction(REFRESH), PendingIntent.FLAG_IMMUTABLE)

    override fun onDisabled(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(alarm(context))
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        onUpdate(context, manager, intArrayOf(id))
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty() || this is Homework) return
        NativeExit.gate.publishWidgetView({ context.identityPrefs().getBoolean("pendingLogout", false) }) { allowed ->
            val data = if (allowed) runCatching {
                val raw = context.getSharedPreferences(PREFS, 0).getString(SNAPSHOT, null)
                JSONObject(raw ?: "{}")
            }.getOrDefault(JSONObject()) else JSONObject()
            update(context, manager, ids, data)
        }
    }

    private fun update(context: Context, manager: AppWidgetManager, ids: IntArray, data: JSONObject) {
        if (ids.isEmpty() || this is Homework) return
        val now = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(now).atZone(campusZone).toLocalDate()
        val weekly = this is Week
        val window = widgetWindow(data, weekly, now)
        val view = if (weekly) WidgetWeek.render(context, today, window, now)
            else WidgetToday.render(context, today, window)
        val launch = Intent(context, CampusActivity::class.java).setAction(OPEN)
            .putExtra("page", if (weekly) "grid" else "home")
            .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        view.setOnClickPendingIntent(if (weekly) R.id.widget_week_root else R.id.widget_today_root,
            PendingIntent.getActivity(context, if (weekly) 101 else 102, launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        manager.updateAppWidget(ids, view)
        context.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC, window.refresh, alarm(context))
    }
}
