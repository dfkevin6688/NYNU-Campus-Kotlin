package cn.nynu.campusdemo

import android.app.Application
import android.net.Uri
import android.os.Build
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
private val FEEDBACK_CATEGORIES = setOf("feature", "improvement", "issue")

/** One of the caller's own submissions returned by `/v1/suggestions/mine`. */
internal data class FeedbackRecord(
    val id: String,
    val category: String,
    val message: String,
    val received: String,
    val status: String,
    val images: Int,
)

internal fun feedbackCategoryLabel(category: String): String = when (category) {
    "feature" -> "新增功能"
    "improvement" -> "改进建议"
    "issue" -> "问题反馈"
    else -> "反馈"
}

internal fun feedbackStatusLabel(status: String): String = when (status) {
    "pending" -> "待处理"
    "handled" -> "已处理"
    "cancelled" -> "已撤销"
    else -> "待处理"
}

/** Server timestamps are `2026-12-25T17:45:00+08:00`; show `2026-12-25 17:45`. */
internal fun formatFeedbackTime(received: String): String =
    if (received.length >= 16 && received[10] == 'T') received.substring(0, 16).replace('T', ' ')
    else received

internal fun normalizeFeedbackText(text: String): String = text.trim().replace(Regex("\\s+"), " ")

/** Exact (whitespace-insensitive) match among submissions that are still standing. */
internal fun findDuplicateFeedback(records: List<FeedbackRecord>, text: String): FeedbackRecord? {
    val key = normalizeFeedbackText(text)
    if (key.isEmpty()) return null
    return records.firstOrNull { it.status != "cancelled" && normalizeFeedbackText(it.message) == key }
}

/** `/v1/suggestions/mine` on the same validated HTTPS origin as submit/cancel. */
internal fun feedbackMineEndpoint(base: String): String? =
    feedbackEndpoint(base, false)?.let { "$it/mine" }

/** Parses `{"items":[...]}`; any malformed entry rejects the whole list. */
internal fun parseFeedbackHistory(body: String?): List<FeedbackRecord>? {
    val json = runCatching { JSONObject(body ?: "") }.getOrNull() ?: return null
    val array = json.optJSONArray("items") ?: return null
    val out = ArrayList<FeedbackRecord>(array.length())
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: return null
        val id = item.optString("id")
        val category = item.optString("category")
        if (id.isEmpty() || category !in FEEDBACK_CATEGORIES) return null
        val status = when (item.optString("status")) {
            "pending" -> "pending"
            "handled" -> "handled"
            "cancelled" -> "cancelled"
            else -> "pending"
        }
        out.add(FeedbackRecord(id, category, item.optString("message"), item.optString("received"),
            status, item.optInt("images").coerceAtLeast(0)))
    }
    return out
}

internal class FeedbackFlow(private val post: suspend (String, String?, String?, List<String>?) -> FeedbackReply) {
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

internal const val FEEDBACK_CLIENT_MODEL_MAX = 64
internal const val FEEDBACK_CLIENT_VERSION_MAX = 32
internal const val FEEDBACK_OS_VERSION_MAX = 40

/** Display-only client metadata: strip control characters, collapse spaces, cap length. */
internal fun feedbackClientText(raw: String, max: Int): String =
    raw.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        .replace(Regex("\\s+"), " ").take(max).trim()

internal fun feedbackClientModel(manufacturer: String?, model: String?): String {
    val maker = manufacturer?.trim().orEmpty()
    val name = model?.trim().orEmpty()
    val combined = when {
        name.isEmpty() -> maker
        maker.isEmpty() -> name
        name.startsWith(maker, ignoreCase = true) -> name
        else -> "$maker $name"
    }
    return feedbackClientText(combined, FEEDBACK_CLIENT_MODEL_MAX)
}

internal fun feedbackClientVersion(versionName: String?, versionCode: Int): String {
    val name = versionName?.trim().orEmpty()
    val raw = if (name.isEmpty()) versionCode.toString() else "$name ($versionCode)"
    return feedbackClientText(raw, FEEDBACK_CLIENT_VERSION_MAX)
}

internal fun feedbackOsVersion(release: String?, sdkInt: Int): String {
    val rel = release?.trim().orEmpty()
    val raw = if (rel.isEmpty()) "Android (API $sdkInt)" else "Android $rel (API $sdkInt)"
    return feedbackClientText(raw, FEEDBACK_OS_VERSION_MAX)
}

internal class FeedbackViewModel(app: Application) : AndroidViewModel(app) {
    private val clientApp = app
    private val base = app.getString(R.string.campus_service_origin)
    val configured = feedbackEndpoint(base, false) != null && feedbackEndpoint(base, true) != null
    // 展示用机型 / 版本 / 系统，仅随反馈提交体上报，不用于身份或鉴权。
    private val clientModel = feedbackClientModel(Build.MANUFACTURER, Build.MODEL)
    private val clientVersion = runCatching {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        feedbackClientVersion(info.versionName, info.versionCode)
    }.getOrDefault("")
    private val osVersion = feedbackOsVersion(Build.VERSION.RELEASE, Build.VERSION.SDK_INT)
    // Stable per-install anonymous token: lets the author list their own
    // submissions on the next visit. No campus identifier or cookie is sent.
    private val owner: String = run {
        val prefs = app.getSharedPreferences("feedback_owner", android.content.Context.MODE_PRIVATE)
        prefs.getString("token", null)?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().also { prefs.edit().putString("token", it).apply() }
    }
    private val flow = FeedbackFlow post@{ id, category, text, image ->
        val url = feedbackEndpoint(base, category == null)
        if (url == null) return@post FeedbackReply.Rejected(FeedbackFailure.UNCONFIGURED)
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("id", id).put("token", owner)
            if (category != null) {
                body.put("category", category).put("message", text)
                if (clientModel.isNotEmpty()) body.put("client_model", clientModel)
                if (clientVersion.isNotEmpty()) body.put("client_version", clientVersion)
                if (osVersion.isNotEmpty()) body.put("os_version", osVersion)
                val list = image.orEmpty().take(MAX_FEEDBACK_IMAGES)
                // 单张沿用旧字段 image，兼容尚未升级的服务端；多张（2–5 张）发送 images 数组。
                if (list.size == 1) body.put("image", list[0])
                else if (list.size > 1) body.put("images", JSONArray(list))
            }
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            val headers = ClientHeaders.headers(clientApp, mapOf("Content-Type" to "application/json"))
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

    /** 本机匿名标识对应的历史提交，供页面展示与重复提交判断。 */
    var history by androidx.compose.runtime.mutableStateOf<List<FeedbackRecord>>(emptyList())
        private set
    var historyBusy by androidx.compose.runtime.mutableStateOf(false)
        private set
    var historyNotice by androidx.compose.runtime.mutableStateOf("")
        private set

    init { refreshHistory() }

    fun duplicateOf(text: String): FeedbackRecord? = findDuplicateFeedback(history, text)

    /** 拉取自己提交过的反馈；失败时保留已有列表，仅在列表为空时给出提示。 */
    fun refreshHistory() {
        val url = feedbackMineEndpoint(base)
        if (url == null) { historyNotice = "此开发包未配置反馈服务。"; return }
        if (historyBusy) return
        viewModelScope.launch {
            historyBusy = true
            val fetched = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = JSONObject().put("token", owner).toString().toByteArray(Charsets.UTF_8)
                    val headers = ClientHeaders.headers(clientApp, mapOf("Content-Type" to "application/json"))
                    val connection = Http.openPlain("POST", url, 8000, 15000, headers)
                    try {
                        connection.doOutput = true
                        connection.setFixedLengthStreamingMode(bytes.size)
                        connection.outputStream.use { it.write(bytes) }
                        val status = connection.responseCode
                        if (status in 200..299) parseFeedbackHistory(Http.text(connection)) else null
                    } finally {
                        connection.disconnect()
                    }
                }.getOrNull()
            }
            if (fetched != null) {
                history = fetched
                historyNotice = ""
            } else if (history.isEmpty()) {
                historyNotice = "暂时无法读取提交记录，请稍后重试。"
            }
            historyBusy = false
        }
    }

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
                refreshHistory()
            }
        }
    }

    fun cancel() {
        viewModelScope.launch {
            flow.cancel()
            refreshHistory()
        }
    }
}
