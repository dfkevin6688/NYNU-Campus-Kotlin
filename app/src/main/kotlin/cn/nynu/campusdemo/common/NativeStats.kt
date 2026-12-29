package cn.nynu.campusdemo.common
import cn.nynu.campusdemo.R

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Executors
import cn.nynu.campusdemo.CampusNetworkContract
import cn.nynu.campusdemo.core.network.ClientHeaders
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.feature.cats.CatInstallationBinding
import cn.nynu.campusdemo.services

/**
 * 可选使用统计的核心状态机（与 Android 依赖分离，可用假偏好/假传输测试）。
 *
 * 撤回语义：
 *  - 每次开关变化递增撤回代次并清理未发送批次；关闭后旧任务在取批次前、发起传输前
 *    都核对当前开关与代次，旧批次不会复活或继续发送；
 *  - 发送成功只扣减本次请求实际携带的增量，期间新增的同键计数保留；
 *  - 不同代次、不同安装标识或重复确认不会扣减当前队列；
 *  - 网络请求不在状态锁内执行，失败保留原计数可再次尝试。
 */
internal class NativeStatsCore(
    private val prefs: SharedPreferences,
    private val installProvider: () -> String?,
    private val versionProvider: () -> String?,
    private val originProvider: () -> URI?,
    private val sender: (url: String, body: ByteArray) -> Int,
    private val schedule: (() -> Unit) -> Unit,
    private val dayProvider: () -> String = { LocalDate.now(ZoneId.of("Asia/Shanghai")).toString() },
) {
    private val lock = Any()
    private var epoch = 0L
    private var uploading = false
    private val installPattern = Regex("bind-[a-f0-9]{64}")

    internal fun isEnabled(): Boolean = prefs.getString("stats", null) == "true"

    internal fun epochForTest(): Long = synchronized(lock) { epoch }

    /** 开关变化：递增撤回代次并丢弃所有未发送批次，避免关闭后旧任务/重开复活。 */
    fun setEnabled(enabled: Boolean) {
        synchronized(lock) {
            epoch += 1
            // 开关状态与撤回清理必须同步落盘，避免关闭后进程重建把旧批次读回复发。
            prefs.edit()
                .putString("stats", enabled.toString())
                .putString("statsPrompted", "true")
                .remove(QUEUE)
                .commit()
        }
    }

    fun record(event: String, target: String) {
        if (!isEnabled()) return
        if (event !in ALLOWED_EVENTS) return
        if (event == "open" && target != "app") return
        if (event == "module" && target !in MODULE_TARGETS) return
        val install = installProvider() ?: return
        if (!installPattern.matches(install)) return
        val version = versionProvider() ?: return
        if (!VERSION.matches(version)) return
        val day = dayProvider()
        var taskEpoch = -1L
        synchronized(lock) {
            if (!isEnabled()) return
            taskEpoch = epoch
            val queue = readQueue().takeIf { it.optString("install") == install } ?: JSONObject()
            val existing = queue.optJSONArray("events") ?: JSONArray()
            val events = if (existing.length() >= MAX_QUEUE_ROWS) eligible(existing, LocalDate.parse(day)) else existing
            var found = false
            for (i in 0 until events.length()) {
                val row = events.optJSONObject(i) ?: continue
                if (row.optString("day") == day && row.optString("version") == version &&
                    row.optString("event") == event && row.optString("target") == target) {
                    row.put("n", row.optInt("n", 0).coerceIn(0, Int.MAX_VALUE - 1) + 1)
                    found = true
                    break
                }
            }
            if (!found && events.length() < MAX_QUEUE_ROWS) {
                events.put(
                    JSONObject().put("day", day).put("version", version)
                        .put("event", event).put("target", target).put("n", 1),
                )
            }
            writeQueue(queue.put("install", install).put("events", events))
        }
        if (taskEpoch < 0) return
        schedule { runCatching { uploadOnce(taskEpoch) } }
    }

    /** Worker 任务体：先核对开关/代次，再取批次；离开锁后再次核对才开始传输。 */
    internal fun uploadOnce(taskEpoch: Long) {
        val root = originProvider() ?: return
        val install = installProvider() ?: return
        val batch = synchronized(lock) {
            if (!isEnabled() || epoch != taskEpoch || uploading) return
            val queue = readQueue()
            if (!installPattern.matches(install) || queue.optString("install") != install) return
            val today = LocalDate.parse(dayProvider())
            val events = eligible(queue.optJSONArray("events") ?: return, today)
            queue.put("events", events)
            if (events.length() == 0) {
                writeQueue(queue, durable = true)
                return
            }
            // Batches contain only a single day, so an expired retry cannot
            // strand valid events or re-key a partially acknowledged batch.
            val payload = queue.optString("pending").takeIf { text ->
                text.isNotEmpty() && runCatching {
                    val body = JSONObject(text)
                    val rows = body.getJSONArray("events")
                    val day = rows.getJSONObject(0).getString("day")
                    validDay(day, today) && VERSION.matches(body.getString("version")) &&
                        body.getString("install") == install && rows.length() in 1..MAX_BATCH_ROWS &&
                        (0 until rows.length()).all {
                            val row = rows.getJSONObject(it)
                            row.getString("day") == day && row.getInt("n") in 1..MAX_COUNT
                        }
                }.getOrDefault(false)
            } ?: preparePayload(install, events) ?: return
            val snapshot = parseBatch(payload, install) ?: return
            // Keep the exact wire bytes and the inclusive counters in a single durable value.
            if (!writeQueue(queue.put("pending", payload), durable = true)) return
            uploading = true
            snapshot
        }
        var more = false
        try {
            if (!isEnabled() || epochForTest() != taskEpoch || installProvider() != install) return
            val url = root.resolve(root.path.removeSuffix("/") + "/v1/stats").toString()
            val status = try { sender(url, batch.payload.toByteArray(Charsets.UTF_8)) } catch (_: Exception) { return }
            if (status in 200..299 && confirmDelivered(batch.id, taskEpoch, install, batch.sentCounts)) {
                more = synchronized(lock) { readQueue().has("events") }
            }
        } finally {
            synchronized(lock) { uploading = false }
        }
        if (more) schedule { uploadOnce(taskEpoch) }
    }

    private fun validDay(value: String, today: LocalDate): Boolean {
        val day = runCatching { LocalDate.parse(value) }.getOrNull() ?: return false
        return day >= today.minusDays(31) && day <= today
    }

    // Only locally provable protocol violations are discarded. HTTP failures keep the frozen request.
    private fun eligible(rows: JSONArray, today: LocalDate): JSONArray {
        val accepted = JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (!validDay(row.optString("day"), today) || !VERSION.matches(row.optString("version")) ||
                row.optInt("n", 0) <= 0) continue
            val target = row.optString("target")
            when (row.optString("event")) {
                "open" -> if (target != "app") continue
                "module" -> if (target !in MODULE_TARGETS) continue
                else -> continue
            }
            accepted.put(row)
        }
        return accepted
    }

    private fun preparePayload(install: String, events: JSONArray): String? {
        val version = events.optJSONObject(0)?.optString("version") ?: return null
        val day = events.getJSONObject(0).getString("day")
        val sending = JSONArray()
        for (i in 0 until minOf(events.length(), MAX_BATCH_ROWS)) {
            val row = events.optJSONObject(i) ?: continue
            if (row.optString("version") != version || row.optString("day") != day) continue
            sending.put(JSONObject().put("day", row.optString("day"))
                .put("event", row.optString("event")).put("target", row.optString("target"))
                .put("n", row.getInt("n").coerceAtMost(MAX_COUNT)))
        }
        if (sending.length() == 0) return null
        return JSONObject().put("batch", UUID.randomUUID().toString())
            .put("install", install).put("version", version).put("events", sending).toString()
    }

    private fun parseBatch(payload: String, install: String): PendingBatch? = runCatching {
        val body = JSONObject(payload)
        if (body.getString("install") != install) return null
        val events = body.getJSONArray("events")
        val counts = LinkedHashMap<String, Int>()
        for (i in 0 until events.length()) {
            val row = events.getJSONObject(i).put("version", body.getString("version"))
            val key = eventKey(row)
            counts[key] = (counts[key] ?: 0) + row.getInt("n")
        }
        PendingBatch(body.getString("batch"), payload, counts)
    }.getOrNull()

    /**
     * 确认一次已成功发送的批次：只按本次实际携带的数量扣减当前代次同安装队列，
     * 重复回执与跨代/跨安装结果均不重复扣减。
     */
    internal fun confirmDelivered(
        batchId: String, taskEpoch: Long, install: String, sentCounts: Map<String, Int>,
    ): Boolean {
        if (sentCounts.isEmpty()) return false
        synchronized(lock) {
            if (!isEnabled() || epoch != taskEpoch) return false
            val queue = readQueue()
            if (queue.optString("install") != install) return false
            val frozen = parseBatch(queue.optString("pending"), install) ?: return false
            if (frozen.id != batchId || frozen.sentCounts != sentCounts) return false
            val events = queue.optJSONArray("events") ?: return false
            val outstanding = sentCounts.toMutableMap()
            val next = JSONArray()
            for (i in 0 until events.length()) {
                val row = events.optJSONObject(i) ?: continue
                val key = eventKey(row)
                val sent = outstanding[key]
                if (sent == null || sent <= 0) {
                    next.put(row)
                    continue
                }
                val remaining = row.optInt("n", 1) - sent
                outstanding[key] = (-remaining).coerceAtLeast(0)
                if (remaining > 0) {
                    row.put("n", remaining)
                    next.put(row)
                }
            }
            return writeQueue(JSONObject().put("install", install).put("events", next), durable = true)
        }
    }

    private fun readQueue(): JSONObject =
        runCatching { JSONObject(prefs.getString(QUEUE, "") ?: "") }.getOrNull() ?: JSONObject()

    private fun writeQueue(value: JSONObject, durable: Boolean = false): Boolean {
        val edit = prefs.edit()
        if ((value.optJSONArray("events")?.length() ?: 0) == 0) edit.remove(QUEUE)
        else edit.putString(QUEUE, value.toString())
        if (durable) return edit.commit()
        edit.apply()
        return true
    }

    private fun eventKey(row: JSONObject): String =
        listOf(row.optString("day"), row.optString("version"), row.optString("event"), row.optString("target"))
            .joinToString("|")

    private data class PendingBatch(
        val id: String,
        val payload: String,
        val sentCounts: Map<String, Int>,
    )

    companion object {
        private const val QUEUE = "native_stats_queue"
        private const val MAX_QUEUE_ROWS = 280
        private const val MAX_COUNT = 500
        private val VERSION = Regex("""[0-9]+(?:[.][0-9]+){1,3}(?:-[0-9A-Za-z.]{1,32})?""")
        private const val MAX_BATCH_ROWS = 150
        private val ALLOWED_EVENTS = setOf("open", "module")
        private val MODULE_TARGETS = setOf("home", "grid", "tasks", "profile")
    }
}

/**
 * Native usage statistics entry. The legacy WebView services.js uploader is not loaded by
 * native pages, so without this no Kotlin row can reach /v1/stats.
 * Only runs while the user's "stats" preference is true; sends the binding install id, app
 * version, and coarse event counters with X-NYNU-Package so the server records client='kotlin'.
 */
internal object NativeStats {
    @Volatile private var runtime: NativeStatsCore? = null
    private val runtimeLock = Any()

    private fun runtime(app: Context): NativeStatsCore = runtime ?: synchronized(runtimeLock) {
        runtime ?: create(app.applicationContext).also { runtime = it }
    }

    private fun create(app: Context): NativeStatsCore {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nynu-native-stats").apply { isDaemon = true }
        }
        return NativeStatsCore(
            prefs = app.services(),
            installProvider = { runCatching { CatInstallationBinding.from(app) }.getOrNull() },
            versionProvider = { packageVersionName(app) },
            originProvider = { CampusNetworkContract.origin(app.getString(R.string.campus_service_origin)) },
            sender = { url, body -> httpPost(app, url, body) },
            schedule = { task -> executor.execute { runCatching { task() } } },
        )
    }

    private fun packageVersionName(context: Context): String? = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun httpPost(app: Context, url: String, bytes: ByteArray): Int {
        val connection = runCatching {
            Http.openPlain(
                "POST", url, 8_000, 20_000,
                ClientHeaders.headers(app, mapOf("Content-Type" to "application/json")),
            ) as HttpURLConnection
        }.getOrNull() ?: return -1
        return try {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            connection.responseCode
        } catch (_: Exception) {
            -1
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    @JvmStatic
    fun record(context: Context, event: String, target: String) {
        runtime(context.applicationContext).record(event, target)
    }

    /** 统计开关统一入口：写入偏好、递增撤回代次并清掉未发送旧批次。 */
    @JvmStatic
    fun setEnabled(context: Context, enabled: Boolean) {
        runtime(context.applicationContext).setEnabled(enabled)
    }
}
