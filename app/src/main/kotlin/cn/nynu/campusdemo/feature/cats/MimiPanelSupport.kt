package cn.nynu.campusdemo.feature.cats

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal data class MimiPanelCat(val id: String, val name: String, val status: String = "", val description: String = "",
    val photoKey: String = "", val aliases: String = "")

/** 回执携带的结构化副作用；[MimiPanelReceipt.kind] 仅用于展示，不得参与业务判断。 */
internal enum class MimiReceiptEffect {
    /** 公开相册/目击等缓存需要失效并重新读取。 */
    ArchiveMutation,
    /** 按 ticket 撤销对应的历史纠错回执。 */
    RevokeTicket,
    /** 写入或覆盖本机提交记录（照片投稿、介绍修改、信息纠错）。 */
    UpsertRecord,
}

/** 兼容旧版本已持久化/旧构造点传入的中文 kind，只在读取边界映射一次。 */
internal fun mimiReceiptEffectsForLegacyKind(kind: String): Set<MimiReceiptEffect> = buildSet {
    if (kind in setOf("审核", "关联", "照片删除", "档案编辑", "封面", "补认照片", "照片投稿", "介绍修改")) {
        add(MimiReceiptEffect.ArchiveMutation)
    }
    if (kind == "撤销纠错") add(MimiReceiptEffect.RevokeTicket)
    if (kind in setOf("照片投稿", "介绍修改", "信息纠错")) add(MimiReceiptEffect.UpsertRecord)
}

internal data class MimiPanelReceipt(
    val catName: String, val kind: String, val message: String, val ticket: String = "",
    val at: Long = System.currentTimeMillis(), val catId: String = "", val photoId: String = "",
    val publicChanged: Boolean = true, // transient signal from confirmed server response, not display copy
    val effects: Set<MimiReceiptEffect> = emptySet(),
)

internal sealed interface MimiNativePanelTarget {
    data object Ranking : MimiNativePanelTarget
    data object Submissions : MimiNativePanelTarget
    data object Review : MimiNativePanelTarget
    data object Device : MimiNativePanelTarget
    data object More : MimiNativePanelTarget
    data object About : MimiNativePanelTarget
    data class Vote(val cat: MimiPanelCat) : MimiNativePanelTarget
    data class Upload(val cat: MimiPanelCat, val direct: Boolean = false) : MimiNativePanelTarget
    data class Note(val cat: MimiPanelCat) : MimiNativePanelTarget
    data class Appeal(val cat: MimiPanelCat, val photoId: String? = null) : MimiNativePanelTarget
    data class Tag(val photoId: String, val existingCats: Set<String> = emptySet()) : MimiNativePanelTarget
    data class AdminMenu(val cat: MimiPanelCat) : MimiNativePanelTarget
    data class AdminCat(val cat: MimiPanelCat?) : MimiNativePanelTarget
    data class AdminPhoto(
        val photoId: String, val album: String? = null, val thumbnail: String = "",
    ) : MimiNativePanelTarget
    data class AdminCover(val cat: MimiPanelCat, val source: String? = null) : MimiNativePanelTarget
}

/** Owner supplies session identity and an unwrapped response. No transport lives in the view. */
internal fun interface MimiPanelRequest {
    suspend fun execute(operation: String, body: JSONObject): JSONObject
}

internal val panelCatId = Regex("[A-Za-z0-9_-]{1,64}")
internal val panelPhotoId = Regex("[a-f0-9]{32}")
internal val panelTicket = Regex("[A-F0-9]{16}")
internal val panelVersion = Regex("[a-f0-9]{24}")
internal const val maxImageData = 6_990_400
internal val panelRegions = listOf("东区", "中区", "西区")
internal val panelStatuses = linkedMapOf(
    "campus" to "在校", "adopted" to "已领养", "missing" to "失踪", "pending" to "待确认", "deceased" to "已离世",
)
internal val panelReasons = linkedMapOf(
    "name" to "名字或别名有误", "photo" to "照片不是这只猫", "status" to "状态有误",
    "duplicate" to "重复档案", "copyright" to "侵权或不想展示", "other" to "其他",
)
internal val panelReviewKinds = linkedMapOf("photo" to "照片认猫", "note" to "介绍修改", "appeal" to "信息纠错")

internal fun mimiUploadCandidates(cats: List<MimiPanelCat>, query: String): List<MimiPanelCat> {
    val term = query.trim()
    return cats.filter { panelCatId.matches(it.id) && !it.id.startsWith("cat-multi") &&
        (it.name.contains(term, ignoreCase = true) || it.aliases.contains(term, ignoreCase = true)) }
        .distinctBy { it.id }
}

internal fun mimiUploadHint(photoChosen: Boolean, multiple: Boolean, count: Int, unknown: Boolean): String? =
    when {
        !photoChosen -> "请先选择照片"
        multiple && count !in 1..8 -> "请选择 1 至 8 只猫咪"
        multiple && count == 1 && !unknown -> "请再选一只猫，或勾选「还有猫咪待确认」"
        else -> null
    }

internal fun mimiPanelUploadBody(
    current: MimiPanelCat, cats: List<MimiPanelCat>, selected: Set<String>, multiple: Boolean,
    unknown: Boolean, region: String, imageData: String, direct: Boolean,
): JSONObject? {
    val known = cats.filter { panelCatId.matches(it.id) && !it.id.startsWith("cat-multi") }.associateBy { it.id }
    if (current.id !in known || region !in panelRegions || !mimiPanelIsImageData(imageData)) return null
    val ids = if (multiple) selected.toList() else listOf(current.id)
    val unknownCats = multiple && unknown
    if (ids.size !in 1..8 || ids.any { it !in known } || multiple && ids.size < 2 && !unknownCats) return null
    val primary = known.getValue(ids.first())
    return JSONObject().put("cat_id", primary.id).put("cat_name", primary.name.take(60))
        .put("image", imageData).put("caption", "拍摄区域：$region").put("raw", true).put("direct", direct)
        .put("marks", JSONArray().apply { ids.drop(1).forEach { put(JSONObject().put("cat_id", it)) } })
        .put("unknown_cats", unknownCats)
}

internal fun mimiPanelIsImageData(value: String): Boolean {
    if (value.length !in 32..maxImageData) return false
    val end = value.indexOf(',')
    return end in 18..36 && value.substring(0, end) in setOf(
        "data:image/jpeg;base64", "data:image/png;base64", "data:image/webp;base64",
    )
}

internal fun mimiPanelReviewRequest(kind: String, alreadyViewed: List<String>): JSONObject? {
    if (kind != "overview" && kind !in panelReviewKinds) return null
    val seen = alreadyViewed.filter(panelPhotoId::matches).distinct()
    if (seen.size > 100) return null
    return JSONObject().put("kind", kind).apply { if (seen.isNotEmpty()) put("viewed", JSONArray(seen)) }
}

internal fun JSONObject.mimiStr(key: String): String = opt(key) as? String ?: ""
internal fun JSONObject.mimiRows(key: String): List<JSONObject> =
    optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }.orEmpty()
internal fun JSONObject.mimiStrings(key: String): List<String> =
    optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }.orEmpty()
internal fun JSONObject.mimiRequireRows(key: String): List<JSONObject> {
    check(optJSONArray(key) != null) { "服务器返回的列表不完整。" }
    return mimiRows(key)
}

internal fun MimiNativePanelTarget.label(): String = when (this) {
    MimiNativePanelTarget.Ranking -> "累计人气榜"
    MimiNativePanelTarget.Submissions -> "我的投稿"
    MimiNativePanelTarget.Review -> "公审"
    MimiNativePanelTarget.Device -> "设备码"
    MimiNativePanelTarget.More -> "咪咪"
    MimiNativePanelTarget.About -> "关于与隐私"
    is MimiNativePanelTarget.Vote -> "为" + cat.name + "投票"
    is MimiNativePanelTarget.Upload -> if (direct) "直接发布照片" else "照片投稿"
    is MimiNativePanelTarget.Note -> "建议修改介绍"
    is MimiNativePanelTarget.Appeal -> "纠正" + cat.name + "的信息"
    is MimiNativePanelTarget.Tag -> "补认照片中的猫咪"
    is MimiNativePanelTarget.AdminMenu -> "管理" + cat.name
    is MimiNativePanelTarget.AdminCat -> if (cat == null) "新增小猫" else "编辑" + cat.name + "的档案"
    is MimiNativePanelTarget.AdminPhoto -> "管理照片"
    is MimiNativePanelTarget.AdminCover -> "设置" + cat.name + "的封面"
}

/** Large/read-write workspaces are pages; menus and individual reveals remain dialogs. */
internal fun mimiUsesWorkspace(target: MimiNativePanelTarget): Boolean = when (target) {
    MimiNativePanelTarget.Ranking, MimiNativePanelTarget.Submissions, MimiNativePanelTarget.Review,
    is MimiNativePanelTarget.Vote, is MimiNativePanelTarget.Upload, is MimiNativePanelTarget.Note,
    is MimiNativePanelTarget.Appeal, is MimiNativePanelTarget.Tag, is MimiNativePanelTarget.AdminCat,
    is MimiNativePanelTarget.AdminPhoto, is MimiNativePanelTarget.AdminCover -> true
    else -> false
}

internal fun mimiReportedCount(data: JSONObject?, key: String): String? {
    val number = data?.opt(key) as? Number ?: return null
    return number.toLong().takeIf { it >= 0L && it.toDouble() == number.toDouble() }?.toString()
}

internal fun MimiNativePanelTarget.requiresAdmin(): Boolean =
    this is MimiNativePanelTarget.AdminMenu || this is MimiNativePanelTarget.AdminPhoto ||
        this is MimiNativePanelTarget.AdminCat || this is MimiNativePanelTarget.AdminCover ||
        this is MimiNativePanelTarget.Upload && direct

// Only small public summaries, for this registered screen. Personal votes, submissions,
// review names/tasks and original photos never become warm snapshots.
internal class MimiPanelCache {
    class Entry<T>(private val now: () -> Long) {
        var value: T? = null
            private set
        private var saved = 0L
        fun put(data: T?) { value = data; saved = now() }
        fun recent(): T? = value?.takeIf { now() - saved in 0 until 30_000_000_000L }
    }
    private val ranking = Entry<JSONObject>(System::nanoTime)
    private val review = Entry<JSONObject>(System::nanoTime)
    fun rankingPreview() = ranking.recent()
    fun reviewPreview() = review.recent()
    fun rememberRanking(data: JSONObject) { ranking.put(mimiPublicRankingPreview(data)) }
    fun rememberReview(data: JSONObject) { review.put(mimiReviewCountPreview(data)) }
    var code = ""
    fun invalidate() {
        ranking.put(null)
        review.put(null)
    }
}

internal fun mimiPublicRankingPreview(data: JSONObject): JSONObject? {
    val cats = data.optJSONArray("cats") ?: return null
    if (cats.length() > 1000) return null
    return JSONObject().put("cats", JSONArray().apply {
        for (index in 0 until cats.length()) {
            val row = cats.optJSONObject(index) ?: return null
            val id = row.opt("id") as? String ?: return null
            if (!panelCatId.matches(id)) return null
            put(JSONObject().put("id", id).put("name", row.optString("name").take(80)).apply {
                mimiCount(row.opt("votes"))?.let { put("votes", it) }
            })
        }
    })
}

internal fun mimiReviewCountPreview(groups: JSONObject): JSONObject? = JSONObject().apply {
    for (key in panelReviewKinds.keys) {
        val row = groups.optJSONObject(key) ?: continue
        val count = mimiCount(row.opt("count")) ?: continue
        put(key, JSONObject().put("count", count))
    }
}.takeIf { it.length() > 0 }

internal class PanelWork(private val scope: CoroutineScope, val cache: MimiPanelCache = MimiPanelCache()) {
    var silent by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    var failed by mutableStateOf(false)
        private set
    fun run(quiet: Boolean = false, keepVisibleOnFailure: Boolean = false, block: suspend () -> Unit) {
        if (busy) return
        silent = quiet
        busy = true
        message = ""
        failed = false
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (!quiet || !keepVisibleOnFailure)
                    warn(failure.message?.take(160)?.takeIf(String::isNotBlank) ?: "请求未完成，请稍后重试。")
            } finally { busy = false }
        }
    }
    fun warn(text: String) { failed = true; message = text }
}
internal data class PanelDisplayImage(val data: String, val label: String, val mark: Pair<Float, Float>? = null)

internal const val panelChevron = "M9 5L16 12L9 19"
internal const val panelPhotoMark = "M3 5H21V19H3ZM6 15L10 11L13 14L16 10L20 15"
internal const val panelNoteMark = "M6 3H18V21H6ZM9 8H15M9 12H15M9 16H13"
internal const val panelReviewMark = "M5 5H19V16H10L5 20ZM12 8V12M12 14H12.1"
internal const val panelRankMark = "M3 19H21M5 15H9V19M10 9H14V19M15 12H19V19"
internal const val panelInboxMark = "M4 6H20V19H4ZM4 13H9L10 15H14L15 13H20"
