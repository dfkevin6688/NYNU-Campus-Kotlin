package cn.nynu.campusdemo.feature.trajectory

import cn.nynu.campusdemo.designsystem.CampusDisclosureMark
import cn.nynu.campusdemo.designsystem.campusDisclosureTween
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import cn.nynu.campusdemo.feature.academic.AcademicEmpty
import cn.nynu.campusdemo.feature.academic.AcademicPage
import cn.nynu.campusdemo.feature.academic.AcademicPanel
import cn.nynu.campusdemo.CampusServiceAction
import cn.nynu.campusdemo.CampusServiceBackground
import cn.nynu.campusdemo.CampusServiceBar
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.designsystem.SceneArtImage
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.core.model.campusDay
import cn.nynu.campusdemo.feature.academic.academicMuted

private const val mapCalendar = "M5 5H19Q21 5 21 7V19Q21 21 19 21H5Q3 21 3 19V7Q3 5 5 5ZM7 3V8M17 3V8M3 10H21M8 15H10M14 15H16"
private const val mapBuilding = "M4 21H20M6 21V7L12 3L18 7V21M9 11H15M9 15H15M11 21V18H13V21"
private const val mapDining = "M5 3V10Q5 13 8 13M11 3V10Q11 13 8 13V21M8 3V10M17 3Q14 7 14 13H18M18 3V21"
private const val mapGate = "M5 21V4H19V21M8 21V8H16V21M13 15H14"
private val traceDateLabel = DateTimeFormatter.ofPattern("M月d日")
private val traceFullDateLabel = DateTimeFormatter.ofPattern("uuuu年M月d日")
private val traceSyncFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(campusZone)
private const val pickerDayMillis = 86_400_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TraceServiceScreen(
    page: AcademicPage,
    progress: String,
    back: () -> Unit,
    refresh: () -> Unit,
    today: LocalDate = campusDay(),
) {
    val colors = MaterialTheme.colorScheme
    val history = remember(page.trace) { TraceHistory(page.trace) }
    var period by rememberSaveable { mutableStateOf(TracePeriod.All) }
    var chosenDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var choosingDate by rememberSaveable { mutableStateOf(false) }
    val picked = chosenDay?.let(LocalDate::ofEpochDay)
    val groups = remember(history, period, today, picked) { history.visible(period, today, picked) }
    val latestVisible = groups.values.firstOrNull()?.firstOrNull()?.day
    val busy = progress.isNotEmpty()
    var overrides by rememberSaveable { mutableStateOf<Map<String, Boolean>>(linkedMapOf()) }

    Column(
        Modifier.fillMaxSize().background(CampusServiceBackground()).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CampusServiceBar(page.topic.title, back) {
            CampusServiceAction("同步", refresh, enabled = !busy, icon = "refresh")
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(
            Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 32.dp),
        ) {
            traceBlock("trace-cover") { TraceMapHero(history.lastDate) }
            traceBlock("trace-summary") {
                if (history.total > 0) TraceOverview(history, today)
                if (page.synced > 0 || page.issue.isNotBlank() || busy) {
                    val status = when {
                        busy -> progress
                        page.issue.isNotBlank() -> page.issue
                        else -> "上次同步 " + traceSyncFormat.format(Instant.ofEpochMilli(page.synced))
                    }
                    Text(
                        status,
                        Modifier.padding(start = 3.dp, top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!busy && page.issue.isNotBlank()) colors.error else colors.onSurfaceVariant,
                    )
                }
            }
            if (page.synced > 0 || history.total > 0) {
                traceBlock("trace-filter") {
                    TraceFilter(period, picked, today) { selected ->
                        if (selected == TracePeriod.Date) choosingDate = true else period = selected
                    }
                }
                if (groups.isEmpty()) traceBlock("trace-no-results") {
                    AcademicEmpty(
                        Glyph.pin,
                        if (history.total == 0) "暂无轨迹记录" else "这段时间暂无记录",
                        if (history.total > 0) "可以切换时间范围查看已同步的记录。" else "同步后在这里查看学校返回的记录。",
                    )
                }
            } else if (!busy && page.issue.isBlank()) {
                traceBlock("trace-first-sync") {
                    AcademicEmpty(Glyph.pin, "尚未同步轨迹", "点击右上角同步，从学校读取轨迹记录。")
                }
            }
            groups.forEach { (month, days) ->
                traceBlock("trace-month-$month") {
                    Text("${month.year}年${month.monthValue}月",
                        Modifier.padding(start = 3.dp, top = 4.dp), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                }
                days.forEach { day ->
                    val id=day.day.toString()
                    val open=overrides[id] ?: (day.day==latestVisible)
                    traceDaySection(day,today,open,day.day==history.lastDate) {
                        overrides=LinkedHashMap(overrides).apply { put(id,!open) }
                    }
                }
            }
        }
    }
    if (choosingDate) {
        // Material date picker represents days as midnight UTC. The event data remains campus-local.
        val limits = minOf(history.firstDate?.year ?: today.year, today.year)..maxOf(today.year, history.lastDate?.year ?: today.year)
        val limitDay = today.toEpochDay() * pickerDayMillis
        val selectable = remember(limitDay) { object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= limitDay
        } }
        val chooser = rememberDatePickerState(
            initialSelectedDateMillis = (picked ?: history.lastDate ?: today).coerceAtMost(today)
                .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            yearRange = limits,
            selectableDates = selectable,
        )
        DatePickerDialog(
            onDismissRequest = { choosingDate = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        chooser.selectedDateMillis?.let {
                            chosenDay = Math.floorDiv(it, pickerDayMillis)
                            period = TracePeriod.Date
                        }
                        choosingDate = false
                    },
                    enabled = chooser.selectedDateMillis != null,
                ) { Text("查看当天") }
            },
            dismissButton = { TextButton(onClick = { choosingDate = false }) { Text("取消") } },
        ) { DatePicker(state = chooser) }
    }
}

/** Decorative campus artwork only; it is never fed event coordinates or user data. */
@Composable
private fun TraceMapHero(lastDate: LocalDate?) {
    val dark = isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val base = colors.primaryContainer
    val shape = RoundedCornerShape(22.dp)
    Box(
        Modifier.fillMaxWidth().clip(shape).background(base)
            .border(1.dp, colors.outlineVariant, shape),
    ) {
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
            TraceCampusArtwork(dark, Modifier.fillMaxWidth(.74f).fillMaxHeight())
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to base, .31f to base, .79f to Color.Transparent,
            )))
        }
        Column(
            Modifier.fillMaxWidth(.58f).heightIn(min = 140.dp).padding(horizontal = 15.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        ) {
            Mark(Glyph.pin, 20.dp, colors.primary)
            BasicText(
                "我的南师足迹", maxLines = 1,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = colors.onSurface),
                autoSize = TextAutoSize.StepBased(minFontSize = 15.sp, maxFontSize = 22.sp),
            )
            Text(lastDate?.let { "最近：" + traceDateLabel.format(it).toCharArray().joinToString("\u2060") }
                ?: "学校同步记录", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text("校园插画 · 非实际路线", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun TraceCampusArtwork(dark: Boolean, modifier: Modifier) {
    val trail = if (dark) Color(0xFFF9D59F) else Color(0xFFFFF6C7)
    Box(modifier) {
        SceneArtImage(Scene.Lake, dark, Modifier.matchParentSize(), contentScale = ContentScale.Crop,
            contentDescription = null, alignment = BiasAlignment(1f, .52f))
        Box(Modifier.matchParentSize().drawBehind {
            val w = size.width
            val h = size.height
            val path = Path().apply {
                moveTo(w * .42f, h * .88f)
                cubicTo(w * .50f, h * .61f, w * .78f, h * .88f, w * .85f, h * .67f)
                cubicTo(w * .93f, h * .56f, w * .91f, h * .44f, w * .81f, h * .38f)
            }
            val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx()))
            drawPath(path, Color(0xFF1B4D65).copy(alpha = .65f),
                style = Stroke(3.6.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash))
            drawPath(path, trail, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash))
            drawCircle(trail, 3.dp.toPx(), Offset(w * .81f, h * .38f))
        })
    }
}

@Composable
private fun TraceOverview(history: TraceHistory, today: LocalDate) {
    val start = history.firstDate ?: return
    val end = history.lastDate ?: return
    val format = if (start.year != today.year || end.year != today.year) traceFullDateLabel else traceDateLabel
    val span = if (start == end) format.format(end) else "${format.format(start)} 至 ${format.format(end)}"
    AcademicPanel {
        Text("已同步记录", style = MaterialTheme.typography.labelMedium, color = academicMuted())
        Text(span, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("${history.days.size} 天有记录 · ${history.total} 条", style = MaterialTheme.typography.bodySmall,
            color = academicMuted())
    }
}

@Composable
private fun TraceFilter(
    selected: TracePeriod,
    picked: LocalDate?,
    today: LocalDate,
    choose: (TracePeriod) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(22.dp))
                .padding(3.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            TracePeriod.entries.forEach { option ->
                val active = selected == option
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(19.dp))
                        .background(if (active) colors.primary else Color.Transparent)
                        .selectable(active, role = Role.Tab, onClick = { choose(option) }).padding(horizontal = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(option.label, color = if (active) colors.onPrimary else colors.onSurface,
                        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center)
                }
            }
        }
        if (selected == TracePeriod.Date && picked != null) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Mark(mapCalendar, 14.dp, colors.primary)
                Text((if (picked.year == today.year) traceDateLabel else traceFullDateLabel).format(picked),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}

private fun LazyListScope.traceBlock(id:String, content:@Composable () -> Unit) {
    item(id) { Column(Modifier.fillMaxWidth().padding(bottom=10.dp)) { content() } }
}

/** One lazy item per record: expanding a date does not compose the whole day above/below the viewport. */
internal fun LazyListScope.traceDaySection(day:TraceDay, today:LocalDate, open:Boolean, mostRecent:Boolean, toggle:()->Unit) {
    val hasRows=open && day.records.isNotEmpty()
    item("trace-day-${day.day}",contentType="day-header") {
        val shape=if(hasRows) RoundedCornerShape(topStart=20.dp,topEnd=20.dp) else RoundedCornerShape(20.dp)
        Column(Modifier.fillMaxWidth().padding(bottom=if(hasRows) 0.dp else 10.dp)
            .clip(shape).background(MaterialTheme.colorScheme.surface).padding(horizontal=14.dp,vertical=10.dp)) {
            TraceDayHeader(day,today,open,mostRecent,toggle)
        }
    }
    if(hasRows) itemsIndexed(day.records, key={index,_->"trace-entry-${day.day}-$index"},contentType={_,_->"trace-row"}) { index,record ->
        val colors=MaterialTheme.colorScheme
        val first=index==0
        val last=index==day.records.lastIndex
        val shape=if(last) RoundedCornerShape(bottomStart=20.dp,bottomEnd=20.dp) else androidx.compose.ui.graphics.RectangleShape
        Box(Modifier.animateItem(fadeInSpec=campusDisclosureTween(),placementSpec=null,fadeOutSpec=null)
            .fillMaxWidth().padding(bottom=if(last) 10.dp else 0.dp).clip(shape).background(colors.surface)
            .padding(start=14.dp,end=14.dp,bottom=if(last) 10.dp else 0.dp).drawWithCache {
                val start=Offset(13.dp.toPx(),if(first) 8.dp.toPx() else 0f)
                val end=Offset(start.x,if(last) (size.height-16.dp.toPx()).coerceAtLeast(start.y) else size.height)
                val stroke=1.dp.toPx()
                val dash=PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(),3.dp.toPx()))
                val line=colors.primary.copy(alpha=.24f)
                onDrawBehind { if(day.records.size>1) drawLine(line,start,end,strokeWidth=stroke,pathEffect=dash) }
            }) { TraceRecordLine(record) }
    }
}

@Composable
private fun TraceDayHeader(day: TraceDay, today: LocalDate, open:Boolean, mostRecent: Boolean,toggle:()->Unit) {
    val colors=MaterialTheme.colorScheme
    val badge=when { day.day==today->"今天"; mostRecent->"最近记录"; else->null }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(11.dp))
                .semantics { stateDescription = if (open) "已展开" else "已收起" }
                .clickable(role = Role.Button, onClickLabel = if (open) "收起记录" else "展开记录") { toggle() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(40.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                Mark(mapCalendar, 19.dp, colors.primary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(traceDateLabel.format(day.day), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, color = if (badge != null) colors.primary else colors.onSurface)
                Text(listOfNotNull(badge, "${day.records.size} 条").joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            CampusDisclosureMark(open, 18.dp)
        }
}

@Composable
private fun TraceRecordLine(row: TraceRow) {
    val colors = MaterialTheme.colorScheme
    val icon = when (tracePlaceKind(row.place)) {
        TracePlaceKind.Library -> Glyph.book
        TracePlaceKind.Residence -> Glyph.home
        TracePlaceKind.Class -> mapBuilding
        TracePlaceKind.Dining -> mapDining
        TracePlaceKind.Gate -> mapGate
        TracePlaceKind.Place -> Glyph.pin
    }

    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(26.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Mark(icon, 15.dp, colors.primary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(row.place, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            val bits = listOfNotNull(
                row.time.substringAfter(' '),
                when (row.direction) { "in" -> "进"; "out" -> "出"; else -> null },
                row.gate.takeIf { it.isNotBlank() }?.let { "门禁 $it" },
            )
            Text(bits.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}
