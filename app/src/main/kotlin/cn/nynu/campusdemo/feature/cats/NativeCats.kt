package cn.nynu.campusdemo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
private val mimiOtherStatuses = mimiStatusLabels - "campus" - "deceased"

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
    onUpload: ((String) -> Unit)? = null,
    onOpenSightingsMap: ((MimiSightingsArea) -> Unit)? = null,
    onRequestSightingsMore: (() -> Unit)? = null,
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
    MimiTransition(page, detail = { page ->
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
                onOpenSightingsMap = onOpenSightingsMap,
                onRequestSightingsMore = onRequestSightingsMore,
            )
        }
    }) {
        val campusCount = remember(rows) { rows.count { it.status.equals("campus", ignoreCase = true) } }
        val activeFilter = filter.takeIf { it in mimiOtherStatuses || it in setOf("campus", "all", "followed") } ?: "campus"
        val cats = remember(rows, activeFilter, query) { selectCats(rows, activeFilter, query) }
        val colors = MaterialTheme.colorScheme
        if (picking) {
            val choices = remember(rows) {
                rows.map { MimiPanelCat(it.id, it.name, it.status, photoKey = it.photoKey, aliases = it.aliases) }
            }
            MimiCatPicker(choices, initial = null, onDismiss = { picking = false }) { ids ->
                picking = false
                (onUpload ?: openAlbum)(ids.first())
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .background(MimiBackground())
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
                                    enabled = !refreshing) { close(); onRefreshLocal() }
                            }
                            MimiAction("更多说明", Glyph.book, enabled = actionsReady) {
                                close(); action("more")
                            }
                            if (onOpenComplete != null) {
                                HorizontalDivider(Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    color = colors.primary.copy(.12f))
                                MimiAction("完整功能", Glyph.tasks) {
                                    close(); onOpenComplete()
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
                    CampusServiceAction("更多说明", { action("more") }, enabled = actionsReady)
                    onRefreshLocal?.let { refresh ->
                        CampusServiceAction(if (refreshing) "刷新中…" else "刷新", { refresh() },
                            enabled = !refreshing, icon = "refresh")
                    }
                    onOpenComplete?.let { openComplete ->
                        CampusServiceAction("完整功能", { openComplete() })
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
                    maxWidth < 310.dp || LocalDensity.current.fontScale > 1.35f -> 2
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
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(colors.surface)) {
                            MimiHeroCard(
                                campusCount = campusCount.takeIf { directoryAvailable },
                                totalCount = rows.size.takeIf { directoryAvailable },
                                actionsReady = actionsReady && rows.isNotEmpty(),
                                onUpload = { picking = true },
                            )
                            HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.outlineVariant)
                            MimiTools(actionsReady, action)
                        }
                    }
                    item(key = "mimi-search", span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            MimiSearch(query, "搜索名字、别名或标签") { query = it.take(100) }
                            MimiFilters(activeFilter) { filter = it }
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
                                        when {
                                            !directoryAvailable -> "档案还未同步，可在右上角刷新"
                                            activeFilter == "followed" && query.isBlank() -> "在猫咪档案里点「关注」，就能在这里找到它"
                                            else -> "没有找到符合条件的猫咪"
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    } else {
                        items(cats, key = { it.id }) { cat ->
                            CatCard(cat, portraitTrack, enabled = actionsReady || starting) {
                                openAlbum(cat.id)
                            }
                        }
                    }
                }
            }
        }
    }
}

private val LocalMimiPortrait = staticCompositionLocalOf<@Composable (String) -> Modifier> { { Modifier } }

@Composable
internal fun mimiPortraitMotion(id: String): Modifier = LocalMimiPortrait.current(id)

@OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
private fun MimiTransition(
    page: JSONObject?,
    detail: @Composable (JSONObject) -> Unit,
    directory: @Composable () -> Unit,
) {
    SharedTransitionLayout(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = page,
            // Refreshes and album pagination update the same screen without replaying the entrance.
            contentKey = { it?.optString("album") ?: "" },
            transitionSpec = {
                (fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(160))).using(null)
            },
            label = "咪咪档案",
        ) { shown ->
            val visibility = this
            val portrait: @Composable (String) -> Modifier = { id ->
                if (id.isBlank()) Modifier else Modifier.sharedElement(
                    rememberSharedContentState(key = id),
                    animatedVisibilityScope = visibility,
                    boundsTransform = { _, _ -> tween(360, easing = FastOutSlowInEasing) },
                )
            }
            CompositionLocalProvider(LocalMimiPortrait provides portrait) {
                if (shown == null) directory() else detail(shown)
            }
        }
    }
}

@Composable
internal fun MimiSearch(value: String, hint: String, update: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    BasicTextField(
        value, update, singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        modifier = Modifier.fillMaxWidth().background(colors.surface, CircleShape)
            .border(1.dp, colors.outlineVariant, CircleShape).semantics { contentDescription = hint },
    ) { inner ->
        Row(Modifier.heightIn(min = 48.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark(mimiSearchGlyph, 18.dp, colors.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp)) {
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                inner()
            }
            if (value.isNotEmpty()) IconButton({ update("") }, Modifier.semantics { contentDescription = "清空搜索内容" }) {
                Mark(mimiClearGlyph, 16.dp, colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MimiFilters(active: String, select: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    BackHandler(expanded) { expanded = false }
    fun choose(key: String) {
        expanded = false
        focus.clearFocus()
        select(key)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            for ((key, label) in listOf("campus" to "在校", "followed" to "我的关注", "all" to "全部")) {
                MimiFilterLabel(label, active == key, Modifier.weight(if (key == "followed") 1.48f else 1f)
                    .selectable(active == key, role = Role.Tab) { choose(key) })
            }
            Spacer(Modifier.size(1.dp, 16.dp).background(colors.onSurfaceVariant.copy(alpha = .25f)))
            MimiFilterLabel(if (expanded) "状态" else mimiOtherStatuses[active] ?: "状态", !expanded && active in mimiOtherStatuses,
                Modifier.weight(1.32f).clickable(role = Role.Button) {
                    focus.clearFocus()
                    expanded = !expanded
                }.semantics { stateDescription = if (expanded) "已展开" else "已收起" },
                arrow = if (expanded) "M6 15L12 9L18 15" else "M6 9L12 15L18 9")
        }
        if (expanded) {
            Row(Modifier.fillMaxWidth().selectableGroup().clip(RoundedCornerShape(16.dp)).background(colors.surface)) {
                mimiOtherStatuses.forEach { (key, label) ->
                    MimiFilterLabel(label, active == key, Modifier.weight(1f)
                        .selectable(active == key, role = Role.RadioButton) { choose(key) })
                }
            }
        }
    }
}

@Composable
private fun MimiFilterLabel(label: String, selected: Boolean, modifier: Modifier, arrow: String? = null) {
    val colors = MaterialTheme.colorScheme
    val ink = if (selected) colors.primary else colors.onSurfaceVariant
    Box(modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = ink,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
            if (arrow != null) Mark(arrow, 16.dp, ink)
        }
        if (selected) Spacer(Modifier.align(Alignment.BottomCenter).size(24.dp, 3.dp).background(ink, CircleShape))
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
    actionsReady: Boolean,
    onUpload: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 300.dp || LocalDensity.current.fontScale > 1.18f
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!compact) MimiHeroIllustration(colors.surface.luminance() < .45f, Modifier.width(65.dp).height(48.dp))
            Column(Modifier.weight(1f)) {
                Text(campusCount?.let { "在校 $it 只" } ?: "校园猫咪档案", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, color = colors.onSurface)
                Text(totalCount?.let { "共 $it 份档案" } ?: "等待目录同步", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            Button(
                onClick = onUpload, enabled = actionsReady,
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 9.dp),
            ) {
                Mark(panelPhotoMark, 18.dp)
                Spacer(Modifier.width(4.dp))
                Text("投稿照片")
            }
        }
    }
}

@Composable
private fun MimiTools(enabled: Boolean, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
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
    val portraitHeight = portraitTrack * .85f
    val portrait = cat.photoKey.startsWith("cats/portraits/")
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surface)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { if (statusBadge.isNotBlank()) stateDescription = statusBadge },
    ) {
        Box(Modifier.fillMaxWidth().height(portraitHeight), contentAlignment = Alignment.Center) {
            Box(Modifier.size((portraitHeight - 13.dp).coerceAtLeast(1.dp))
                .then(mimiPortraitMotion(cat.id))
                .clip(CircleShape)
                .background(colors.surfaceVariant), contentAlignment = Alignment.Center) {
                if (cat.photoKey.isNotBlank()) {
                    val image = Modifier.fillMaxSize()
                    // Only pre-masked bundled portraits need compensation for their baked-in margin.
                    CatImage(cat.photoKey, if (portrait) image.scale(1.09f) else image)
                } else {
                    Mark(Glyph.cats, 32.dp, colors.primary)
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
                fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val nickname = if (cat.status != "campus") statusBadge.ifBlank { cat.nickname } else cat.nickname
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
