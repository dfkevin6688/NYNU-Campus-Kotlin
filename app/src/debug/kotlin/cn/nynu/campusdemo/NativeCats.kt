package cn.nynu.campusdemo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

private const val mimiSearchGlyph = "M10.5 3.5A7 7 0 1 0 10.5 17.5A7 7 0 1 0 10.5 3.5M16 16L21 21"
private const val mimiClearGlyph = "M6 6L18 18M18 6L6 18"
private const val mimiRefreshGlyph = "M17 1L21 5L17 9M3 11V9A4 4 0 0 1 7 5H21M7 23L3 19L7 15M21 13V15A4 4 0 0 1 17 19H3"

private val mimiStatusLabels = mapOf(
    "campus" to "在校",
    "adopted" to "已领养",
    "missing" to "失踪",
    "deceased" to "已离世",
    "pending" to "待确认",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeCats(
    data: JSONObject?,
    album: PublicAlbum?,
    action: (String) -> Unit,
    openAlbum: (String) -> Unit,
    requestPage: (String, String?, String?) -> Unit,
    openFullPhoto: (NativePhotoGesture) -> Boolean,
    browse: suspend (PublicAlbumSelection, String) -> androidx.compose.ui.graphics.ImageBitmap?,
    coldRows: List<CatSummary>? = null,
    deferredActions: Boolean = false,
    starting: Boolean = false,
    confirmedFollows: Set<String>? = null,
    onBack: (() -> Unit)? = null,
    onRefreshLocal: (() -> Unit)? = null,
    onOpenComplete: (() -> Unit)? = null,
    viewerActions: MimiViewerActions? = null,
    refreshing: Boolean = false,
) {
    var lastRows by remember { mutableStateOf(emptyList<CatSummary>()) }
    val liveRows = remember(data, confirmedFollows) {
        data?.takeIf { it.optBoolean("list") }?.let { readCatList(it, confirmedFollows) }
    }
    LaunchedEffect(liveRows) { if (liveRows != null) lastRows = liveRows }
    val rows = liveRows ?: coldRows ?: lastRows
    val directoryAvailable = liveRows != null || rows.isNotEmpty()
    val actionsReady = !starting && (liveRows != null || deferredActions)
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("campus") }
    val grid = rememberLazyGridState()
    var picking by remember { mutableStateOf(false) }

    val page = data?.optJSONObject("catPage")
    if (page != null) {
        key(page.optString("kind"), page.optString("album").ifBlank { page.optString("title") }) {
            val visit = page.optString("visit").takeIf(::validPublicAlbumVisit)
            val currentAlbum = album?.takeIf { it.matchesPage(page.optString("album"), visit) }
            CatServicePage(
                page,
                currentAlbum,
                action,
                requestPage,
                openFullPhoto,
                browse,
                onBack = onBack,
                onRefreshLocal = onRefreshLocal,
                onOpenComplete = onOpenComplete,
                viewerActions = viewerActions,
                refreshing = refreshing,
            )
        }
        return
    }

    val campusCount = remember(rows) { rows.count { it.status.equals("campus", ignoreCase = true) } }
    val filters = listOf(
        "campus" to "在校",
        "followed" to "关注",
        "all" to "全部",
        "adopted" to "已领养",
        "missing" to "失踪",
        "pending" to "待确认",
    )
    // A restored screen may still refer to a retired filter.
    val activeFilter = filters.firstOrNull { it.first == filter }?.first ?: "campus"
    val cats = remember(rows, activeFilter, query) { selectCats(rows, activeFilter, query) }
    val colors = MaterialTheme.colorScheme

    Column(
        Modifier
            .fillMaxSize()
            .background(CampusServiceBackground())
            .safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (onBack != null) {
            CampusServiceBar("南师咪咪", onBack, Modifier.widthIn(max = 880.dp).fillMaxWidth()) {
                // Same anchored overflow pattern as the timetable: a rounded bordered menu with
                // icon + label rows, anchored to the top-right button instead of a bare list.
                CampusAnchoredOverflow("更多") { close ->
                    Column(Modifier.widthIn(min = 184.dp).width(IntrinsicSize.Max).padding(horizontal = 6.dp)) {
                        if (onRefreshLocal != null) {
                            MimiAction(if (refreshing) "刷新中…" else "刷新", mimiRefreshGlyph,
                                enabled = !refreshing) { close(); picking = false; onRefreshLocal() }
                        }
                        MimiAction("更多说明", Glyph.book, enabled = actionsReady) {
                            close(); picking = false; action("more")
                        }
                        if (onOpenComplete != null) {
                            HorizontalDivider(Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                color = colors.primary.copy(.12f))
                            MimiAction("完整功能", Glyph.tasks) {
                                close(); picking = false; onOpenComplete()
                            }
                        }
                    }
                }
            }
        } else {
            Row(
                Modifier
                    .widthIn(max = 880.dp)
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CampusServiceAction("更多说明", { picking = false; action("more") }, enabled = actionsReady)
                onRefreshLocal?.let { refresh ->
                    CampusServiceAction(if (refreshing) "刷新中…" else "刷新", { picking = false; refresh() },
                        enabled = !refreshing, icon = "refresh")
                }
                onOpenComplete?.let { openComplete ->
                    CampusServiceAction("完整功能", { picking = false; openComplete() })
                }
            }
        }



        if (refreshing) {
            LinearProgressIndicator(Modifier.widthIn(max = 880.dp).fillMaxWidth()
                .padding(horizontal = 16.dp).semantics { contentDescription = "正在刷新咪咪" })
        }
        BoxWithConstraints(Modifier.widthIn(max = 880.dp).fillMaxWidth().weight(1f)) {
            val columns = when {
                maxWidth >= 840.dp -> 6
                maxWidth >= 720.dp -> 5
                maxWidth >= 600.dp -> 4
                else -> 3
            }
            // All columns share one portrait track; distributing remaining pixels must not change its height.
            val portraitTrack = ((maxWidth - 32.dp - (10 * (columns - 1)).dp) / columns).coerceAtLeast(1.dp)
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = grid,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "mimi-hero", span = { GridItemSpan(maxLineSpan) }) {
                    MimiHeroCard(
                        campusCount = campusCount.takeIf { directoryAvailable },
                        totalCount = rows.size.takeIf { directoryAvailable },
                        picking = picking,
                        actionsReady = actionsReady,
                        onToggleUpload = {
                            picking = !picking
                            if (picking) {
                                filter = "all"
                                query = ""
                            }
                        },
                    )
                }

                item(key = "mimi-tools", span = { GridItemSpan(maxLineSpan) }) {
                    MimiTools(actionsReady) { route ->
                        picking = false
                        action(route)
                    }
                }

                if (picking) {
                    item(key = "mimi-picking-hint", span = { GridItemSpan(maxLineSpan) }) {
                        val shape = RoundedCornerShape(16.dp)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .background(colors.surface)
                                .border(1.dp, colors.primary.copy(alpha = 0.35f), shape)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Mark(Glyph.cats, 18.dp, colors.primary)
                            Text(
                                "选择猫咪进入档案，再点「上传照片」",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurface,
                            )
                        }
                    }
                }

                item(key = "mimi-search", span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it.take(100) },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(
                                "搜索名称、别名、标签",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.surface,
                            unfocusedContainerColor = colors.surfaceContainerLow,
                            unfocusedBorderColor = colors.primary.copy(alpha = 0.18f),
                            focusedBorderColor = colors.primary,
                        ),
                        textStyle = MaterialTheme.typography.bodyLarge,
                        leadingIcon = { Mark(mimiSearchGlyph, 19.dp, colors.onSurfaceVariant) },
                        trailingIcon = if (query.isEmpty()) null else {
                            {
                                IconButton(
                                    onClick = { query = "" },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .semantics { contentDescription = "清空搜索内容" },
                                ) {
                                    Mark(mimiClearGlyph, 16.dp, colors.onSurfaceVariant)
                                }
                            }
                        },
                    )
                }

                item(key = "mimi-filters", span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        filters.forEach { (key, label) ->
                            val selected = activeFilter == key
                            val pillShape = RoundedCornerShape(16.dp)
                            Surface(
                                onClick = { filter = key },
                                shape = pillShape,
                                color = if (selected) colors.primary else colors.primaryContainer.copy(alpha = .5f),
                                contentColor = if (selected) colors.onPrimary else colors.onSurface,
                                modifier = Modifier.heightIn(min = 36.dp),
                            ) {
                                Box(
                                    Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                if (cats.isEmpty()) {
                    item(key = "mimi-empty", span = { GridItemSpan(maxLineSpan) }) {
                        CampusServiceCard(Modifier.padding(vertical = 18.dp)) {
                            Column(
                                Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Mark(Glyph.cats, 32.dp, colors.onSurfaceVariant)
                                Text(
                                    if (directoryAvailable) "暂无符合条件的猫咪" else "档案还未同步，可在右上角刷新",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    items(cats, key = { it.id }) { cat ->
                        CatCard(cat, portraitTrack, enabled = actionsReady || starting) {
                            picking = false
                            openAlbum(cat.id)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MimiAction(
    label: String,
    icon: String,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ink = colors.primary.copy(alpha = if (enabled) 1f else .45f)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(15.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = action)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(Modifier.size(30.dp).background(colors.primary.copy(.09f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center) {
            Mark(icon, 18.dp, ink)
        }
        Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
            color = colors.onSurface.copy(alpha = if (enabled) 1f else .45f))
    }
}

@Composable
private fun MimiHeroCard(
    campusCount: Int?,
    totalCount: Int?,
    picking: Boolean,
    actionsReady: Boolean,
    onToggleUpload: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 350.dp || LocalDensity.current.fontScale > 1.15f
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!compact) MimiHeroIllustration(isSystemInDarkTheme(), Modifier.width(78.dp).height(56.dp))
            Column(Modifier.weight(1f)) {
                Text(campusCount?.let { "在校 $it 只" } ?: "校园猫咪档案", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, color = colors.onSurface)
                Text(totalCount?.let { "共 $it 份档案" } ?: "等待目录同步", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            Button(
                onClick = onToggleUpload, enabled = actionsReady,
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 9.dp),
            ) {
                Mark(if (picking) mimiClearGlyph else "M12 4V20M4 12H20", 16.dp)
                Spacer(Modifier.width(4.dp))
                Text(if (picking) "取消选猫" else "投稿照片")
            }
        }
    }
}

@Composable
private fun MimiTools(enabled: Boolean, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min)
            .background(colors.surfaceContainerLow.copy(.82f), RoundedCornerShape(18.dp)),
    ) {
        for ((route, icon, title) in listOf(
            Triple("ranking", Glyph.chart, "人气榜"),
            Triple("review", Glyph.tasks, "公审"),
            Triple("mine", Glyph.user, "我的投稿"),
        )) {
            Row(
                Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(enabled = enabled, role = Role.Button) { open(route) }
                    .padding(vertical = 7.dp, horizontal = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Mark(icon, 17.dp, if (enabled) colors.primary else colors.onSurfaceVariant)
                Text(title, style = MaterialTheme.typography.labelMedium,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MimiHeroIllustration(dark: Boolean, modifier: Modifier) {
    val brick = if (dark) Color(0xFF7B9BB6) else Color(0xFF9FBDD6)
    val roof = if (dark) Color(0xFF53799B) else Color(0xFF5D8DB7)
    val trees = if (dark) Color(0xFF53958E) else Color(0xFF94C6B3)
    val grass = if (dark) Color(0xFF6BA68D) else Color(0xFF9ABB87)
    val glass = if (dark) Color(0xFFC2E4ED) else Color(0xFFF8FCFF)
    val ginger = if (dark) Color(0xFFCB9169) else Color(0xFFE6A777)
    val shadow = if (dark) Color(0xFF9F634F) else Color(0xFFB97451)
    val cream = if (dark) Color(0xFFF0C595) else Color(0xFFFFE4BD)
    val ink = Color(0xFF6E4339)

    Canvas(modifier) {
        val wide = 136f
        val high = 96f
        val ratio = minOf(size.width / wide, size.height / high)
        withTransform({
            translate((size.width - wide * ratio) / 2f, (size.height - high * ratio) / 2f)
            scale(ratio, ratio, Offset.Zero)
        }) {
            drawOval(grass.copy(alpha = 0.28f), Offset(6f, 64f), Size(124f, 24f))
            drawOval(grass.copy(alpha = 0.34f), Offset(22f, 74f), Size(98f, 12f))
            // 远景建筑剪影
            heroBuilding(14f, 28f, 34f, 40f, lerp(brick, glass, 0.14f), roof, glass)
            heroBuilding(46f, 18f, 46f, 50f, brick, roof, glass)
            heroBuilding(90f, 34f, 30f, 34f, lerp(brick, trees, 0.22f), roof, glass)
            for ((tx, ty) in listOf(10f to 62f, 124f to 60f)) {
                drawLine(roof.copy(alpha = 0.65f), Offset(tx, ty), Offset(tx, ty + 10f), 1.6f, StrokeCap.Round)
                drawCircle(trees, 6f, Offset(tx, ty))
                drawCircle(trees.copy(alpha = 0.68f), 4f, Offset(tx - 3f, ty + 2f))
            }
            // 草地前景小猫（右下方）
            withTransform({
                translate(36f, 28f)
                scale(0.88f, 0.88f, Offset.Zero)
            }) {
                drawPath(
                    Path().apply {
                        moveTo(70f, 48f)
                        cubicTo(98f, 47f, 96f, 29f, 89f, 33f)
                        cubicTo(84f, 34f, 88f, 42f, 75f, 42f)
                    },
                    ginger,
                    style = Stroke(5f, cap = StrokeCap.Round),
                )
                drawOval(ginger, Offset(37f, 32f), Size(45f, 24f))
                drawOval(shadow.copy(alpha = 0.52f), Offset(38f, 49f), Size(38f, 7f))
                heroPolygon(ginger, 19f, 40f, 18f, 25f, 27f, 31f, 36f, 30f, 46f, 24f, 46f, 41f)
                heroPolygon(shadow, 20f, 33f, 20f, 28f, 25f, 32f)
                heroPolygon(shadow, 40f, 32f, 44f, 28f, 44f, 34f)
                drawOval(ginger, Offset(18f, 31f), Size(31f, 23f))
                drawOval(cream, Offset(23f, 43f), Size(21f, 11f))
                drawOval(cream, Offset(41f, 51f), Size(18f, 5f))
                drawPath(
                    Path().apply {
                        moveTo(23f, 40f)
                        quadraticTo(26f, 42f, 29f, 40f)
                        moveTo(37f, 40f)
                        quadraticTo(40f, 42f, 43f, 40f)
                    },
                    ink,
                    style = Stroke(1.3f, cap = StrokeCap.Round),
                )
                heroPolygon(ink, 31.2f, 44f, 35f, 44f, 33f, 46f)
                drawLine(shadow, Offset(32f, 32.5f), Offset(32f, 36f), 1.4f, StrokeCap.Round)
                drawLine(shadow, Offset(36f, 33f), Offset(35.7f, 36f), 1.4f, StrokeCap.Round)
            }
        }
    }
}

private fun DrawScope.heroBuilding(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    wall: Color,
    roof: Color,
    windowColor: Color,
) {
    drawRoundRect(wall, Offset(x, y), Size(w, h), CornerRadius(2f))
    heroPolygon(roof, x - 2f, y + 1f, x + 4f, y - 5f, x + w + 4f, y - 5f, x + w + 1f, y + 1f)
    val cols = 3
    val floors = 2
    val cellW = (w - 8f) / cols
    for (floor in 0 until floors) {
        for (col in 0 until cols) {
            drawRoundRect(
                windowColor.copy(alpha = 0.85f),
                Offset(x + 5f + col * cellW, y + 7f + floor * 10f),
                Size(4.5f, 5f),
                CornerRadius(1f),
            )
        }
    }
}

private fun DrawScope.heroPolygon(color: Color, vararg points: Float) {
    drawPath(
        Path().apply {
            moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
            close()
        },
        color,
    )
}

@Composable
private fun CatCard(cat: CatSummary, portraitTrack: Dp, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(17.dp)
    val statusBadge = catStatusLabel(cat.status)
    val dark = colors.surface.luminance() < .45f
    val palette = listOf(CampusDirectoryTint.Sky, CampusDirectoryTint.Apricot,
        CampusDirectoryTint.Mint, CampusDirectoryTint.Violet)
    val tint = palette[cat.id.hashCode().mod(palette.size)]
    val paper = lerp(tint.back(dark), colors.surface, .32f)
    val portraitHeight = portraitTrack * .77f
    val portrait = cat.photoKey.startsWith("cats/portraits/")
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(Brush.verticalGradient(listOf(paper, lerp(paper, colors.surface, .58f))))
            .border(1.dp, tint.ink(dark).copy(.09f), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { if (statusBadge.isNotBlank()) stateDescription = statusBadge },
    ) {
        Box(Modifier.fillMaxWidth().height(portraitHeight), contentAlignment = Alignment.Center) {
            Box(Modifier.size((portraitHeight - 8.dp).coerceAtLeast(1.dp))
                .border(1.dp, colors.surface.copy(.9f), CircleShape).padding(1.dp).clip(CircleShape)
                .background(lerp(colors.surfaceVariant, paper, .4f)), contentAlignment = Alignment.Center) {
                if (cat.photoKey.isNotBlank()) {
                    val image = Modifier.fillMaxSize()
                    // Only pre-masked bundled portraits need compensation for their baked-in margin.
                    CatImage(cat.photoKey, if (portrait) image.scale(1.09f) else image)
                } else {
                    Mark(Glyph.cats, 32.dp, tint.ink(dark))
                }
            }

            if (cat.added > 0) {
                Text(
                    "+${cat.added}",
                    modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
                        .background(colors.primary, CircleShape)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = colors.onPrimary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (cat.followed) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp)
                        .background(Color(0xFF193954), CircleShape)
                        .semantics { contentDescription = "已关注" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("★", color = Color(0xFFFFD271), fontSize = 14.sp, lineHeight = 16.sp)
                }
            }
        }

        Column(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(cat.name, style = MaterialTheme.typography.titleSmall,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                fontWeight = FontWeight.ExtraBold, color = colors.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val nickname = cat.nickname
            val count = cat.photoCount?.let { "$it 张" }
            val metaStyle = MaterialTheme.typography.bodySmall
            val metaColor = colors.onSurfaceVariant
            // Fixed children are measured before the weighted nickname, so a long nickname cannot hide the count.
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                // Reserve the real CJK line height even when there are no displayable metadata.
                Text("张", Modifier.clearAndSetSemantics {}, style = metaStyle, color = Color.Transparent)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    if (nickname != null) Text(nickname, Modifier.weight(1f, fill = false),
                        style = metaStyle, color = metaColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (nickname != null && count != null) Text(" · ", style = metaStyle, color = metaColor,
                        maxLines = 1, softWrap = false)
                    if (count != null) Text(count, style = metaStyle, color = metaColor, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

private fun catStatusLabel(status: String): String =
    mimiStatusLabels[status.lowercase()] ?: status.takeIf { it.isNotBlank() }.orEmpty()
