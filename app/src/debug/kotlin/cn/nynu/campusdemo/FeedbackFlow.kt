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
import java.net.URI
import java.util.UUID

internal data class FeedbackState(val busy: Boolean = false, val sent: Boolean = false, val message: String = "")

internal const val MAX_FEEDBACK_IMAGES = 5
private const val FEEDBACK_IMAGE_PREFIX = "data:image/jpeg;base64,"

internal class FeedbackFlow(private val post: suspend (String, String?, String?, List<String>?) -> Boolean) {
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
            val accepted = try { post(id, next?.category, next?.message, next?.images) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { false }
            if (accepted) draft = null
            mutable.value = when {
                !accepted && cancel -> FeedbackState(sent = true, message = "未能撤销，可重试。")
                !accepted -> FeedbackState(message = "未收到服务器确认，可重试。")
                cancel -> FeedbackState(message = "本次反馈已撤销。")
                else -> FeedbackState(sent = true, message = "反馈已发送。")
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
    val configured = feedbackEndpoint(base, false) != null
    // Only the current screen can withdraw its receipt. No campus identifier or cookie is sent.
    private val owner = UUID.randomUUID().toString()
    private val flow = FeedbackFlow { id, category, text, image ->
        withContext(Dispatchers.IO) {
            val url = feedbackEndpoint(base, category == null) ?: throw IOException()
            val body = JSONObject().put("id", id).put("token", owner)
            if (category != null) {
                body.put("category", category).put("message", text)
                val list = image.orEmpty().take(MAX_FEEDBACK_IMAGES)
                // 单张沿用旧字段 image，兼容尚未升级的服务端；多张（2–5 张）发送 images 数组。
                if (list.size == 1) body.put("image", list[0])
                else if (list.size > 1) body.put("images", JSONArray(list))
            }
            val bytes = body.toString().toByteArray()
            @Suppress("DEPRECATION")
            val version = app.packageManager.getPackageInfo(app.packageName, 0).versionCode.toString()
            val connection = Http.openPlain("POST", url, 8000, 20000, mapOf(
                "Content-Type" to "application/json", "X-NYNU-Version" to version))
            try {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
                connection.responseCode in 200..299 && JSONObject(Http.text(connection)).opt("accepted") == true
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
