package cn.nynu.campusdemo

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.net.HttpURLConnection
import java.util.ArrayList
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class MimiUploadPhotoDraft(
    val imageData: String,
    val capture: MimiUploadCapture,
    val cats: Set<String>? = null,
    val unknownCats: Boolean? = null,
    val area: MimiUploadAreaChoice = MimiUploadAreaChoice(),
)

internal interface MimiUploadQueueAccess {
    val items: List<MimiQueuedUpload>
    val idempotencySupported: Boolean
    fun observe(listener: (List<MimiQueuedUpload>) -> Unit): () -> Unit
    fun setIdempotencyCapability(supported: Boolean)
    fun enqueue(
        drafts: List<MimiUploadPhotoDraft>, catIds: Set<String>, catNames: Map<String, String>, unknownCats: Boolean,
        batchArea: MimiUploadArea?, positionConsent: Boolean, returnResult: (String) -> Unit,
    )
    fun cancel(id: String)
    fun retry(id: String)
    fun acknowledge(id: String)
    fun close()
    suspend fun followReceipts(active: () -> Boolean, deliver: (MimiPanelReceipt) -> Unit)
}

private val mimiUploadQueueLocks = ConcurrentHashMap<String, Any>()
private fun mimiQueueLock(key: String): Any = mimiUploadQueueLocks.getOrPut(key) { Any() }

/** Persistent app-scoped queue. It owns image bytes only until a receipt or a terminal state. */
internal class MimiUploadQueue(
    context: Context,
    private val account: String,
    private val scopeKey: String,
    private val scopeEpoch: String,
) : MimiUploadQueueAccess {
    private val app = context.applicationContext
    private val origin = MimiUploadV2Adapter.origin(app).orEmpty()
    private val queueKey = mimiUploadQueueKey(account, scopeKey, scopeEpoch, origin)
    private val imageDir = File(app.filesDir, "mimi-upload-private-v1/$queueKey")
    private val prefName = "mimi.upload.v1.$queueKey"
    private val prefs: SharedPreferences by lazy { app.getSharedPreferences(prefName, Context.MODE_PRIVATE) }
    private val lock = mimiQueueLock(queueKey)
    private val main = Handler(Looper.getMainLooper())
    private val subscribers = LinkedHashSet<(List<MimiQueuedUpload>) -> Unit>()
    private var rows: List<MimiQueuedUpload> = emptyList()
    private var capabilityState by mutableStateOf(false)
    @Volatile private var closed = false

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "items" || key == "idempotency_supported" || key == "capability_origin" ||
            key == "capability_owner" || key == "capability_scope_key" || key == "capability_epoch") {
            refreshFromDisk()
        }
    }

    init {
        rows = readRows()
        capabilityState = readCapability()
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
    }

    override val items: List<MimiQueuedUpload> get() = synchronized(lock) { readRows() }
    override val idempotencySupported: Boolean get() = capabilityState

    override fun setIdempotencyCapability(supported: Boolean) =
        updateCapability(supported, schedulePaused = supported)

    /**
     * Worker calls this with [schedulePaused] false because its own loop drains the queue; host/session
     * callers let paused, never-sent items resume once the authenticated device check advertised support.
     */
    internal fun updateCapability(supported: Boolean, schedulePaused: Boolean) {
        val currentOrigin = origin
        val saved = prefs.edit()
            .putBoolean("idempotency_supported", supported)
            .putString("capability_origin", if (supported) currentOrigin else "")
            .putString("capability_owner", if (supported) account else "")
            .putString("capability_scope_key", if (supported) scopeKey else "")
            .putString("capability_epoch", if (supported) scopeEpoch else "")
            .commit()
        if (!saved) return
        var paused = false
        val snapshot = synchronized(lock) {
            if (closed) return
            capabilityState = readCapability()
            rows = readRows()
            paused = rows.any {
                (it.status == MimiUploadStatus.Queued || it.status == MimiUploadStatus.Backoff) && it.runAt <= 0
            }
            rows.toList()
        }
        publish(snapshot)
        if (supported && schedulePaused && paused && capabilityState) {
            MimiUploadScheduler.schedule(app, account, scopeKey, scopeEpoch)
        }
    }

    private fun refreshFromDisk() {
        if (closed) return
        val snapshot = synchronized(lock) {
            if (closed) return
            rows = readRows()
            capabilityState = readCapability()
            rows.toList()
        }
        publish(snapshot)
    }

    private fun publish(snapshot: List<MimiQueuedUpload>) {
        val listeners = synchronized(lock) { if (closed) emptyList() else subscribers.toList() }
        if (listeners.isEmpty()) return
        val run = {
            if (!closed) listeners.forEach { runCatching { it(snapshot) } }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else main.post(run)
    }

    override fun observe(listener: (List<MimiQueuedUpload>) -> Unit): () -> Unit {
        val snapshot = synchronized(lock) {
            if (closed) return {}
            subscribers.add(listener)
            readRows()
        }
        val run: () -> Unit = { runCatching { listener(snapshot) }; Unit }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else main.post { run() }
        return { synchronized(lock) { subscribers.remove(listener) } }
    }

    override fun enqueue(
        drafts: List<MimiUploadPhotoDraft>, catIds: Set<String>, catNames: Map<String, String>, unknownCats: Boolean,
        batchArea: MimiUploadArea?, positionConsent: Boolean, returnResult: (String) -> Unit,
    ) {
        if (!idempotencySupported) {
            returnResult("服务尚未确认逐张幂等能力，请使用单张投稿；当前照片未进入队列。")
            return
        }
        if (origin.isBlank()) {
            returnResult("当前服务源未开启批量投稿，请使用单张投稿。")
            return
        }
        if (drafts.size !in 1..MIMI_BATCH_MAX_PHOTOS || catIds.isEmpty() ||
            catIds.size > 8 || catIds.any { !panelCatId.matches(it) }) {
            returnResult("请选择 1 至 9 张照片和有效猫咪。")
            return
        }
        val files = ArrayList<File>(drafts.size)
        try {
            check(imageDir.isDirectory || imageDir.mkdirs()) { "无法创建投稿队列目录。" }
            val now = System.currentTimeMillis()
            val prepared = drafts.map { draft ->
                if (!mimiPanelIsImageData(draft.imageData)) error("有照片无法读取，请重新选择。")
                val photoCats = draft.cats ?: catIds
                if (photoCats.isEmpty() || photoCats.size > 8 || photoCats.any { !panelCatId.matches(it) }) {
                    error("有照片的猫咪关联不完整。")
                }
                val raw = try {
                    Base64.getDecoder().decode(draft.imageData.substringAfter(','))
                } catch (_: IllegalArgumentException) {
                    error("有照片无法读取，请重新选择。")
                }
                if (raw.size !in MIMI_UPLOAD_POLICY.minBytes..MIMI_UPLOAD_MAX_BYTES ||
                    !jpegHasNoPrivateMetadata(raw)) error("照片压缩结果无效，请重新选择。")
                raw
            }
            val staged = mimiUploadQueuedUploads(
                drafts = drafts, catIds = catIds, catNames = catNames, unknownCats = unknownCats,
                batchArea = batchArea, positionConsent = positionConsent, origin = origin, now = now,
            )
            staged.forEachIndexed { index, item ->
                check(mimiUploadKeyValid(item.id)) { "无法生成幂等键。" }
                val file = itemFile(item.id)
                val temporary = File(file.parentFile, "${item.id}.tmp")
                temporary.outputStream().use { it.write(prepared[index]) }
                if (!temporary.renameTo(file)) {
                    temporary.delete()
                    error("无法保存照片到待上传队列。")
                }
                files.add(file)
            }
            val snapshot = synchronized(lock) {
                if (closed) null else {
                    val next = (readRows() + staged).takeLast(200)
                    if (!persist(next)) null else {
                        rows = next
                        next.toList()
                    }
                }
            }
            if (snapshot == null) {
                files.forEach { it.delete() }
                returnResult("无法保存投稿队列。请重试。")
            } else {
                publish(snapshot)
                MimiUploadScheduler.schedule(app, account, scopeKey, scopeEpoch)
                returnResult("已加入 ${staged.size} 张照片，正在上传。")
            }
        } catch (failure: Exception) {
            files.forEach { it.delete() }
            returnResult(failure.message?.take(120)?.takeIf(String::isNotBlank) ?: "无法读取照片队列。")
        }
    }

    override fun cancel(id: String) {
        transition(id) { it.cancel() }
        scheduleIfSupported()
    }

    override fun retry(id: String) {
        if (!idempotencySupported) return
        transition(id) { it.retry(System.currentTimeMillis()) }
        scheduleIfSupported()
    }

    override fun acknowledge(id: String) {
        var removed = false
        var snapshot: List<MimiQueuedUpload>? = null
        synchronized(lock) {
            if (closed) return
            val current = readRows()
            val target = current.firstOrNull { it.id == id && (it.receipt != null || !it.retainsPhoto) } ?: return
            val next = current.filterNot { it.id == target.id }
            if (!persist(next)) return
            rows = next
            snapshot = next.toList()
            removed = true
        }
        snapshot?.let(::publish)
        if (removed) itemFile(id).delete()
    }

    override suspend fun followReceipts(active: () -> Boolean, deliver: (MimiPanelReceipt) -> Unit) {
        if (!active()) return
        val channel = Channel<List<MimiQueuedUpload>>(Channel.CONFLATED)
        val unobserve = observe { snapshot -> if (active()) channel.trySend(snapshot) }
        try {
            for (snapshot in channel) {
                if (!active()) break
                for (item in snapshot) {
                    if (item.status != MimiUploadStatus.Accepted || item.receipt == null || item.announced) continue
                    val marked = announce(item.id) ?: continue
                    if (!active()) break
                    val receipt = marked.receipt ?: continue
                    deliver(
                        MimiPanelReceipt(
                            catName = marked.catName.ifBlank { "照片投稿" },
                            kind = "照片投稿",
                            message = if (receipt.status == "approved") "照片已直接发布。" else "已提交，等待公审。",
                            catId = marked.catId,
                            photoId = receipt.photoId,
                            publicChanged = receipt.status == "approved",
                        ),
                    )
                }
            }
        } finally {
            unobserve()
        }
    }

    private fun scheduleIfSupported() {
        if (!idempotencySupported || origin.isBlank()) return
        MimiUploadScheduler.schedule(app, account, scopeKey, scopeEpoch)
    }

    fun due(now: Long): MimiQueuedUpload? = synchronized(lock) {
        if (closed || !idempotencySupported) return@synchronized null
        readRows().firstOrNull { it.status in setOf(MimiUploadStatus.Queued, MimiUploadStatus.Backoff) && it.runAt <= now }
    }

    fun begin(id: String, now: Long): MimiQueuedUpload? = transition(id) { row ->
        if (row.status !in setOf(MimiUploadStatus.Queued, MimiUploadStatus.Backoff) || row.runAt > now) null
        else row.begin(now)
    }

    fun finish(id: String, outcome: MimiUploadOutcome, now: Long) {
        transition(id) { row ->
            if (row.status != MimiUploadStatus.Sending) null else row.finish(outcome, now)
        }
    }

    fun interrupt(id: String, now: Long) {
        transition(id) { row -> if (row.status == MimiUploadStatus.Sending) row.interrupted(now) else null }
    }

    fun recoverInterrupted(now: Long) {
        recoverRows { it.interrupted(now) }
    }

    fun pauseWithoutCapability() {
        recoverRows { it.pausedWithoutCapability() }
    }

    fun markSourceChanged(id: String) {
        transition(id) { row -> if (row.retainsPhoto) row.sourceChanged() else null }
    }

    private fun recoverRows(transform: (MimiQueuedUpload) -> MimiQueuedUpload) {
        var snapshot: List<MimiQueuedUpload>? = null
        val delete = ArrayList<String>()
        synchronized(lock) {
            if (closed) return
            val current = readRows()
            var changed = false
            val next = current.map { row ->
                val updated = transform(row)
                if (updated !== row) changed = true
                if (!updated.retainsPhoto && updated.status != row.status) delete.add(updated.id)
                updated
            }
            if (!changed || !persist(next)) return
            rows = next
            snapshot = next.toList()
        }
        snapshot?.let(::publish)
        delete.forEach { itemFile(it).delete() }
    }

    fun nextRunAt(now: Long): Long? = synchronized(lock) {
        readRows().filter { it.status == MimiUploadStatus.Backoff }
            .minOfOrNull { maxOf(now, it.runAt) }
    }

    fun imageBytes(id: String): ByteArray? = runCatching {
        itemFile(id).takeIf { it.isFile && it.length() in 1..MIMI_UPLOAD_MAX_BYTES.toLong() }?.readBytes()
    }.getOrNull()

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            subscribers.clear()
        }
        runCatching { prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
    }

    fun announce(id: String): MimiQueuedUpload? = transition(id) { row ->
        if (row.receipt == null || row.announced) null else row.copy(announced = true)
    }

    fun expire(now: Long) {
        var snapshot: List<MimiQueuedUpload>? = null
        val delete = ArrayList<String>()
        synchronized(lock) {
            if (closed) return
            val current = readRows()
            val next = ArrayList<MimiQueuedUpload>(current.size)
            var changed = false
            for (row in current) {
                val age = now - row.createdAt
                val terminal = row.status in setOf(
                    MimiUploadStatus.Accepted, MimiUploadStatus.Cancelled,
                    MimiUploadStatus.Expired, MimiUploadStatus.Unconfirmed,
                )
                val cutoff = if (terminal) MIMI_BATCH_HISTORY_MS else MIMI_BATCH_RECOVERY_MS
                when {
                    row.retainsPhoto && age >= cutoff -> {
                        val expired = row.expire()
                        changed = true
                        if (!expired.retainsPhoto) delete.add(expired.id)
                        next.add(expired)
                    }
                    !row.retainsPhoto && terminal && age >= MIMI_BATCH_HISTORY_MS -> {
                        changed = true
                        delete.add(row.id)
                    }
                    else -> next.add(row)
                }
            }
            if (!changed || !persist(next)) return
            rows = next
            snapshot = next.toList()
        }
        snapshot?.let(::publish)
        delete.forEach { itemFile(it).delete() }
    }

    private fun transition(id: String, transform: (MimiQueuedUpload) -> MimiQueuedUpload?): MimiQueuedUpload? {
        var result: MimiQueuedUpload? = null
        var snapshot: List<MimiQueuedUpload>? = null
        var delete = false
        synchronized(lock) {
            if (closed) return null
            val current = readRows().toMutableList()
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return null
            val nextRow = transform(current[index]) ?: return null
            current[index] = nextRow
            if (!persist(current)) return null
            rows = current
            snapshot = current.toList()
            result = nextRow
            delete = !nextRow.retainsPhoto
        }
        snapshot?.let(::publish)
        if (delete) itemFile(id).delete()
        return result
    }

    private fun itemFile(id: String) = File(imageDir, "$id.jpg")

    private fun readRows(): List<MimiQueuedUpload> {
        val raw = prefs.getString("items", null) ?: return emptyList()
        return runCatching {
            val json = JSONArray(raw)
            buildList {
                for (index in 0 until json.length()) {
                    val value = json.optJSONObject(index) ?: continue
                    decode(value)?.let(::add)
                }
            }.distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    private fun persist(value: List<MimiQueuedUpload>): Boolean = try {
        prefs.edit().putString("items", JSONArray().apply { value.forEach { put(encode(it)) } }.toString()).commit()
    } catch (_: Exception) {
        false
    }

    private fun readCapability(): Boolean = prefs.getBoolean("idempotency_supported", false) &&
        origin.isNotBlank() &&
        prefs.getString("capability_origin", null) == origin &&
        prefs.getString("capability_owner", null) == account &&
        prefs.getString("capability_scope_key", null) == scopeKey &&
        prefs.getString("capability_epoch", null) == scopeEpoch

    private fun encode(item: MimiQueuedUpload) = JSONObject().apply {
        put("id", item.id)
        put("cat_id", item.catId)
        put("cat_name", item.catName)
        put("marks", JSONArray(item.marks))
        put("unknown_cats", item.unknownCats)
        put("sighting", item.sighting ?: JSONObject.NULL)
        put("status", item.status.name)
        put("attempts", item.attempts)
        put("sent_at", item.sentAt)
        put("created_at", item.createdAt)
        put("run_at", item.runAt)
        put("cancel_requested", item.cancelRequested)
        put("may_have_committed", item.mayHaveCommitted)
        put("issue", item.issue?.name ?: JSONObject.NULL)
        put("receipt", item.receipt?.let { JSONObject().put("photo_id", it.photoId).put("status", it.status) } ?: JSONObject.NULL)
        put("announced", item.announced)
        put("origin", item.origin)
        put("batch_id", item.batchId)
        put("batch_index", item.batchIndex)
        put("batch_size", item.batchSize)
    }

    private fun decode(value: JSONObject): MimiQueuedUpload? {
        val id = value.optString("id")
        if (!mimiUploadKeyValid(id)) return null
        val catId = value.optString("cat_id")
        if (!panelCatId.matches(catId)) return null
        val marks = value.optJSONArray("marks")?.let { array ->
            (0 until array.length()).mapNotNull { array.opt(it) as? String }
        }.orEmpty().filter(panelCatId::matches)
        val status = runCatching { MimiUploadStatus.valueOf(value.optString("status")) }
            .getOrDefault(MimiUploadStatus.Expired)
        val issue = value.optString("issue").takeIf { it.isNotEmpty() && it != "null" }
            ?.let { runCatching { MimiUploadIssue.valueOf(it) }.getOrNull() }
        val receipt = value.optJSONObject("receipt")?.let { raw ->
            val photoId = raw.optString("photo_id")
            val state = raw.optString("status")
            if (panelPhotoId.matches(photoId) && state in setOf("pending", "approved")) {
                MimiUploadReceipt(photoId, state)
            } else null
        }
        val sighting = value.optJSONObject("sighting")
        return MimiQueuedUpload(
            id = id,
            catId = catId,
            catName = value.optString("cat_name"),
            marks = marks,
            unknownCats = value.optBoolean("unknown_cats"),
            sighting = sighting,
            status = status,
            attempts = value.optInt("attempts"),
            sentAt = value.optLong("sent_at"),
            createdAt = value.optLong("created_at", System.currentTimeMillis()),
            runAt = value.optLong("run_at"),
            cancelRequested = value.optBoolean("cancel_requested"),
            mayHaveCommitted = value.optBoolean("may_have_committed"),
            issue = issue,
            receipt = receipt,
            announced = value.optBoolean("announced"),
            origin = value.optString("origin"),
            batchId = value.optString("batch_id"),
            batchIndex = value.optInt("batch_index", 1).coerceAtLeast(1),
            batchSize = value.optInt("batch_size", 1).coerceAtLeast(1),
        )
    }

    companion object {
        /** Application exit cleanup: cancels the job and removes every account/scope queue file. */
        fun clearAll(context: Context) {
            val app = context.applicationContext
            MimiUploadScheduler.cancel(app)
            runCatching {
                val directory = File(app.applicationInfo.dataDir, "shared_prefs")
                directory.listFiles()?.filter {
                    it.name.startsWith("mimi.upload.v1.") && it.name.endsWith(".xml")
                }?.forEach { file ->
                    val name = file.name.removeSuffix(".xml")
                    runCatching { app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit() }
                    runCatching { file.delete() }
                }
            }
            runCatching { File(app.filesDir, "mimi-upload-private-v1").deleteRecursively() }
        }
    }
}

internal object MimiUploadScheduler {
    private const val JOB_ID = 0x4D49_4D49

    fun schedule(context: Context, owner: String, scopeKey: String, epoch: String, at: Long? = null) {
        val manager = context.getSystemService(android.app.job.JobScheduler::class.java) ?: return
        val extras = PersistableBundle().apply {
            putString("owner", owner)
            putString("scope_key", scopeKey)
            putString("epoch", epoch)
        }
        val builder = JobInfo.Builder(JOB_ID, ComponentName(context, MimiUploadJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setExtras(extras)
        if (at != null) builder.setMinimumLatency((at - System.currentTimeMillis()).coerceAtLeast(1_000L))
        manager.schedule(builder.build())
    }

    fun cancel(context: Context) {
        context.getSystemService(android.app.job.JobScheduler::class.java)?.cancel(JOB_ID)
    }
}

internal object MimiUploadWorker {
    suspend fun identityCurrent(context: Context, owner: String, scopeKey: String, epoch: String): Boolean =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            if (owner.isBlank() || scopeKey !in mimiUploadScopeKeys || epoch.isBlank()) return@withContext false
            if (NativeExit.blocked(app)) return@withContext false
            if (app.services().getString(scopeKey, null) != epoch) return@withContext false
            runCatching { RoomStore(app).restore().owner == owner }.getOrDefault(false)
        }
}

internal class MimiUploadJobService : JobService() {
    private var serviceScope: CoroutineScope? = null
    private var workerMarker: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        serviceScope?.cancel()
        val owner = params.extras?.getString("owner").orEmpty()
        val scopeKey = params.extras?.getString("scope_key").orEmpty()
        val epoch = params.extras?.getString("epoch").orEmpty()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        serviceScope = scope
        val marker = Job()
        workerMarker = marker
        scope.launch {
            val app = applicationContext
            var queue: MimiUploadQueue? = null
            try {
                if (owner.isBlank() || scopeKey !in mimiUploadScopeKeys || epoch.isBlank()) return@launch
                if (!MimiUploadWorker.identityCurrent(app, owner, scopeKey, epoch)) return@launch
                if (MimiUploadV2Adapter.origin(app) == null) return@launch
                val activeQueue = MimiUploadQueue(app, owner, scopeKey, epoch)
                queue = activeQueue
                activeQueue.recoverInterrupted(System.currentTimeMillis())
                activeQueue.expire(System.currentTimeMillis())
                val capable = MimiUploadV2Adapter.probeIdempotency(app)
                if (!capable) {
                    activeQueue.updateCapability(false, schedulePaused = false)
                    activeQueue.pauseWithoutCapability()
                    return@launch
                }
                activeQueue.updateCapability(true, schedulePaused = false)
                while (isActive && MimiUploadWorker.identityCurrent(app, owner, scopeKey, epoch)) {
                    val now = System.currentTimeMillis()
                    val next = activeQueue.due(now) ?: break
                    val currentOrigin = MimiUploadV2Adapter.origin(app) ?: break
                    if (next.origin != currentOrigin) {
                        activeQueue.markSourceChanged(next.id)
                        continue
                    }
                    if (!MimiUploadWorker.identityCurrent(app, owner, scopeKey, epoch)) break
                    val item = activeQueue.begin(next.id, now) ?: continue
                    val outcome = try {
                        val stillCurrent = MimiUploadWorker.identityCurrent(app, owner, scopeKey, epoch)
                        if (!stillCurrent || MimiUploadV2Adapter.origin(app) != item.origin) {
                            activeQueue.interrupt(item.id, System.currentTimeMillis())
                            if (!stillCurrent) break
                            continue
                        }
                        MimiUploadV2Adapter.send(app, item, activeQueue.imageBytes(item.id))
                    } catch (cancelled: CancellationException) {
                        withContext(NonCancellable) { activeQueue.interrupt(item.id, System.currentTimeMillis()) }
                        throw cancelled
                    }
                    activeQueue.finish(item.id, outcome, System.currentTimeMillis())
                }
                if (isActive && activeQueue.idempotencySupported &&
                    MimiUploadWorker.identityCurrent(app, owner, scopeKey, epoch)) {
                    activeQueue.nextRunAt(System.currentTimeMillis())?.let {
                        MimiUploadScheduler.schedule(app, owner, scopeKey, epoch, it)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Transient failure leaves the persisted rows for the next job start to recover.
            } finally {
                withContext(NonCancellable) { runCatching { queue?.close() } }
                if (workerMarker === marker) {
                    workerMarker = null
                    serviceScope = null
                    runCatching { jobFinished(params, false) }
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        serviceScope?.cancel()
        serviceScope = null
        workerMarker = null
        return true
    }
}

internal object MimiUploadV2Adapter {
    private val bindingPattern = Regex("bind-[a-f0-9]{64}")

    fun origin(context: Context): String? = mimiUploadQueueOrigin(
        context.getString(R.string.campus_service_origin), context.getString(R.string.mimi_staging_origin),
    )

    fun available(context: Context): Boolean = origin(context) != null

    suspend fun probeIdempotency(context: Context): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val origin = origin(app) ?: return@withContext false
        val binding = CatInstallationBinding.from(app)
        val prepare = runCatching {
            MimiNativeHttp.prepare(MimiNativeOperation.Device, binding, JSONObject(), MimiNativeProtocol.StagedV2)
        }.getOrNull() ?: return@withContext false
        val base = CampusNetworkContract.origin(origin) ?: return@withContext false
        val reply = runCatching {
            MimiNativeHttp.exchange(prepare, { true }, null) { path, accept ->
                val target = base.resolve(base.path.removeSuffix("/") + path).toString()
                Http.openPlain(
                    "POST", target, 8_000, 20_000,
                    ClientHeaders.headers(app, mapOf("Accept" to accept)),
                )
            }
        }.getOrNull()
        mimiUploadDeviceSupportsIdempotency((reply as? MimiNativeReply.Json)?.data)
    }

    suspend fun send(context: Context, item: MimiQueuedUpload, bytes: ByteArray?): MimiUploadOutcome =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val origin = origin(app) ?: return@withContext MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged)
            if (item.origin != origin) {
                return@withContext MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged)
            }
            val binding = CatInstallationBinding.from(app)
            val headers = ClientHeaders.headers(
                app,
                mapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json;charset=UTF-8",
                    "Idempotency-Key" to item.id,
                ),
            )
            sendOnce(origin, binding, item, bytes, headers)
        }

    internal fun sendOnce(
        origin: String,
        binding: String,
        item: MimiQueuedUpload,
        bytes: ByteArray?,
        headers: Map<String, String?>,
        open: (String, Map<String, String?>) -> HttpURLConnection = { url, requestHeaders ->
            Http.openPlain("POST", url, 8_000, 20_000, requestHeaders)
        },
    ): MimiUploadOutcome {
        if (item.origin != origin) return MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged)
        if (!bindingPattern.matches(binding) || !mimiUploadKeyValid(item.id) ||
            !panelCatId.matches(item.catId) || item.marks.size > 7 || item.marks.any { !panelCatId.matches(it) }) {
            return MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto)
        }
        if (bytes == null || bytes.size !in MIMI_UPLOAD_POLICY.minBytes..MIMI_UPLOAD_MAX_BYTES ||
            !jpegHasNoPrivateMetadata(bytes)) {
            return MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto)
        }
        val base = CampusNetworkContract.origin(origin) ?: return MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged)
        val body = JSONObject().apply {
            put("token", binding)
            put("cat_id", item.catId)
            put("cat_name", item.catName.take(60))
            put("image", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes))
            put("caption", "")
            put("raw", true)
            put("direct", false)
            put("unknown_cats", item.unknownCats)
            put("marks", JSONArray().apply { item.marks.forEach { put(JSONObject().put("cat_id", it)) } })
            put("sighting", item.sighting ?: JSONObject())
        }
        val json = body.toString().toByteArray(Charsets.UTF_8)
        if (json.size > 7 * 1024 * 1024) return MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto)
        val target = base.resolve(base.path.removeSuffix("/") + "/v2/mimi/photos").toString()
        val requestHeaders = LinkedHashMap<String, String?>()
        headers.forEach { (key, value) -> if (!key.equals("Idempotency-Key", ignoreCase = true)) requestHeaders[key] = value }
        requestHeaders["Accept"] = requestHeaders.entries.firstOrNull { it.key.equals("Accept", true) }?.value ?: "application/json"
        requestHeaders["Content-Type"] = requestHeaders.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
            ?: "application/json;charset=UTF-8"
        requestHeaders["Idempotency-Key"] = item.id
        var connection: HttpURLConnection? = null
        return try {
            connection = open(target, requestHeaders)
            Http.writeBody(connection, json)
            val status = connection.responseCode
            val response = Http.bytes(connection, 1_048_576).toString(Charsets.UTF_8)
            val retryAfter = connection.getHeaderField("Retry-After")
            mimiUploadOutcome(status, response, retryAfter, System.currentTimeMillis())
        } catch (_: Exception) {
            MimiUploadOutcome.Retry(MimiUploadIssue.Network, uncertain = true)
        } finally {
            runCatching { connection?.disconnect() }
        }
    }
}

internal fun mimiUploadQueueAccess(
    context: Context, account: String, scopeKey: String, scopeEpoch: String,
): MimiUploadQueueAccess? {
    val app = context.applicationContext
    if (!mimiUploadQueueEnabled(
            account, scopeKey, scopeEpoch,
            app.getString(R.string.campus_service_origin), app.getString(R.string.mimi_staging_origin),
        )
    ) return null
    return MimiUploadQueue(app, account, scopeKey, scopeEpoch)
}
