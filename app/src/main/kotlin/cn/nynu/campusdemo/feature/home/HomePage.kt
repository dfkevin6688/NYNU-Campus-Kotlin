package cn.nynu.campusdemo.feature.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.unit.*
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.rememberFirstFrameStage
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.timetable.agenda

internal data class DailyPlan(
    val date: LocalDate, val week: Int?, val today: List<Occurrence>,
    val featured: Occurrence?, val status: String, val available: Boolean
)

internal fun plan(schedule: Schedule?, now: Instant): DailyPlan {
    val clock = now.atZone(campusZone)
    val day = clock.toLocalDate()
    val minute = clock.hour * 60 + clock.minute
    val week = schedule?.weekAt(day)
    if (schedule == null || week == null || week !in schedule.covered)
        return DailyPlan(day, week, emptyList(), null, "本机暂无本周课表", false)
    val rows = agenda(schedule.rows, week, day.dayOfWeek.value)
    val timed = rows.mapNotNull { row -> lessonMinutes(row.time)?.let { row to it } }
    val next = timed.filter { minute <= it.second.last }.minByOrNull { it.second.first }
    if (next != null) return DailyPlan(day, week, rows, next.first,
        courseCountdown(next.second.first - minute), true)
    if (timed.size != rows.size)
        return DailyPlan(day, week, rows, null, "今天有课程时间待确认", true)
    val upcoming = schedule.rows.filter {
        (it.week > week || (it.week == week && it.day > day.dayOfWeek.value)) &&
            (week..it.week).all { w -> w in schedule.covered }
    }
        .minWithOrNull(compareBy(Occurrence::week, Occurrence::day, Occurrence::start))
    val label = if (upcoming == null) "暂无后续课程" else {
        val date = schedule.termStart.plusWeeks(upcoming.week - 1L).plusDays(upcoming.day - 1L)
        "下一节  ·  " + (if (date == day.plusDays(1)) "明天" else date.format(DateTimeFormatter.ofPattern("M月d日")))
    }
    return DailyPlan(day, week, rows, upcoming, label, true)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NativeHome(state: CampusState, now: Instant, desktop: Desktop, editing: Boolean,
                        edit: () -> Unit, cancel: () -> Unit, save: (Desktop) -> Unit, service: (Tile) -> Unit) {
    val palette = MaterialTheme.colorScheme
    val plan = remember(state.schedule, now) { plan(state.schedule, now) }
    var draft by remember(editing) { mutableStateOf(desktop) }
    val shown = if (editing) draft else desktop
    var picked by remember(editing) { mutableStateOf<Tile?>(null) }
    var adding by remember(editing) { mutableStateOf(false) }
    val motions = remember(editing) { mutableMapOf<Tile, CardMotion>() }
    var lifted by remember(editing) { mutableStateOf<Tile?>(null) }
    val scroll = rememberScrollState()
    // First-frame split: landscape shell first, then the first 3 tiles, then the rest. This keeps
    // a tab switch from measuring/laying out the whole HomeGrid in one long frame.
    val homeStage = rememberFirstFrameStage(2)
    val cardsStage = if (editing) 2 else homeStage
    val cardsVisible = cardsStage > 0
    val visibleItems = if (cardsStage >= 2) shown.items else shown.items.take(3)
    BackHandler(enabled = editing, onBack = cancel)
    CompositionLocalProvider(LocalContentColor provides palette.onSurface) {
        val dark = isSystemInDarkTheme()
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(if (dark)
            listOf(Color(0xff102338), Color(0xff142e49), Color(0xff0d1b32))
            else listOf(Color(0xff97d0ff), Color(0xffe8f4fd), Color(0xffd0e4fc))))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.TopCenter) {
            BoxWithConstraints(Modifier.widthIn(max = 540.dp).fillMaxWidth()) {
                val artHeight = maxWidth.coerceAtMost(460.dp)
                val overlap = artHeight * (53f / 390f)
                Column(Modifier.fillMaxWidth().verticalScroll(scroll).navigationBarsPadding()
                    .padding(bottom = if (editing) 40.dp else 98.dp),
                    verticalArrangement = Arrangement.spacedBy(-overlap)) {
                    MaterialExpressiveTheme(colorScheme = palette) {
                        HomeLandscape(shown.scene, plan, artHeight, editing, edit) { service(Tile.Agenda) }
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 13.dp),
                        verticalArrangement = Arrangement.spacedBy(11.dp)) {
                        if (cardsVisible) {
                        if (editing) EditorControls(shown, { draft = it }, { adding = true }, cancel, { save(shown) })
                        if (!editing && (state.login != LoginState.SignedIn || state.schedule?.outdated(now) == true)) {
                            Surface(onClick = { service(Tile.Agenda) }, shape = RoundedCornerShape(18.dp)) {
                                Text(if (state.login == LoginState.Expired) "会话已过期，点此重新登录" else "本机课表待更新，点此查看",
                                    Modifier.fillMaxWidth().padding(15.dp))
                            }
                        }
                        if (shown.items.isEmpty() && !editing) {
                            OutlinedButton(edit, Modifier.fillMaxWidth()) { Text("添加组件") }
                        }
                        // Listen on the stationary grid so moving a child never restarts the gesture.
                        val reorder = if (!editing) Modifier else Modifier.pointerInput(Unit) {
                            var original = draft
                            var zones = emptyList<Rect>()
                            var grab = Offset.Zero
                            var destination = -1
                            detectDragGesturesAfterLongPress(
                                onDragStart = { point ->
                                    original = draft
                                    // Stable hit zones prevent two differently sized cards trading places repeatedly.
                                    zones = original.items.map { motions[it.tile]?.slot ?: Rect.Zero }
                                    destination = zones.indexOfFirst { it.contains(point) }
                                    original.items.getOrNull(destination)?.tile?.let { tile ->
                                        val motion = motions.getValue(tile)
                                        grab = point - motion.position
                                        lifted = tile
                                    }
                                },
                                onDragCancel = {
                                    if (lifted != null) draft = original
                                    lifted = null
                                },
                                onDragEnd = { lifted = null }
                            ) { change, _ ->
                                val tile = lifted ?: return@detectDragGesturesAfterLongPress
                                change.consume()
                                val point = change.position
                                motions.getValue(tile).position = point - grab
                                val index = zones.indexOfFirst { it.inflate(4.dp.toPx()).contains(point) }
                                if (index >= 0 && index != destination) {
                                    destination = index
                                    val from = original.items.indexOfFirst { it.tile == tile }
                                    draft = original.copy(items = HomeLayout.move(original.items, from, index))
                                }
                            }
                        }
                        HomeGrid(visibleItems, reorder) {
                            visibleItems.forEach { item ->
                                key(item.tile) {
                                    val moving = lifted == item.tile
                                    val motion = remember(editing) {
                                        motions.getOrPut(item.tile) { CardMotion() }
                                    }
                                    val lift by animateFloatAsState(if (moving) 1f else 0f, tween(130), label = "抬起卡片")
                                    val shape = RoundedCornerShape(23.dp)
                                    if (editing) {
                                        val goal = motion.slot.topLeft
                                        LaunchedEffect(goal, moving) {
                                            if (!moving && motion.slot.topLeft == goal && motion.position != goal) {
                                                val start = motion.position
                                                animate(0f, 1f, animationSpec = tween(205)) { progress, _ ->
                                                    if (lifted != item.tile) motion.position = start + (goal - start) * progress
                                                }
                                            }
                                        }
                                    }
                                    val slot = if (!editing) Modifier else Modifier.onPlaced {
                                        motion.place(Rect(it.positionInParent(), it.size.toSize()))
                                    }
                                    Box(Modifier.then(slot).zIndex(if (moving) 2f else lift)) {
                                        if (moving) Box(Modifier.matchParentSize()
                                            .background(palette.primary.copy(.08f), shape)
                                            .border(1.dp, palette.primary.copy(.35f), shape))
                                        Box(Modifier.fillMaxSize()
                                            .graphicsLayer {
                                                val delta = if (editing) motion.position - motion.slot.topLeft else Offset.Zero
                                                translationX = delta.x
                                                translationY = delta.y
                                                scaleX = 1f + .045f * lift
                                                scaleY = scaleX
                                                shadowElevation = 10.dp.toPx() * lift
                                                this.shape = shape
                                            }.panel()
                                            .combinedClickable(onLongClick = if (editing) null else edit,
                                                onClick = { if (editing) picked = item.tile else service(item.tile) }),
                                            contentAlignment = Alignment.Center) {
                                            HomeTile(item, plan, now, state, editing)
                                            if (editing) Box(Modifier.matchParentSize()
                                                .border(1.dp, palette.primary.copy(.45f), shape))
                                        }
                                    }
                                }
                            }
                        }
                        }
                    }
                }
            }
        }
        if (editing && (picked != null || adding)) TileMenu(shown, picked, { picked = null; adding = false },
            { draft = it; picked = null; adding = false })
    }
}

private class CardMotion {
    var slot by mutableStateOf(Rect.Zero)
        private set
    var position by mutableStateOf(Offset.Zero)

    fun place(bounds: Rect) {
        if (slot == Rect.Zero) position = bounds.topLeft
        slot = bounds
    }
}

@Composable
private fun Modifier.panel() = clip(RoundedCornerShape(23.dp))
    .background(MaterialTheme.colorScheme.surface.copy(.86f))
    .border(1.dp, Color.White.copy(if (isSystemInDarkTheme()) .14f else .88f), RoundedCornerShape(23.dp))

// Size each track from its contents, including font scaling. Spanning cards share the
// combined height of their rows, so two small cards can stack beside one tall card.
@Composable
private fun HomeGrid(items: List<HomeItem>, modifier: Modifier, content: @Composable () -> Unit) {
    if (items.isEmpty()) return
    val slots = remember(items) { HomeLayout.slots(items) }
    Layout(content, modifier.fillMaxWidth()) { children, constraints ->
        val gap = 10.dp.roundToPx()
        fun edge(col: Int) = col * (constraints.maxWidth + gap) / 4
        val widths = IntArray(items.size) { i ->
            val col = slots[i].column
            (edge(col + items[i].width) - edge(col) - gap).coerceAtLeast(1)
        }
        val heights = IntArray(items.indices.maxOf { slots[it].row + items[it].height }) { 76.dp.roundToPx() }
        fun span(i: Int): Int {
            val start = slots[i].row
            return (start until start + items[i].height).sumOf { heights[it] + gap } - gap
        }
        for (i in items.indices.sortedBy { items[it].height }) {
            val extra = children[i].minIntrinsicHeight(widths[i]) - span(i)
            if (extra > 0) {
                val count = items[i].height
                repeat(count) { heights[slots[i].row + it] += (extra + it) / count }
            }
        }
        val y = heights.runningFold(0) { acc, height -> acc + height + gap }
        val cards = children.mapIndexed { i, child -> child.measure(Constraints.fixed(widths[i], span(i))) }
        layout(constraints.maxWidth, y.last() - gap) {
            cards.forEachIndexed { i, card -> card.placeRelative(edge(slots[i].column), y[slots[i].row]) }
        }
    }
}
