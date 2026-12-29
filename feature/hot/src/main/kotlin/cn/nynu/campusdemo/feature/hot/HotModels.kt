package cn.nynu.campusdemo.feature.hot

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal data class HotReply(
    val id: String,
    val nickname: String,
    val avatar: String,
    val content: String,
    val time: String,
    val likes: Int,
    val isAnon: Boolean,
    val isAuthor: Boolean,
    val replyTo: String,
)

internal data class HotComment(
    val id: String,
    val nickname: String,
    val avatar: String,
    val content: String,
    val time: String,
    val likes: Int,
    val isAnon: Boolean,
    val isAuthor: Boolean,
    val replies: List<HotReply>,
)

internal data class HotEntry(
    val rank: Int,
    val rankShow: String,
    val threadId: String,
    val title: String,
    val excerpt: String,
    val cate: String,
    val hotText: String,
    val hotVal: Int,
    val likes: Int,
    val commentsCount: Int,
    val views: Int,
    val postTime: String,
    val thumb: String,
    val nickname: String,
    val isAnon: Boolean,
    val authorAvatar: String,
    val authorLevel: String,
    val content: String,
    val images: List<String>,
    val detailPostTime: String,
    val shortUrl: String,
    val detailViews: Int,
    val detailLikes: Int,
    val commentTotal: Int,
    val comments: List<HotComment>,
    /** 该帖详情/评论抓取完整度（v2 降级展示用）。 */
    val detailIncomplete: Boolean = false,
    val detailStatus: String = "ok",
    val commentsStatus: String = "ok",
    val commentsCollected: Int = -1,
) {
    val collectedComments: Int
        get() = if (commentsCollected >= 0) commentsCollected else comments.sumOf { 1 + it.replies.size }
}

internal data class HotBoard(
    val updatedAt: String,
    val source: String,
    val date: String = "",
    val slot: String = "evening",
    val capturedAt: String = "",
    val contentScope: String = "full",
    val snapshotId: Long = 0,
    val items: List<HotEntry>,
)

internal fun parseHotBoard(raw: String): HotBoard {
    val root = JSONObject(raw)
    val arr = root.optJSONArray("items") ?: JSONArray()
    val items = ArrayList<HotEntry>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val d = o.optJSONObject("detail") ?: JSONObject()
        val cArr = o.optJSONArray("comments") ?: JSONArray()
        val comments = ArrayList<HotComment>(cArr.length())
        for (j in 0 until cArr.length()) {
            val c = cArr.optJSONObject(j) ?: continue
            val rArr = c.optJSONArray("replies") ?: JSONArray()
            val replies = ArrayList<HotReply>(rArr.length())
            for (k in 0 until rArr.length()) {
                val r = rArr.optJSONObject(k) ?: continue
                val text = r.optString("content")
                if (text.isBlank()) continue
                replies += HotReply(
                    id = r.optString("id"), nickname = r.optString("nickname"), avatar = hotAbsoluteUrl(r.optString("avatar")),
                    content = text, time = r.optString("time"), likes = r.optInt("likes"),
                    isAnon = r.optBoolean("isAnon"), isAuthor = r.optBoolean("isAuthor"),
                    replyTo = r.optString("replyTo"),
                )
            }
            val text = c.optString("content")
            if (text.isBlank()) continue
            comments += HotComment(
                id = c.optString("id"), nickname = c.optString("nickname"), avatar = hotAbsoluteUrl(c.optString("avatar")),
                content = text, time = c.optString("time"), likes = c.optInt("likes"),
                isAnon = c.optBoolean("isAnon"), isAuthor = c.optBoolean("isAuthor"), replies = replies,
            )
        }
        val imgArr = d.optJSONArray("images") ?: JSONArray()
        val images = ArrayList<String>(imgArr.length())
        for (j in 0 until imgArr.length()) imgArr.optString(j).takeIf { it.isNotBlank() }?.let(images::add)
        val title = o.optString("title")
        if (title.isBlank()) continue
        val incomplete = o.optBoolean("detailIncomplete", false)
        items += HotEntry(
            rank = o.optInt("rank"), rankShow = o.optString("rankShow"), threadId = o.optString("threadId"),
            title = title, excerpt = o.optString("excerpt"), cate = o.optString("cate"),
            hotText = o.optString("hotText"), hotVal = o.optInt("hotVal"),
            likes = o.optInt("likes"), commentsCount = o.optInt("commentsCount", o.optInt("commentTotal")),
            views = o.optInt("views"), postTime = o.optString("postTime"), thumb = o.optString("thumb"),
            nickname = o.optString("nickname"), isAnon = o.optBoolean("isAnon"),
            authorAvatar = hotAbsoluteUrl(o.optString("authorAvatar")), authorLevel = o.optString("authorLevel"),
            content = d.optString("content"), images = images,
            detailPostTime = d.optString("postTime").ifBlank { o.optString("postTime") },
            shortUrl = d.optString("shortUrl"),
            detailViews = d.optInt("views", o.optInt("views")),
            detailLikes = d.optInt("likes", o.optInt("likes")),
            commentTotal = o.optInt("commentTotal", o.optInt("comments")),
            comments = comments,
            detailIncomplete = incomplete,
            detailStatus = o.optString("detailStatus", if (incomplete) "failed" else "ok"),
            commentsStatus = o.optString("commentsStatus", "ok"),
            commentsCollected = o.optInt("commentsCollected", -1),
        )
    }
    val updatedAt = root.optString("updatedAt")
    val updatedDate = updatedAt.substringBefore(' ')
    val updatedTime = updatedAt.substringAfter(' ', "")
    val date = root.optString("date").ifBlank { updatedDate }
    val slot = root.optString("slot").ifBlank { "evening" }
    val capturedAt = root.optString("capturedAt").ifBlank {
        if (date.length == 10 && updatedTime.length >= 5) "${date}T${updatedTime.take(5)}:00+08:00" else updatedAt
    }
    return HotBoard(
        updatedAt = updatedAt.ifBlank { "$date ${capturedAt.drop(11).take(5)}" },
        source = root.optString("source"),
        date = date, slot = slot, capturedAt = capturedAt,
        contentScope = root.optString("contentScope").ifBlank { "full" },
        snapshotId = root.optLong("snapshotId", 0L),
        items = items,
    )
}

/** 校园集市 CDN 返回的头像/图片可能是协议相对地址（//b1.cdn.zanao.com/...）或 http，统一补全为 https。 */
internal fun hotAbsoluteUrl(path: String): String {
    val p = path.trim()
    return when {
        p.startsWith("//") -> "https:$p"
        p.startsWith("http://") -> "https://" + p.removePrefix("http://")
        else -> p
    }
}

/** 校园集市 CDN：帖子图片路径需要拼尺寸样式；头像等已带样式或完整域名的地址原样保留。 */
internal fun hotCdnUrl(path: String, style: String): String {
    val p = path.trim()
    if (p.isBlank()) return ""
    val full = when {
        p.startsWith("//") -> "https:$p"
        p.startsWith("http://") -> "https://" + p.removePrefix("http://")
        p.startsWith("https://") -> p
        else -> "https://b1.cdn.zanao.com/" + p.trimStart('/')
    }
    return if (full.contains("@!")) full else full + style
}

internal fun hotSlotLabel(slot: String): String = when (slot.lowercase()) {
    "morning" -> "上午场"
    "evening", "manual" -> "下午场"
    else -> "热榜"
}

internal fun hotDateLabel(date: String): String {
    val parts = date.split('-')
    return if (parts.size == 3) {
        val month = parts[1].toIntOrNull() ?: return date
        val day = parts[2].toIntOrNull() ?: return date
        "$month 月 $day 日"
    } else date
}

internal fun hotTimeLabel(capturedAt: String, fallbackUpdatedAt: String = ""): String {
    if (capturedAt.length >= 16 && capturedAt.contains('T')) return capturedAt.substring(11, 16)
    if (fallbackUpdatedAt.length >= 16) return fallbackUpdatedAt.substring(11, 16)
    return fallbackUpdatedAt.takeLast(5)
}

/** 列表顶部/历史条目上的期次名，例如「12 月 27 日下午场 · 18:42 更新」。 */
internal fun hotEditionTitle(board: HotBoard): String {
    val time = hotTimeLabel(board.capturedAt, board.updatedAt)
    val date = board.date.ifBlank { board.updatedAt.substringBefore(' ') }
    return "${hotDateLabel(date)}${hotSlotLabel(board.slot)} · $time 更新"
}

// 说明：曾尝试用第三方小程序的明文 URL Scheme（weixin://dl/business/?appid=wx3921ddb0258ff14f&path=pages/info/info&query=...）
// 直达校园集市帖子页，但真机实测微信只打开普通 WebView（未进入小程序 AppBrand），且会弹出系统「微信/微信分身」选择框；
// 该能力需小程序管理员在微信公众平台开启「明文 URL Scheme」后才可用，第三方应用无法代为开启。
// 因此改为「去微信查看」弹窗：复制链接并打开微信，引导用户在微信聊天框粘贴发送后点击链接进入小程序，不再使用该 Scheme。

internal fun hotCacheNote(board: HotBoard): String =
    "离线缓存 · ${hotDateLabel(board.date)} ${hotTimeLabel(board.capturedAt, board.updatedAt)} 抓取，联网后自动更新"

// ---------------------------------------------------------------------------
// 预览/联调用的历史与降级示例（M0 接服务端 /v1/hot/history 后由真实快照替换）

internal data class HotTopItem(val rank: Int, val title: String, val hotText: String, val commentsCount: Int)

internal data class HotHistoryEntry(
    val snapshotId: Long,
    val date: String,
    val slot: String,
    val capturedAt: String,
    val top: List<HotTopItem>,
    /** 仅本地预览直接携带快照；真实历史目录为 null，点击时再请求 /v1/hot/topics?snapshot=。 */
    val board: HotBoard? = null,
)

private fun hotRotateBoard(base: HotBoard, date: String, slot: String, time: String, snapshotId: Long, shift: Int): HotBoard {
    val count = base.items.size
    val rotated = if (count == 0) emptyList() else (0 until count).map { i -> base.items[(i + shift) % count] }
        .mapIndexed { index, item -> item.copy(rank = index + 1, rankShow = (index + 1).toString().padStart(2, '0')) }
    val capturedAt = "${date}T${time}:00+08:00"
    return base.copy(
        updatedAt = "$date $time", date = date, slot = slot, capturedAt = capturedAt,
        snapshotId = snapshotId, items = rotated,
    )
}

internal fun previewHistoryEntries(base: HotBoard): List<HotHistoryEntry> {
    val today = runCatching { LocalDate.parse(base.date.ifBlank { "2026-12-27" }) }.getOrElse { LocalDate.of(2026, 12, 27) }
    data class Spec(val daysAgo: Int, val slot: String, val time: String, val shift: Int)
    // 每天只保留上午场 / 下午场两期；手动刷新会更新并替换对应场次的快照，不再单列「手动更新」。
    val specs = listOf(
        Spec(0, base.slot.ifBlank { "evening" }, hotTimeLabel(base.capturedAt, base.updatedAt), 0),
        Spec(0, "morning", "10:16", 1),
        Spec(1, "evening", "18:27", 1),
        Spec(1, "morning", "09:48", 3),
        Spec(2, "evening", "19:05", 2),
        Spec(2, "morning", "11:12", 0),
        Spec(3, "evening", "18:52", 1),
        Spec(3, "morning", "10:03", 2),
        Spec(4, "evening", "19:20", 3),
    )
    var id = 140L
    return specs.map { spec ->
        val date = today.minusDays(spec.daysAgo.toLong()).toString()
        val board = hotRotateBoard(base, date, spec.slot, spec.time, id, spec.shift)
        val top = board.items.take(3).map { HotTopItem(it.rank, it.title, it.hotText, it.commentsCount) }
        HotHistoryEntry(id, date, spec.slot, board.capturedAt, top, board).also { id-- }
    }
}

/** 部分降级演示：评论失败 / 详情缺失 / 评论只收录部分。 */
internal fun previewPartialBoard(base: HotBoard): HotBoard {
    val items = base.items.mapIndexed { index, item ->
        when (index) {
            0 -> item.copy(commentsStatus = "failed", comments = emptyList(), commentsCollected = 0)
            1 -> item.copy(detailIncomplete = true, detailStatus = "failed", content = "", images = emptyList())
            2 -> {
                val kept = item.comments.take(2).mapIndexed { i, c ->
                    if (i == 0) c.copy(replies = c.replies.take(1)) else c.copy(replies = emptyList())
                }
                val collected = kept.sumOf { 1 + it.replies.size }
                item.copy(comments = kept, commentsCollected = collected, commentsStatus = "ok")
            }
            else -> item
        }
    }
    return base.copy(items = items)
}

/** 摘要模式演示：仅保留标题/摘要/原帖链接。 */
internal fun previewSummaryBoard(base: HotBoard): HotBoard = base.copy(
    contentScope = "summary",
    items = base.items.map {
        it.copy(content = "", images = emptyList(), comments = emptyList(),
            commentsStatus = "ok", commentsCollected = 0, commentTotal = 0)
    },
)

internal fun filterHotHidden(board: HotBoard, hidden: Set<String>): HotBoard {
    if (hidden.isEmpty()) return board
    val kept = board.items.filter { it.threadId !in hidden }
    if (kept.size == board.items.size) return board
    return board.copy(items = kept)
}

internal fun parseHotHistory(body: String): HotRepository.HistoryPage {
    val root = JSONObject(body)
    val arr = root.optJSONArray("snapshots") ?: JSONArray()
    val entries = ArrayList<HotHistoryEntry>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val topArr = o.optJSONArray("top") ?: JSONArray()
        val top = ArrayList<HotTopItem>(topArr.length())
        for (j in 0 until topArr.length()) {
            val t = topArr.optJSONObject(j) ?: continue
            top += HotTopItem(
                rank = t.optInt("rank"), title = t.optString("title"),
                hotText = t.optString("hotText"), commentsCount = t.optInt("commentsCount"),
            )
        }
        entries += HotHistoryEntry(
            snapshotId = o.optLong("snapshotId"), date = o.optString("date"), slot = o.optString("slot"),
            capturedAt = o.optString("capturedAt"), top = top, board = null,
        )
    }
    return HotRepository.HistoryPage(entries, root.optLong("nextBeforeId", 0), root.optBoolean("hasMore", false))
}

internal fun parseHotHiddenIds(rawJson: String?): List<String> {
    if (rawJson.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(rawJson)
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optString(i).takeIf { it.isNotBlank() }?.let { id -> if (id !in out) out.add(id) }
        }
        out
    }.getOrDefault(emptyList())
}

/** 一次 fetchLatest 对应的写入票据：请求序号与发起时代次，用于拒绝迟到/过期提交。 */
internal data class HotWriteTicket(val requestId: Long, val generation: Long)

/** 一次历史快照读取的结果，附带该次读取是否刷新了共享下架名单。 */
internal data class HotSnapshotOutcome(
    val board: HotBoard?,
    val change: HotCacheChange,
    val publishIfCurrent: (() -> Unit) -> Boolean = { publish -> publish(); true },
)

/** 已准备好的首页内容，发布时再核对仓库是否仍处于读出时的代次。 */
internal class HotLatestRead(
    val board: HotBoard?,
    val fresh: Boolean,
    val publishIfCurrent: (() -> Unit) -> Boolean = { publish -> publish(); true },
)

/** 一次 saveCache 造成的缓存失效范围；历史与内存快照据此同步失效或保留。 */
internal data class HotCacheChange(
    val hiddenChanged: Boolean,
    val scopeChanged: Boolean,
    val applied: Boolean = true,
) {
    val changed: Boolean get() = hiddenChanged || scopeChanged
}
