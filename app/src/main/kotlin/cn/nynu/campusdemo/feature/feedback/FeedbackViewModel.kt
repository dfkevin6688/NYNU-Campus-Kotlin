package cn.nynu.campusdemo.feature.feedback

import android.app.Application
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.UUID
import cn.nynu.campusdemo.R
import cn.nynu.campusdemo.common.campusServiceBase
import cn.nynu.campusdemo.core.network.ClientHeaders
import cn.nynu.campusdemo.core.network.Http

internal fun feedbackEndpoint(base: String, cancel: Boolean): String? {
    val origin = campusServiceBase(base) ?: return null
    return origin + "/v1/suggestions" + if (cancel) "/cancel" else ""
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

/** `/v1/suggestions/mine` on the same validated HTTPS origin as submit/cancel. */
internal fun feedbackMineEndpoint(base: String): String? =
    feedbackEndpoint(base, false)?.let { "$it/mine" }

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

    private val historyStore = FeedbackHistoryStore(viewModelScope) { fetchFeedbackHistory() }
    val historyState = historyStore.state

    init { refreshHistory() }

    fun duplicateOf(text: String): FeedbackRecord? = findDuplicateFeedback(historyState.value.records, text)

    /** 拉取自己提交过的反馈；进行中的旧查询会被新请求取代，批量刷新合并为一次。 */
    fun refreshHistory() {
        historyStore.refresh()
    }

    private suspend fun fetchFeedbackHistory(): List<FeedbackRecord>? {
        val url = feedbackMineEndpoint(base) ?: return null
        return withContext(Dispatchers.IO) {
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
            val before = state.value.cancelledId
            flow.cancel()
            // 仅当本次调用收到撤销确认时按 id 更新历史；拒绝/超时/结果未知不改变本机记录。
            feedbackCancelConfirmedId(before, state.value)?.let(historyStore::applyCancelled)
            refreshHistory()
        }
    }
}
