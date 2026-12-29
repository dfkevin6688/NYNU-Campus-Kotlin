package cn.nynu.campusdemo.feature.cats

import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import org.json.JSONObject
import cn.nynu.campusdemo.CampusNetworkContract

internal const val MIMI_BATCH_MAX_PHOTOS = 9
internal const val MIMI_BATCH_MAX_ATTEMPTS = 5
internal const val MIMI_BATCH_RECOVERY_MS = 48L * 60 * 60 * 1_000L
internal const val MIMI_BATCH_HISTORY_MS = 7L * 24 * 60 * 60 * 1_000L

internal val mimiUploadKeyPattern = Regex("[A-Za-z0-9._-]{16,128}")
internal val mimiUploadScopeKeys = setOf("scope", "guest_scope")
internal const val MIMI_UPLOAD_QUEUE_MAX = 200
internal const val MIMI_UPLOAD_QUEUE_DISPLAY_TARGET = 30

internal sealed interface MimiUploadQueuePlan {
    data class Accepted(val next: List<MimiQueuedUpload>, val evictedIds: List<String>) : MimiUploadQueuePlan
    data class Rejected(val remaining: Int) : MimiUploadQueuePlan
}

internal const val MIMI_UPLOAD_ORPHAN_GRACE_MS = 24L * 60 * 60 * 1_000L

/**
 * 队列容量规划：待发送、发送中、可重试记录（持有照片）与待核对记录（可能无照片但保留原幂等键
 * 和核对入口）都受保护；优先淘汰允许移除的已终结历史（已取消/已过期/已受理/终态失败）。
 * 受保护记录或剩余名额不足时整批拒绝，禁止为腾空间静默移除待核对项、自动重发或突破上限。
 */
internal fun mimiUploadPlanQueueInsert(
    current: List<MimiQueuedUpload>,
    staged: List<MimiQueuedUpload>,
    max: Int = MIMI_UPLOAD_QUEUE_MAX,
): MimiUploadQueuePlan {
    val protectedRows = current.filter { it.protectedFromEviction }
    val remaining = (max - protectedRows.size).coerceAtLeast(0)
    if (staged.size > remaining) return MimiUploadQueuePlan.Rejected(remaining)
    val historyBudget = remaining - staged.size
    val history = current.filter { !it.protectedFromEviction }
    val keptHistoryIds = history.takeLast(historyBudget).mapTo(HashSet()) { it.id }
    val next = current.filter { it.protectedFromEviction || it.id in keptHistoryIds } + staged
    val evictedIds = history.filter { it.id !in keptHistoryIds }.map { it.id }
    return MimiUploadQueuePlan.Accepted(next, evictedIds)
}

/** 按完整批次展示队列：从最新批次起累计到至少 [target] 张，不会在批次中间截断。 */
internal fun mimiUploadBatchesForDisplay(
    items: List<MimiQueuedUpload>,
    target: Int = MIMI_UPLOAD_QUEUE_DISPLAY_TARGET,
): List<List<MimiQueuedUpload>> {
    if (items.isEmpty()) return emptyList()
    val batches = items.groupBy { it.batchId.ifBlank { it.id } }.values
        .map { batch -> batch.sortedBy { it.batchIndex } }
        .sortedWith(
            compareByDescending<List<MimiQueuedUpload>> { batch -> batch.maxOfOrNull { it.createdAt } ?: 0L }
                .thenByDescending { batch -> batch.first().batchId.ifBlank { batch.first().id } },
        )
    val shown = ArrayList<List<MimiQueuedUpload>>()
    var total = 0
    for (batch in batches) {
        shown.add(batch)
        total += batch.size
        if (total >= target) break
    }
    return shown
}

internal enum class MimiUploadStatus {
    Queued, Sending, Backoff, Failed, Unconfirmed, Accepted, Cancelled, Expired;

    val pending: Boolean get() = this == Queued || this == Sending || this == Backoff
}

internal data class MimiQueuedUpload(
    val id: String,
    val catId: String,
    val catName: String,
    val marks: List<String>,
    val unknownCats: Boolean,
    val sighting: JSONObject?,
    val status: MimiUploadStatus = MimiUploadStatus.Queued,
    val attempts: Int = 0,
    val sentAt: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val runAt: Long = 0,
    val cancelRequested: Boolean = false,
    val mayHaveCommitted: Boolean = false,
    val issue: MimiUploadIssue? = null,
    val receipt: MimiUploadReceipt? = null,
    val announced: Boolean = false,
    val origin: String = "",
    val batchId: String = "",
    val batchIndex: Int = 1,
    val batchSize: Int = 1,
) {
    val canRetry get() = status == MimiUploadStatus.Failed && sighting != null && issue != MimiUploadIssue.SourceChanged
    val retainsPhoto get() = status.pending || canRetry
    /** 待核对记录通常已无照片/目击字段，但必须保留原幂等键与“查看投稿”核对入口。 */
    val awaitingReview get() = status == MimiUploadStatus.Unconfirmed
    val protectedFromEviction get() = retainsPhoto || awaitingReview

    fun cancel(): MimiQueuedUpload = when {
        status == MimiUploadStatus.Sending -> copy(cancelRequested = true)
        status.pending || canRetry -> stop()
        else -> this
    }

    fun interrupted(now: Long): MimiQueuedUpload {
        if (status != MimiUploadStatus.Sending) return this
        val interrupted = copy(mayHaveCommitted = true)
        if (cancelRequested) return interrupted.stop()
        if (attempts >= MIMI_BATCH_MAX_ATTEMPTS) return interrupted.copy(
            status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed, runAt = 0,
        )
        return interrupted.copy(
            status = MimiUploadStatus.Backoff, runAt = now, issue = MimiUploadIssue.Unconfirmed, sentAt = 0,
        )
    }

    fun expire(): MimiQueuedUpload = if (!retainsPhoto) this
        else if (mayHaveCommitted || status == MimiUploadStatus.Sending) copy(
            status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed,
        ) else copy(status = MimiUploadStatus.Expired, sighting = null)

    fun retry(now: Long): MimiQueuedUpload = if (canRetry) copy(
        status = MimiUploadStatus.Queued, attempts = 0, runAt = now, issue = null, cancelRequested = false, sentAt = 0,
    ) else this

    fun begin(now: Long): MimiQueuedUpload =
        copy(status = MimiUploadStatus.Sending, attempts = attempts + 1, sentAt = now)

    /** A Changed service origin or explicit capability loss never silently resends old photo bytes. */
    fun sourceChanged(): MimiQueuedUpload = if (!retainsPhoto) this else copy(
        status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.SourceChanged,
    )

    /** Capability loss: only results whose fate is unknown become unconfirmed; unsent items pause as queued. */
    fun pausedWithoutCapability(): MimiQueuedUpload = when {
        status == MimiUploadStatus.Sending || mayHaveCommitted -> copy(
            status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed, runAt = 0,
        )
        status == MimiUploadStatus.Backoff || status == MimiUploadStatus.Queued -> copy(
            status = MimiUploadStatus.Queued, runAt = 0, issue = null, sentAt = 0,
        )
        else -> this
    }

    fun finish(outcome: MimiUploadOutcome, now: Long): MimiQueuedUpload = when (outcome) {
        is MimiUploadOutcome.Accepted -> copy(
            status = MimiUploadStatus.Accepted, receipt = outcome.receipt, sighting = null, issue = null,
        )
        is MimiUploadOutcome.Rejected -> when {
            outcome.issue == MimiUploadIssue.SourceChanged -> copy(
                status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.SourceChanged,
            )
            cancelRequested -> stop()
            mayHaveCommitted && outcome.issue != MimiUploadIssue.Conflict -> copy(
                status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed,
            )
            else -> copy(status = MimiUploadStatus.Failed, sighting = null, issue = outcome.issue)
        }
        is MimiUploadOutcome.Retry -> {
            val next = copy(mayHaveCommitted = mayHaveCommitted || outcome.uncertain)
            if (cancelRequested) next.stop()
            else if (attempts >= MIMI_BATCH_MAX_ATTEMPTS) {
                if (next.mayHaveCommitted) next.copy(
                    status = MimiUploadStatus.Unconfirmed, sighting = null,
                    issue = MimiUploadIssue.Unconfirmed, runAt = 0,
                ) else next.copy(status = MimiUploadStatus.Failed, runAt = 0, issue = outcome.issue, sentAt = 0)
            } else next.copy(
                status = MimiUploadStatus.Backoff,
                runAt = maxOf(now + mimiUploadBackoff(attempts), outcome.retryAt ?: 0),
                issue = outcome.issue,
                sentAt = if (outcome.uncertain) sentAt else 0,
            )
        }
    }

    private fun stop(): MimiQueuedUpload = if (mayHaveCommitted) copy(
        status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed, runAt = 0,
    ) else copy(status = MimiUploadStatus.Cancelled, sighting = null, issue = null, runAt = 0)
}

internal fun mimiUploadNewKey(): String = UUID.randomUUID().toString()

internal fun mimiUploadKeyValid(value: String?): Boolean = value != null && mimiUploadKeyPattern.matches(value)

internal fun mimiUploadQueueOrigin(campusRaw: String, stagingRaw: String): String? {
    val base = CampusNetworkContract.origin(campusRaw) ?: return null
    val staged = CampusNetworkContract.origin(stagingRaw) ?: return null
    return if (base == staged) base.toString() else null
}

internal fun mimiUploadQueueEnabled(
    account: String, scopeKey: String, scopeEpoch: String, campusRaw: String, stagingRaw: String,
): Boolean = account.isNotBlank() && scopeKey in mimiUploadScopeKeys && scopeEpoch.isNotBlank() &&
    mimiUploadQueueOrigin(campusRaw, stagingRaw) != null

internal fun mimiUploadQueueKey(account: String, scopeKey: String, scopeEpoch: String, origin: String): String {
    val source = listOf(account, scopeKey, scopeEpoch, origin).joinToString("\u0000")
    return MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
        .take(16).joinToString("") { "%02x".format(Locale.ROOT, it) }
}
