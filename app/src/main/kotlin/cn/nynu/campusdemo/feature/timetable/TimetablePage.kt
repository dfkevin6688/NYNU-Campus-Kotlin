package cn.nynu.campusdemo.feature.timetable

import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.core.model.campusZone

import androidx.core.content.edit

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import cn.nynu.campusdemo.designsystem.CampusAnchoredOverflow
import cn.nynu.campusdemo.designsystem.CampusOverflowAction
import cn.nynu.campusdemo.CampusServicePalette
import cn.nynu.campusdemo.feature.learning.ExamDialog
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.feature.learning.LessonDialog
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.common.SlotIdentity
import cn.nynu.campusdemo.feature.learning.TimetableDialog
import cn.nynu.campusdemo.common.detailIdentity
import cn.nynu.campusdemo.common.rebindSelectedSlots
import cn.nynu.campusdemo.rememberFirstFrameStage
import cn.nynu.campusdemo.serviceRefreshIcon
import cn.nynu.campusdemo.serviceValue
import cn.nynu.campusdemo.services
import cn.nynu.campusdemo.show
import cn.nynu.campusdemo.core.model.termKey
import cn.nynu.campusdemo.feature.learning.cachedAssessmentRules
import cn.nynu.campusdemo.feature.learning.withRules

internal fun weekBadge(weeks: Set<Int>) = when {
    weeks.isEmpty() -> ""
    weeks.size == 1 -> "第" + weeks.first() + "周"
    weeks.all { it % 2 == 1 } -> "单周"
    weeks.all { it % 2 == 0 } -> "双周"
    else -> ""
}

// Merge intersecting intervals for display only. Detail always lists every original record.
internal fun gridGroups(dayRows: List<Occurrence>): List<List<Occurrence>> {
    val result = mutableListOf<MutableList<Occurrence>>()
    var end = 0
    for (row in dayRows.sortedBy { it.start }) {
        if (row.start >= end) result.add(mutableListOf())
        result.last().add(row)
        end = maxOf(end, row.start + row.length)
    }
    return result
}

internal val timetableExam = Color(0xffcb467b)
internal val timetableCheck = Color(0xff25ac96)

@Composable
internal fun TimetablePage(state: CampusState, now: LocalDateTime, weekly: (Boolean) -> Unit,
                           sync: () -> Unit, profile: () -> Unit) {
    val source = state.schedule ?: return
    val today = now.toLocalDate()
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext as android.app.Application
    val termId = termKey(source.termStart)
    var rules by remember(termId) { mutableStateOf<Map<String,String>>(emptyMap()) }
    var version by remember(termId) { mutableIntStateOf(0) }
    DisposableEffect(termId) {
        val prefs = app.getSharedPreferences("course_rules", 0)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == termId) version++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(termId, version) {
        rules = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { cachedAssessmentRules(app, termId) }
    }
    val data = remember(source, rules) { source.withRules(rules) }
    val rawStyle = serviceValue("scheduleStyle")
    val style = remember(rawStyle) { ScheduleStyle.decode(rawStyle) }
    var settings by remember { mutableStateOf(false) }
    var calendar by remember { mutableStateOf(false) }
    var correction by rememberSaveable(termId) { mutableStateOf("") }
    var correctionName by rememberSaveable(termId) { mutableStateOf("") }
    val current = data.weekAt(today) ?: return
    val weeks = remember(data.covered, current) { (data.covered + current).sorted() }
    // Only persist a settled school week, never a page index: coverage may change after sync.
    var savedWeek by rememberSaveable(data.owner, termId, current) { mutableIntStateOf(current) }
    val pager = remember(data.owner, termId, current, weeks) {
        PagerState(currentPage = weeks.indexOf(timetableWeek(savedWeek, current, weeks))) { weeks.size }
    }
    val week = weeks[pager.settledPage]
    LaunchedEffect(pager) {
        snapshotFlow { weeks[pager.settledPage] }.collect { savedWeek = it }
    }
    var weekPicker by remember { mutableStateOf(false) }
    val palette = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val bg = if (dark) listOf(Color(0xff182b46), Color(0xff132c39), Color(0xff242640))
        else listOf(Color(0xffe0edfc), Color(0xffefebfa), Color(0xffe0f4f3))
    var exams by remember { mutableStateOf(false) }
    var detailSelection by remember(data.owner, termId) { mutableStateOf<List<SlotIdentity>?>(null) }
    val details = remember(data, detailSelection) {
        detailSelection?.let { rebindSelectedSlots(it, data.rows, Occurrence::detailIdentity) }
    }
    LaunchedEffect(detailSelection, details) {
        if (detailSelection != null && details == null) detailSelection = null
    }
    var selected by rememberSaveable(week) { mutableIntStateOf(0) }
    CompositionLocalProvider(LocalContentColor provides palette.onSurface) {
        Column(Modifier.fillMaxSize().background(Brush.linearGradient(bg)).statusBarsPadding().navigationBarsPadding()
            .padding(start = 7.dp, end = 7.dp, bottom = 85.dp, top = 7.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = "选择周次") { weekPicker = true }
                    .semantics { heading() }, verticalArrangement = Arrangement.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("第${week}周", fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(3.dp))
                        Mark(Glyph.chevronDown, 14.dp, palette.primary)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Legend("考试", timetableExam)
                        Spacer(Modifier.width(10.dp))
                        Legend("考查", timetableCheck)
                    }
                }
                TimetableViewSwitch(state.weekly, weekly)
                IconButton(
                    onClick = { selected = 0; pager.requestScrollToPage(weeks.indexOf(current)) },
                    modifier = Modifier.size(48.dp).semantics { contentDescription = "回到本周" },
                ) {
                    Mark(calendarTodayGlyph, 22.dp, palette.primary)
                }
                CampusAnchoredOverflow("更多课表操作") { close ->
                    TimetableActions(
                        stamp = data.synced.atZone(campusZone).format(DateTimeFormatter.ofPattern("M月d日 HH:mm")),
                        busy = state.busy,
                        showExams = { close(); exams = true },
                        showSettings = { close(); settings = true },
                        showTerm = { close(); calendar = true },
                        onSync = { close(); sync() },
                    )
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.message.isNotEmpty() || state.session.expired || data.outdated(java.time.Instant.now())) {
                Text(state.message.ifBlank { if (state.session.expired) "请重新登录" else "本机课表已过期" },
                    Modifier.clickable(onClick = profile).padding(8.dp), color = palette.error, fontSize = 13.sp)
            }
            // The actual grid is still one screen. Compose handles drag, fling and cancellation;
            // no drag-offset state is read by the header or the expensive course cells.
            // Only the visible week is mounted. Prefetching both neighbours drew three full grids
            // (and their layers) on the first frame, which was the timetable's 70-100ms spike.
            HorizontalPager(
                state = pager, modifier = Modifier.fillMaxWidth().weight(1f),
                key = { weeks[it] }, beyondViewportPageCount = 0,
            ) { page ->
                val pageWeek = weeks[page]
                // A timetable page is first composed either when switching to the timetable or
                // while swiping to an adjacent week. Both mounts start with the cheap grid shell
                // and add lesson cards in two batches on the following frames; earlier this single
                // frame took 37-49ms and was the main remaining 120Hz spike.
                val reveal = when (rememberFirstFrameStage(2)) {
                    0 -> TimetableRevealStage.Shell
                    1 -> TimetableRevealStage.FirstBatch
                    else -> TimetableRevealStage.All
                }
                Box(Modifier.fillMaxSize().graphicsLayer()) {
                    FittedTimetableGrid(
                        data = data, week = pageWeek, now = now, weekly = state.weekly,
                        // In weekly mode `selected` is unused. Passing the week-derived 0 made
                        // both grids recompose/re-measure when a swipe settled (a 16-18ms
                        // animation-frame spike), so keep it stable there; daily mode still
                        // follows the selected day.
                        selected = if (state.weekly) 0 else if (pageWeek == week) selected else 0,
                        style = style,
                        reveal = reveal,
                        choose = {
                            selected = it
                            weekly(false)
                        },
                        show = { detailSelection = it.map(Occurrence::detailIdentity) },
                    )
                }
            }
        }
        if (weekPicker) TimetableWeekPicker(weeks, current, week, {
            if (it != week) selected = 0
            pager.requestScrollToPage(weeks.indexOf(it))
            weekPicker = false
        }, { weekPicker = false })
        if (exams) ExamDialog(data.rows) { exams = false }
        if (settings) CampusServicePalette {
            ScheduleStyleDialog(style, {
                context.services().edit { putString("scheduleStyle", it.encode()) }
                settings = false
            }, { settings = false })
        }
        if (calendar) TimetableDialog(onDismissRequest = { calendar = false }, title = "学期信息",
            text = { TimetableTermInfo(data.termStart, data.covered, today) },
            confirmButton = { TextButton({ calendar = false }) { Text("关闭") } })
        if (correction.isNotEmpty()) {
            val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current as androidx.lifecycle.ViewModelStoreOwner
            val vm = remember(owner) { androidx.lifecycle.ViewModelProvider(owner)[CorrectionViewModel::class.java] }
            CourseCorrection(termId, correction, correctionName, vm) { correction = ""; correctionName = "" }
        } else details?.let { LessonDialog(it, data.rows, { code, name -> correction = code; correctionName = name }) { detailSelection = null } }
    }
}

@Composable
private fun TimetableTermInfo(start: java.time.LocalDate, weeks: Set<Int>, today: java.time.LocalDate) {
    Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        termSummary(start, weeks, today).forEach { Text(it) }
        HorizontalDivider(Modifier.padding(vertical = 5.dp))
        Text("冬夏作息", style = MaterialTheme.typography.titleSmall)
        Text("10 月 1 日起用冬季作息，5 月 1 日起用夏季作息。下午、晚间按连节时段展示。",
            style = MaterialTheme.typography.bodySmall)
        val colors = MaterialTheme.colorScheme
        (listOf(CampusClock.SeasonalBell("节次", "冬季", "夏季")) + CampusClock.seasonalBells())
            .forEachIndexed { index, row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val color = if (index == 0) colors.onSurfaceVariant else colors.onSurface
                    val style = MaterialTheme.typography.bodySmall
                    Text(row.periods, Modifier.weight(.50f), color = color, style = style)
                    Text(row.winter, Modifier.weight(1f), color = color, style = style)
                    Text(row.summer, Modifier.weight(1f), color = color, style = style)
                }
            }
    }
}

@Composable
private fun Legend(label: String, tint: Color) {
    Box(Modifier.size(8.dp).background(tint, CircleShape))
    Text(label, Modifier.padding(start = 4.dp), fontSize = 12.sp, lineHeight = 16.sp)
}

private const val calendarTodayGlyph =
    "M6 5H18Q21 5 21 8V18Q21 21 18 21H6Q3 21 3 18V8Q3 5 6 5ZM7 3V7M17 3V7M3 10H21M11 15H13V17H11Z"

@Composable
private fun TimetableViewSwitch(weekly: Boolean, change: (Boolean) -> Unit) {
    val palette = MaterialTheme.colorScheme
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(96.dp, 38.dp).background(palette.surface.copy(.72f), CircleShape))
        Row(Modifier.selectableGroup()) {
            listOf(false, true).forEach { isWeek ->
                val active = weekly == isWeek
                Box(Modifier.size(48.dp).clip(CircleShape).selectable(
                    selected = active, role = Role.RadioButton, onClick = { change(isWeek) },
                ).semantics { contentDescription = if (isWeek) "周视图" else "日视图" },
                    contentAlignment = Alignment.Center) {
                    // Keep the hit area 48 dp even though the selection pill looks lighter.
                    Box(Modifier.size(42.dp, 32.dp).background(
                        if (active) palette.primary.copy(.15f) else Color.Transparent, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Text(if (isWeek) "周" else "日", fontSize = 14.sp, maxLines = 1,
                            fontWeight = FontWeight.SemiBold, color = if (active) palette.primary else palette.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun TimetableWeekPicker(
    weeks: List<Int>, current: Int, selected: Int, choose: (Int) -> Unit, dismiss: () -> Unit
) {
    val palette = MaterialTheme.colorScheme
    TimetableDialog(
        onDismissRequest = dismiss,
        title = "选择周次",
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                weeks.chunked(4).forEach { line ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        line.forEach { week ->
                            val active = week == selected
                            Column(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                                .background(if (active) palette.primaryContainer else Color.Transparent)
                                .selectable(active, role = Role.RadioButton) { choose(week) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Text("${week}周", fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                                if (week == current) Text("本周", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        repeat(4 - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text("关闭") } },
    )
}

private const val timetableSliders = "M3 7H7M11 7H21M3 17H13M17 17H21M7 7A2 2 0 1 0 11 7A2 2 0 1 0 7 7M13 17A2 2 0 1 0 17 17A2 2 0 1 0 13 17"

@Composable
internal fun TimetableActions(
    stamp: String, busy: Boolean, showExams: () -> Unit, showSettings: () -> Unit,
    showTerm: () -> Unit, onSync: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.widthIn(min = 184.dp).width(IntrinsicSize.Max).padding(horizontal = 6.dp)) {
        CampusOverflowAction("考试课", Glyph.tasks, action = showExams)
        CampusOverflowAction("课表设置", timetableSliders, action = showSettings)
        CampusOverflowAction("学期信息", Glyph.grid, action = showTerm)
        HorizontalDivider(Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            color = colors.primary.copy(.12f))
        CampusOverflowAction("同步课表", serviceRefreshIcon, enabled = !busy, action = onSync)
        Text("上次同步  $stamp", Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
            color = colors.onSurface.copy(.72f), style = MaterialTheme.typography.bodySmall)
    }
}
