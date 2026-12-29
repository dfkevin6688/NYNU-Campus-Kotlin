@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package cn.nynu.campusdemo.feature.cats

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.CampusServiceAction
import cn.nynu.campusdemo.CampusServiceBackground
import cn.nynu.campusdemo.CampusServiceBar
import cn.nynu.campusdemo.CampusServiceCard
import cn.nynu.campusdemo.designsystem.CatImage

internal data class DetailMetadata(
    val status: String,
    val tags: List<String>,
    val photoCount: String,
)

internal data class DetailControls(
    val vote: JSONObject?,
    val upload: JSONObject?,
    val menu: List<JSONObject>,
    val extra: List<JSONObject>,
)

private val knownDetailStatuses = setOf("在校", "已领养", "失踪", "已离世", "待确认")
private val photoCountPattern = Regex("""^\d+\s*张照片$""")

/** 拆解详情页拼接的 `text` 字段为状态、别名标签与优先取用 `album.total` 的张数标签。 */
internal fun parseDetailMetadata(text: String, albumTotal: Long?): DetailMetadata {
    val parts = text.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }
    var status = ""
    var countFromText = ""
    val tags = ArrayList<String>()
    for ((index, part) in parts.withIndex()) {
        when {
            index == 0 && part in knownDetailStatuses -> status = part
            part == "加载中…" || part == "待补照片" || photoCountPattern.matches(part) -> countFromText = part
            else -> tags.add(part)
        }
    }
    val photoCount = if (albumTotal != null && albumTotal >= 0L) "$albumTotal 张照片" else countFromText
    return DetailMetadata(status = status, tags = tags, photoCount = photoCount)
}

/** 格式化公开相册右上方已加载张数统计。 */
internal fun formatAlbumCountLabel(loadedCount: Int, albumTotal: Long?, compact: Boolean = false): String =
    if (albumTotal != null && albumTotal >= loadedCount) (if (compact) "" else "已加载 ") + "$loadedCount / $albumTotal"
    else "$loadedCount 张"

/** 按文案归类详情页动作：投票、上传、顶部「更多」菜单与其余兜底动作。 */
internal fun classifyDetailControls(controls: JSONArray?, isDetail: Boolean = true): DetailControls {
    if (controls == null) return DetailControls(null, null, emptyList(), emptyList())
    var vote: JSONObject? = null
    var upload: JSONObject? = null
    val menu = ArrayList<JSONObject>()
    val extra = ArrayList<JSONObject>()
    for (i in 0 until controls.length()) {
        val item = controls.optJSONObject(i) ?: continue
        val command = item.optString("action")
        val label = item.optString("text").trim()
        if (command.isEmpty() || label.isBlank()) continue
        if (!isDetail) {
            extra.add(item)
            continue
        }
        when {
            upload == null && label == "上传照片" -> upload = item
            vote == null && (label.startsWith("投 ") || label == "取消投票") -> vote = item
            label == "建议修改" || label == "信息有误" || label == "管理" -> menu.add(item)
            else -> extra.add(item)
        }
    }
    return DetailControls(vote = vote, upload = upload, menu = menu, extra = extra)
}

/** 拆分缩略图角标文案（如 `新增 · ♥ 12`）。 */
internal fun parseTileBadges(rawBadge: String): List<String> =
    rawBadge.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }

@Composable
private fun CatControl(button: JSONObject?, action: (String) -> Unit, modifier: Modifier = Modifier) {
    val command = button?.optString("action").orEmpty()
    val title = button?.optString("text").orEmpty()
    if (command.isEmpty() || title.isBlank()) return
    val colors = MaterialTheme.colorScheme
    if (command.contains("follow") || title == "关注" || title == "取消关注") {
        val followed = title == "取消关注" || button?.optBoolean("before") == true
        FilledTonalButton(
            onClick = { action(command) },
            modifier = modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = if (followed) colors.primaryContainer else colors.surfaceContainerHigh,
                contentColor = if (followed) colors.primary else colors.onSurfaceVariant,
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(if (followed) "★ 已关注" else "+ 关注", maxLines = 1)
        }
    } else {
        OutlinedButton(
            onClick = { action(command) },
            modifier = modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(999.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun CatServicePage(
    page: JSONObject,
    album: PublicAlbum?,
    action: (String) -> Unit,
    requestPage: (String, String?, String?) -> Unit,
    openFullPhoto: (NativePhotoGesture) -> Boolean,
    browse: suspend (PublicAlbumSelection, String) -> androidx.compose.ui.graphics.ImageBitmap?,
    onBack: (() -> Unit)? = null,
    onRefreshLocal: (() -> Unit)? = null,
    onOpenComplete: (() -> Unit)? = null,
    viewerActions: MimiViewerActions? = null,
    refreshing: Boolean = false,
    onOpenSightingsMap: ((MimiSightingsArea) -> Unit)? = null,
    onRequestSightingsMore: (() -> Unit)? = null,
) {
    var viewing by remember(album?.id, album?.visit) { mutableStateOf<PublicAlbumSelection?>(null) }
    val colors = MaterialTheme.colorScheme
    val kind = page.optString("kind")
    val isDetail = kind == "detail"
    val controls = page.optJSONArray("controls")
    val classified = remember(controls, isDetail) { classifyDetailControls(controls, isDetail) }
    val rows = page.optJSONArray("rows")
    val tiles = album?.tiles()
    val compatibilityPhotos = if (tiles == null) page.optJSONArray("photos") else null
    val photoCount = tiles?.size ?: compatibilityPhotos?.length() ?: 0
    val title = page.optString("title")
    val albumId = page.optString("album")
    val scroll = key(albumId, album?.visit) { rememberLazyListState() }
    val latestPageRequest by rememberUpdatedState(requestPage)
    // The entire grid is one lazy item. Its last visible row matters, not the item index.
    if (isDetail && viewing == null && album != null && album.canRequestPage() && !album.info.retryable) {
        LaunchedEffect(scroll, album.id, album.visit, photoCount) {
            snapshotFlow {
                val layout = scroll.layoutInfo
                val grid = layout.visibleItemsInfo.lastOrNull { it.key == "mimi-album-grid" }
                grid != null && grid.offset + grid.size <= layout.viewportEndOffset + layout.viewportSize.height / 3
            }.first { it }
            latestPageRequest(album.id, album.visit, null)
        }
    }

    Column(
        Modifier.fillMaxSize().background(if (isDetail) MimiBackground() else CampusServiceBackground()).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (onBack != null) {
            if (isDetail) MimiDetailToolbar(classified.menu, onBack, action)
            else CampusServiceBar(title.ifBlank { "南师咪咪" }, onBack) {
                if (onRefreshLocal != null) CampusServiceAction(if (refreshing) "刷新中…" else "刷新",
                    onRefreshLocal, enabled = !refreshing, icon = "refresh")
                if (onOpenComplete != null) CampusServiceAction("完整功能", onOpenComplete)
            }
        }

        LazyColumn(
            Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f),
            state = scroll,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isDetail) {
                item(key = "mimi-detail-hero") {
                    val cover = page.optJSONObject("cover")
                    val coverKey = page.optString("key")
                    val localCover = if (tiles != null) album?.selectNativeCover(coverKey)
                        else album?.selectCurrentCover(albumId, coverKey, compatibilityPhotos)
                    val metadata = remember(page.optString("text"), album?.total) {
                        parseDetailMetadata(page.optString("text"), album?.total)
                    }
                    MimiDetailHero(albumId, title, coverKey, metadata, classified, page.optString("body"), page.optJSONObject("follow"), action,
                        onCover = when {
                            localCover != null -> { { viewing = localCover } }
                            cover != null -> { { action(cover.getString("action")) } }
                            else -> null
                        })
                }
                if (page.has("sightings_available") || page.optBoolean("sightings_detail_loading")) {
                    item(key = "mimi-detail-sightings") {
                        MimiSightingsCard(
                            page,
                            onOpenSightingsMap,
                            onRequestSightingsMore,
                            onRetrySightings = onRefreshLocal,
                            retrying = refreshing,
                        )
                    }
                }
                val extra = classified.extra + if (onBack == null) classified.menu.filter { it.optString("text") != "建议修改" } else emptyList()
                if (extra.isNotEmpty()) item(key = "mimi-detail-extra") {
                    MimiCard {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            extra.forEach { CatControl(it, action) }
                        }
                    }
                }
            } else item {
                CampusServiceCard {
                    if (title.isNotBlank()) {
                        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    val text = page.optString("text")
                    if (text.isNotBlank()) {
                        Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                    val body = page.optString("body")
                    if (body.isNotBlank()) {
                        Text(body, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
                    }
                    if (classified.extra.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            classified.extra.forEach { CatControl(it, action) }
                        }
                    }
                }
            }

            if (rows != null) items(rows.length()) { index ->
                val row = rows.optJSONObject(index) ?: return@items
                CampusServiceCard {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val key = row.optString("key")
                        if (row.has("key") && key.isNotBlank()) {
                            CatImage(key, Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)))
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                row.optString("title"),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val text = row.optString("text")
                            if (text.isNotBlank()) {
                                Text(text, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                        CatControl(row.optJSONObject("button"), action)
                    }
                }
            }

            val foot = page.optString("foot").ifBlank { if (album?.info?.busy == true && album.photos.isNotEmpty()) "正在加载照片…" else "" }
            val hasMoreControl = (album != null && album.canRequestPage()) || (album == null && page.optJSONObject("more") != null)
            if (isDetail || photoCount > 0 || foot.isNotBlank() || hasMoreControl) {
                item(key = "mimi-album-grid") {
                    val content: @Composable ColumnScope.() -> Unit = {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (isDetail) "照片" else "公开相册",
                                Modifier.weight(1f),
                                color = colors.onSurface,
                                style = if (isDetail) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            if (photoCount > 0 || album?.total != null) {
                                Text(
                                    formatAlbumCountLabel(photoCount, album?.total, compact = isDetail),
                                    style = if (isDetail) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                        if (photoCount > 0) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (line in 0 until (photoCount + 2) / 3) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        repeat(3) { column ->
                                            val position = line * 3 + column
                                            val tile = tiles?.getOrNull(position)
                                            val old = compatibilityPhotos?.optJSONObject(position)
                                            val button = old?.optJSONObject("button")
                                            if (tile == null && old == null) Spacer(Modifier.weight(1f)) else {
                                                val thumb = tile?.thumbnail ?: old?.optString("key").orEmpty()
                                                val id = tile?.id ?: old?.optString("photoId").orEmpty()
                                                val local = album?.selectCurrentPhoto(albumId,id,thumb)
                                                val badgeText = tile?.tileBadge ?: old?.optString("text").orEmpty()
                                                val badges = parseTileBadges(badgeText)
                                                val newBadge = badges.firstOrNull { it.contains("新增") }
                                                val trailingBadge = badges.filterNot { it.contains("新增") }.joinToString(" · ")
                                                Surface(
                                                    onClick = {
                                                        if (local != null) viewing = local
                                                        else button?.let { action(it.getString("action")) }
                                                    },
                                                    enabled = local != null || button != null,
                                                    modifier = Modifier.weight(1f),
                                                    shape = RoundedCornerShape(if (isDetail) 14.dp else 12.dp),
                                                    color = colors.surfaceContainerHigh,
                                                ) {
                                                    Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                                                        CatImage(
                                                            thumb,
                                                            Modifier.fillMaxSize().semantics {
                                                                contentDescription = (tile?.tileLabel ?: button?.optString("text").orEmpty())
                                                                    .ifBlank { "第 ${position + 1} 张" }
                                                            },
                                                        )
                                                        if (newBadge != null) {
                                                            Text(
                                                                newBadge,
                                                                Modifier.align(Alignment.TopStart).padding(5.dp)
                                                                    .clip(RoundedCornerShape(999.dp))
                                                                    .background(colors.primary.copy(alpha = 0.90f))
                                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontWeight = FontWeight.Bold,
                                                                color = colors.onPrimary,
                                                            )
                                                        }
                                                        if (trailingBadge.isNotBlank()) {
                                                            Text(
                                                                trailingBadge,
                                                                Modifier.align(Alignment.BottomEnd).padding(5.dp)
                                                                    .clip(RoundedCornerShape(999.dp))
                                                                    .background(Color(0xB30B2033))
                                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontWeight = FontWeight.SemiBold,
                                                                color = Color.White,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (foot.isNotBlank()) {
                            Text(foot, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        } else if (isDetail && photoCount == 0 && album?.info?.busy != true && !hasMoreControl) {
                            Text("还没有公开照片，点「上传照片」分享第一张吧。", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        }
                        if (album != null && album.canRequestPage() && (!isDetail || album.info.retryable)) {
                            FilledTonalButton(
                                onClick = { requestPage(album.id,album.visit,null) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = colors.primaryContainer,
                                    contentColor = colors.primary,
                                ),
                            ) {
                                Text(if (album.info.retryable) "重试加载照片" else "加载更多照片")
                            }
                        } else if (album == null) {
                            page.optJSONObject("more")?.let { moreBtn ->
                                CatControl(moreBtn, action, Modifier.fillMaxWidth())
                            }
                        }
                        if (isDetail && (onRefreshLocal != null || onOpenComplete != null)) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                onRefreshLocal?.let {
                                    TextButton(it, enabled = !refreshing, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(if (refreshing) "刷新中…" else "刷新照片")
                                    }
                                }
                                onOpenComplete?.let { TextButton(it, Modifier.heightIn(min = 48.dp)) { Text("完整功能") } }
                            }
                        }
                    }
                    if (isDetail) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp),
                        content = content)
                    else CampusServiceCard(content = content)
                }
            }
        }
    }

    if (album != null) viewing?.let { start ->
        PublicAlbumViewer(
            album, start, title, browse, requestPage,
            onOldViewer = openFullPhoto,
            onClose = { viewing = null },
            nativeActions = viewerActions,
        )
    }
}

private fun readPublicSightings(raw: JSONArray?): List<MimiPublicSighting> {
    if (raw == null) return emptyList()
    val items = ArrayList<MimiPublicSighting>(raw.length())
    for (index in 0 until raw.length()) {
        val row = raw.optJSONObject(index) ?: continue
        MimiPublicSighting.read(row)?.let(items::add)
    }
    return items
}

/**
 * 猫咪详情的公开目击轨迹：
 * - 最新照片区域未知时明确显示「未知」，不猜测区域；
 * - 最近有区域的公开目击作为摘要独立呈现，只使用服务端公开日期，不用上传时间补齐；
 * - 历史目击只展示服务端按日期与区域聚合后的公开记录，可继续分页。
 */
@Composable
private fun MimiSightingsCard(
    page: JSONObject,
    onOpenSightingsMap: ((MimiSightingsArea) -> Unit)?,
    onRequestSightingsMore: (() -> Unit)?,
    onRetrySightings: (() -> Unit)?,
    retrying: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val available = page.optBoolean("sightings_available")
    val loadingDetail = page.optBoolean("sightings_detail_loading")
    val failedDetail = page.optBoolean("sightings_detail_failed")
    val latestArea = MimiSightingsArea.parse(page.opt("latest_photo_area"))
    val latestSighting = MimiPublicSighting.read(page.optJSONObject("latest_sighting"))
    val source = page.optJSONArray("sightings")
    val sightings = remember(source) { readPublicSightings(source) }
    val days = remember(sightings) { mimiSightingHistoryDays(sightings) }
    val loadingPage = page.optBoolean("sightings_loading")
    val pageFailed = page.optBoolean("sightings_page_failed")
    val hasMore = page.optBoolean("sightings_has_more")

    MimiCard {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "目击轨迹",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                )
                Text(
                    "审核通过后次日公开 · 按日汇总",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
            if (available && sightings.isNotEmpty()) {
                Text(
                    "${sightings.size} 条",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                )
            }
        }
        when {
            loadingDetail && !available -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    "正在读取目击轨迹…",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            failedDetail && !available -> {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "目击轨迹暂时无法读取",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.error,
                    )
                    onRetrySightings?.let { retry ->
                        TextButton(
                            onClick = retry,
                            enabled = !retrying,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text(if (retrying) "重试中…" else "重试") }
                    }
                }
            }
            !available -> Text(
                "暂无公开目击记录",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            available -> {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "最近公开目击",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                        if (latestSighting != null) {
                            Text(
                                mimiSightingDateLabel(latestSighting.date),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = colors.onSurface,
                            )
                            MimiSightingAreaButton(latestSighting.area, onOpenSightingsMap)
                        } else {
                            Text(
                                "暂无公开目击",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    VerticalDivider(
                        Modifier.height(70.dp),
                        color = colors.outlineVariant.copy(alpha = .7f),
                    )
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "最新照片区域",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                        if (latestArea != null) {
                            MimiSightingAreaButton(latestArea, onOpenSightingsMap)
                        } else {
                            Text(
                                "未知",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.semantics { contentDescription = "最新照片区域未知" },
                            )
                        }
                    }
                }
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = .7f))
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "历史目击",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "按日倒序",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (days.isEmpty()) {
                        if (loadingPage) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(
                                "正在加载公开目击…",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        } else if (!pageFailed) {
                            Text(
                                "暂无公开目击记录",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    } else {
                        MimiSightingTimeline(days, onOpenSightingsMap)
                    }
                    if (pageFailed) {
                        val retry = if (days.isEmpty()) onRetrySightings
                        else onRequestSightingsMore ?: onRetrySightings
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "目击记录加载失败",
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.error,
                            )
                            retry?.let {
                                TextButton(
                                    onClick = it,
                                    enabled = !retrying,
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) { Text(if (retrying) "重试中…" else "重试加载") }
                            }
                        }
                    }
                    if (loadingPage && days.isNotEmpty()) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 2.dp))
                    }
                    if (hasMore && onRequestSightingsMore != null && !pageFailed) {
                        FilledTonalButton(
                            onClick = onRequestSightingsMore,
                            enabled = !loadingPage && !retrying,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = colors.surfaceContainerHigh,
                                contentColor = colors.primary,
                            ),
                        ) {
                            Text(if (loadingPage) "正在加载…" else "加载更多目击")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MimiSightingTimeline(
    days: List<MimiSightingDay>,
    onOpenSightingsMap: ((MimiSightingsArea) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        days.forEachIndexed { index, day ->
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    Modifier.width(14.dp).fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    if (index < days.lastIndex) {
                        Box(
                            Modifier.width(2.dp).fillMaxHeight().padding(top = 5.dp)
                                .background(colors.outlineVariant),
                        )
                    }
                    Box(
                        Modifier.padding(top = 4.dp).size(10.dp)
                            .background(colors.primary, CircleShape),
                    )
                }
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            mimiSightingDateLabel(day.date),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                        )
                        Text(
                            "${day.rows.size} 个区域",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        day.rows.forEach { row ->
                            MimiSightingAreaButton(row.area, onOpenSightingsMap)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MimiSightingAreaButton(area: MimiSightingsArea, onOpen: ((MimiSightingsArea) -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val modifier = Modifier.heightIn(min = 40.dp).semantics {
        contentDescription = if (onOpen == null) area.label else "在地图中查看${area.label}"
    }
    if (onOpen == null) {
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(10.dp),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .70f)),
        ) {
            Text(
                area.label,
                Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
        }
        return
    }
    Surface(
        onClick = { onOpen(area) },
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
        border = BorderStroke(1.dp, colors.primary.copy(alpha = .28f)),
    ) {
        Text(
            area.label,
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
