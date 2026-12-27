package cn.nynu.campusdemo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.Locale

private const val hotFlameIcon = "M12 22C7.6 22 4.5 18.7 4.5 14.8C4.5 11.4 6.8 9.6 8.3 6.4" +
    "C9.5 8.2 10.3 9.4 11.6 8.6C12 5.6 13.5 3.2 16.5 2.2C15.8 5.4 20 8.4 20 14.2" +
    "C20 18.7 17 22 12 22ZM12 18.8C14 18.8 15.4 17.4 15.4 15.5C15.4 13.6 14 12.6 13.1 11.1" +
    "C12.6 12.6 11.2 13.1 10.6 14.1C10.1 14.9 9.6 15.5 9.6 16.4C9.6 17.8 10.6 18.8 12 18.8Z"

/**
 * 今日热点（只读）。当前原型从随包示例快照读取；接入服务端后改为
 * `GET /v1/hot/topics` + 本地缓存 + 离线兜底，展示层（本文件）不变。
 */
@Composable
internal fun HotSeedDemoPanel(onExit: () -> Unit) {
    val context = LocalContext.current
    var board by remember { mutableStateOf<HotBoard?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { runCatching { loadHotSeed(context) }.getOrNull() }
        board = loaded
        failed = loaded == null
    }
    Surface(Modifier.fillMaxSize().background(CampusServiceBackground()), color = Color.Transparent) {
        when {
            failed -> HotUnavailableScreen(onExit, "暂无可用热点", "热点内容暂时无法加载，请稍后再来看看。")
            board == null -> Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                CampusServiceBar("今日热点", onExit)
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
                }
            }
            else -> HotFlow(board!!, cacheNote = null, onExit = onExit)
        }
    }
}

internal fun loadHotSeed(context: android.content.Context): HotBoard =
    context.assets.open("hot-seed.json").bufferedReader().use { parseHotBoard(it.readText()) }

/**
 * 热点主流程：最新榜 → 详情 / 历史热点 → 历史某期榜单 → 该期详情。
 * [cacheNote] 非空表示当前展示的是离线缓存（带抓取时间提示）。
 * 历史目录当前用示例数据（[previewHistoryEntries]），接服务端后替换为 `/v1/hot/history`。
 */
@Composable
internal fun HotFlow(board: HotBoard, cacheNote: String? = null, onExit: () -> Unit) {
    val historyEntries = remember(board) { previewHistoryEntries(board) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    var snapshotId by rememberSaveable { mutableStateOf<Long?>(null) }
    val snapshotBoard = snapshotId?.let { id -> historyEntries.firstOrNull { it.snapshotId == id }?.board }
    val listBoard = snapshotBoard ?: board
    val selected = detailId?.let { id -> listBoard.items.firstOrNull { it.threadId == id } }
    BackHandler(enabled = selected != null || snapshotBoard != null || historyOpen) {
        when {
            selected != null -> detailId = null
            snapshotBoard != null -> snapshotId = null
            else -> historyOpen = false
        }
    }
    when {
        selected != null -> key(listBoard.snapshotId, selected.threadId) {
            HotDetailScreen(selected, listBoard, isHistory = snapshotBoard != null) { detailId = null }
        }
        snapshotBoard != null -> HotListScreen(
            board = snapshotBoard, cacheNote = null, historyMode = true,
            onBack = { snapshotId = null }, onOpen = { detailId = it.threadId }, onHistory = null,
        )
        historyOpen -> HotHistoryScreen(historyEntries, onBack = { historyOpen = false }, onOpen = { snapshotId = it.snapshotId })
        else -> HotListScreen(
            board = board, cacheNote = cacheNote, historyMode = false,
            onBack = onExit, onOpen = { detailId = it.threadId }, onHistory = { historyOpen = true },
        )
    }
}

@Composable
internal fun HotUnavailableScreen(onBack: () -> Unit, title: String, message: String) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        CampusServiceBar("今日热点", onBack)
        Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Column(
                Modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.size(58.dp).clip(CircleShape).background(colors.surfaceVariant.copy(alpha = .7f)),
                    contentAlignment = Alignment.Center,
                ) { Mark(hotFlameIcon, 28.dp, colors.onSurfaceVariant) }
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                Text(message, fontSize = 13.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun HotListScreen(
    board: HotBoard, cacheNote: String?, historyMode: Boolean,
    onBack: () -> Unit, onOpen: (HotEntry) -> Unit, onHistory: (() -> Unit)?,
    onRefresh: (() -> Unit)? = null, refreshing: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .45f
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        CampusServiceBar(if (historyMode) "历史热点" else "今日热点", onBack) {
            if (onRefresh != null) CampusServiceAction(
                if (refreshing) "刷新中" else "刷新", onRefresh, enabled = !refreshing, icon = "refresh",
            )
            if (onHistory != null) CampusServiceAction("历史", onHistory, icon = Glyph.clock)
        }
        LazyColumn(
            Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (cacheNote != null) item(key = "cache-note") { HotCacheNote(cacheNote) }
            item(key = "hot-hero") { HotHeroCard(board, dark, historyMode) }
            item(key = "hot-heading") {
                Row(Modifier.fillMaxWidth().padding(top = 2.dp, start = 2.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (historyMode) {
                        Text("热榜 TOP ${board.items.size}", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                        Spacer(Modifier.weight(1f))
                        Text("抓取于 ${hotTimeLabel(board.capturedAt, board.updatedAt)}", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    } else {
                        Text(
                            hotEditionTitle(board), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = colors.onSurface,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("TOP ${board.items.size}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
                    }
                }
            }
            itemsIndexed(board.items, key = { _, it -> it.threadId }) { _, item ->
                HotRowCard(item, dark) { onOpen(item) }
            }
            item(key = "hot-foot") {
                Text(
                    if (historyMode) "历史快照 · 内容为抓取时状态 · 原帖可能已变化"
                    else "内容来自校园集市 · 每天上午场、下午场各一期 · 点击条目查看正文与评论",
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    fontSize = 11.sp, lineHeight = 15.sp, textAlign = TextAlign.Center,
                    color = colors.onSurfaceVariant.copy(alpha = .82f),
                )
            }
        }
    }
}

@Composable
private fun HotCacheNote(text: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceVariant.copy(alpha = .65f))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Mark(Glyph.info, 14.dp, colors.onSurfaceVariant)
        Text(text, fontSize = 11.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun HotHeroCard(board: HotBoard, dark: Boolean, historyMode: Boolean) {
    val gradient = if (dark) listOf(Color(0xFF4A2F3A), Color(0xFF5C362E)) else listOf(Color(0xFFFDE4CC), Color(0xFFF8CDA8))
    val titleColor = if (dark) Color(0xFFFFF2E4) else Color(0xFF4B2A1E)
    val muted = if (dark) Color(0xFFFFD8BC).copy(alpha = .78f) else Color(0xFF93614A)
    val accent = if (dark) Color(0xFFFFB86B) else Color(0xFFE0762F)
    val shape = RoundedCornerShape(22.dp)
    val time = hotTimeLabel(board.capturedAt, board.updatedAt)
    Box(Modifier.fillMaxWidth().clip(shape).background(Brush.linearGradient(gradient))) {
        Canvas(Modifier.matchParentSize()) {
            drawCircle(Color.White.copy(alpha = if (dark) .05f else .32f), size.minDimension * .46f,
                Offset(size.width * .92f, -size.height * .12f))
            drawCircle(accent.copy(alpha = if (dark) .14f else .18f), size.minDimension * .32f,
                Offset(size.width * .76f, size.height * .98f))
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    if (historyMode) "历史快照 · 内容为抓取时状态" else "24H HOT · 校园集市",
                    color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = .6.sp,
                )
                Text(
                    if (historyMode) "${hotDateLabel(board.date)} · ${hotSlotLabel(board.slot)}"
                    else "南师人现在都在聊什么",
                    color = titleColor, fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold,
                )
                Text(
                    if (historyMode) "抓取于 $time · 点击条目查看当时的正文与评论"
                    else "每天上午场、下午场各一期 · 更新于 ${hotDateLabel(board.date)} $time",
                    color = muted, fontSize = 11.5.sp, lineHeight = 15.sp,
                )
            }
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(accent.copy(alpha = if (dark) .22f else .16f)),
                contentAlignment = Alignment.Center,
            ) { Mark(if (historyMode) Glyph.clock else hotFlameIcon, 26.dp, accent) }
        }
    }
}

@Composable
private fun HotRowCard(item: HotEntry, dark: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = colors.surface, contentColor = colors.onSurface,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
            HotRankBadge(item.rank)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    item.title, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    HotTag(item.cate, hotCategoryColor(item.cate, dark))
                    Text("热度 ${item.hotText}", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = hotHeatColor(dark))
                    Text("·", fontSize = 11.5.sp, color = colors.onSurfaceVariant.copy(alpha = .6f))
                    Text("${item.commentsCount} 评论", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                }
            }
            if (item.thumb.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(colors.surfaceVariant)) {
                    HotRemoteImage(hotCdnUrl(item.thumb, "@!sm_w200_h200"), Modifier.fillMaxSize(), ContentScale.Crop, dark)
                }
            }
        }
    }
}

@Composable
private fun HotRankBadge(rank: Int) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .45f
    val (bg, fg) = when (rank) {
        1 -> (if (dark) Color(0xFFFFB454) else Color(0xFFF59A2E)) to Color(0xFF44210C)
        2 -> (if (dark) Color(0xFFB9C8DA) else Color(0xFF9AAEC6)) to Color(0xFF1E2D3D)
        3 -> (if (dark) Color(0xFFE7A07C) else Color(0xFFD98C62)) to Color(0xFF41200F)
        else -> colors.surfaceVariant to colors.onSurfaceVariant
    }
    Box(
        Modifier.size(width = 28.dp, height = 25.dp).clip(RoundedCornerShape(8.dp)).background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (rank in 1..99) rank.toString().padStart(2, '0') else rank.toString(),
            color = fg, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold,
        )
    }
}

@Composable
private fun HotTag(text: String, color: Color) {
    if (text.isBlank()) return
    Text(
        text,
        Modifier.clip(RoundedCornerShape(5.dp)).background(color.copy(alpha = .14f)).padding(horizontal = 5.dp, vertical = 1.dp),
        color = color, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1,
    )
}

private fun hotCategoryColor(cate: String, dark: Boolean): Color {
    val palette = if (dark) listOf(
        Color(0xFFF4A261), Color(0xFF8ECAE6), Color(0xFFB7A6F5), Color(0xFF86D3B8), Color(0xFFF28C9E),
    ) else listOf(
        Color(0xFFC96A2E), Color(0xFF3E7FA6), Color(0xFF6D5BC4), Color(0xFF3E8E75), Color(0xFFC25A70),
    )
    return palette[(cate.hashCode() and 0x7fffffff) % palette.size]
}

private fun hotHeatColor(dark: Boolean) = if (dark) Color(0xFFFFB066) else Color(0xFFDD6B24)

// ---------------------------------------------------------------------------
// 历史热点页

@Composable
internal fun HotHistoryScreen(
    entries: List<HotHistoryEntry>, onBack: () -> Unit, onOpen: (HotHistoryEntry) -> Unit,
    loading: Boolean = false, failed: Boolean = false, hasMore: Boolean = false,
    loadingMore: Boolean = false, onLoadMore: (() -> Unit)? = null, onRetry: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .45f
    val today = entries.maxOfOrNull { it.date } ?: LocalDate.now().toString()
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        CampusServiceBar("历史热点", onBack)
        if (loading && entries.isEmpty()) {
            Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
            }
            return@Column
        }
        if (failed && entries.isEmpty()) {
            Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("历史热点暂时无法加载", fontSize = 14.sp, color = colors.onSurfaceVariant)
                    if (onRetry != null) TextButton(onClick = onRetry) { Text("重试") }
                }
            }
            return@Column
        }
        LazyColumn(
            Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "history-intro") {
                Text("每天上午场、下午场各一期 · 点任意一期查看当时的榜单与帖子", Modifier.padding(start = 2.dp, top = 2.dp, bottom = 2.dp),
                    fontSize = 12.sp, color = colors.onSurfaceVariant)
            }
            entries.groupBy { it.date }.forEach { (date, list) ->
                item(key = "history-date-$date") { HistoryDateHeader(date, today) }
                items(list, key = { "history-snap-${it.snapshotId}" }) { entry ->
                    HistoryEditionCard(entry, dark) { onOpen(entry) }
                }
            }
            if (entries.isEmpty()) {
                item(key = "history-empty") {
                    Text("暂时还没有历史热点", Modifier.fillMaxWidth().padding(vertical = 26.dp),
                        fontSize = 13.sp, textAlign = TextAlign.Center, color = colors.onSurfaceVariant)
                }
            }
            if (hasMore && onLoadMore != null) {
                item(key = "history-more") {
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.Center) {
                        if (loadingMore) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else TextButton(onClick = onLoadMore) { Text("加载更多") }
                    }
                }
            }
            item(key = "history-foot") {
                Text("每天最多上午场、下午场两期 · 内容为抓取时状态", Modifier.fillMaxWidth().padding(top = 2.dp),
                    fontSize = 11.sp, textAlign = TextAlign.Center, color = colors.onSurfaceVariant.copy(alpha = .82f))
            }
        }
    }
}

private fun historyDayLabel(date: String, today: String): String {
    val label = hotDateLabel(date)
    return try {
        val d = LocalDate.parse(date); val t = LocalDate.parse(today)
        when {
            d == t -> "今天 · $label"
            d == t.minusDays(1) -> "昨天 · $label"
            else -> label
        }
    } catch (_: Exception) { label }
}

@Composable
private fun HistoryDateHeader(date: String, today: String) {
    Text(
        historyDayLabel(date, today),
        Modifier.padding(start = 3.dp, top = 8.dp, bottom = 1.dp),
        fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun HistoryEditionCard(entry: HotHistoryEntry, dark: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = if (entry.slot.lowercase() == "morning") {
        if (dark) Color(0xFFFFC978) else Color(0xFFD9861F)
    } else hotHeatColor(dark)
    Surface(
        onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = colors.surface, contentColor = colors.onSurface,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.width(52.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(hotSlotLabel(entry.slot), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = accent, maxLines = 1)
                Text(hotTimeLabel(entry.capturedAt, ""), fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, color = colors.onSurface)
            }
            Box(Modifier.width(1.dp).height(52.dp).background(colors.outlineVariant.copy(alpha = .55f)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                entry.top.take(3).forEach { top ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            top.rank.toString(), fontSize = 11.sp, fontWeight = FontWeight.ExtraBold,
                            color = if (top.rank <= 3) accent else colors.onSurfaceVariant,
                            modifier = Modifier.width(11.dp),
                        )
                        Text(
                            top.title, fontSize = 13.sp, lineHeight = 17.sp, color = colors.onSurface,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Mark(Glyph.arrow, 15.dp, colors.onSurfaceVariant.copy(alpha = .7f))
        }
    }
}

// ---------------------------------------------------------------------------
// 热点详情页（支持抓取降级 / 摘要范围 / 历史快照）

@Composable
internal fun HotDetailScreen(item: HotEntry, board: HotBoard, isHistory: Boolean, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .45f
    val summaryMode = board.contentScope == "summary"
    var showOriginalDialog by rememberSaveable { mutableStateOf(false) }
    if (showOriginalDialog) {
        HotOriginalPostDialog(
            shortUrl = item.shortUrl,
            onDismiss = { showOriginalDialog = false },
        )
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        CampusServiceBar("热点详情", onBack)
        LazyColumn(
            Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "article") { HotArticleCard(item, dark, isHistory, summaryMode) { showOriginalDialog = true } }
            if (summaryMode) {
                item(key = "summary-note") {
                    HotNoticeCard(
                        title = "仅展示榜单摘要",
                        body = "当前内容范围为摘要模式，完整正文、图片与评论请点击上方「去微信查看」。",
                        dark = dark,
                    )
                }
            } else {
                item(key = "comments-head") {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp, start = 2.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("全部评论", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                        if (item.commentsStatus != "failed") {
                            Spacer(Modifier.width(6.dp))
                            Text(item.commentTotal.toString(), fontSize = 13.sp, color = colors.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            Text("共 ${item.commentTotal} 条", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        }
                    }
                }
                when {
                    item.commentsStatus == "failed" -> item(key = "comments-failed") {
                        HotNoticeCard(
                            title = "本期评论暂未同步",
                            body = "评论未能获取，可点击上方「去微信查看」查看实时评论。",
                            dark = dark,
                        )
                    }
                    item.comments.isEmpty() -> item(key = "comments-empty") {
                        Text(
                            if (item.commentTotal == 0) "还没有评论" else "暂时没有可展示的评论",
                            Modifier.fillMaxWidth().padding(vertical = 18.dp),
                            color = colors.onSurfaceVariant, fontSize = 13.sp, textAlign = TextAlign.Center,
                        )
                    }
                    else -> {
                        val accent = hotHeatColor(dark)
                        item(key = "comments-card") { HotCommentsCard(item.comments, dark, accent) }
                        val collected = item.collectedComments
                        if (collected < item.commentTotal) {
                            item(key = "comments-note") {
                                Text(
                                    "本快照收录 $collected 条（共 ${item.commentTotal} 条）",
                                    Modifier.fillMaxWidth().padding(top = 1.dp),
                                    fontSize = 11.sp, textAlign = TextAlign.Center,
                                    color = colors.onSurfaceVariant.copy(alpha = .82f),
                                )
                            }
                        }
                    }
                }
            }
            item(key = "hot-foot") {
                Text(
                    if (isHistory) "历史快照 · 内容为抓取时状态，原帖可能已变化"
                    else if (summaryMode) "摘要模式 · 内容来自校园集市"
                    else "内容来自校园集市 · 关注南师新鲜事",
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    fontSize = 11.5.sp, textAlign = TextAlign.Center, color = colors.onSurfaceVariant.copy(alpha = .82f),
                )
            }
        }
    }
}

@Composable
private fun HotNoticeCard(title: String, body: String, dark: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceVariant.copy(alpha = if (dark) .55f else .65f))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.Top,
    ) {
        Mark(Glyph.info, 16.dp, colors.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Text(body, fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun HotArticleCard(item: HotEntry, dark: Boolean, isHistory: Boolean, summaryMode: Boolean, onOriginal: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val detailMissing = item.detailIncomplete || item.detailStatus == "failed"
    CampusServiceCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HotTag(item.cate, hotCategoryColor(item.cate, dark))
            if (isHistory) HotTag("历史快照", hotHeatColor(dark))
            if (item.rank > 0) Text("24 小时热榜 #${item.rank}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        }
        Text(item.title, fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            HotAvatar(item.authorAvatar, item.nickname, 34.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.nickname.ifBlank { "匿名同学" }, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (item.authorLevel.isNotBlank()) HotTag(item.authorLevel, colors.onSurfaceVariant)
                }
                Text("${item.detailPostTime} · 浏览 ${compactCount(item.detailViews)}",
                    fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = .55f)))
        when {
            summaryMode -> {
                Text(item.excerpt.ifBlank { "（暂无摘要）" }, fontSize = 15.5.sp, lineHeight = 25.sp, color = colors.onSurface)
                Text("仅展示榜单摘要 · 完整内容请去微信查看", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            }
            detailMissing -> {
                Text(item.excerpt.ifBlank { "（暂无摘要）" }, fontSize = 15.5.sp, lineHeight = 25.sp, color = colors.onSurface)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceVariant.copy(alpha = .65f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.Top,
                ) {
                    Mark(Glyph.info, 15.dp, colors.onSurfaceVariant)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("详情暂未获取", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                        Text("正文与图片未同步，可点击下方「去微信查看」查看完整内容。",
                            fontSize = 11.5.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
            else -> {
                if (item.content.isNotBlank()) {
                    Text(item.content, fontSize = 15.5.sp, lineHeight = 25.sp, color = colors.onSurface)
                }
                if (item.images.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item.images.forEach { path -> HotDetailImage(path) }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            HotMetric(Glyph.chart, "浏览 ${compactCount(item.detailViews)}")
            HotMetric(hotFlameIcon, "点赞 ${compactCount(item.detailLikes)}")
            if (!summaryMode && !detailMissing) HotMetric(Glyph.tasks, "评论 ${compactCount(item.commentTotal)}")
        }
        if (item.shortUrl.startsWith("https://")) {
            TextButton(
                onClick = onOriginal,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            ) { Text("去微信查看", fontSize = 12.5.sp) }
        }
    }
}

/**
 * 「去微信查看」弹窗（原「查看原帖」）。
 * 真机实测（华为 Android 12 / 微信 8.0.79）：
 * - 第三方小程序的明文 URL Scheme（weixin://dl/business/?appid=wx3921ddb0258ff14f...，带不带 path 均试过）
 *   会被系统先弹「微信 / 微信分身」选择框，选定主微信后只落到 WXCustomSchemeEntryActivity → MMWebViewUI，
 *   页面提示「对不起，当前页面无法访问」；该能力需校园集市在小程序后台开启「明文 URL Scheme」，我们无法代为开启。
 * - 原帖 H5 在普通浏览器会跳到「微信打开」引导页。
 * 因此改为：弹窗给出三步引导（点「去微信查看」复制链接并打开微信 → 粘贴到聊天框发送 → 点击链接进入小程序）。
 */
@Composable
private fun HotOriginalPostDialog(shortUrl: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("去微信查看", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "原帖在「校园集市」微信小程序内，微信暂不支持从本应用直接打开，需要借微信聊天框中转：\n\n" +
                    "1. 点「去微信查看」：自动复制原帖链接并打开微信；\n" +
                    "2. 在微信里打开「文件传输助手」或任意聊天，把复制的内容粘贴到聊天框并发送；\n" +
                    "3. 点击发出去的链接，即可进入小程序查看原帖。",
                fontSize = 13.5.sp, lineHeight = 21.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = {
                val copied = copyHotPostLink(context, shortUrl)
                if (!copied) {
                    Toast.makeText(context, "复制失败，请稍后重试", Toast.LENGTH_SHORT).show()
                } else {
                    val wechatOpened = openWeChatApp(context)
                    Toast.makeText(
                        context,
                        if (wechatOpened) "已复制链接并打开微信，请粘贴到聊天框发送后点击"
                        else "已复制链接，请打开微信粘贴到聊天框发送后点击",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                onDismiss()
            }) { Text("去微信查看") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun copyHotPostLink(context: Context, url: String): Boolean = runCatching {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    manager.setPrimaryClip(ClipData.newPlainText("校园集市原帖", url))
}.isSuccess

private fun openWeChatApp(context: Context): Boolean = runCatching {
    // 需 AndroidManifest <queries> 声明 com.tencent.mm，否则 Android 11+ 下 getLaunchIntentForPackage 返回 null。
    val launch = context.packageManager.getLaunchIntentForPackage("com.tencent.mm")
        ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage("com.tencent.mm")
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(launch)
    true
}.getOrDefault(false)


@Composable
private fun HotMetric(icon: String, text: String) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Mark(icon, 15.dp, colors.onSurfaceVariant)
        Text(text, fontSize = 12.sp, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun HotDetailImage(path: String) {
    val colors = MaterialTheme.colorScheme
    val bitmap by produceHotBitmap(hotCdnUrl(path, "@!sm_w800_h800"))
    val ratio = bitmap?.let { (it.width.toFloat() / it.height.coerceAtLeast(1)).coerceIn(.45f, 2.4f) } ?: (4f / 3f)
    Box(
        Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(14.dp)).background(colors.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap!!, contentDescription = "帖子图片", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = colors.onSurfaceVariant.copy(alpha = .7f))
        }
    }
}

/** 评论区合并为一张卡片、楼与楼之间只用细分隔线，尽量把纵向空间留给内容。 */
@Composable
private fun HotCommentsCard(comments: List<HotComment>, dark: Boolean, accent: Color) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape)) {
        comments.forEachIndexed { index, comment ->
            if (index > 0) {
                Box(Modifier.fillMaxWidth().padding(start = 52.dp, end = 12.dp).height(1.dp)
                    .background(colors.outlineVariant.copy(alpha = .45f)))
            }
            HotCommentRow(comment, dark, accent)
        }
    }
}

@Composable
private fun HotCommentRow(comment: HotComment, dark: Boolean, accent: Color) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top,
    ) {
        HotAvatar(comment.avatar, comment.nickname, 32.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(comment.nickname.ifBlank { "匿名同学" }, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (comment.isAuthor) HotTag("楼主", accent)
            }
            Text(comment.content, fontSize = 14.sp, lineHeight = 20.sp, color = colors.onSurface)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(comment.time, fontSize = 11.sp, color = colors.onSurfaceVariant)
                if (comment.likes > 0) Text("赞 ${comment.likes}", fontSize = 11.sp, color = colors.onSurfaceVariant)
            }
            if (comment.replies.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 2.dp).clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceVariant.copy(alpha = if (dark) .5f else .6f))
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    comment.replies.forEach { reply -> HotReplyRow(reply, accent) }
                }
            }
        }
    }
}

@Composable
private fun HotReplyRow(reply: HotReply, accent: Color) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
        HotAvatar(reply.avatar, reply.nickname, 20.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(reply.nickname.ifBlank { "匿名同学" }, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (reply.isAuthor) HotTag("楼主", accent)
                if (reply.replyTo.isNotBlank()) {
                    Text("回复 ${reply.replyTo}", fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(reply.content, fontSize = 13.sp, lineHeight = 18.sp, color = colors.onSurface)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(reply.time, fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                if (reply.likes > 0) Text("赞 ${reply.likes}", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun HotAvatar(url: String, name: String, size: Dp) {
    // 校园集市头像为协议相对地址（//b1.cdn.zanao.com/...），需补全 https 才能加载真实头像；失败时才回退首字底色。
    val bitmap by produceHotBitmap(hotAbsoluteUrl(url))
    Box(
        Modifier.size(size).clip(CircleShape).background(Brush.linearGradient(listOf(Color(0xFFF2A65A), Color(0xFFE27D5F)))),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap!!, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(name.trim().take(1).ifBlank { "匿" }, color = Color.White,
                fontSize = (size.value * .42f).sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun HotRemoteImage(url: String, modifier: Modifier, scale: ContentScale, dark: Boolean) {
    val bitmap by produceHotBitmap(url)
    if (bitmap != null) {
        Image(bitmap!!, contentDescription = null, modifier = modifier, contentScale = scale)
    } else {
        Box(modifier.background(if (dark) Color(0xFF213B56) else Color(0xFFE3EDF7)))
    }
}

@Composable
private fun produceHotBitmap(url: String): State<ImageBitmap?> =
    produceState<ImageBitmap?>(initialValue = if (url.isBlank()) null else HotImageCache.cached(url), url) {
        if (url.isNotBlank() && value == null) value = HotImageCache.load(url)
    }

private object HotImageCache {
    private val cache = object : LruCache<String, ImageBitmap>(14 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun cached(url: String): ImageBitmap? = cache.get(url)

    suspend fun load(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
        cache.get(url)?.let { return@withContext it }
        var connection: HttpURLConnection? = null
        runCatching {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 15000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                setRequestProperty("Accept", "image/*,*/*;q=0.8")
            }
            val bytes = connection!!.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1080) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
        }.getOrNull()?.also { cache.put(url, it) }.also { runCatching { connection?.disconnect() } }
    }
}

private fun compactCount(value: Int): String = when {
    value >= 10000 -> String.format(Locale.US, "%.1fW", value / 10000.0).replace(".0W", "W")
    else -> value.toString()
}
