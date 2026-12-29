package cn.nynu.campusdemo.feature.water

import cn.nynu.campusdemo.designsystem.CampusDisclosureMark
import cn.nynu.campusdemo.designsystem.campusDisclosureTween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.sp
import cn.nynu.campusdemo.CampusServiceBackground
import cn.nynu.campusdemo.CampusServiceBar
import cn.nynu.campusdemo.CampusServiceCard
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

private val shanghai = ZoneId.of("Asia/Shanghai")

internal fun waterReceiptGroups(bills: List<WaterBillRow>) = bills.groupBy { row ->
    if (row.millis > 0) Instant.ofEpochMilli(row.millis).atZone(shanghai).toLocalDate() else null
}

// Only normalize the known complete provider message; an unknown location stays as reported.
private val waterLocation = """([东中西]区[1-9][0-9]{0,2}号)楼?([1-9][0-9]?楼[东西南北][1-9][0-9]?)"""
private val providerReceipt = Regex("""水控/直饮机设备(?:\($waterLocation\)|（$waterLocation）)消费""")

internal fun waterReceiptTitle(raw: String): String {
    val match = providerReceipt.matchEntire(raw.trim())
    if (match != null) {
        val building = match.groups[1]?.value ?: match.groups[3]?.value
        val machine = match.groups[2]?.value ?: match.groups[4]?.value
        if (building != null && machine != null) return "${building}楼 · $machine"
    }
    return raw.takeUnless { it.isBlank() || it.trim() == "null" } ?: "饮水消费"
}

@Composable
internal fun WaterReceiptTile(state: WaterNativeState, modifier: Modifier, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val recent = remember(state.bills) { state.bills.sortedByDescending { it.millis }.take(3) }
    CampusServiceCard(modifier.clickable(role = Role.Button, onClickLabel = "查看消费记录", onClick = onOpen)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("消费记录", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            state.todayCents?.let {
                Text("今日 ¥" + String.format(Locale.ROOT, "%.2f", it / 100.0), color = colors.primary,
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            Mark(Glyph.arrow, 16.dp, colors.primary)
        }
        if (recent.isEmpty()) {
            Text(when {
                state.billsIssue.isNotBlank() -> "未能读取记录"
                state.billsLoaded -> "暂无记录"
                state.working -> "读取中…"
                else -> "暂未获取记录"
            }, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        } else for (row in recent) {
            val date = row.millis.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(shanghai) }
            val time = date?.let { "${it.monthValue}月${it.dayOfMonth}日" }
                ?: row.time.substringAfterLast(' ').ifBlank { "日期未知" }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(waterReceiptTitle(row.msg), style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(time, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(row.amount, style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold, color = colors.onSurface, maxLines = 1)
            }
        }
        if (recent.isNotEmpty()) Text("查看全部", Modifier.align(Alignment.End),
            style = MaterialTheme.typography.labelMedium, color = colors.primary)
    }
}

@Composable
internal fun WaterHistoryPage(state: WaterNativeState, onBill: (String) -> Unit, onBack: () -> Unit) {
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(Modifier.fillMaxSize().background(CampusServiceBackground()).safeDrawingPadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            CampusServiceBar("消费记录", onBack)
            Column(Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(16.dp)) {
                WaterReceipts(state, standalone = true, onBill = onBill)
            }
        }
    }
}

@Composable
internal fun WaterReceipts(state: WaterNativeState, standalone: Boolean = false, onBill: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .4f
    val drop = if (dark) Color(0xFF82E3E1) else Color(0xFF147B86)
    val year = LocalDate.now(shanghai).year
    val groups = remember(state.bills) { waterReceiptGroups(state.bills) }
    var expanded by remember { mutableStateOf(false) }
    WaterPanel {
        val toggle = if (standalone) Modifier else Modifier
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(role = Role.Button, onClickLabel = if (expanded) "收起消费记录" else "展开消费记录") {
                expanded = !expanded
            }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).then(toggle), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (standalone) "账单明细" else "消费记录", Modifier.weight(1f), color = colors.onSurface, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold)
            state.todayCents?.let {
                Text("今日 ¥" + String.format(Locale.ROOT, "%.2f", it / 100.0), color = colors.primary,
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            if (!standalone) CampusDisclosureMark(expanded, 18.dp)
        }
        AnimatedVisibility(
            visible = standalone || expanded,
            enter = expandVertically(animationSpec = campusDisclosureTween()) + fadeIn(campusDisclosureTween()),
            exit = shrinkVertically(animationSpec = campusDisclosureTween()) + fadeOut(campusDisclosureTween()),
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.billsIssue.isNotBlank()) {
                    Text(state.billsIssue, style = MaterialTheme.typography.bodySmall, color = colors.error)
                } else if (groups.isEmpty()) {
                    Text(when {
                        state.billsLoaded -> "暂无消费记录"
                        state.working -> "正在读取账单…"
                        else -> "暂未获取账单"
                    }, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                for ((day, rows) in groups) {
                    Text(
                        when {
                            day == null -> "日期未提供"
                            day.year == year -> "${day.monthValue}月${day.dayOfMonth}日"
                            else -> "${day.year}年${day.monthValue}月${day.dayOfMonth}日"
                        },
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
                    )
                    Column {
                        for ((index, bill) in rows.withIndex()) {
                            if (index != 0) HorizontalDivider(Modifier.padding(start = 44.dp), color = colors.outlineVariant)
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(
                                    enabled = !state.working && bill.id.isNotBlank(), role = Role.Button, onClickLabel = "查看账单详情",
                                ) { onBill(bill.id) }.padding(vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(34.dp).background(colors.primaryContainer, CircleShape),
                                    contentAlignment = Alignment.Center) { Mark(Glyph.drop, 19.dp, drop) }
                                Column(Modifier.weight(1f)) {
                                    // Keep the middle dot attached to its second label on a narrow screen.
                                    val display = waterReceiptTitle(bill.msg)
                                    val parts = display.split(" · ", limit = 2)
                                    val title = if (display != bill.msg && parts.size == 2) {
                                        parts[0] + " ·\u2060" + parts[1].toCharArray().joinToString("\u2060")
                                    } else display
                                    Text(title, color = colors.onSurface, fontSize = 15.sp, lineHeight = 20.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (bill.time.isNotBlank()) Text(bill.time.substringAfterLast(' '),
                                        fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
                                    bill.volumeMl?.let {
                                        Text("本机记录 · $it mL", fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
                                    }
                                }
                                Text(bill.amount, Modifier.widthIn(max = 88.dp), color = colors.onSurface, textAlign = TextAlign.End,
                                    fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                if (groups.isNotEmpty() || state.todayCents != null) {
                    Text("实付金额已扣除优惠，0.00 可能由积分抵扣。", style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
            }
        }
    }
}
