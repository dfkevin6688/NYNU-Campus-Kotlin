package cn.nynu.campusdemo

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.format.DateTimeFormatter

internal const val academicDown = "M6 9L12 15L18 9"
internal const val academicSearch = "M4 10A6 6 0 1 0 16 10A6 6 0 1 0 4 10M14.5 14.5L20 20"

private enum class GradeTab(val label: String) {
    Current("本学期"), History("历史"), Fitness("体测成绩")
}

@Composable
internal fun AcademicServiceScreen(
    page: AcademicPage,
    progress: String,
    back: () -> Unit,
    changeRoom: (RoomFilter) -> Unit,
    refresh: (Boolean) -> Unit,
    owner: String,
    fitnessReadBlock: () -> FitnessResult.Failure?,
    fitnessPreview: (suspend (Int) -> FitnessResult)? = null,
    refreshFitnessSchoolAccount: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val busy = progress.isNotEmpty()
    val rooms = page.topic == Academic.Rooms
    val grades = page.topic == Academic.Grades
    var gradeTab by rememberSaveable(page.topic) { mutableStateOf(GradeTab.Current) }
    val fitness = grades && gradeTab == GradeTab.Fitness
    var fitnessToolbarAction by remember(page.topic) { mutableStateOf<FitnessToolbarAction?>(null) }
    val publishFitnessToolbarAction: (FitnessToolbarAction?) -> Unit = remember(page.topic) {
        { action -> fitnessToolbarAction = action }
    }
    val schoolState = rememberSaveableStateHolder()
    val roomScroll = rememberLazyListState()
    var expandedTerms by rememberSaveable(page.topic) { mutableStateOf(arrayListOf<String>()) }
    var placeTermRows by remember(page.topic) { mutableStateOf(true) }
    LaunchedEffect(page.answer) {
        // The room list has a cover and a form before the result header.
        if (rooms && page.catalog != null && page.answer != null) roomScroll.animateScrollToItem(2)
    }
    Column(
        Modifier.fillMaxSize()
            .background(CampusServiceBackground())
            .safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CampusServiceBar(page.topic.title, back) {
            if (!rooms) {
                if (fitness) {
                    fitnessToolbarAction?.let { action ->
                        CampusServiceAction(action.label, action.onClick, enabled = action.enabled, icon = "refresh")
                    }
                } else CampusServiceAction("同步", { refresh(false) }, enabled = !busy, icon = "refresh")
            }
        }
        if (grades) {
            Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                AcademicTabStrip(GradeTab.entries.map { it.label }, gradeTab.ordinal, enabled = true) {
                    gradeTab = GradeTab.entries[it]
                }
            }
        }
        if (grades) {
            val currentYear = remember { campusDay().year }
            val fitnessWindow = remember(owner) { FitnessWindowResult(currentYear) }
            DisposableEffect(fitnessWindow) { onDispose { fitnessWindow.clear() } }
            if (fitnessReadBlock()?.invalidatesFitnessResult == true) {
                LaunchedEffect(fitnessWindow) { fitnessWindow.clear() }
            }
            if (fitness) {
                FitnessGrades(owner, fitnessWindow, currentYear,
                    selected = { gradeTab == GradeTab.Fitness }, readBlock = fitnessReadBlock,
                    refreshSchoolAccount = refreshFitnessSchoolAccount, preview = fitnessPreview,
                    publishToolbarAction = publishFitnessToolbarAction)
                return@Column
            }
        }
        val status = progress.ifBlank { page.issue }
        if (status.isNotBlank()) {
            val error = page.issue.isNotBlank() && !busy
            Column(
                Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (error) colors.errorContainer else academicTint(.06f))
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    status, style = MaterialTheme.typography.bodySmall,
                    color = if (error) colors.onErrorContainer else colors.onSurface,
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = academicTint(.16f))
            }
        }
        schoolState.SaveableStateProvider(if (grades) gradeTab.name else page.topic.name) {
            val scroll = if (rooms) roomScroll else rememberLazyListState()
            AcademicSchoolList(page, busy, gradeTab == GradeTab.History, scroll, expandedTerms,
                placeTermRows, onTermClick = { term ->
                    expandedTerms = ArrayList(expandedTerms).apply { if (!remove(term)) add(term) }
                    placeTermRows = true
                }, beforeDetailToggle = { placeTermRows = false }, changeRoom, refresh)
        }
    }
}

@Composable
private fun ColumnScope.AcademicSchoolList(
    page: AcademicPage,
    busy: Boolean,
    history: Boolean,
    scroll: LazyListState,
    expandedTerms: List<String>,
    placeTermRows: Boolean,
    onTermClick: (String) -> Unit,
    beforeDetailToggle: () -> Unit,
    changeRoom: (RoomFilter) -> Unit,
    refresh: (Boolean) -> Unit,
) {
        LazyColumn(
            Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f),
            state = scroll,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        ) {
            if (page.topic == Academic.Rooms) {
                item(key = "room-cover") { RoomCover(page, busy, changeRoom) }
                val catalog = page.catalog
                if (catalog == null) {
                    if (!busy) item {
                        AcademicEmpty(Glyph.grid, "无法读取内置教室目录", "请检查应用安装是否完整。")
                    }
                } else {
                    roomItems(catalog, page.filter, page.terms, changeRoom, page.answer, busy) { refresh(true) }
                }
            } else {
                val toggleTerm: (String) -> Unit = { term ->
                    scroll.retainAcademicViewport()
                    onTermClick(term)
                }
                if (page.topic == Academic.Plan) {
                    // Legacy snapshots have no verified term; stale reads must not badge an old term.
                    val fresh = page.synced > 0 && System.currentTimeMillis() - page.synced in 0..86_400_000L
                    val plan = if (fresh) page.plan else page.plan?.copy(currentTerm = null)
                    planItems(plan, busy, expandedTerms.toSet(), toggleTerm)
                } else if (page.synced > 0) {
                    gradeItems(
                        page.grades, page.current, history, expandedTerms,
                        onTermClick = toggleTerm,
                        placeTermRows = placeTermRows,
                        beforeDetailToggle = {
                            scroll.retainAcademicViewport()
                            beforeDetailToggle()
                        },
                    )
                } else {
                    item { AcademicCover(Scene.Library, "学业成绩", "教务系统", Glyph.chart) }
                    if (!busy) item {
                        AcademicEmpty(Glyph.book, "暂无成绩", "点「同步」从教务系统读取成绩。")
                    }
                }
                if (page.synced > 0) {
                    item(key = "academic-last-sync") {
                        val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(campusZone)
                            .format(Instant.ofEpochMilli(page.synced))
                        Row(academicListMotion().padding(start = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Mark(Glyph.clock, 14.dp, academicMuted())
                            Text("上次同步 $time", color = academicMuted(), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
}

@Composable
internal fun academicTint(amount: Float): Color =
    lerp(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.primary, amount)

@Composable
internal fun academicMuted(): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = .73f)

@Composable
internal fun AcademicCover(
    scene: Scene, title: String, subtitle: String, icon: String, eyebrow: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val base = academicTint(.10f)
    val shape = RoundedCornerShape(23.dp)
    Box(
        Modifier.fillMaxWidth().clip(shape)
            .background(base)
            .border(1.dp, colors.primary.copy(alpha = .12f), shape),
    ) {
        BoxWithConstraints(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
            val isLibrary = scene == Scene.Library
            // Cap the library art's aspect ratio so the birds and the building sign fit the same crop.
            val artWidth = if (isLibrary) minOf(maxWidth * .66f, maxHeight * 2.10f) else maxWidth * .66f
            SceneArtImage(
                scene, isSystemInDarkTheme(), Modifier.fillMaxHeight().width(artWidth),
                contentScale = ContentScale.Crop, contentDescription = null,
                alignment = if (isLibrary) BiasAlignment(1f, -.24f) else Alignment.CenterEnd,
            )
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(.69f)
                    .background(Brush.horizontalGradient(0f to base, .20f to base,
                        .72f to base.copy(alpha = .12f), 1f to Color.Transparent)),
            )
        }
        Column(
            Modifier.fillMaxWidth(.55f).heightIn(min = 104.dp).padding(vertical = 13.dp, horizontal = 15.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            if (eyebrow == null) {
                Mark(icon, 19.dp, colors.primary)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Mark(icon, 16.dp, colors.primary)
                    Text(eyebrow, style = MaterialTheme.typography.labelMedium, color = academicMuted())
                }
            }
            Text(title, color = colors.onSurface, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleLarge.copy(lineBreak = LineBreak.Paragraph))
            if (subtitle.isNotBlank()) {
                val label = when {
                    eyebrow != null -> academicKeepSubtitleTogether(subtitle)
                    scene == Scene.Library -> subtitle.replace(Regex("第 [12] 学期")) {
                        it.value.replace(' ', '\u00A0')
                    }
                    else -> subtitle
                }
                Text(label, color = academicMuted(),
                    style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Paragraph))
            }
        }
    }
}

// In a narrow cover, prefer breaking before the full short direction, not midway through it.
private fun academicKeepSubtitleTogether(subtitle: String): String {
    val parts = subtitle.split(" · ", limit = 2)
    val direction = parts.getOrNull(1) ?: return subtitle
    if (direction.any(Char::isWhitespace) || direction.length > 8) return subtitle
    return parts[0] + " ·\u2060" + direction.toCharArray().joinToString("\u2060")
}

@Composable
internal fun AcademicTabs(
    first: String,
    second: String,
    secondSelected: Boolean,
    enabled: Boolean = true,
    selectSecond: (Boolean) -> Unit,
) {
    AcademicTabStrip(listOf(first, second), if (secondSelected) 1 else 0, enabled) {
        selectSecond(it == 1)
    }
}

@Composable
private fun AcademicTabStrip(labels: List<String>, selectedIndex: Int, enabled: Boolean, select: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(academicTint(.06f))
            .padding(3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(19.dp))
                    .background(if (selected) colors.primary else Color.Transparent)
                    .selectable(selected, enabled = enabled, role = Role.Tab) { select(index) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold,
                    color = (if (selected) colors.surface else colors.onSurface)
                        .copy(alpha = if (enabled) 1f else .65f),
                    style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
internal fun AcademicPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    CampusServiceCard(modifier, content)
}

// Keep courses lazy: animate only mounted rows, not a column containing the whole term.
internal const val academicDisclosureMillis = 280

internal fun <T> academicDisclosureTween() = tween<T>(academicDisclosureMillis, easing = LinearEasing)

internal fun LazyListState.retainAcademicViewport() {
    // The tapped row/header stays in the list. Keep its viewport, using the same
    // measured first-row index and pixel offset for the pending disclosure remeasure.
    if (layoutInfo.visibleItemsInfo.isNotEmpty()) {
        requestScrollToItem(firstVisibleItemIndex, firstVisibleItemScrollOffset)
    }
}

internal fun LazyItemScope.academicListMotion(placeRows: Boolean = true): Modifier = Modifier.animateItem(
    fadeInSpec = academicDisclosureTween(),
    placementSpec = if (placeRows) academicDisclosureTween() else null,
    fadeOutSpec = academicDisclosureTween(),
)

@Composable
internal fun AcademicDisclosureMark(expanded: Boolean, size: Dp) {
    val angle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = academicDisclosureTween(),
        label = "AcademicDisclosure",
    )
    Box(Modifier.rotate(angle)) { Mark(academicDown, size, academicMuted()) }
}

@Composable
internal fun AcademicTermSummary(
    title: String,
    metrics: List<Pair<String, String>>,
    expanded: Boolean?,
    badge: String? = null,
    metricColors: Map<String, Color> = emptyMap(),
    onClick: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val interaction = if (expanded != null) {
        Modifier.semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(
                onClickLabel = if (expanded) "收起课程列表" else "展开课程列表",
                role = Role.Button,
                onClick = onClick,
            )
    } else Modifier
    AcademicPanel(modifier = interaction) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (badge == null) {
                Text(title, Modifier.weight(1f), color = colors.onSurface,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            } else {
                FlowRow(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(title, color = colors.onSurface, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.CenterVertically))
                    Text(
                        badge, Modifier.align(Alignment.CenterVertically)
                            .background(colors.primaryContainer, RoundedCornerShape(12.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        color = colors.primary, style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            if (expanded != null) {
                AcademicDisclosureMark(expanded, 18.dp)
            }
        }
        if (metrics.isNotEmpty()) {
            HorizontalDivider(color = colors.onSurface.copy(alpha = .10f))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((value, label) in metrics) {
                    Column(
                        Modifier.widthIn(min = 74.dp).weight(1f).padding(horizontal = 3.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(value, fontWeight = FontWeight.Bold, color = metricColors[label] ?: colors.primary,
                            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        Text(label, color = academicMuted(), style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
internal fun AcademicEmpty(icon: String, title: String, detail: String? = null) {
    AcademicPanel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(38.dp).background(academicTint(.08f), CircleShape), contentAlignment = Alignment.Center) {
                Mark(icon, 20.dp, MaterialTheme.colorScheme.primary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = academicMuted()) }
            }
        }
    }
}
