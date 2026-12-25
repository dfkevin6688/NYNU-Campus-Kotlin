package cn.nynu.campusdemo.feature.power

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import cn.nynu.campusdemo.CampusWidget
import cn.nynu.campusdemo.DormMeter
import cn.nynu.campusdemo.Http
import cn.nynu.campusdemo.MeterCache
import cn.nynu.campusdemo.NativeDormPreference
import cn.nynu.campusdemo.NativeExit
import cn.nynu.campusdemo.RoomStore
import cn.nynu.campusdemo.SyncContext
import cn.nynu.campusdemo.nativeDormScope
import cn.nynu.campusdemo.services
import cn.nynu.campusdemo.validOwner
import cn.nynu.campusdemo.identityPrefs
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Stable account/epoch/meter identity for daily markers. Never contains a password or a raw account. */
internal object PowerDailyRefreshKeys {
    private val automaticAttemptLocks = Array(32) { Any() }

    fun forBinding(owner: String, epoch: String, binding: cn.nynu.campusdemo.NativeDormBinding): String? {
        val ownerScope = nativeDormScope(owner, epoch) ?: return null
        val meter = runCatching { DormMeter.from(JSONObject(binding.raw)) }.getOrNull() ?: return null
        val room = sha256("${meter.area}:${meter.building}:${meter.room}:${meter.company}")
        return "power.daily.$ownerScope.$room"
    }

    fun attempt(key: String) = "$key.attemptedAt"

    fun success(key: String) = "$key.autoSucceededAt"

    fun successSource(key: String) = "$key.autoSuccessSource"

    fun claimAutomaticAttempt(
        prefs: SharedPreferences,
        key: String,
        now: Long,
        lastReadingAt: Long,
        writeAttempt: (Long) -> Boolean,
    ): Boolean {
        val lock = automaticAttemptLocks[key.hashCode() and (automaticAttemptLocks.size - 1)]
        synchronized(lock) {
            val lastAttemptAt = prefs.getLong(attempt(key), 0L)
            val lastSuccessAt = prefs.getLong(success(key), 0L)
            if (!PowerDailyRefreshPolicy.due(lastAttemptAt, lastSuccessAt, lastReadingAt, now)) return false
            return writeAttempt(now)
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

/** Persisted, network-constrained one-shot jobs survive process death and reboot. */
internal object PowerDailyRefreshScheduler {
    private const val JOB_ID = 0x4e5950
    private const val NETWORK_DELAY_MS = 30_000L

    fun scheduleNext(context: Context, earliestAt: Long = System.currentTimeMillis() + NETWORK_DELAY_MS): Boolean {
        val application = context.applicationContext
        val now = System.currentTimeMillis()
        val requestedAt = maxOf(now + NETWORK_DELAY_MS, earliestAt)
        val job = JobInfo.Builder(JOB_ID, ComponentName(application, PowerDailyRefreshJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(requestedAt - now)
            .setOverrideDeadline(requestedAt - now + 60 * 60 * 1000L)
            .setPersisted(true)
            .build()
        return application.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS
    }
}

/** Reads only the existing read-only room-balance endpoint. Redirects, auth failures and malformed
 * responses are failures. A job has no Activity, WebView or credential access and never signs in. */
internal object PowerBackgroundRead {
    private const val ENTRY = "https://dk.nynu.edu.cn/member/power"
    private const val ROOMS = "$ENTRY/rooms"
    private const val MAX_BODY_CHARS = 240_000

    fun read(binding: cn.nynu.campusdemo.NativeDormBinding, at: Long): JSONObject? = try {
        val room = JSONObject(binding.raw)
        val body = listOf("schoolId" to "4", "areaId" to room.getString("areaId"),
            "buildId" to room.getString("buildId"), "compCode" to room.optString("compCode"))
            .joinToString("&") { (key, value) -> encode(key) + "=" + encode(value) }
        val connection = Http.open("POST", ROOMS, 8_000, 15_000, mapOf(
            "User-Agent" to SyncContext.POWER_UA,
            "Origin" to "https://dk.nynu.edu.cn",
            "Referer" to ENTRY,
            "X-Requested-With" to "XMLHttpRequest",
            "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
        ))
        try {
            Http.writeBody(connection, body.toByteArray(Charsets.UTF_8))
            if (connection.responseCode != 200) null
            else PowerBackgroundReadDecoder.reading(Http.text(connection), room.getString("roomId"), at)
        } finally {
            connection.disconnect()
        }
    } catch (_: Exception) {
        null
    }

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())
}

/** Keeps the same strict numeric/room matching guarantees as the foreground official reader. */
internal object PowerBackgroundReadDecoder {
    private val amount = Regex("[0-9]+(?:[.][0-9]+)?")
    private val identifier = Regex("[0-9]{1,20}")

    fun reading(raw: String, roomId: String, at: Long): JSONObject? = runCatching {
        require(raw.length in 1..240_000 && identifier.matches(roomId))
        require(at in 1..8_640_000_000_000_000L)
        val packet = JSONObject(raw)
        require(packet.optInt("code", 0) == 1)
        val rooms = packet.getJSONArray("data")
        require(rooms.length() <= 10_000)
        val row = (0 until rooms.length()).asSequence()
            .mapNotNull { rooms.optJSONObject(it) }
            .firstOrNull { it.optString("value").substringBefore(',') == roomId }
            ?: error("room unavailable")
        val fields = row.getString("value").split(',', limit = 2)
        require(fields.size == 2 && identifier.matches(fields[0]))
        val power = fields[1].trim()
        require(power.length <= 32 && amount.matches(power) && power.toDouble() < 1e9)
        JSONObject().put("power", power).put("roomName", row.optString("title").take(140)).put("at", at)
    }.getOrNull()
}

/** JobService is invoked by Android's scheduler, including after a reboot. */
internal class PowerDailyRefreshJobService : JobService() {
    private var scope: CoroutineScope? = null
    private var task: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (task?.isActive == true) return false
        val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = work
        task = work.launch {
            val app = applicationContext
            var nextAt = PowerDailyRefreshPolicy.nextDayWithoutBinding(System.currentTimeMillis())
            var updateWidget = false
            try {
                val outcome = runPowerDailyRefresh(app)
                nextAt = outcome.nextAt
                updateWidget = outcome.updated
            } catch (_: Exception) {
                // Fail closed. The last committed balance remains available to the page and widget.
            }
            withContext(Dispatchers.Main.immediate) {
                if (updateWidget) CampusWidget.refreshSaved(app)
                PowerDailyRefreshScheduler.scheduleNext(app, nextAt)
                jobFinished(params, false)
                task = null
                scope?.cancel()
                scope = null
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        task?.cancel()
        task = null
        scope?.cancel()
        scope = null
        return true
    }

    private data class Outcome(val updated: Boolean, val nextAt: Long)

    private suspend fun runPowerDailyRefresh(context: Context): Outcome = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val noBinding = Outcome(false, PowerDailyRefreshPolicy.nextDayWithoutBinding(now))
        if (NativeExit.blocked(context)) return@withContext noBinding
        val initialRevision = NativeExit.gate.revision
        val session = runCatching { RoomStore(context).restore() }.getOrNull()
            ?.takeIf { !it.expired && validOwner(it.owner) } ?: return@withContext noBinding
        val owner = session.owner
        val prefs = context.services()
        val epoch = prefs.getString("scope", null)?.takeIf { it.length in 1..64 } ?: return@withContext noBinding
        val binding = NativeDormPreference(owner, epoch, { prefs.getString(it, null) }, { key, value ->
            NativeExit.gate.use(initialRevision, { context.identityPrefs().getBoolean("pendingLogout", false) }, false) {
                context.services().getString("scope", null) == epoch &&
                    context.services().edit().putString(key, value).commit()
            }
        }).load() ?: return@withContext noBinding
        val dailyKey = PowerDailyRefreshKeys.forBinding(owner, epoch, binding) ?: return@withContext noBinding
        val attemptKey = PowerDailyRefreshKeys.attempt(dailyKey)
        val successKey = PowerDailyRefreshKeys.success(dailyKey)
        val lastAttempt = prefs.getLong(attemptKey, 0L)
        val lastSuccess = prefs.getLong(successKey, 0L)
        val meters = MeterCache(epoch, { prefs.getString(it, null) }, { key, value ->
            NativeExit.gate.use(initialRevision, { context.identityPrefs().getBoolean("pendingLogout", false) }, false) {
                val currentEpoch = context.services().getString("scope", null)
                currentEpoch == epoch && context.services().edit().putString(key, value).commit()
            }
        })
        val previousReading = meters.currentSnapshot(binding.raw)?.ledger?.last?.at ?: 0L
        if (!PowerDailyRefreshPolicy.due(lastAttempt, lastSuccess, previousReading, now)) {
            return@withContext Outcome(false,
                PowerDailyRefreshPolicy.nextCheckAt(lastAttempt, lastSuccess, previousReading, now))
        }
        val marked = PowerDailyRefreshKeys.claimAutomaticAttempt(
            prefs = prefs,
            key = dailyKey,
            now = now,
            lastReadingAt = previousReading,
        ) { attemptedAt ->
            NativeExit.gate.use(initialRevision,
                { context.identityPrefs().getBoolean("pendingLogout", false) }, false) {
                context.services().getString("scope", null) == epoch &&
                    context.services().edit().putLong(attemptKey, attemptedAt).commit()
            }
        }
        if (!marked) return@withContext noBinding
        val reply = PowerBackgroundRead.read(binding, System.currentTimeMillis())
            ?: return@withContext Outcome(false, PowerDailyRefreshPolicy.nextCheckAt(now, lastSuccess, previousReading, System.currentTimeMillis()))
        val currentOwner = runCatching { RoomStore(context).restore().owner }.getOrNull()
        if (currentOwner != owner || NativeExit.blocked(context) || context.services().getString("scope", null) != epoch) {
            return@withContext noBinding
        }
        val saved = meters.updateSnapshot("record", binding.raw, reply.toString())
            ?: return@withContext Outcome(false, PowerDailyRefreshPolicy.nextCheckAt(now, lastSuccess, previousReading, System.currentTimeMillis()))
        val successAt = saved.ledger.last?.at ?: return@withContext noBinding
        val recorded = NativeExit.gate.use(initialRevision,
            { context.identityPrefs().getBoolean("pendingLogout", false) }, false) {
            context.services().getString("scope", null) == epoch &&
                context.services().edit().putLong(successKey, successAt)
                    .putString(PowerDailyRefreshKeys.successSource(dailyKey), "background")
                    .commit()
        }
        if (!recorded) return@withContext noBinding
        Outcome(true, PowerDailyRefreshPolicy.nextCheckAt(now, successAt, successAt, successAt))
    }
}
