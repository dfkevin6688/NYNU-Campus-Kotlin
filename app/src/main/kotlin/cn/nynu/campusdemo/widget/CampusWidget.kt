package cn.nynu.campusdemo

import cn.nynu.campusdemo.widget.widgetProjection

import cn.nynu.campusdemo.widget.widgetWindow

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import java.time.Instant
import org.json.JSONObject
import android.content.res.Configuration
import android.os.Build
import android.util.SizeF
import android.widget.RemoteViews
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicLong
import cn.nynu.campusdemo.common.CampusWindowTheme
import cn.nynu.campusdemo.feature.home.HomePreferences
import cn.nynu.campusdemo.feature.learning.LEARNING_IDENTITY_LEASE
import cn.nynu.campusdemo.feature.learning.LEARNING_PRINCIPAL
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.home.plan
import cn.nynu.campusdemo.widget.CampusShortcut
import cn.nynu.campusdemo.widget.courseContent
import cn.nynu.campusdemo.widget.WidgetContent
import cn.nynu.campusdemo.widget.lifeContent

/** AppWidgetManager can throw for one id; still hide the other installed views. */
internal fun revokeWidgetViews(ids: List<Int>, update: (Int) -> Unit): Boolean {
    var submitted = true
    for (id in ids) if (runCatching { update(id) }.isFailure) submitted = false
    return submitted
}

// Keep provider names and snapshot keys stable for launchers across upgrades.
abstract class CampusWidget : AppWidgetProvider() {
    class Week : CampusWidget()
    class Next : CampusWidget()
    class Homework : CampusWidget()
    class Mini : CampusWidget()
    class Power : CampusWidget()
    class Water : CampusWidget()
    class Laundry : CampusWidget()
    class Quick : CampusWidget()
    class Scenic : CampusWidget()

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

        private val queue = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        private val generation = AtomicLong()
        // A suspended Room read can release the dispatcher. Hold the mutex across the entire
        // publication and reject obsolete requests again immediately before each Binder call.
        private val publishing = kotlinx.coroutines.sync.Mutex()

        /** Serializes against an already running normal publication; never enters the coalescing queue. */
        internal suspend fun revokeSensitiveViews(context: Context, homeworkOnly: Boolean = false): Boolean =
            withContext(Dispatchers.IO) {
                publishing.lock()
                try {
                    val app = context.applicationContext
                    val submitted = submitRedactedViews(app, homeworkOnly)
                    if (!submitted && !homeworkOnly) scheduleRevocationRetry(app)
                    submitted
                } finally { publishing.unlock() }
            }

        private fun submitRedactedViews(app: Context, homeworkOnly: Boolean = false): Boolean {
            val manager = AppWidgetManager.getInstance(app)
            // Stable lightweight layout with neither old images nor old text. Quick links are public.
            val instances = Panel.entries.filter { if (homeworkOnly) it == Panel.Homework else it != Panel.Quick }
                .flatMap { panel -> panel.ids(app).map { it to panel } }.toMap()
            return revokeWidgetViews(instances.keys.toList()) { id ->
                val panel = instances.getValue(id)
                val view = RemoteViews(app.packageName, R.layout.widget_redacted)
                view.setTextViewText(R.id.widget_redacted_title, panel.title)
                view.setOnClickPendingIntent(R.id.widget_redacted_root, widgetTap(app, id, 0, panel.route))
                manager.updateAppWidget(id, view)
            }
        }

        private fun scheduleRevocationRetry(app: Context) {
            val tick = PendingIntent.getBroadcast(app, 0, Intent(app, Week::class.java).setAction(REFRESH),
                PendingIntent.FLAG_IMMUTABLE)
            app.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC, System.currentTimeMillis() + 30_000L, tick)
        }

        internal fun refreshSaved(context: Context, done: () -> Unit = {}) {
            val app = context.applicationContext
            val request = generation.incrementAndGet()
            queue.launch {
                try {
                    publishing.lock()
                    try {
                        if (generation.get() == request) publish(app, request)
                    } finally { publishing.unlock() }
                } catch (e: Exception) {
                    android.util.Log.w("CampusWidget", "Local update failed: ${e.javaClass.simpleName}")
                } finally { done() }
            }
        }

        @JvmStatic fun requestPin(context: Context, kind: String?): Boolean {
            val panel = Panel.entries.find { it.key == kind } ?: return false
            val manager = AppWidgetManager.getInstance(context)
            return manager.isRequestPinAppWidgetSupported &&
                manager.requestPinAppWidget(ComponentName(context, panel.provider), null, null)
        }

        private suspend fun publish(app: Context, request: Long) {
            val manager = AppWidgetManager.getInstance(app)
            val alarm = app.getSystemService(AlarmManager::class.java)
            val tick = PendingIntent.getBroadcast(app,0,Intent(app,Week::class.java).setAction(REFRESH),
                PendingIntent.FLAG_IMMUTABLE)
            val instances = Panel.entries.flatMap { type -> type.ids(app).map { type to it } }
            if (instances.isEmpty()) { alarm.cancel(tick); return }
            val needsOwner = instances.any { it.first != Panel.Quick }
            if (!needsOwner) alarm.cancel(tick)
            if (NativeExit.blocked(app)) {
                if (!submitRedactedViews(app)) scheduleRevocationRetry(app)
                else alarm.cancel(tick)
                if (instances.none { it.first == Panel.Quick }) return
            }
            val revision = NativeExit.gate.revision
            val prefs = app.services()
            val scope = prefs.getString("scope", null)
            val learningIdentity = prefs.getString(LEARNING_IDENTITY_LEASE, null)
            val learningPrincipal = prefs.getString(LEARNING_PRINCIPAL, null)
            val courses = instances.any { it.first.route == CampusShortcut.GRID }
            // Homework uses the term from Room even without a course widget.
            val needsSchedule = courses || instances.any { it.first == Panel.Homework }
            val store = if (needsOwner && !NativeExit.blocked(app)) RoomStore(app) else null
            val owner = store?.let { runCatching { it.restore().owner }.getOrDefault("") }.orEmpty()
            val schedule = if (store != null && needsSchedule && validOwner(owner)) {
                runCatching { store.cached(owner) }.getOrNull()
            } else null
            val now = System.currentTimeMillis()
            val instant = Instant.ofEpochMilli(now)
            val day = instant.atZone(campusZone).toLocalDate()
            // Use the current Room projection directly. The persisted JSON has no owner.
            val json by lazy(LazyThreadSafetyMode.NONE) { widgetProjection(schedule) }
            val daily by lazy(LazyThreadSafetyMode.NONE) { widgetWindow(json, false, now) }
            val weekly by lazy(LazyThreadSafetyMode.NONE) { widgetWindow(json, true, now) }
            val plan by lazy(LazyThreadSafetyMode.NONE) { plan(schedule, instant) }
            val scene = if (instances.any { it.first == Panel.Scenic }) runCatching {
                HomePreferences(app).desktop.first().scene
            }.getOrDefault(Scene.Lake) else Scene.Lake
            val config = app.resources.configuration
            val dark = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            var next = if (courses) minOf(daily.refresh,weekly.refresh)
                else day.plusDays(1).atStartOfDay(campusZone).toInstant().toEpochMilli()
            for ((panel,id) in instances) {
                if (request != generation.get()) return
                if (panel != Panel.Quick && NativeExit.blocked(app)) continue
                val options = manager.getAppWidgetOptions(id)
                val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
                val width = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH
                    else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                val height = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
                    else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                val size = PanelSize(width.takeIf { it > 0 } ?: if (panel == Panel.Next || panel == Panel.Scenic) 292 else 140,
                    height.takeIf { it > 0 } ?: 140)
                val settings = app.settingsFor(id)
                fun fallback() = renderPanel(app,panel,id,size,dark,now,Scene.Lake,WidgetContent(panel.title,"打开应用查看"))
                fun renderAt(size: PanelSize): RemoteViews =
                    when (panel) {
                        Panel.Week -> WidgetWeek.render(app,day,weekly,now,size).apply {
                            setOnClickPendingIntent(R.id.widget_week_root,widgetTap(app,id,0,panel.route))
                        }
                        Panel.Quick -> renderLinks(app,id,settings,size,dark)
                        else -> {
                            val data = when (panel) {
                                Panel.Mini,Panel.Next,Panel.Scenic -> courseContent(panel,plan,daily,now)
                                else -> app.lifeContent(panel,owner,schedule,now,size.tall,size.wide && size.tall,settings.privateMode)
                            }
                            if (data.boundary > now) next = minOf(next,data.boundary)
                            renderPanel(app,panel,id,size,dark,now,settings.scene ?: scene,data)
                        }
                    }
                val view = runCatching {
                    // Launcher may defer a provider update during drag. Supply layouts it can
                    // choose immediately, including when it rotates without sending a broadcast.
                    val variants = panel.breakpoints(size)
                    if (Build.VERSION.SDK_INT >= 31 && variants.size > 1) {
                        RemoteViews(variants.entries.associate { (min, actual) ->
                            SizeF(min.width.toFloat(), min.height.toFloat()) to renderAt(actual)
                        })
                    } else renderAt(size)
                }.getOrElse {
                    android.util.Log.w("CampusWidget","$panel render failed: ${it.javaClass.simpleName}")
                    fallback()
                }
                NativeExit.gate.publishWidgetView({ app.identityPrefs().getBoolean("pendingLogout",false) }) { allowed ->
                    if (request == generation.get()) {
                        val valid = allowed && revision == NativeExit.gate.revision && scope == prefs.getString("scope",null) &&
                            (panel != Panel.Homework || (learningIdentity == prefs.getString(LEARNING_IDENTITY_LEASE, null) &&
                                learningPrincipal == prefs.getString(LEARNING_PRINCIPAL, null)))
                        runCatching { manager.updateAppWidget(id, if (valid || owner.isEmpty()) view else fallback()) }
                            .onFailure { runCatching { manager.updateAppWidget(id,fallback()) } }
                    }
                }
            }
            if (request == generation.get() && !NativeExit.blocked(app) && needsOwner)
                alarm.set(AlarmManager.RTC,next,tick)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            CampusWindowTheme.syncSystemNightMode(context)
            context.widgetPrefs().edit { remove("snapshot") }
            val legacy = PendingIntent.getBroadcast(context,0,Intent(context,Next::class.java).setAction(REFRESH),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            if (legacy != null) context.getSystemService(AlarmManager::class.java).cancel(legacy)
        }
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_DELETED) {
            val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,0)
            context.widgetPrefs().edit { remove("panel.$id") }
        }
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_RESTORED) {
            val old = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_OLD_IDS).orEmptyIds()
            val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS).orEmptyIds()
            val values = old.map { context.settingsFor(it).encode() }
            context.widgetPrefs().edit {
                old.forEach { remove("panel.$it") }
                ids.toList().zip(values).forEach { (id,value) -> putString("panel.$id",value) }
            }
        }
        val pending = goAsync()
        refreshSaved(context) { pending?.finish() }
    }

    private fun IntArray?.orEmptyIds() = this ?: intArrayOf()
}
