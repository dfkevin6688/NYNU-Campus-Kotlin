package cn.nynu.campusdemo.feature.feedback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** One of the caller's own submissions returned by `/v1/suggestions/mine`. */
data class FeedbackRecord(
    val id: String,
    val category: String,
    val message: String,
    val received: String,
    val status: String,
    val images: Int,
)

fun feedbackCategoryLabel(category: String): String = when (category) {
    "feature" -> "新增功能"
    "improvement" -> "改进建议"
    "issue" -> "问题反馈"
    else -> "反馈"
}

fun feedbackStatusLabel(status: String): String = when (status) {
    "pending" -> "待处理"
    "handled" -> "已处理"
    "cancelled" -> "已撤销"
    else -> "待处理"
}

/** Server timestamps are `2026-12-25T17:45:00+08:00`; show `2026-12-25 17:45`. */
fun formatFeedbackTime(received: String): String =
    if (received.length >= 16 && received[10] == 'T') received.substring(0, 16).replace('T', ' ')
    else received

internal fun normalizeFeedbackText(text: String): String = text.trim().replace(Regex("\\s+"), " ")

/** Exact (whitespace-insensitive) match among submissions that are still standing. */
fun findDuplicateFeedback(records: List<FeedbackRecord>, text: String): FeedbackRecord? {
    val key = normalizeFeedbackText(text)
    if (key.isEmpty()) return null
    return records.firstOrNull { it.status != "cancelled" && normalizeFeedbackText(it.message) == key }
}

/** Parses `{"items":[...]}`; any malformed entry rejects the whole list. */
fun parseFeedbackHistory(body: String?): List<FeedbackRecord>? {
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

data class FeedbackHistoryState(
    val records: List<FeedbackRecord> = emptyList(),
    val busy: Boolean = false,
    val notice: String = "",
)

/**
 * 反馈历史加载器：忙时把刷新请求合并为一次待执行刷新；提交或撤销成功后调用 [refresh]
 * 会让仍在进行中的旧查询失效，保证最终列表、计数与重复判断以最后一次操作为准。
 */
class FeedbackHistoryStore(
    private val scope: CoroutineScope,
    private val fetch: suspend () -> List<FeedbackRecord>?,
) {
    private val mutable = MutableStateFlow(FeedbackHistoryState())
    val state = mutable.asStateFlow()
    private var generation = 0L
    private var running = false
    private var pending = false
    /** 已收到服务端确认撤销的反馈 id：后续查询即使返回旧状态也不得复活该记录。 */
    private val cancelledIds = HashSet<String>()

    fun refresh() {
        generation++
        pending = true
        pump()
    }

    /** 使当前进行中的查询失效，但不主动发起新请求。 */
    fun invalidate() {
        generation++
    }

    /**
     * 撤销已获服务端确认（2xx 且 accepted=true）后，按本次反馈 id 定点更新本机历史：
     * 旧查询立即失效；只把该 id 标为 cancelled 并清空不应再展示的正文/图片摘要；
     * 同文但 id 不同的其他有效记录保持不变。随后由调用方 [refresh] 与远端核对。
     */
    fun applyCancelled(id: String) {
        if (id.isEmpty()) return
        generation++
        cancelledIds += id
        val current = mutable.value
        val updated = current.records.map { record ->
            if (record.id == id) record.copy(status = "cancelled", message = "", images = 0) else record
        }
        mutable.value = current.copy(records = updated)
    }

    private fun pump() {
        if (running || !pending) return
        pending = false
        running = true
        val requestGeneration = generation
        mutable.value = mutable.value.copy(busy = true)
        scope.launch {
            val fetched = try {
                fetch()
            } catch (cancelled: CancellationException) {
                running = false
                pending = false
                throw cancelled
            } catch (_: Exception) {
                null
            }
            running = false
            if (requestGeneration == generation) {
                val current = mutable.value
                // 服务端回执可能短暂滞后；本会话已确认撤销的 id 一律按已撤销展示，不复活旧正文。
                val reconciled = fetched?.map { record ->
                    if (record.id in cancelledIds) record.copy(status = "cancelled", message = "", images = 0) else record
                }
                mutable.value = if (reconciled != null) {
                    current.copy(records = reconciled, notice = "", busy = pending)
                } else {
                    current.copy(
                        notice = if (current.records.isEmpty()) "暂时无法读取提交记录，请稍后重试。" else current.notice,
                        busy = pending,
                    )
                }
            }
            pump()
        }
    }
}
