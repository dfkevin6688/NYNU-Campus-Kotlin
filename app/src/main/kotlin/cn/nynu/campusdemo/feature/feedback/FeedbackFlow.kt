package cn.nynu.campusdemo

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.UUID

internal data class FeedbackState(val busy: Boolean = false, val sent: Boolean = false, val message: String = "")

/** 反馈请求的失败分类；只用于提示与诊断，不包含响应正文或异常原文。 */
internal enum class FeedbackFailure {
    UNCONFIGURED, BAD_REQUEST, TOO_LARGE, UPGRADE_REQUIRED, RATE_LIMITED, SERVER,
    TIMEOUT, NETWORK, INVALID_RESPONSE, NOT_ACCEPTED,
}

/** 只有服务端 2xx 且明确返回 accepted=true 才算成功。 */
internal sealed interface FeedbackReply {
    data object Accepted : FeedbackReply
    data class Rejected(val failure: FeedbackFailure) : FeedbackReply
}

internal fun classifyFeedbackResponse(status: Int, body: String?): FeedbackReply = when {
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

internal const val MAX_FEEDBACK_IMAGES = 5
private const val FEEDBACK_IMAGE_PREFIX = "data:image/jpeg;base64,"

internal class FeedbackFlow(private val post: suspend (String, String?, String?, List<String>?) -> FeedbackReply) {
    private data class Draft(val category: String, val message: String, val images: List<String>)

    private val gate = Mutex()
    private val mutable = MutableStateFlow(FeedbackState())
    val state = mutable.asStateFlow()
    private var id = ""
    private var draft: Draft? = null

    suspend fun submit(category: String, text: String, images: List<String> = emptyList()) {
        val message = text.trim()
        if (category !in setOf("feature", "improvement", "issue") || message.length !in 1..500) return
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
                reply is FeedbackReply.Accepted && cancel -> FeedbackState(message = "本次反馈已撤销。")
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

internal fun feedbackEndpoint(base: String, cancel: Boolean): String? {
    val origin = runCatching { URI(base.trim()) }.getOrNull() ?: return null
    if (origin.scheme != "https" || origin.host == null || origin.userInfo != null ||
        origin.fragment != null || origin.query != null || !Regex("(/[A-Za-z0-9_-]+)?/?").matches(origin.rawPath)) return null
    return origin.toString().trimEnd('/') + "/v1/suggestions" + if (cancel) "/cancel" else ""
}

internal class FeedbackViewModel(app: Application) : AndroidViewModel(app) {
    private val base = app.getString(R.string.campus_service_origin)
    val configured = feedbackEndpoint(base, false) != null && feedbackEndpoint(base, true) != null
    // Only the current screen can withdraw its receipt. No campus identifier or cookie is sent.
    private val owner = UUID.randomUUID().toString()
    private val flow = FeedbackFlow post@{ id, category, text, image ->
        val url = feedbackEndpoint(base, category == null)
        if (url == null) return@post FeedbackReply.Rejected(FeedbackFailure.UNCONFIGURED)
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("id", id).put("token", owner)
            if (category != null) {
                body.put("category", category).put("message", text)
                val list = image.orEmpty().take(MAX_FEEDBACK_IMAGES)
                // 单张沿用旧字段 image，兼容尚未升级的服务端；多张（2–5 张）发送 images 数组。
                if (list.size == 1) body.put("image", list[0])
                else if (list.size > 1) body.put("images", JSONArray(list))
            }
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            val headers = ClientHeaders.headers(app, mapOf("Content-Type" to "application/json"))
            val connection = Http.openPlain("POST", url, 8000, 20000, headers)
            try {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
                val status = connection.responseCode
                val replyText = try {
                    Http.text(connection)
                } catch (e: SocketTimeoutException) {
                    return@withContext FeedbackReply.Rejected(FeedbackFailure.TIMEOUT)
                } catch (e: InterruptedIOException) {
                    return@withContext FeedbackReply.Rejected(FeedbackFailure.TIMEOUT)
                } catch (e: IOException) {
                    return@withContext FeedbackReply.Rejected(FeedbackFailure.NETWORK)
                }
                classifyFeedbackResponse(status, replyText)
            } catch (e: SocketTimeoutException) {
                FeedbackReply.Rejected(FeedbackFailure.TIMEOUT)
            } catch (e: InterruptedIOException) {
                FeedbackReply.Rejected(FeedbackFailure.TIMEOUT)
            } catch (e: IOException) {
                FeedbackReply.Rejected(FeedbackFailure.NETWORK)
            } finally {
                connection.disconnect()
            }
        }
    }
    val state = flow.state
    var text by androidx.compose.runtime.mutableStateOf("")
    var category by androidx.compose.runtime.mutableStateOf("improvement")
    var images by androidx.compose.runtime.mutableStateOf<List<String>>(emptyList())
    var imageBusy by androidx.compose.runtime.mutableStateOf(false)
    var imageNotice by androidx.compose.runtime.mutableStateOf("")
    private var imageJob: Job? = null

    fun attachImage(uri: Uri?) {
        imageJob?.cancel()
        if (uri == null) { imageBusy = false; imageNotice = ""; return }
        if (images.size >= MAX_FEEDBACK_IMAGES) {
            imageBusy = false
            imageNotice = "最多添加 $MAX_FEEDBACK_IMAGES 张图片"
            return
        }
        imageJob = viewModelScope.launch {
            imageBusy = true
            imageNotice = ""
            val data = readFeedbackUploadImage(getApplication(), uri) { true }
            imageBusy = false
            when {
                data == null -> imageNotice = "无法读取图片，请换一张或检查权限"
                images.size >= MAX_FEEDBACK_IMAGES -> imageNotice = "最多添加 $MAX_FEEDBACK_IMAGES 张图片"
                else -> images = images + data
            }
        }
    }

    fun removeImage(index: Int) {
        if (index in images.indices) images = images.filterIndexed { i, _ -> i != index }
        imageNotice = ""
    }

    fun submit() {
        viewModelScope.launch {
            flow.submit(category, text, images)
            if (state.value.sent) {
                text = ""
                images = emptyList()
                imageNotice = ""
            }
        }
    }

    fun cancel() { viewModelScope.launch { flow.cancel() } }
}
