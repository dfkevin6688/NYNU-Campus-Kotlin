@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package cn.nynu.campusdemo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.flow.first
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
import org.json.JSONArray
import org.json.JSONObject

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
