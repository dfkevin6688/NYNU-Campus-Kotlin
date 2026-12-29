package cn.nynu.campusdemo.feature.academic

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class RoomWeekBand(val start: Int, val end: Int, val occupied: Boolean?)

private val periodPattern = Regex("(?:第\\s*)?([1-9][0-9]?)(?:\\s*节)?")
private fun roomPeriodNumber(label: String): Int? =
    periodPattern.matchEntire(label.trim())?.groupValues?.get(1)?.toInt()

/** Only merge adjacent, proven consecutive periods on the same day. */
internal fun roomWeekBands(schedule: List<Pair<String, List<Boolean>>>, day: Int): List<RoomWeekBand> {
    if (schedule.isEmpty()) return emptyList()
    val out = mutableListOf<RoomWeekBand>()
    var start = 0
    var occupied = schedule[0].second.getOrNull(day)
    var previous = roomPeriodNumber(schedule[0].first)
    for (index in 1 until schedule.size) {
        val next = schedule[index].second.getOrNull(day)
        val period = roomPeriodNumber(schedule[index].first)
        if (next != occupied || previous == null || period != previous + 1) {
            out.add(RoomWeekBand(start, index - 1, occupied))
            start = index
            occupied = next
        }
        previous = period
    }
    out.add(RoomWeekBand(start, schedule.lastIndex, occupied))
    return out
}

@Composable
internal fun RoomWeekSchedule(schedule: List<Pair<String, List<Boolean>>>) {
    val days = "一二三四五六日"
    val week = remember(schedule) { days.indices.map { roomWeekBands(schedule, it) } }
    val colors = MaterialTheme.colorScheme
    val emptyTint = academicTint(.17f)
    val occupiedTint = colors.onSurface.copy(alpha = .07f)
    val unknownTint = colors.onSurface.copy(alpha = .025f)
    val gap = 4.dp
    val axis = 27.dp
    val rowHeight = 26.dp
    val markerShape = RoundedCornerShape(7.dp)
    AcademicPanel {
        Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) {
            RoomWeekLegend("空闲", emptyTint)
            RoomWeekLegend("占用", occupiedTint)
            if (week.any { day -> day.any { it.occupied == null } }) RoomWeekLegend("未知", unknownTint)
        }
        HorizontalDivider(color = colors.onSurface.copy(alpha = .09f))
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(axis), contentAlignment = Alignment.Center) {
                Text("节次", color = academicMuted(), style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
            days.forEach { day ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(day.toString(), color = academicMuted(), style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clearAndSetSemantics { contentDescription = "星期$day" })
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Column(Modifier.width(axis)) {
                schedule.forEach { (period, _) ->
                    Box(Modifier.fillMaxWidth().height(rowHeight), contentAlignment = Alignment.Center) {
                        Text(roomPeriodNumber(period)?.toString() ?: period, color = academicMuted(),
                            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            week.forEachIndexed { day, bands ->
                BoxWithConstraints(Modifier.weight(1f)) {
                    val labelStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                    val measure = rememberTextMeasurer()
                    val labelWidth = with(LocalDensity.current) { (maxWidth - 2.dp).roundToPx() }
                    Column {
                        bands.forEach { band ->
                            val first = schedule[band.start].first
                            val last = schedule[band.end].first
                            val from = roomPeriodNumber(first)
                            val to = roomPeriodNumber(last)
                            val range = when {
                                from == null || to == null -> "空"
                                from == to -> from.toString()
                                else -> "$from–$to"
                            }
                            val state = when (band.occupied) { false -> "空闲"; true -> "占用"; null -> "未知" }
                            val tint = when (band.occupied) { false -> emptyTint; true -> occupiedTint; null -> unknownTint }
                            val periodDescription = if (band.start == band.end) {
                                from?.let { "第${it}节" } ?: first
                            } else "第${from}至第${to}节"
                            Box(
                                Modifier.fillMaxWidth().height(rowHeight * (band.end - band.start + 1))
                                    .clearAndSetSemantics {
                                        contentDescription = "星期${days[day]}，$periodDescription，$state"
                                    }
                                    .padding(vertical = 1.5.dp).background(tint, markerShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (band.occupied == false) {
                                    val full = if (range == "空") range else "${range}节"
                                    val label = when {
                                        measure.measure(full, labelStyle, maxLines = 1).size.width <= labelWidth -> full
                                        measure.measure(range, labelStyle, maxLines = 1).size.width <= labelWidth -> range
                                        else -> "空"
                                    }
                                    Text(label, style = labelStyle, color = colors.primary, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomWeekLegend(label: String, tint: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(tint, RoundedCornerShape(4.dp)))
        Text(label, style = MaterialTheme.typography.labelSmall, color = academicMuted())
    }
}
