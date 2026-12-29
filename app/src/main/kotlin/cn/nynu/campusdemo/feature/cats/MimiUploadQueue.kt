package cn.nynu.campusdemo.feature.cats
import cn.nynu.campusdemo.R

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayList
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.channels.Channel

internal data class MimiUploadPhotoDraft(
    val imageData: String,
    val capture: MimiUploadCapture,
    val cats: Set<String>? = null,
    val unknownCats: Boolean? = null,
    val area: MimiUploadAreaChoice = MimiUploadAreaChoice(),
)

/** 入队的结构化结果：界面只根据结果类型清空草稿，不解析中文提示。 */
internal sealed interface MimiUploadEnqueueResult {
    val message: String
    val accepted: Boolean get() = false

    data class Enqueued(val count: Int, val scheduled: Boolean) : MimiUploadEnqueueResult {
        override val accepted: Boolean get() = true
        override val message: String
            get() = if (scheduled) "已加入 $count 张照片，正在上传。"
            else "已加入 $count 张照片，已保存，等待调度上传。"
    }

    data class Rejected(override val message: String) : MimiUploadEnqueueResult
}

internal interface MimiUploadQueueAccess {
    val items: List<MimiQueuedUpload>
    val idempotencySupported: Boolean
    fun observe(listener: (List<MimiQueuedUpload>) -> Unit): () -> Unit
    fun setIdempotencyCapability(supported: Boolean)
    fun enqueue(
        drafts: List<MimiUploadPhotoDraft>, catIds: Set<String>, catNames: Map<String, String>, unknownCats: Boolean,
        batchArea: MimiUploadArea?, positionConsent: Boolean, returnResult: (MimiUploadEnqueueResult) -> Unit,
    )
    fun cancel(id: String)
    fun retry(id: String)
    fun acknowledge(id: String)
    fun close()
    suspend fun followReceipts(active: () -> Boolean, deliver: (MimiPanelReceipt) -> Unit)
}

private const val MIMI_RECEIPT_BATCH_LIMIT = 20
private val mimiUploadQueueLocks = ConcurrentHashMap<String, Any>()
private fun mimiQueueLock(key: String): Any = mimiUploadQueueLocks.getOrPut(key) { Any() }

internal interface MimiUploadQueueNotifier {
    fun isMainThread(): Boolean
    fun post(block: () -> Unit)
}

internal data class MimiUploadQueuePlatform(
    val origin: String,
    val queueKey: String,
    val imageDir: File,
    val prefs: SharedPreferences,
    val notifier: MimiUploadQueueNotifier,
    val schedule: (Long?) -> Boolean,
    val gate: MimiUploadQueueGate = MimiUploadQueueGate.shared,
)

private class AndroidMimiUploadQueueNotifier : MimiUploadQueueNotifier {
    private val main = Handler(Looper.getMainLooper())

    override fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()
    override fun post(block: () -> Unit) {
        main.post(block)
    }
}

private fun androidMimiUploadQueuePlatform(
    context: Context, account: String, scopeKey: String, scopeEpoch: String,
): MimiUploadQueuePlatform {
    val app = context.applicationContext
    val origin = MimiUploadV2Adapter.origin(app).orEmpty()
    val queueKey = mimiUploadQueueKey(account, scopeKey, scopeEpoch, origin)
    return MimiUploadQueuePlatform(
        origin = origin,
        queueKey = queueKey,
        imageDir = File(app.filesDir, "mimi-upload-private-v1/$queueKey"),
        prefs = app.getSharedPreferences("mimi.upload.v1.$queueKey", Context.MODE_PRIVATE),
        notifier = AndroidMimiUploadQueueNotifier(),
        schedule = { at -> MimiUploadScheduler.schedule(app, account, scopeKey, scopeEpoch, at) },
    )
}

/** Persistent app-scoped queue. It owns image bytes only until a receipt or a terminal state. */
internal class MimiUploadQueue internal constructor(
    private val account: String,
    private val scopeKey: String,
    private val scopeEpoch: String,
    platform: MimiUploadQueuePlatform,
    entryToken: Long = platform.gate.currentToken(),
) : MimiUploadQueueAccess {
    constructor(
        context: Context, account: String, scopeKey: String, scopeEpoch: String,
    ) : this(account, scopeKey, scopeEpoch, androidMimiUploadQueuePlatform(context, account, scopeKey, scopeEpoch))

    constructor(
        context: Context, account: String, scopeKey: String, scopeEpoch: String, entryToken: Long,
    ) : this(account, scopeKey, scopeEpoch, androidMimiUploadQueuePlatform(context, account, scopeKey, scopeEpoch), entryToken)

    private val origin = platform.origin
    private val queueKey = platform.queueKey
    private val imageDir = platform.imageDir
    private val prefs = platform.prefs
    private val gate = platform.gate
    private val gateToken = entryToken
    private val lock = mimiQueueLock(queueKey)
    private val notifier = platform.notifier
    private val requestSchedule = platform.schedule
    private fun scheduleActive(at: Long?): Boolean =
        if (!gate.isActive(gateToken)) false
        else gate.active(gateToken, { false }) { requestSchedule(at) }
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
        if (!gate.isActive(gateToken)) return
        gate.active(gateToken, {}) { updateCapabilityActive(supported, schedulePaused) }
    }

    private fun updateCapabilityActive(supported: Boolean, schedulePaused: Boolean) {
        // A host session re-entry starts a fresh bounded probe budget.
        if (supported && schedulePaused) prefs.edit().putInt("probe_unknown_count", 0).commit()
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
                it.status == MimiUploadStatus.Queued || it.status == MimiUploadStatus.Backoff ||
                    it.status == MimiUploadStatus.Sending
            }
            rows.toList()
        }
        publish(snapshot)
        if (supported && schedulePaused && paused && capabilityState) {
            scheduleActive(null)
        }
    }

    private fun refreshFromDisk() {
        if (closed || !gate.isActive(gateToken)) return
        val snapshot = synchronized(lock) {
            if (closed) return
            rows = readRows()
            capabilityState = readCapability()
            rows.toList()
        }
        publish(snapshot)
    }

    private fun publish(snapshot: List<MimiQueuedUpload>) {
        if (!gate.isActive(gateToken)) return
        val listeners = synchronized(lock) { if (closed) emptyList() else subscribers.toList() }
        if (listeners.isEmpty()) return
        val run = {
            if (!closed && gate.isActive(gateToken)) listeners.forEach { runCatching { it(snapshot) } }
        }
        if (notifier.isMainThread()) run() else notifier.post(run)
    }

    override fun observe(listener: (List<MimiQueuedUpload>) -> Unit): () -> Unit {
        val snapshot = synchronized(lock) {
            if (closed) return {}
            subscribers.add(listener)
            readRows()
        }
        val run: () -> Unit = { runCatching { listener(snapshot) }; Unit }
        if (notifier.isMainThread()) run() else notifier.post { run() }
        return { synchronized(lock) { subscribers.remove(listener) } }
    }

    override fun enqueue(
        drafts: List<MimiUploadPhotoDraft>, catIds: Set<String>, catNames: Map<String, String>, unknownCats: Boolean,
        batchArea: MimiUploadArea?, positionConsent: Boolean, returnResult: (MimiUploadEnqueueResult) -> Unit,
    ) {
        if (!gate.isActive(gateToken)) {
            returnResult(MimiUploadEnqueueResult.Rejected("上传队列会话已失效，请返回当前登录账号后重新投稿。"))
            return
        }
        val executed = gate.active(gateToken, { false }) {
            enqueueActive(drafts, catIds, catNames, unknownCats, batchArea, positionConsent, returnResult)
            true
        }
        if (!executed) {
            returnResult(MimiUploadEnqueueResult.Rejected("上传队列会话已失效，请返回当前登录账号后重新投稿。"))
        }
    }

    private fun enqueueActive(
        drafts: List<MimiUploadPhotoDraft>, catIds: Set<String>, catNames: Map<String, String>, unknownCats: Boolean,
        batchArea: MimiUploadArea?, positionConsent: Boolean, returnResult: (MimiUploadEnqueueResult) -> Unit,
    ) {
        if (!idempotencySupported) {
            returnResult(MimiUploadEnqueueResult.Rejected("服务尚未确认逐张幂等能力，请使用单张投稿；当前照片未进入队列。"))
            return
        }
        if (origin.isBlank()) {
            returnResult(MimiUploadEnqueueResult.Rejected("当前服务源未开启批量投稿，请使用单张投稿。"))
            return
        }
        if (drafts.size !in 1..MIMI_BATCH_MAX_PHOTOS || catIds.isEmpty() ||
            catIds.size > 8 || catIds.any { !panelCatId.matches(it) }) {
            returnResult(MimiUploadEnqueueResult.Rejected("请选择 1 至 9 张照片和有效猫咪。"))
            return
        }
        // 本地提交区：图片落盘、队列持久化与淘汰清理都在同一队列锁与退出闸门读锁内完成，
        // 退出清理等待该区结束才清空目录，且不会在清理后重建任何文件或偏好。
        synchronized(lock) {
            if (closed) {
                returnResult(MimiUploadEnqueueResult.Rejected("上传队列已关闭，本次照片未保存。"))
                return
            }
            val files = ArrayList<File>(drafts.size)
            val staged: List<MimiQueuedUpload>
            val now = System.currentTimeMillis()
            try {
                check(imageDir.isDirectory || imageDir.mkdirs()) { "无法创建投稿队列目录。" }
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
                staged = mimiUploadQueuedUploads(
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
            } catch (failure: Exception) {
                files.forEach { runCatching { it.delete() } }
                returnResult(MimiUploadEnqueueResult.Rejected(failure.message?.take(120)?.takeIf(String::isNotBlank) ?: "无法读取照片队列。"))
                return
            }
            when (val plan = mimiUploadPlanQueueInsert(readRows(), staged)) {
                is MimiUploadQueuePlan.Rejected -> {
                    files.forEach { runCatching { it.delete() } }
                    returnResult(
                        MimiUploadEnqueueResult.Rejected(
                            "队列剩余名额不足：当前最多还能加入 ${plan.remaining} 张（本批 ${staged.size} 张），请先等待上传完成或清理已完成记录。",
                        ),
                    )
                    return
                }
                is MimiUploadQueuePlan.Accepted -> {
                    if (!persist(plan.next)) {
                        files.forEach { runCatching { it.delete() } }
                        returnResult(MimiUploadEnqueueResult.Rejected("无法保存投稿队列。请重试。"))
                        return
                    }
                    rows = plan.next
                    val snapshot = plan.next.toList()
                    plan.evictedIds.forEach { runCatching { itemFile(it).delete() } }
                    publish(snapshot)
                    val scheduled = runCatching { scheduleActive(null) }.getOrDefault(false)
                    returnResult(MimiUploadEnqueueResult.Enqueued(staged.size, scheduled))
                }
            }
        }
    }

    override fun cancel(id: String) {
        if (!gate.isActive(gateToken)) return
        transition(id) { it.cancel() }
        scheduleIfSupported()
    }

    override fun retry(id: String) {
        if (!gate.isActive(gateToken) || !idempotencySupported) return
        transition(id) { it.retry(System.currentTimeMillis()) }
        scheduleIfSupported()
    }

    override fun acknowledge(id: String) {
        if (!gate.isActive(gateToken)) return
        gate.active(gateToken, {}) { acknowledgeActive(id) }
    }

    private fun acknowledgeActive(id: String) {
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
        if (removed) runCatching { itemFile(id).delete() }
    }

    override suspend fun followReceipts(active: () -> Boolean, deliver: (MimiPanelReceipt) -> Unit) {
        if (!active() || !gate.isActive(gateToken)) return
        val channel = Channel<Unit>(Channel.CONFLATED)
        // 注册观察与首次读取队列快照都在 IO 线程，不在界面线程同步读盘。
        val unobserve = withContext(Dispatchers.IO) {
            observe { if (active()) channel.trySend(Unit) }
        }
        try {
            // 首次进入主动检查一次持久化队列，避免错过页面离开期间的既有回执。
            channel.trySend(Unit)
            while (active() && gate.isActive(gateToken)) {
                val outcome = deliverReceiptBatch(active, deliver)
                if (outcome == BatchOutcome.Continue) continue
                if (!active() || !gate.isActive(gateToken)) break
                // Idle/DeliveryFailed：未交付项保留未通知标记，等待队列变化或下一次进入再恢复。
                withTimeoutOrNull(250L) { channel.receive() }
            }
        } finally {
            unobserve()
        }
    }

    private enum class BatchOutcome { Continue, Idle, DeliveryFailed }

    private suspend fun deliverReceiptBatch(
        active: () -> Boolean,
        deliver: (MimiPanelReceipt) -> Unit,
    ): BatchOutcome {
        val candidates = pendingReceipts(MIMI_RECEIPT_BATCH_LIMIT)
        if (candidates.isEmpty()) return BatchOutcome.Idle
        val delivered = ArrayList<MimiQueuedUpload>(minOf(candidates.size, MIMI_RECEIPT_BATCH_LIMIT))
        var failed = false
        try {
            for (item in candidates) {
                val receipt = item.receipt ?: continue
                if (!active() || !gate.isActive(gateToken) || !kotlinx.coroutines.currentCoroutineContext().isActive) break
                try {
                    deliver(
                        MimiPanelReceipt(
                            catName = item.catName.ifBlank { "照片投稿" },
                            kind = "照片投稿",
                            message = if (receipt.status == "approved") "照片已直接发布。" else "已提交，等待公审。",
                            catId = item.catId,
                            photoId = receipt.photoId,
                            publicChanged = receipt.status == "approved",
                            effects = setOf(MimiReceiptEffect.ArchiveMutation, MimiReceiptEffect.UpsertRecord),
                        ),
                    )
                } catch (e: CancellationException) {
                    // 已交付部分在取消/离页时也要落盘，避免重复观察时重复回执。
                    if (delivered.isNotEmpty()) {
                        val ids = delivered.mapTo(HashSet()) { it.id }
                        delivered.clear()
                        withContext(kotlinx.coroutines.NonCancellable) { markReceiptsAnnounced(ids) }
                    }
                    throw e
                } catch (_: Exception) {
                    failed = true
                    break
                }
                delivered.add(item)
            }
        } finally {
            if (delivered.isNotEmpty()) {
                val ids = delivered.mapTo(HashSet()) { it.id }
                val marked = withContext(kotlinx.coroutines.NonCancellable) { markReceiptsAnnounced(ids) }
                if (marked.isEmpty()) failed = true
            }
        }
        if (failed) return BatchOutcome.DeliveryFailed
        return if (delivered.size >= MIMI_RECEIPT_BATCH_LIMIT) BatchOutcome.Continue else BatchOutcome.Idle
    }

    private suspend fun pendingReceipts(limit: Int): List<MimiQueuedUpload> = withContext(Dispatchers.IO) {
        gate.active(gateToken, { emptyList() }) {
            synchronized(lock) {
                if (closed) return@active emptyList()
                readRows().asSequence()
                    .filter { it.status == MimiUploadStatus.Accepted && it.receipt != null && !it.announced }
                    .take(limit)
                    .toList()
            }
        }
    }

    /** 后台批量持久化已交付回执的“已通知”标记；单次只提交本小批。 */
    private suspend fun markReceiptsAnnounced(ids: Set<String>): List<MimiQueuedUpload> =
        withContext(Dispatchers.IO) {
            if (ids.isEmpty()) return@withContext emptyList()
            gate.active(gateToken, { emptyList() }) {
                var marked: List<MimiQueuedUpload> = emptyList()
                var snapshot: List<MimiQueuedUpload>? = null
                synchronized(lock) {
                    if (closed) return@active emptyList()
                    val current = readRows()
                    var changed = false
                    val updated = current.map { row ->
                        if (row.id in ids && row.status == MimiUploadStatus.Accepted &&
                            row.receipt != null && !row.announced) {
                            changed = true
                            row.copy(announced = true)
                        } else row
                    }
                    if (!changed) return@active emptyList()
                    if (!persist(updated)) return@active emptyList()
                    rows = updated
                    snapshot = updated.toList()
                    marked = updated.filter { it.id in ids && it.announced }
                }
                snapshot?.let(::publish)
                marked
            }
        }
    /** Records one Unknown probe result and returns the next bounded re-probe time, or null when exhausted. */
    internal fun noteProbeUnknown(now: Long): Long? {
        if (!gate.isActive(gateToken)) return null
        return gate.active(gateToken, { null }) {
            val failures = prefs.getInt("probe_unknown_count", 0) + 1
            prefs.edit().putInt("probe_unknown_count", failures).commit()
            mimiUploadProbeRetryDelayMs(failures)?.let { now + it }
        }
    }

    internal fun resetProbeFailures() {
        if (!gate.isActive(gateToken)) return
        gate.active(gateToken, {}) {
            prefs.edit().putInt("probe_unknown_count", 0).commit()
        }
    }

    private fun scheduleIfSupported() {
        if (!idempotencySupported || origin.isBlank() || !gate.isActive(gateToken)) return
        runCatching { scheduleActive(null) }
    }

    fun due(now: Long): MimiQueuedUpload? {
        if (!gate.isActive(gateToken)) return null
        return synchronized(lock) {
            if (closed || !idempotencySupported) return@synchronized null
            readRows().firstOrNull { it.status in setOf(MimiUploadStatus.Queued, MimiUploadStatus.Backoff) && it.runAt <= now }
        }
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
        if (!gate.isActive(gateToken)) return
        gate.active(gateToken, {}) {
            recoverRowsActive { it.interrupted(now) }
            reconcileFilesActive(now)
        }
    }

    fun pauseWithoutCapability() {
        if (!gate.isActive(gateToken)) return
        gate.active(gateToken, {}) { recoverRowsActive { it.pausedWithoutCapability() } }
    }

    fun markSourceChanged(id: String) {
        transition(id) { row -> if (row.retainsPhoto) row.sourceChanged() else null }
    }

    private fun recoverRowsActive(transform: (MimiQueuedUpload) -> MimiQueuedUpload) {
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
        delete.forEach { runCatching { itemFile(it).delete() } }
    }

    fun nextRunAt(now: Long): Long? {
        if (!gate.isActive(gateToken)) return null
        return synchronized(lock) {
            readRows().filter { it.status == MimiUploadStatus.Backoff }
                .minOfOrNull { maxOf(now, it.runAt) }
        }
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
        if (!gate.isActive(gateToken)) return
        gate.active(gateToken, {}) {
            expireRowsActive(now)
            reconcileFilesActive(now)
        }
    }

    /** 回收确定性无主的旧照片/临时文件；坏索引、被引用或宽限期内文件一律保留。 */
    internal fun reconcileFiles(now: Long) {
        if (!gate.isActive(gateToken)) return
        gate.active(gateToken, {}) { reconcileFilesActive(now) }
    }

    private fun reconcileFilesActive(now: Long) {
        if (closed) return
        synchronized(lock) {
            if (closed) return
            if (!imageDir.isDirectory) return
            val index = MimiUploadQueueCodec.inspect(prefs.getString("items", null))
            if (index is MimiUploadQueueIndex.Malformed) return
            val referenced = when (index) {
                is MimiUploadQueueIndex.Rows -> index.rows.mapTo(HashSet()) { it.id }
                else -> emptySet()
            }
            val cutoff = now - MIMI_UPLOAD_ORPHAN_GRACE_MS
            val children = imageDir.listFiles() ?: return
            for (file in children) {
                if (!file.isFile) continue
                val name = file.name
                val id = when {
                    name.endsWith(".jpg") -> name.removeSuffix(".jpg")
                    name.endsWith(".tmp") -> name.removeSuffix(".tmp")
                    else -> continue
                }
                if (!mimiUploadKeyValid(id) || id in referenced) continue
                if (runCatching { java.nio.file.Files.isSymbolicLink(file.toPath()) }.getOrDefault(true)) continue
                val modified = file.lastModified()
                if (modified <= 0L || modified > cutoff) continue
                runCatching { file.delete() }
            }
        }
    }

    private fun expireRowsActive(now: Long) {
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
        delete.forEach { runCatching { itemFile(it).delete() } }
    }

    private fun transition(id: String, transform: (MimiQueuedUpload) -> MimiQueuedUpload?): MimiQueuedUpload? {
        if (!gate.isActive(gateToken)) return null
        return gate.active(gateToken, { null }) { transitionActive(id, transform) }
    }

    private fun transitionActive(id: String, transform: (MimiQueuedUpload) -> MimiQueuedUpload?): MimiQueuedUpload? {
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
        if (delete) runCatching { itemFile(id).delete() }
        return result
    }

    private fun itemFile(id: String) = File(imageDir, "$id.jpg")

    private fun readRows(): List<MimiQueuedUpload> =
        MimiUploadQueueCodec.decodeRows(prefs.getString("items", null))

    private fun persist(value: List<MimiQueuedUpload>): Boolean = try {
        prefs.edit().putString("items", MimiUploadQueueCodec.encodeRows(value)).commit()
    } catch (_: Exception) {
        false
    }

    private fun readCapability(): Boolean = prefs.getBoolean("idempotency_supported", false) &&
        origin.isNotBlank() &&
        prefs.getString("capability_origin", null) == origin &&
        prefs.getString("capability_owner", null) == account &&
        prefs.getString("capability_scope_key", null) == scopeKey &&
        prefs.getString("capability_epoch", null) == scopeEpoch

    companion object {
        /** Application exit cleanup: returns verifiable per-target status instead of assuming success. */
        fun clearAll(context: Context): MimiUploadCleanupResult {
            val app = context.applicationContext
            return clearMimiUploadStateExclusive(MimiUploadQueueGate.shared, AndroidMimiUploadCleanupIo(app))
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

/** 可验证的退出清理结果；任一项失败都保留给上层继续阻断并允许重试。 */
internal data class MimiUploadCleanupResult(
    val schedulerCancelled: Boolean,
    val prefsCleared: Boolean,
    val imagesCleared: Boolean,
    val failures: List<String>,
) {
    val ok: Boolean get() = schedulerCancelled && prefsCleared && imagesCleared && failures.isEmpty()
}

/** 退出清理边界（Android 实际实现见下，JVM 测试可注入失败与假残留）。 */
internal interface MimiUploadCleanupIo {
    fun cancelScheduler(): Boolean
    /** null 表示枚举本身失败；空列表表示本来不存在目标。 */
    fun listPrefTargets(): List<String>?
    fun clearPref(name: String): Boolean
    fun prefResidual(name: String): Boolean
    fun deleteImageRoot(): Boolean
    fun imageResidual(): Boolean
}

internal fun clearMimiUploadState(io: MimiUploadCleanupIo): MimiUploadCleanupResult {
    val failures = ArrayList<String>()
    val schedulerOk = try { io.cancelScheduler() } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    if (!schedulerOk) failures += "scheduler"
    var prefsOk = true
    val targets = try { io.listPrefTargets() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    if (targets == null) {
        prefsOk = false
        failures += "prefs:enumerate"
    } else {
        for (name in targets) {
            val cleared = try { io.clearPref(name) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            val residual = try { io.prefResidual(name) } catch (e: CancellationException) { throw e } catch (_: Exception) { true }
            if (!cleared || residual) {
                prefsOk = false
                failures += "prefs:$name"
            }
        }
    }
    var imagesOk = try { io.deleteImageRoot() } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    val residual = try { io.imageResidual() } catch (e: CancellationException) { throw e } catch (_: Exception) { true }
    if (!imagesOk || residual) {
        imagesOk = false
        failures += "images"
    }
    return MimiUploadCleanupResult(schedulerOk, prefsOk, imagesOk, failures.toList())
}

private class AndroidMimiUploadCleanupIo(private val app: Context) : MimiUploadCleanupIo {
    private val prefsDir = File(app.applicationInfo.dataDir, "shared_prefs")
    private val imagesRoot = File(app.filesDir, "mimi-upload-private-v1")

    override fun cancelScheduler(): Boolean = try {
        MimiUploadScheduler.cancel(app)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    override fun listPrefTargets(): List<String>? {
        if (!prefsDir.exists()) return emptyList()
        if (!prefsDir.isDirectory) return null
        val files = prefsDir.listFiles() ?: return null
        return files.filter { it.isFile && it.name.startsWith("mimi.upload.v1.") && it.name.endsWith(".xml") }
            .map { it.name.removeSuffix(".xml") }
    }

    private fun prefFile(name: String) = File(prefsDir, "$name.xml")

    override fun clearPref(name: String): Boolean {
        return try {
            val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
            val committed = prefs.edit().clear().commit()
            if (!committed || prefs.all.isNotEmpty()) {
                false
            } else {
                val file = prefFile(name)
                if (file.exists()) file.delete()
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override fun prefResidual(name: String): Boolean = try {
        app.getSharedPreferences(name, Context.MODE_PRIVATE).all.isNotEmpty() || prefFile(name).exists()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        true
    }

    override fun deleteImageRoot(): Boolean = try {
        imagesRoot.deleteRecursively() && !imagesRoot.exists()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    override fun imageResidual(): Boolean = try { imagesRoot.exists() } catch (_: Exception) { true }
}
