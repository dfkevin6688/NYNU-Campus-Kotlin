package cn.nynu.campusdemo

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Native usage statistics for the Kotlin line. The legacy WebView services.js uploader is not
 * loaded by native pages, so without this no 0.1.x batch (and no Kotlin row) can reach /v1/stats.
 * Only runs while the user's "stats" preference is true; sends the binding install id, app
 * version, and coarse event counters with X-NYNU-Package so the server records client='kotlin'.
 */
internal object NativeStats {
    private const val QUEUE = "native_stats_queue"
    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nynu-native-stats").apply { isDaemon = true }
    }

    @JvmStatic
    fun record(context: Context, event: String, target: String) {
        val app = context.applicationContext
        if (app.services().getString("stats", null) != "true") return
        if (event !in setOf("open", "module")) return
        if (event == "open" && target != "app") return
        if (event == "module" && target !in setOf("home", "grid", "tasks", "profile")) return
        val install = CatInstallationBinding.from(app)
        if (!install.matches(Regex("bind-[a-f0-9]{64}"))) return
        val version = packageVersionName(app) ?: return
        val day = LocalDate.now(ZoneId.systemDefault()).toString()
        synchronized(lock) {
            val prefs = app.services()
            val queue = runCatching { JSONObject(prefs.getString(QUEUE, "") ?: "") }.getOrNull() ?: JSONObject()
            val events = queue.optJSONArray("events") ?: JSONArray()
            var found = false
            for (i in 0 until events.length()) {
                val row = events.optJSONObject(i) ?: continue
                if (row.optString("day") == day && row.optString("version") == version &&
                    row.optString("event") == event && row.optString("target") == target) {
                    row.put("n", row.optInt("n", 0) + 1)
                    found = true
                    break
                }
            }
            if (!found && events.length() < 280) {
                events.put(JSONObject().put("day", day).put("version", version)
                    .put("event", event).put("target", target).put("n", 1))
            }
            prefs.edit().putString(QUEUE, JSONObject().put("install", install).put("events", events).toString()).apply()
        }
        worker.execute { runCatching { upload(app) } }
    }

    private fun packageVersionName(context: Context): String? = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun channel(packageName: String): String = when {
        packageName.endsWith(".dev.auditproof") -> "auditproof"
        packageName.endsWith(".dev") -> "dev"
        packageName.endsWith(".mimicandidate") -> "mimicandidate"
        packageName.endsWith(".nativepreview") -> "nativepreview"
        else -> "release"
    }

    private fun upload(app: Context) {
        val prefs = app.services()
        val install: String
        val sending: JSONArray
        val keys: Set<String>
        synchronized(lock) {
            val queue = runCatching { JSONObject(prefs.getString(QUEUE, "") ?: "") }.getOrNull() ?: return
            install = queue.optString("install")
            if (!install.matches(Regex("bind-[a-f0-9]{64}"))) return
            val events = queue.optJSONArray("events") ?: return
            if (events.length() == 0) return
            sending = JSONArray()
            val keySet = mutableSetOf<String>()
            for (i in 0 until minOf(events.length(), 150)) {
                val row = events.optJSONObject(i) ?: continue
                // The wire event schema is exactly {day,event,target,n}; version travels once at
                // the batch level. An extra version key makes /v1/stats reject the whole batch.
                sending.put(JSONObject().put("day", row.optString("day"))
                    .put("event", row.optString("event"))
                    .put("target", row.optString("target"))
                    .put("n", row.optInt("n", 1)))
                keySet.add(eventKey(row))
            }
            if (sending.length() == 0) return
            keys = keySet
        }
        val version = packageVersionName(app) ?: return
        val root = CampusNetworkContract.origin(app.getString(R.string.campus_service_origin)) ?: return
        val prefix = root.path.removeSuffix("/")
        val url = root.resolve(prefix + "/v1/stats").toString()
        val versionCode = runCatching {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(app.packageName, 0).versionCode
        }.getOrDefault(0)
        val body = JSONObject().put("batch", UUID.randomUUID().toString())
            .put("install", install).put("version", version).put("events", sending).toString()
        val bytes = body.toByteArray(Charsets.UTF_8)
        val connection = runCatching {
            Http.openPlain("POST", url, 8_000, 20_000, mapOf(
                "Content-Type" to "application/json",
                "X-NYNU-Version" to versionCode.toString(),
                "X-NYNU-Package" to app.packageName,
                "X-NYNU-Channel" to channel(app.packageName),
            )) as java.net.HttpURLConnection
        }.getOrNull() ?: return
        try {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            if (status in 200..299) {
                synchronized(lock) {
                    val queue = runCatching { JSONObject(prefs.getString(QUEUE, "") ?: "") }.getOrNull() ?: return
                    val events = queue.optJSONArray("events") ?: return
                    val kept = JSONArray()
                    for (i in 0 until events.length()) {
                        val row = events.optJSONObject(i) ?: continue
                        if (eventKey(row) !in keys) kept.put(row)
                    }
                    prefs.edit().putString(QUEUE, JSONObject().put("install", install).put("events", kept).toString()).apply()
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun eventKey(row: JSONObject): String =
        listOf(row.optString("day"), row.optString("version"), row.optString("event"), row.optString("target"))
            .joinToString("|")
}
