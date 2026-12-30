package cn.nynu.campusdemo.feature.feedback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.util.UUID

data class FeedbackState(
    val busy: Boolean = false,
    val sent: Boolean = false,
    val message: String = "",
    /** 仅在服务端 2xx 且 accepted=true 确认撤销后记录本次反馈 id，供历史存储按 id 定点更新。 */
    val cancelledId: String = "",
)

/** 反馈请求的失败分类；只用于提示与诊断，不包含响应正文或异常原文。 */
enum class FeedbackFailure {
    UNCONFIGURED, BAD_REQUEST, TOO_LARGE, UPGRADE_REQUIRED, RATE_LIMITED, SERVER,
    TIMEOUT, NETWORK, INVALID_RESPONSE, NOT_ACCEPTED,
}

/** 只有服务端 2xx 且明确返回 accepted=true 才算成功。 */
sealed interface FeedbackReply {
    data object Accepted : FeedbackReply
    data class Rejected(val failure: FeedbackFailure) : FeedbackReply
}

fun classifyFeedbackResponse(status: Int, body: String?): FeedbackReply = when {
    status in 200..299 -> {
        val json = runCatching { JSONObject(body ?: "") }.getOrNull()
        when {
            json == null -> FeedbackReply.Rejected(FeedbackFailure.INVALID_RESPONSE)
            json.opt("accepted") == true -> FeedbackReply.Accepted
            else -> FeedbackReply.Rejected(FeedbackFailure.NOT_ACCEPTED)
        }
    }
    status == 400 -> FeedbackReply.Rejected(FeedbackFailure.BAD_REQUEST)
    status == 413 -> FeedbackReply.Rejected(FeedbackFailure.TOO_LARGE)
    status == 426 -> FeedbackReply.Rejected(FeedbackFailure.UPGRADE_REQUIRED)
    status == 429 -> FeedbackReply.Rejected(FeedbackFailure.RATE_LIMITED)
    else -> FeedbackReply.Rejected(FeedbackFailure.SERVER)
}

internal fun feedbackFailureMessage(failure: FeedbackFailure): String = when (failure) {
    FeedbackFailure.UNCONFIGURED -> "此开发包未配置反馈服务。"
    FeedbackFailure.BAD_REQUEST -> "反馈内容未通过校验，请修改后重试。"
    FeedbackFailure.TOO_LARGE -> "反馈内容或图片过大，请减少图片后重试。"
    FeedbackFailure.UPGRADE_REQUIRED -> "当前版本过低，请更新应用后再反馈。"
    FeedbackFailure.RATE_LIMITED -> "提交过于频繁，请稍后再试。"
    FeedbackFailure.SERVER -> "反馈服务暂时不可用，请稍后重试。"
    FeedbackFailure.TIMEOUT -> "请求超时，请检查网络后重试。"
    FeedbackFailure.NETWORK -> "网络异常，请检查网络后重试。"
    FeedbackFailure.INVALID_RESPONSE -> "未收到服务器确认，可重试。"
    FeedbackFailure.NOT_ACCEPTED -> "服务器未确认收到该反馈，可重试。"
}

internal fun feedbackCancelFailureMessage(failure: FeedbackFailure): String = when (failure) {
    FeedbackFailure.UNCONFIGURED -> "此开发包未配置反馈服务。"
    FeedbackFailure.UPGRADE_REQUIRED -> "当前版本过低，请更新应用后再撤销。"
    FeedbackFailure.RATE_LIMITED -> "操作过于频繁，请稍后重试撤销。"
    FeedbackFailure.TIMEOUT -> "撤销请求超时，可重试。"
    else -> "未能撤销，可重试。"
}

const val MAX_FEEDBACK_IMAGES = 5
private const val FEEDBACK_IMAGE_PREFIX = "data:image/jpeg;base64,"
internal val FEEDBACK_CATEGORIES = setOf("feature", "improvement", "issue")

/**
 * 本次撤销是否收到服务端肯定回执：只有状态里出现新的 cancelledId 才返回该 id。
 * 拒绝、超时、畸形响应或重复调用都不会让本机历史按“已撤销”更新。
 */
fun feedbackCancelConfirmedId(before: String, after: FeedbackState): String? =
    after.cancelledId.takeIf { it.isNotEmpty() && it != before }

class FeedbackFlow(private val post: suspend (String, String?, String?, List<String>?) -> FeedbackReply) {
    private data class Draft(val category: String, val message: String, val images: List<String>)

    private val gate = Mutex()
    private val mutable = MutableStateFlow(FeedbackState())
    val state = mutable.asStateFlow()
    private var id = ""
    private var draft: Draft? = null

    suspend fun submit(category: String, text: String, images: List<String> = emptyList()) {
        val message = text.trim()
        if (category !in FEEDBACK_CATEGORIES || message.length !in 1..500) return
        if (images.size > MAX_FEEDBACK_IMAGES) return
        if (images.any { !it.startsWith(FEEDBACK_IMAGE_PREFIX) || it.length > 700_000 }) return
        perform(Draft(category, message, images))
    }

    suspend fun cancel() = perform(null)

    private suspend fun perform(next: Draft?) {
        if (!gate.tryLock()) return
        try {
            val cancel = next == null
            if (mutable.value.sent != cancel) return
            if (next != null && draft != next) {
                draft = next
                id = UUID.randomUUID().toString()
            }
            mutable.value = FeedbackState(busy = true, sent = cancel)
            val reply = try { post(id, next?.category, next?.message, next?.images) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { FeedbackReply.Rejected(FeedbackFailure.NETWORK) }
            if (reply is FeedbackReply.Accepted) draft = null
            mutable.value = when {
                reply is FeedbackReply.Accepted && cancel -> FeedbackState(message = "本次反馈已撤销。", cancelledId = id)
                reply is FeedbackReply.Accepted -> FeedbackState(sent = true, message = "反馈已发送。")
                cancel -> FeedbackState(sent = true, message = feedbackCancelFailureMessage((reply as FeedbackReply.Rejected).failure))
                else -> FeedbackState(message = feedbackFailureMessage((reply as FeedbackReply.Rejected).failure))
            }
        } finally {
            if (mutable.value.busy) mutable.value = mutable.value.copy(busy = false)
            gate.unlock()
        }
    }
}
