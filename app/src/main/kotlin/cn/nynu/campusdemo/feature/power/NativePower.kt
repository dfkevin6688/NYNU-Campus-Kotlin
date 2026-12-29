package cn.nynu.campusdemo.feature.power

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale
import cn.nynu.campusdemo.CampusServiceCard
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.common.rememberResumedNow
import cn.nynu.campusdemo.serviceRefreshIcon

@Composable
internal fun NativePower(
    display: NativeDormRefresh.Display,
    compatibilityBusy: Boolean,
    compatibilityIssue: String,
    actionsReady: Boolean,
    historyReady: Boolean,
    details: Boolean,
    refreshInHeader: Boolean = false,
    nowOverride: Long? = null,
    action: (String) -> Unit,
) {
    val room = display.room.orEmpty()
    val model = remember(display.ledger) { PowerLedgerView(display.ledger) }
    val busy = display.busy || compatibilityBusy
    val issue = display.issue ?: compatibilityIssue
    val colors = MaterialTheme.colorScheme
    // Local clock only: do not trigger network reads on a time or day change; paused in background.
    val clock = rememberResumedNow(alignToMinute = true).toEpochMilli()
    val now = nowOverride ?: clock
    var window by rememberSaveable { mutableIntStateOf(7) }
    val days = remember(model, window, now) { powerBalanceDays(model.points, now, window) }

    val usage = remember(model, now) { recentPowerUsage(model, now) }
    val estimate = usage?.daysLeft
    var expanded by remember(room, details) { mutableStateOf(details) }
    val rowCount = model.rowCount(expanded)

    LazyColumn(
        modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
    ) {
        item(key = "balance") {
            Box(Modifier.padding(bottom = 12.dp)) {
                DormReading(room, model.current, dormLightsOn(now), estimate, actionsReady && !busy) { action("pick") }
            }
        }
        if (issue.isNotEmpty()) item {
            Box(Modifier.padding(bottom = 12.dp)) {
                CampusServiceCard { Text(issue, style = MaterialTheme.typography.bodyMedium, color = colors.error) }
            }
        }
        if (powerSettling(now)) item {
            Box(Modifier.padding(bottom = 12.dp)) {
                CampusServiceCard {
                    Text("22:40–次日 02:30 为官方结算时段，期间暂停查询。",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
        if (!refreshInHeader) item(key = "refresh") {
            Box(Modifier.padding(bottom = 12.dp)) {
                PowerAction(
                    if (busy) "刷新中" else "刷新", serviceRefreshIcon,
                    actionsReady && !busy && room.isNotEmpty(), Modifier.fillMaxWidth(),
                ) { action("refresh") }
            }
        }
        if (model.points.isNotEmpty()) {
            item(key = "trend") {
                Box(Modifier.padding(bottom = 12.dp)) { BalanceChart(days, window) { window = it } }
            }
            val recentCharge = model.stats.charges.lastOrNull()
            if (usage != null || recentCharge != null) item(key = "stats") {
                Box(Modifier.padding(bottom = 12.dp)) {
                    CampusServiceCard {
                        if (usage != null) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                PowerMetric("日均用电", powerAmount(usage.daily) + " 度", Modifier.weight(1f))
                                if (estimate != null)
                                    PowerMetric("预计可用", "%.1f 天".format(Locale.CHINA, estimate), Modifier.weight(1f))
                            }
                            Text("按最近 15 天窗口内有效记录估算；超出窗口期的记录自动移出，余额增加的时段不计入；仅供参考。",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        if (recentCharge != null) {
                            Text("最近一次余额增加 " + powerAmount(recentCharge.power) + " 度",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (historyReady || details || model.points.isNotEmpty()) item(key = "history-title") {
            val empty = model.points.isEmpty()
            val bottom = if (rowCount == 0) 20.dp else 0.dp
            Surface(
                onClick = { expanded = !expanded },
                enabled = !empty,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp, 20.dp, bottom, bottom),
                color = colors.surface,
            ) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("查询记录", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Text(if (empty) "暂无记录" else "共 " + model.points.size + " 条",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (!empty) {
                        Text(if (expanded) "收起" else "展开", color = colors.primary,
                            style = MaterialTheme.typography.labelLarge)
                        Mark(if (expanded) Glyph.chevronUp else Glyph.chevronDown, 16.dp, colors.primary)
                    }
                }
            }
        }
        // Independent lazy items, but one continuous card: no external row spacing, only an inset divider.
        items(rowCount, key = { model.row(it).at }) { index ->
            val point = model.row(index)
            val change = model.change(index)
            val shape = if (index + 1 == rowCount) RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
                else androidx.compose.ui.graphics.RectangleShape
            Surface(Modifier.fillMaxWidth(), shape = shape, color = colors.surface) {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    HorizontalDivider(color = colors.onSurface.copy(alpha = .09f))
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(powerTime(point.at), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant)
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                            Text(powerAmount(point.power) + " 度", style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                            change?.let {
                                val sign = if (it > 0) "↑ " else "↓ "
                                Text(sign + powerAmount(kotlin.math.abs(it)) + " 度", style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun DormReading(room: String, reading: PowerPoint?, night: Boolean, estimate: Double?, canPick: Boolean, pick: () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    val sky = if (night) listOf(Color(0xFF132C51), Color(0xFF305981))
        else listOf(Color(0xFFCFEDFF), Color(0xFFE4FBED))
    val ink = if (night) Color(0xFFF6FCFF) else Color(0xFF113D50)
    val secondary = if (night) Color(0xFFCCE3F9) else Color(0xFF345D6E)
    // Balance warnings use the same guarded forecast as the statistics, never an invented meter threshold.
    val warning = when {
        reading?.power == 0.0 -> "余额为零"
        estimate != null && estimate <= 1.0 -> "预计可用不超过一天"
        else -> null
    }
    val accent = when {
        warning != null -> if (night) Color(0xFFFFC078) else Color(0xFFA9450B)
        night -> Color(0xFF9FF3DF)
        else -> Color(0xFF006D61)
    }
    Box(
        Modifier.fillMaxWidth().clip(shape).background(Brush.verticalGradient(sky))
            .border(1.dp, ink.copy(alpha = .1f), shape),
    ) {
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.BottomEnd) {
            DormPowerScene(night, Modifier.fillMaxWidth(.47f).fillMaxHeight())
        }
        Column(
            Modifier.fillMaxWidth(.55f).heightIn(min = 174.dp).padding(start = 17.dp, end = 5.dp, top = 17.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        ) {
            Surface(onClick = pick, enabled = canPick, shape = RoundedCornerShape(16.dp),
                color = ink.copy(alpha = .08f), contentColor = ink) {
                Row(Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Mark(Glyph.pin, 15.dp, ink)
                    Text(if (room.isEmpty()) "选择宿舍" else "切换宿舍",
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
            }
            if (room.isNotEmpty()) Text(room.replace(" · ", "　"), color = ink, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    reading?.let { powerAmount(it.power) } ?: "—",
                    modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
                    style = MaterialTheme.typography.displayMedium.copy(color = accent,
                        fontWeight = FontWeight.Bold, lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified),
                    autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 44.sp),
                    maxLines = 1,
                )
                Text("度", Modifier.padding(start = 4.dp).alignByBaseline(), color = accent,
                    fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            }
            Text("剩余电量", color = ink, style = MaterialTheme.typography.bodyMedium)
            if (warning != null) Text(warning, color = accent, style = MaterialTheme.typography.labelMedium)
            Text(reading?.let { powerTime(it.at) + " 更新" } ?: if (room.isEmpty()) "请先选择宿舍" else "暂无读数",
                color = secondary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PowerAction(
    label: String, icon: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tint = colors.primary
    FilledTonalButton(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 54.dp),
        shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = colors.surface, contentColor = tint,
            disabledContainerColor = colors.surface, disabledContentColor = colors.onSurfaceVariant.copy(alpha = .54f),
        ),
    ) {
        Box(Modifier.size(32.dp).background(tint.copy(alpha = if (enabled) .12f else .03f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center) { Mark(icon, 19.dp) }
        Spacer(Modifier.width(7.dp))
        Text(label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun PowerMetric(label: String, value: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun BalanceChart(days: List<PowerBalanceDay>, window: Int, choose: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val readings = days.mapNotNull { it.reading }
    val peak = readings.maxOfOrNull { it.power } ?: 0.0
    val tint = colors.primary
    CampusServiceCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("余额趋势", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, color = colors.onSurface)
            Row(
                Modifier.selectableGroup().clip(RoundedCornerShape(16.dp))
                    .background(colors.primary.copy(alpha = .09f)).padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (count in listOf(7, 30)) {
                    val selected = count == window
                    Box(
                        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                            .background(if (selected) tint else Color.Transparent)
                            .selectable(selected = selected, role = Role.Tab, onClick = { choose(count) })
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("近" + count + "天", style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            color = if (selected) colors.onPrimary else tint)
                    }
                }
            }
        }
        if (readings.isEmpty()) {
            Text("这段时间没有查询记录", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        } else {
            val chartMint = if (colors.surface.luminance() < .45f) Color(0xFF65CDB4) else Color(0xFF29A991)
            val description = readings.joinToString("，") { powerTime(it.at).take(5) + " " + powerAmount(it.power) + " 度" }
            Text("最高 " + powerAmount(peak) + " 度", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Canvas(Modifier.fillMaxWidth().height(98.dp).semantics { contentDescription = description }) {
                val step = size.width / days.size
                val width = minOf(step * .7f, 24.dp.toPx())
                val h = size.height - 3.dp.toPx()
                for (i in 0..2) {
                    val y = h * i / 2
                    drawLine(colors.onSurface.copy(alpha = .10f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                }
                days.forEachIndexed { index, day ->
                    val amount = day.reading?.power ?: return@forEachIndexed
                    val x = step * (index + .5f)
                    if (amount == 0.0) {
                        drawCircle(tint, 2.5.dp.toPx(), Offset(x, h))
                    } else {
                        val bar = (h * (amount / peak).toFloat()).coerceAtLeast(1.dp.toPx())
                        drawRoundRect(
                            Brush.verticalGradient(listOf(tint, chartMint), h - bar, h),
                            Offset(x - width / 2, h - bar), Size(width, bar), CornerRadius(width * .38f),
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (day in listOf(days.first(), days[days.lastIndex / 2], days.last())) {
                    Text(day.date.toString().takeLast(5), style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
            }
            Text("每日末次读数 · 空白表示未查询", style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
        }
    }
}
