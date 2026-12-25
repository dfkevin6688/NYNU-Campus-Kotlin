package cn.nynu.campusdemo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.time.LocalDateTime
import java.time.LocalTime

internal fun timetableWeek(requested: Int, current: Int, weeks: List<Int>): Int =
    requested.takeIf { it in weeks } ?: current

internal const val TIMETABLE_MAX_PERIODS = 10

internal fun timetableDays(rows: List<Occurrence>) =
    (1..7).filter { day -> day <= 5 || rows.any { it.day == day } }

internal fun timetablePeriods(rows: List<Occurrence>, slotCount: Int) =
    maxOf(8, slotCount, rows.maxOfOrNull { it.start + it.length - 1 } ?: 0).coerceAtMost(TIMETABLE_MAX_PERIODS)

// Using common pixel edges avoids rounding each row independently; even the last slot
// and weekend column end exactly at the measured viewport edge, not behind the nav bar.
internal fun timetableEdges(size: Int, count: Int): List<Int> =
    (0..count).map { i -> (size.toLong() * i / count).toInt() }

/** Minimum date font size tried before switching the whole header to the two-line layout. */
internal const val TIMETABLE_DATE_MIN_SP = 11f

/** How the header renders each weekday's day-of-month. Never hides the date. */
internal sealed interface TimetableDateFit {
    /** Weekday and date share one row; date is shrunk (if needed) to this size. */
    data class Inline(val dateSizeSp: Float) : TimetableDateFit
    /** Weekday above date, used when even the minimum inline size cannot fit. */
    data object Stacked : TimetableDateFit
}

/**
 * Picks the header date layout from the worst-case two-digit date ("88") and the
 * widest weekday label, never from the current week's actual digits. The mode
 * therefore depends only on screen width and style, so consecutive weeks look
 * the same, and the date is always shown (inline at the largest fitting size,
 * or stacked when even [minSizeSp] would overflow).
 */
internal fun timetableDateFit(
    columnWidthPx: Int,
    dayWidthPx: Int,
    extraWidthPx: Int,
    baseSizeSp: Float,
    minSizeSp: Float = TIMETABLE_DATE_MIN_SP,
    stepSp: Float = 0.5f,
    dateWidthAt: (Float) -> Int,
): TimetableDateFit {
    if (columnWidthPx <= 0) return TimetableDateFit.Stacked
    val fixed = dayWidthPx + extraWidthPx
    val floor = minOf(baseSizeSp, minSizeSp)
    var size = baseSizeSp
    while (size >= floor - 1e-4f) {
        if (fixed + dateWidthAt(size) <= columnWidthPx) return TimetableDateFit.Inline(size)
        size -= stepSp
    }
    return TimetableDateFit.Stacked
}

// CampusClock can return the same 90-minute range for both halves of a pair.
// Interpolate across that whole span. Breaks occupy no rows in the fitted grid.
internal fun timetablePosition(bells: List<String>, time: LocalTime): Float? {
    val minute = time.hour * 60 + time.minute
    var index = 0
    while (index < bells.size) {
        val range = bells[index]
        if (range.isEmpty()) return null
        val start = LocalTime.parse(range.take(5)).toSecondOfDay() / 60
        val end = LocalTime.parse(range.substring(6, 11)).toSecondOfDay() / 60
        if (minute < start) return if (index == 0) null else index.toFloat()
        val span = if ("所属时段" in range && bells.getOrNull(index + 1) == range) 2 else 1
        if (minute < end) return index + span * (minute - start).toFloat() / (end - start)
        index += span
    }
    return null
}

internal fun Occurrence.inProgress(time: LocalTime): Boolean =
    this.time.length >= 11 && "所属时段" !in this.time &&
        time >= LocalTime.parse(this.time.take(5)) && time < LocalTime.parse(this.time.substring(6, 11))

@Composable
internal fun FittedTimetableGrid(
    data: Schedule, week: Int, now: LocalDateTime, weekly: Boolean, selected: Int, style: ScheduleStyle,
    reveal: TimetableRevealStage = TimetableRevealStage.All,
    choose: (Int) -> Unit, show: (List<Occurrence>) -> Unit
) {
    // Keep the school grid at ten periods without rewriting imported data or lesson details.
    val all = remember(data.rows, week) { agenda(data.rows, week).filter { it.start in 1..TIMETABLE_MAX_PERIODS } }
    val today = now.toLocalDate()
    val days = remember(all) { timetableDays(all) }
    val monday = data.termStart.plusWeeks(week - 1L)
    val focus = selected.takeIf { it in days } ?: days.find { monday.plusDays(it - 1L) == today } ?: 1
    val count = remember(all, data.slots) { timetablePeriods(all, data.slots.size) }
    val cols = if (weekly) days else listOf(focus)
    val groups = remember(all) { all.groupBy(Occurrence::day).mapValues { gridGroups(it.value) } }
    val todayColumn = cols.indexOfFirst { monday.plusDays(it - 1L) == today }
    val axisDay = if (todayColumn >= 0) today else monday.plusDays(focus - 1L)
    val bells = remember(axisDay, count, data.slots) {
        (1..count).map { CampusClock.range(axisDay, it, 1, data.slots) }
    }
    val position = remember(todayColumn, week, data.covered, bells, now) {
        if (todayColumn >= 0 && week in data.covered) timetablePosition(bells, now.toLocalTime()) else null
    }
    val palette = MaterialTheme.colorScheme
    val muted = palette.onSurface.copy(.73f)
    val shape = RoundedCornerShape(16.dp)
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 48)
    val dayStyle = TextStyle(fontSize = style.scaled(12).sp)
    val dateStyle = TextStyle(fontSize = style.scaled(15).sp, fontWeight = FontWeight.Bold)
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 2.dp)) {
        val axis = minOf(43.dp, maxWidth * .14f)
        val widthPx = with(density) { maxWidth.roundToPx() }
        val axisPx = with(density) { axis.roundToPx() }
        val dateEdges = remember(widthPx, axisPx, days.size) { timetableEdges(widthPx - axisPx, days.size) }
        val columns = remember(widthPx, axisPx, cols.size) { timetableEdges(widthPx - axisPx, cols.size) }
        // Decide for the whole header from the widest (two-digit) date, so dates
        // are always shown and never change visibility from week to week.
        val headerDateFit = remember(dateEdges, days, dayStyle, dateStyle, density, measurer) {
            val columnWidth = days.indices.minOf { dateEdges[it + 1] - dateEdges[it] }
            val extraWidth = with(density) { 7.dp.roundToPx() }
            val dayWidth = days.maxOf { day ->
                val label = "周" + "一二三四五六日"[day - 1]
                measurer.measure(label, dayStyle, maxLines = 1, softWrap = false).size.width
            }
            timetableDateFit(
                columnWidthPx = columnWidth,
                dayWidthPx = dayWidth,
                extraWidthPx = extraWidth,
                baseSizeSp = style.scaled(15).toFloat(),
            ) { size ->
                measurer.measure("88", dateStyle.copy(fontSize = size.sp), maxLines = 1, softWrap = false).size.width
            }
        }
        fun Int.dpAtDensity() = with(density) { toDp() }
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(48.dp)) {
                Text(axisDay.monthValue.toString() + "月",
                    Modifier.align(Alignment.CenterStart).width(axis), textAlign = TextAlign.Center,
                    fontSize = style.scaled(12).sp, color = muted, maxLines = 1)
                days.forEachIndexed { index, day ->
                    val date = monday.plusDays(day - 1L)
                    val pick = (date == today && weekly) || (!weekly && day == focus)
                    val color = if (pick) palette.primary else palette.onSurface
                    val weekday = "一二三四五六日"[day - 1]
                    Row(Modifier.offset { IntOffset(axisPx + dateEdges[index], 0) }
                        .width((dateEdges[index + 1] - dateEdges[index]).dpAtDensity()).fillMaxHeight()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (pick) palette.primary.copy(.085f) else Color.Transparent)
                        .clickable(role = Role.Button, onClickLabel = "查看当天课表") { choose(day) }
                        .semantics {
                            this.selected = pick
                            contentDescription = "${date.monthValue}月${date.dayOfMonth}日，周$weekday"
                        }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        val layout = headerDateFit
                        if (layout is TimetableDateFit.Inline) {
                            Text("周$weekday", style = dayStyle, color = color.copy(.82f),
                                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(3.dp))
                            Text(date.dayOfMonth.toString(), style = dateStyle.copy(fontSize = layout.dateSizeSp.sp),
                                color = color, maxLines = 1, softWrap = false)
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Text("周$weekday", style = dayStyle.copy(lineHeight = dayStyle.fontSize * 1.05f),
                                    color = color.copy(.82f), maxLines = 1, softWrap = false)
                                Text(date.dayOfMonth.toString(),
                                    style = dateStyle.copy(lineHeight = dateStyle.fontSize * 1.05f),
                                    color = color, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()
                .background(palette.surface.copy(.43f), shape).border(1.dp, palette.outline.copy(.16f), shape)) {
                val heightPx = with(density) { maxHeight.roundToPx() }
                val rows = remember(heightPx, count) { timetableEdges(heightPx, count) }
                Canvas(Modifier.matchParentSize().clip(shape)) {
                    if (todayColumn >= 0) {
                        drawRect(palette.primary.copy(.045f), Offset((axisPx + columns[todayColumn]).toFloat(), 0f),
                            Size((columns[todayColumn + 1] - columns[todayColumn]).toFloat(), size.height))
                    }
                    for (index in 1 until count) {
                        val y = rows[index].toFloat()
                        val section = index == 4 || index == 8
                        drawLine(muted.copy(if (section) .17f else .085f),
                            Offset(2f, y), Offset(size.width - 2f, y), if (section) 1.25.dp.toPx() else 1.dp.toPx())
                    }
                    for (index in cols.indices) {
                        val x = (axisPx + columns[index]).toFloat()
                        drawLine(muted.copy(.065f), Offset(x, 1f), Offset(x, size.height - 1f), 1.dp.toPx())
                    }
                }
                for (index in 0 until count) {
                    val height = (rows[index + 1] - rows[index]).dpAtDensity()
                    TimetablePeriod(index + 1, bells[index], height, style, muted,
                        Modifier.offset { IntOffset(0, rows[index]) }.width(axis).height(height))
                }
                val cellPadding = 1.5.dp
                val cellPaddingPx = with(density) { cellPadding.roundToPx() } * 2
                // First-frame split: the grid header/lines/period labels are the shell; lesson
                // cards (composition + text measurement) arrive in two batches on the next two
                // frames. Card offsets/sizes are absolute, so adding them never reflows the grid.
                // This also applies to a week page first composed during a horizontal swipe.
                val cards = remember(cols, groups) {
                    cols.flatMapIndexed { column, day -> groups[day].orEmpty().map { column to it } }
                }
                val shownCards = cards.take(timetableRevealCount(cards.size, reveal))
                for ((column, group) in shownCards) {
                    val first = group.first().start - 1
                    val last = group.maxOf { it.start + it.length - 1 }.coerceAtMost(count)
                    val active = column == todayColumn && position != null &&
                        group.any { it.inProgress(now.toLocalTime()) }
                    val cellWidth = columns[column + 1] - columns[column]
                    val cellHeight = rows[last] - rows[first]
                    // Feed the already known pixel bounds to the card instead of
                    // subcomposing every card during pager measurement.
                    FittedLessonCard(
                        group = group,
                        modifier = Modifier.offset { IntOffset(axisPx + columns[column], rows[first]) }
                            .size(cellWidth.dpAtDensity(), cellHeight.dpAtDensity()).padding(cellPadding),
                        widthPx = (cellWidth - cellPaddingPx).coerceAtLeast(0),
                        heightPx = (cellHeight - cellPaddingPx).coerceAtLeast(0),
                        style = style,
                        active = active,
                        measurer = measurer,
                    ) { show(group) }
                }
                if (reveal != TimetableRevealStage.Shell && position != null) {
                    val index = position.toInt()
                    val y = rows[index] + (position - index) * (rows[index + 1] - rows[index])
                    val left = (axisPx + columns[todayColumn]).toFloat()
                    val right = (axisPx + columns[todayColumn + 1]).toFloat()
                    val overCard = groups[cols[todayColumn]].orEmpty().any { group ->
                        position > group.first().start - 1 && position < group.maxOf { it.start + it.length - 1 }
                    }
                    Canvas(Modifier.matchParentSize()) {
                        // Keep the marker on the card edge when a line would cross text.
                        if (!overCard) drawLine(palette.primary, Offset(left, y), Offset(right, y), 1.5.dp.toPx())
                        val dot = Offset(left + 1.dp.toPx(), y)
                        drawCircle(palette.surface, 4.dp.toPx(), dot)
                        drawCircle(palette.primary, 3.dp.toPx(), dot)
                    }
                }
                if (week !in data.covered || cols.none { groups[it]?.isNotEmpty() == true }) {
                    Text(if (week !in data.covered) "本机没有本周课表" else if (weekly) "本周没有课程" else "当天没有课程",
                        Modifier.align(Alignment.Center).background(palette.surface, CircleShape).padding(16.dp), color = muted)
                }
            }
        }
    }
}

/** Reveal order for timetable lessons: grid shell, first half of cards, then all cards. */
internal enum class TimetableRevealStage { Shell, FirstBatch, All }

/** Number of lesson cards to compose for a reveal stage; kept pure for unit testing. */
internal fun timetableRevealCount(total: Int, stage: TimetableRevealStage): Int = when (stage) {
    TimetableRevealStage.Shell -> 0
    TimetableRevealStage.FirstBatch -> (total + 1) / 2
    TimetableRevealStage.All -> total
}

@Composable
private fun TimetablePeriod(number: Int, time: String, height: Dp, style: ScheduleStyle,
                            muted: Color, modifier: Modifier) {
    val density = LocalDensity.current
    val showTime = time.isNotEmpty() && height >= 35.dp
    val large = height >= 47.dp
    val numberSize = minOf(style.scaled(12), with(density) { (height * if (showTime) .36f else .70f).toSp().value }).coerceAtLeast(1f)
    val timeSize = minOf(style.scaled(9), with(density) { (height * if (large) .23f else .31f).toSp().value }).coerceAtLeast(1f)
    Column(modifier.semantics { contentDescription = "第${number}节，$time" },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(number.toString(), fontSize = numberSize.sp, lineHeight = (numberSize * 1.04f).sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
        if (showTime) {
            val label = if ("所属时段" in time) "连节"
                else if (large) time.take(5) + "\n" + time.substring(6, 11) else time.take(5)
            Text(label, style = TextStyle(fontFeatureSettings = "tnum"), color = muted,
                fontSize = timeSize.sp, lineHeight = (timeSize * 1.08f).sp,
                textAlign = TextAlign.Center, maxLines = if (large) 2 else 1)
        }
    }
}

private val numberedRoom = Regex("""^(.+?楼)\s*([A-Za-z]?\d{2,4}[A-Za-z]?)(?:[（(].*?[）)])?$""")

// Only the card uses abbreviated labels. Keep the original room for details and accessibility.
internal fun roomLabel(room: String, lines: Int, compact: Boolean = false, fits: (String, Int) -> Boolean): String {
    val (building, number) = numberedRoom.matchEntire(room)?.destructured ?: return room
    if (fits(room, 1)) return room
    val name = building.removeSuffix("教学楼")
    if (compact && name != building && name.isNotBlank() && fits(name + number, 1)) return name + number
    if (lines > 1 && room.endsWith(number) && fits("$building\n$number", 2)) return "$building\n$number"
    if (!room.endsWith(number) && fits(room, lines)) return room
    val separator = if (lines == 1) " " else "\n"
    val labels = if (name == building || name.isBlank()) listOf(building) else listOf(name + "楼", name)
    return labels.map { it + separator + number }.firstOrNull { fits(it, lines) } ?: number
}

@Composable
private fun FittedLessonCard(
    group: List<Occurrence>, modifier: Modifier, widthPx: Int, heightPx: Int,
    style: ScheduleStyle, active: Boolean, measurer: TextMeasurer, click: () -> Unit,
) {
    val row = group.first()
    val dark = isSystemInDarkTheme()
    val palette = MaterialTheme.colorScheme
    val accent = when (row.method) { "考试" -> timetableExam; "考查" -> timetableCheck; else -> palette.primary }
    val bg = when (row.method) {
        "考试" -> if (dark) Color(0xff592e49) else Color(0xffffe6ee)
        "考查" -> if (dark) Color(0xff154e4c) else Color(0xffdaf6f0)
        else -> if (dark) Color(0xff284361) else Color(0xffdfedfc)
    }
    val badge = if (group.size > 1) group.size.toString() + " 项冲突" else row.badge
    val density = LocalDensity.current
    val maxWidth = with(density) { widthPx.toDp() }
    val maxHeight = with(density) { heightPx.toDp() }
    val radius = minOf(style.radius.dp, maxWidth / 2, maxHeight / 2)
    val shape = RoundedCornerShape(radius)
    // Give the top and bottom text lines clearance on highly rounded cards.
    val inset = ((radius - 14.dp) * .42f).coerceAtLeast(0.dp)
    val showRoom = group.size == 1 && row.room.isNotBlank() && maxHeight >= 70.dp && maxWidth >= 38.dp
    val showBadge = badge.isNotEmpty() && maxHeight >= 78.dp && maxWidth >= 46.dp
    val roomLines = if (maxHeight >= 94.dp) 2 else 1
    val labelHeight = (maxHeight - inset * 2) * when {
        showRoom && showBadge -> .54f
        showRoom || showBadge -> .68f
        else -> .90f
    }
    val textSize = minOf(
        style.scaled(when {
            maxWidth < 50.dp -> 11
            maxWidth < 56.dp -> 12
            maxWidth < 72.dp -> 13
            else -> 16
        }),
        with(density) { (labelHeight * .82f).toSp().value }
    ).coerceAtLeast(1f).sp
    val tight = maxHeight < with(density) { textSize.toDp() * 7.6f }
    val line = textSize * if (tight) 1.12f else 1.17f
    val lines = (labelHeight / with(density) { line.toDp() }).toInt().coerceIn(1, if (showRoom) 3 else 4)
    val compactRoom = tight && showBadge
    val roomFont = style.scaled(if (maxWidth < 56.dp) 9 else 10).sp * if (compactRoom) .9f else 1f
    val roomStyle = TextStyle(fontSize = roomFont, lineHeight = roomFont * 1.16f, letterSpacing = 0.sp,
        textAlign = TextAlign.Center, lineBreak = LineBreak.Heading)
    val contentWidth = (widthPx - with(density) { 2.dp.roundToPx() } * 2).coerceAtLeast(1)
    val room = remember(row.room, roomStyle, roomLines, showRoom, compactRoom, contentWidth, measurer) {
        if (!showRoom) "" else roomLabel(row.room, roomLines, compactRoom) { candidate, limit ->
            !measurer.measure(candidate, roomStyle, maxLines = limit,
                constraints = Constraints(maxWidth = contentWidth)).hasVisualOverflow
        }
    }
    val titleStyle = TextStyle(fontSize = textSize, lineHeight = line, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center, lineBreak = LineBreak.Heading)
    val title = remember(row.name, titleStyle, lines, contentWidth, measurer) {
        val name = row.name
        if (lines > 1 && name.startsWith("大学") && name.length == 5 &&
            name.last() in "一二三四五六七八九十123456789ⅠⅡⅢⅣ" &&
            measurer.measure(name, titleStyle, softWrap = false).size.width > contentWidth)
            "大学\n" + name.drop(2)
        else name
    }
    val description = remember(group) {
        group.joinToString("；") {
            listOf(it.name, it.room, it.time, it.method.ifEmpty { "考核待确认" })
                .filter { value -> value.isNotBlank() }.joinToString("，")
        }
    }
    Box(modifier.clip(shape).background(bg).border(
        if (active) 1.5.dp else 1.dp, if (active) palette.primary.copy(.76f) else accent.copy(.22f), shape)
        .clickable(role = Role.Button, onClickLabel = "查看课程详情", onClick = click)
        .semantics {
            contentDescription = (if (active) "正在上课，" else "") +
                if (group.size > 1) "$badge，$description" else description
        },
        contentAlignment = Alignment.Center) {
        Column(Modifier.padding(horizontal = 2.dp, vertical = inset + if (tight) 1.dp else 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, Modifier.weight(1f, fill = false), style = titleStyle, maxLines = lines, overflow = TextOverflow.Ellipsis)
            if (showRoom) Text(room, Modifier.padding(top = if (tight) 1.dp else 3.dp), style = roomStyle,
                color = palette.onSurface.copy(.78f), maxLines = roomLines, overflow = TextOverflow.Ellipsis)
            if (showBadge) Text(badge, fontSize = style.scaled(9).sp, lineHeight = 11.sp,
                color = when {
                    dark -> palette.onSurface
                    row.method == "考试" -> Color(0xffa92959)
                    row.method == "考查" -> Color(0xff09695c)
                    else -> accent
                }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (group.size > 1 && !showBadge) {
            Box(Modifier.align(Alignment.TopEnd).padding(2.dp + radius * .26f).size(4.dp).background(palette.error, CircleShape))
        }
    }
}
