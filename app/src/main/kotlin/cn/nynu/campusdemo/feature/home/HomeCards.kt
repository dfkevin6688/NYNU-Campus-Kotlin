package cn.nynu.campusdemo.feature.home

import androidx.compose.foundation.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.platform.LocalContext
import cn.nynu.campusdemo.feature.water.demoWaterPours
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.geometry.Offset
import cn.nynu.campusdemo.feature.water.dispenser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.nynu.campusdemo.feature.power.displayLabel
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.power.DormPowerScene
import cn.nynu.campusdemo.feature.learning.JournalGroup
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.feature.power.MeterCache
import cn.nynu.campusdemo.feature.power.NativeDormBinding
import cn.nynu.campusdemo.feature.power.PowerLedger
import cn.nynu.campusdemo.feature.power.PowerLedgerView
import cn.nynu.campusdemo.common.rememberStudyJournal
import cn.nynu.campusdemo.serviceValue
import cn.nynu.campusdemo.simulatorFlowsVisible
import cn.nynu.campusdemo.feature.learning.rememberLocalLearningDashboard
import cn.nynu.campusdemo.feature.power.dormLightsOn
import cn.nynu.campusdemo.feature.power.nativeDormScope
import cn.nynu.campusdemo.feature.power.powerAmount
import cn.nynu.campusdemo.feature.power.recentPowerUsage
import cn.nynu.campusdemo.feature.power.powerTime
import cn.nynu.campusdemo.feature.power.powerBalanceDays

internal fun HomeItem.description(): String = when {
    width == 1 -> if (tile == Tile.Tasks) "入口和待办数" else "快捷入口"
    tile == Tile.Agenda -> when {
        width == 2 -> "下一节课和上课提醒"
        height == 1 -> "顶部课程之后的安排和今日余课"
        height == 2 -> "当前及后续课程"
        else -> "全天课表"
    }
    tile == Tile.Power -> when {
        width == 4 -> "近七天趋势和日均用电"
        height == 2 -> "余电和预计使用天数"
        else -> "剩余电量"
    }
    tile == Tile.Laundry -> if (height == 1) "洗衣倒计时或常用设备空闲状态" else "多台收藏设备的状态和更新时间"
    tile == Tile.Water -> if (height == 1) "今日接水量" else "水量和今日消费"
    tile == Tile.Tasks -> when {
        width == 4 -> "课程、作业和截止时间"
        height == 2 -> "最近两项作业"
        else -> "未交和今日截止数"
    }
    else -> "横向入口"
}

@Composable
private fun Info(text: String, lines: Int = 2, color: Color = LocalContentColor.current.copy(alpha = .76f)) {
    Text(text, color = color, fontSize = 12.sp, lineHeight = 16.sp,
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Value(text: String, large: Boolean = false, color: Color = LocalContentColor.current) {
    val size = if (large) 22 else 16
    Text(text, color = color, fontWeight = FontWeight.Bold, fontSize = size.sp, lineHeight = (size+4).sp,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun HomeTile(item: HomeItem, plan: DailyPlan, now: Instant, state: CampusState, editing: Boolean = false) {
    val tile = item.tile
    val accent = when (tile) {
        Tile.Laundry -> if (isSystemInDarkTheme()) Color(0xff82dfcc) else Color(0xff117362)
        Tile.Tasks, Tile.Grades -> if (isSystemInDarkTheme()) Color(0xffc1baff) else Color(0xff5851ac)
        Tile.Cats -> if (isSystemInDarkTheme()) Color(0xffffc99c) else Color(0xff935625)
        else -> MaterialTheme.colorScheme.primary
    }
    val tasks = if (tile == Tile.Tasks) rememberLocalLearningDashboard(state, plan.date) else null
    val journal = tasks?.let { rememberStudyJournal(it) }
    val ready = tasks?.optBoolean("ready") == true && !tasks.optBoolean("authRequired") &&
        tasks.optBoolean("connected") && (tasks.optInt("format") != 2 || tasks.optLong("synced") > 0)
    if (item.width == 1) {
        Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box {
                Box(Modifier.size(36.dp).background(accent.copy(.11f), RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center) { Mark(tile.path, 21.dp, accent) }
                if (ready && journal != null && journal.tasks.isNotEmpty()) {
                    Badge(Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-4).dp)) {
                        Text(if (journal.tasks.size > 99) "99+" else journal.tasks.size.toString())
                    }
                }
            }
            Text(if (tile == Tile.Laundry) "洗衣机" else tile.label, Modifier.padding(top = 4.dp),
                fontSize = 13.sp, lineHeight = 17.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        return
    }
    if (tile == Tile.Laundry) {
        HomeLaundryAvailabilityCard(editing, compact = item.height == 1)
        return
    }
    val strip = if (tile == Tile.Agenda && item.width == 4 && item.height == 1) plan.strip(now) else null
    val tall = item.height > 1
    val wide = item.width == 4
    val background = Brush.linearGradient(listOf(accent.copy(if (tall) .10f else .05f), Color.Transparent))
    Column(Modifier.fillMaxSize().background(background)
        .padding(horizontal = if (wide) 16.dp else 12.dp, vertical = if (tall) 13.dp else 9.dp),
        verticalArrangement = Arrangement.spacedBy(if (tall) 7.dp else 4.dp, Alignment.CenterVertically)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val illustrated = tall && !wide && tile in listOf(Tile.Power, Tile.Water)
            if (!illustrated) Mark(tile.path, 17.dp, accent)
            val heading = if (illustrated && tile == Tile.Water) "今日接水" else tile.label
            Text(heading, Modifier.weight(1f), fontSize = if (illustrated) 16.sp else 14.sp,
                lineHeight = if (illustrated) 21.sp else 18.sp, fontWeight = FontWeight.SemiBold)
            if (illustrated) {
                val picture = Modifier.size(40.dp)
                when (tile) {
                    Tile.Power -> DormPowerScene(dormLightsOn(now.toEpochMilli()), picture)
                    Tile.Water -> {
                        val dark = isSystemInDarkTheme()
                        Canvas(picture) { scale(size.width / 148f, pivot = Offset.Zero) { dispenser(dark) } }
                    }
                    else -> Unit
                }
            }
            if (strip != null) Info(strip.hint, 1, accent)
            else if (wide && tile == Tile.Agenda && plan.available && plan.today.isNotEmpty())
                Info("共 ${plan.today.size} 门", 1, accent)
            else if (wide && ready && journal != null) Info("今日截止 ${journal.today} 项", 1, accent)
            else if (wide && tile == Tile.Power) Info("近 7 天", 1, accent)
        }
        when (tile) {
            Tile.Agenda -> if (strip == null) AgendaContent(item, plan, now, accent)
            else if (strip.course == null) Value(strip.title)
            else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(strip.title, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Info(requireNotNull(strip.course).periodLabel(), 1, accent)
                }
                Info(requireNotNull(strip.course).room.ifBlank { "地点待定" }, 1)
            }
            Tile.Power -> PowerContent(item, state.session.owner, now.toEpochMilli(), accent)
            Tile.Water -> WaterContent(plan.date, tall, accent)
            Tile.Tasks -> if (tasks != null && journal != null) {
                val summary = if (tasks.optBoolean("cacheOpening")) "读取中" else homeTaskSummary(tasks, journal)
                if (!tall || !ready || journal.tasks.isEmpty()) {
                    Value(summary, color = accent)
                    if (tall) Info(if (!ready) "点按查看学习通同步状态" else "上次同步没有未交作业")
                } else {
                    if (!wide) Info(summary, color = accent)
                    journal.tasks.take(if (wide) 4 else 2).forEachIndexed { index, task ->
                        if (index > 0) HorizontalDivider(color = accent.copy(.12f))
                        val overdue = task.group == JournalGroup.Overdue
                        val due = when {
                            overdue -> listOf(task.dateLabel, task.remaining.ifBlank { "已逾期" }).joinToString(" · ")
                            task.group == JournalGroup.Soon -> task.remaining
                            else -> task.dateLabel
                        }
                        val tint = if (task.group == JournalGroup.Soon || overdue) MaterialTheme.colorScheme.error else accent
                        Column {
                            Text(task.shortTitle, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = if (wide) 2 else 1, overflow = TextOverflow.Ellipsis)
                            Info(listOfNotNull(if (task.previous) "上次查到" else null,
                                task.course.takeIf { wide && it.isNotBlank() }, due).joinToString(" · "), 2, tint)
                        }
                    }
                }
            }
            else -> Info(when (tile) {
                Tile.Grades -> "查看学期成绩"
                Tile.Cats -> "校园猫图鉴"
                Tile.Library -> "借阅与馆藏"
                Tile.Climate -> "打开遥控器"
                Tile.Dryer -> "支付宝扫码"
                else -> "全部校园服务"
            })
        }
    }
}

@Composable
private fun AgendaContent(item: HomeItem, plan: DailyPlan, now: Instant, accent: Color) {
    if (!plan.available) { Value("待同步课表"); return }
    val remaining = plan.remaining(now)
    val next = remaining.firstOrNull() ?: plan.featured
    val status = when {
        remaining.isEmpty() && plan.today.isNotEmpty() -> "今日课程已结束"
        remaining.isEmpty() -> "今天没有课程"
        next != plan.featured -> "时间待确认"
        else -> plan.status
    }
    if (item.width == 2 || item.height == 1 || (remaining.isEmpty() && item.height != 3)) {
        if (next == null) { Value(status); return }
        val whenText = if (remaining.isEmpty()) plan.status else status
        if (remaining.isEmpty()) Info(status)
        Info(whenText, color = accent)
        Value(next.name)
        Info(next.periodLabel() + " · " + next.room.ifBlank { "地点待定" })
        return
    }
    val rows = if (item.height == 3) plan.today else remaining.take(2)
    if (rows.isEmpty()) { Value(status); return }
    rows.forEachIndexed { index, course ->
        if (index > 0) HorizontalDivider(color = accent.copy(.12f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text(if (lessonMinutes(course.time) == null) "待定" else course.time.take(5), fontSize = 15.sp,
                    fontWeight = FontWeight.Bold, color = accent)
                val end = course.start + course.length - 1
                Info(if (end == course.start) "第 ${course.start} 节" else "${course.start}–$end 节")
            }
            Column(Modifier.weight(1f)) {
                Text(course.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Info(course.room.ifBlank { "地点待定" })
            }
            if (course == plan.featured) Info(if (plan.status == "正在上课") "上课中" else "下一节", 1, accent)
            else if (course !in remaining) Info("已结束", 1)
        }
    }
    if (item.height == 2 && remaining.size > rows.size) Info("之后还有 ${remaining.size - rows.size} 门课", 1, accent)
}

@Composable
private fun HomeReading(number: String, unit: String, accent: Color) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(number, Modifier.weight(1f, fill = false).alignByBaseline(),
            style = MaterialTheme.typography.displaySmall.copy(color = accent, fontWeight = FontWeight.Bold,
                lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified),
            autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 35.sp), maxLines = 1)
        Text(unit, Modifier.alignByBaseline(), color = accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PowerContent(item: HomeItem, owner: String, now: Long, accent: Color) {
    val epoch = serviceValue("scope")
    val base = remember(owner, epoch) { nativeDormScope(owner, epoch) }
    val raw = if (base != null) serviceValue(base) else ""
    val room = remember(raw) { NativeDormBinding.from(raw) }
    val meterKey = remember(epoch, room) {
        room?.let { MeterCache(epoch, { null }) { _, _ -> false }.readStoreKey(it.raw) }
    }
    val encoded = if (meterKey != null) serviceValue(meterKey) else ""
    val model = remember(meterKey, encoded) {
        PowerLedgerView(if (encoded.isBlank()) null else runCatching {
            PowerLedger.restore(JSONObject(encoded))
        }.getOrNull())
    }
    val reading = model.current
    val balance = reading?.let { powerAmount(it.power) }.orEmpty()
    if (item.width == 2 && item.height == 2 && reading != null) {
        val usage = recentPowerUsage(model, now)
        HomeReading(balance, "度", accent)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            usage?.daysLeft?.let {
                Text(String.format(Locale.CHINA, "预计使用 %.1f 天", it), color = accent,
                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 19.sp)
            } ?: Text("有效记录不足，无法估计", fontSize = 13.sp, lineHeight = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Info(powerTime(reading.at) + " 更新")
        }
        return
    }
    Value(if (balance.isBlank()) if (room == null) "选择宿舍" else "查询余电" else "$balance 度",
        item.height > 1 && balance.isNotBlank(), accent)
    if (item.height == 1) return
    if (room != null && item.width == 4) Info(room.displayLabel())
    if (reading == null) {
        Info(if (room == null) "选择楼栋和房间后查看余电" else "等待本宿舍的查询记录")
        return
    }
    val usage = recentPowerUsage(model, now)
    if (item.width == 4) {
        val days = powerBalanceDays(model.points, now, 7)
        val peak = days.maxOfOrNull { it.reading?.power ?: 0.0 }?.coerceAtLeast(.01) ?: .01
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            days.forEach { day ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.height(42.dp), contentAlignment = Alignment.BottomCenter) {
                        val point = day.reading
                        if (point == null) Info("–")
                        else Box(Modifier.width(14.dp).height((40 * point.power / peak + 2).dp)
                            .background(accent.copy(.78f), RoundedCornerShape(6.dp)))
                    }
                    Info("${day.date.dayOfMonth}日", 1)
                }
            }
        }
        Info(usage?.let { "日均 ${powerAmount(it.daily)} 度" } ?: "窗口内有效记录不足，暂无法估算")
    }
    usage?.daysLeft?.let { Info(String.format(Locale.CHINA, "预计可用 %.1f 天", it), color = accent) }
    Info(powerTime(reading.at) + " 更新")
}

@Composable
private fun WaterContent(date: LocalDate, tall: Boolean, accent: Color) {
    val demo = simulatorFlowsVisible(LocalContext.current) && demoWaterPours.startsWith("$date|")
    val totals = homeWaterTotals(date, if (demo) demoWaterPours else serviceValue("waterPours"),
        if (demo) "" else serviceValue("waterEstimatedPours"))
    val cost = if (demo) null else serviceValue("waterCost").takeIf { it.startsWith("$date|") }
        ?.substringAfter('|')?.toLongOrNull()
    val price = cost?.let { String.format(Locale.CHINA, "¥%.2f", it / 100.0) }
    val amount = totals?.let {
        (if (it.estimated) "约 " else "") + String.format(Locale.CHINA, "%.2f", it.ml / 1000.0)
    }
    if (!tall) {
        Value(when {
            amount != null -> "今日 $amount L"
            price != null -> "今日 $price"
            else -> "扫码接水"
        }, color = accent)
        return
    }
    if (amount != null) HomeReading(amount, "L", accent)
    else Value("扫码接水", large = true, color = accent)
    // 2x2 卡片：不再显示「已接 x 次」，只保留今日消费（无消费记录时显示空记录提示）。
    val detail = price?.let { "消费 $it" } ?: if (totals == null) "暂无水量记录" else null
    if (detail != null) Text(detail, fontSize = 14.sp, lineHeight = 18.sp)
    Info("扫码或选设备 ›", color = accent)
}
