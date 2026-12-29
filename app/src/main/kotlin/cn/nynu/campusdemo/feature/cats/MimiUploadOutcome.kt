package cn.nynu.campusdemo.feature.cats

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject

internal enum class MimiUploadIssue {
    Network, RateLimited, TemporarilyUnavailable, Rejected, Forbidden, InvalidPhoto, Conflict, Unconfirmed, SourceChanged;
}

internal data class MimiUploadReceipt(val photoId: String, val status: String)

internal sealed interface MimiUploadOutcome {
    data class Accepted(val receipt: MimiUploadReceipt) : MimiUploadOutcome
    data class Retry(val issue: MimiUploadIssue, val retryAt: Long? = null, val uncertain: Boolean = false) : MimiUploadOutcome
    data class Rejected(val issue: MimiUploadIssue) : MimiUploadOutcome
}

internal fun mimiUploadBackoff(attempts: Int): Long = (20_000L shl (attempts - 1).coerceIn(0, 5))

internal fun mimiUploadDeviceSupportsIdempotency(data: JSONObject?): Boolean =
    data?.opt("photo_upload_idempotency") == true

/** 设备能力探测结果的三态：只有明确的“不支持”才允许降级/暂停，暂时失败保持原状等待有界重探。 */
internal enum class MimiUploadCapability { Supported, Unsupported, Unknown }

internal const val MIMI_UPLOAD_PROBE_MAX_RETRIES = 3
internal const val MIMI_UPLOAD_PROBE_RETRY_BASE_MS = 30_000L

internal fun mimiUploadProbeCapability(reply: MimiNativeReply?): MimiUploadCapability = when (reply) {
    null -> MimiUploadCapability.Unknown
    is MimiNativeReply.Json -> if (mimiUploadDeviceSupportsIdempotency(reply.data)) {
        MimiUploadCapability.Supported
    } else {
        MimiUploadCapability.Unsupported
    }
    is MimiNativeReply.Failure -> reply.status?.let { status ->
        when (status) {
            408, 425, 429 -> MimiUploadCapability.Unknown
            in 400..499 -> MimiUploadCapability.Unsupported
            else -> MimiUploadCapability.Unknown
        }
    } ?: MimiUploadCapability.Unknown
    else -> MimiUploadCapability.Unknown
}

/** 第 [failures] 次未知结果后的重探延迟；超过上限返回 null（本次运行不再自动重探）。 */
internal fun mimiUploadProbeRetryDelayMs(failures: Int): Long? {
    if (failures < 1 || failures > MIMI_UPLOAD_PROBE_MAX_RETRIES) return null
    return MIMI_UPLOAD_PROBE_RETRY_BASE_MS shl (failures - 1)
}

internal fun mimiUploadRetryAfter(value: String?, now: Long): Long? {
    val raw = value?.trim().orEmpty()
    if (raw.isEmpty()) return null
    raw.toLongOrNull()?.let { return now + (it.coerceIn(0L, 3_600L) * 1_000L) }
    val date = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
            isLenient = false
        }.parse(raw)?.time
    }.getOrNull() ?: return null
    return date.coerceIn(now, now + 3_600_000L)
}

/** Reads one v2 upload response; any uncertain success stays retryable only under the same key. */
internal fun mimiUploadOutcome(status: Int, body: String?, retryAfter: String?, now: Long): MimiUploadOutcome {
    val json = body?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
    if (status in 200..299) {
        val data = json?.takeIf { it.opt("ok") == true }?.optJSONObject("data")
        val photoId = data?.opt("photo_id") as? String
        val state = data?.opt("status") as? String
        if (status == 202 && photoId != null && state != null &&
            panelPhotoId.matches(photoId) && state in setOf("pending", "approved")) {
            return MimiUploadOutcome.Accepted(MimiUploadReceipt(photoId, state))
        }
        return MimiUploadOutcome.Retry(MimiUploadIssue.Unconfirmed, uncertain = true)
    }
    val code = json?.optJSONObject("error")?.opt("code") as? String
    return when (status) {
        429, 503 -> MimiUploadOutcome.Retry(
            if (status == 429) MimiUploadIssue.RateLimited else MimiUploadIssue.TemporarilyUnavailable,
            retryAt = mimiUploadRetryAfter(retryAfter, now),
        )
        408 -> MimiUploadOutcome.Retry(MimiUploadIssue.Network)
        500, 502, 504 -> MimiUploadOutcome.Retry(MimiUploadIssue.TemporarilyUnavailable)
        401, 403 -> MimiUploadOutcome.Rejected(MimiUploadIssue.Forbidden)
        409 -> MimiUploadOutcome.Rejected(MimiUploadIssue.Conflict)
        413, 415 -> MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto)
        400, 422 -> MimiUploadOutcome.Rejected(
            if (code in setOf("invalid_photo", "payload_too_large", "unsupported_media_type")) MimiUploadIssue.InvalidPhoto
            else MimiUploadIssue.Rejected,
        )
        in 500..599 -> MimiUploadOutcome.Retry(MimiUploadIssue.TemporarilyUnavailable)
        else -> MimiUploadOutcome.Rejected(MimiUploadIssue.Rejected)
    }
}
