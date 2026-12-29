@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package cn.nynu.campusdemo.feature.library

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.nynu.campusdemo.CampusServiceBar
import cn.nynu.campusdemo.CampusServiceAction
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.common.rememberResumedNow
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.delay
import java.time.format.DateTimeFormatter

/**
 * 「我的图书馆」原生 Compose 页面。
 *
 * 只消费 [LibraryPersonalMachine] 的状态并转成动作；不直接联网、不接触官方会话、不启动登录。
 * 官方登录/验证由宿主通过 [onOpenOfficialLogin] / [onOpenOfficialVerification] 接线（通常打开既有
 * `LibraryLoginActivity` 或官方登录流程），认证成功后宿主调用 `machine.refresh()`。
 *
 * 宿主接线（详见 `LIBRARY-PERSONAL-WIRING.md`）：
 *  - 在 `ServiceTheme { Surface { ... } }`（或 `CampusActivity` 的 MaterialTheme）内渲染；
 *  - 传入由宿主用 `LibrarySync` 适配的 [LibraryPersonalGateway] 构造的 [LibraryPersonalMachine]；
 *  - 页面销毁/退出服务/切换账号时调用 `machine.reset()`；
 *  - `showTopBar=false` 可用于宿主已自带返回/标题栏的嵌入场景。
 */
@Composable
internal fun LibraryPersonalScreen(
    machine: LibraryPersonalMachine,
    onBack: () -> Unit,
    onOpenOfficialLogin: () -> Unit,
    onOpenOfficialVerification: () -> Unit,
    modifier: Modifier = Modifier,
    showTopBar: Boolean = true,
    autoLoad: Boolean = true,
) {
    val state by machine.state.collectAsStateWithLifecycle()
    val snapshot = state.snapshot
    var history by remember(machine) { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    val now = rememberResumedNow(alignToMinute = true)
    val today = remember(now) { now.atZone(campusZone).toLocalDate() }
    LaunchedEffect(machine, autoLoad) {
        if (autoLoad && machine.state.value.status == LibraryPersonalStatus.Initial) machine.refresh()
    }
    ReadingSpace {
        if (showTopBar) {
            CampusServiceBar(title = "图书馆", onBack = onBack) {
                CampusServiceAction(
                    label = if (state.loading) "同步中…" else "同步",
                    onClick = { machine.refresh() },
                    enabled = state.canRefresh,
                    icon = "refresh",
                )
            }
        }
        LazyColumn(
            modifier = modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item { ReadingHero(personal = true, count = snapshot?.currentTotal) }
            item {
                // 个人借阅从原生馆藏打开，返回时保留原来的搜索结果和滚动位置。
                BorrowTabs(
                    selected = if (history) LibrarySection.History else LibrarySection.Current,
                    showCurrent = { history = false },
                    showHistory = { history = true },
                    toCatalogue = onBack,
                )
            }

            if (state.loading) item {
                Column(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
                    LinearProgressIndicator(
                        Modifier.fillMaxWidth().semantics { contentDescription = "正在同步借阅记录" },
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (snapshot == null) "正在同步借阅记录…" else "正在刷新借阅记录…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (state.status == LibraryPersonalStatus.NeedsLogin) item {
                ReadingCard {
                    Text("需要登录图书馆", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        state.readError?.message ?: "图书馆会话未登录或已失效，请通过学校统一认证后再刷新。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onOpenOfficialLogin,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("前往官方登录") }
                        OutlinedButton(
                            onClick = { machine.refresh() },
                            enabled = state.canRefresh,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("已完成登录，刷新") }
                    }
                }
            }

            if (state.status == LibraryPersonalStatus.NeedsVerification) item {
                ReadingCard {
                    Text("需要完成学校验证", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        state.readError?.message ?: "学校登录要求验证码或安全验证，请在官方页面手动完成一次。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onOpenOfficialVerification,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("完成官方验证") }
                        OutlinedButton(
                            onClick = { machine.refresh() },
                            enabled = state.canRefresh,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("已完成验证，刷新") }
                    }
                }
            }

            if (state.access == LibraryAccess.Ok && state.readError != null) item {
                ReadingCard {
                    Text("读取借阅记录失败", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        state.readError?.message ?: "未能读取借阅数据，请稍后重试。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { machine.refresh() },
                            enabled = state.canRefresh,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("重试") }
                        if (snapshot != null) {
                            Text(
                                "下方显示的是上次同步的记录。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                    }
                }
            }

            if (state.status == LibraryPersonalStatus.Initial) item {
                ReadingCard {
                    Text("我的图书馆", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "同步后查看当前在借、到期日与借阅历史，并可在官方返回允许时续借。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { machine.refresh() },
                        enabled = state.canRefresh,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("同步借阅记录") }
                }
            }

            val notice = state.renewNotice
            if (notice != null) item {
                NoticeBanner(notice) { machine.dismissRenewNotice() }
            }

            if (snapshot != null) {
                item {
                    val meta = buildList {
                        if (snapshot.readAt > 0) add("上次同步：${syncTime(snapshot.readAt)}") else add("上次同步时间未知")
                        if (state.showingStale) add("显示上次同步的记录")
                        if (state.renewNeedsRefresh) add("续借结果以官方返回为准，刷新后可继续操作")
                    }.joinToString(" · ")
                    Text(
                        meta,
                        Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 20.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (history) {
                    item { SectionTitle("借阅历史", "共 ${snapshot.historyTotal} 条") }
                    if (snapshot.history.isEmpty()) item { ReadingEmpty("暂无借阅历史") }
                    items(snapshot.history.size) { index ->
                        val entry = snapshot.history[index]
                        ReadingCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ClothCover(entry.title, Modifier.size(54.dp, 76.dp))
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(entry.title, style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    Text("归还：${entry.returnedDate.ifBlank { "未提供" }}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                } else if (snapshot.current.isEmpty()) {
                    item { ReadingEmpty("暂无在借图书") }
                } else {
                    item {
                        Column(
                            Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { machine.selectAllRenewable() },
                                    enabled = state.canSelect && state.selectableIds.isNotEmpty(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(if (state.allSelectableSelected) "取消全选" else "全选可续借") }
                                Button(
                                    onClick = { machine.requestRenewConfirmation() },
                                    enabled = state.canRequestRenewConfirmation,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    if (state.renewing != null) {
                                        CircularProgressIndicator(
                                            Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text("正在提交…")
                                    } else {
                                        Text("续借所选（${state.selectedIds.size}）")
                                    }
                                }
                            }
                            val hint = when {
                                state.renewing != null -> "正在向图书馆提交续借，请等待结果；不要重复提交。"
                                state.renewNeedsRefresh -> "本次续借已有结果，请刷新后再续借其它图书。"
                                state.selectableIds.isEmpty() -> "当前没有可续借的图书。"
                                state.confirmation != null -> "请确认或取消当前续借。"
                                else -> "续借是否成功以图书馆官方返回的到期日为准；每本只提交一次，结果未确认时请先刷新。"
                            }
                            Text(
                                hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(snapshot.current.size) { index ->
                        val loan = snapshot.current[index]
                        val outcome = state.outcome(loan.id)
                        val selected = state.isSelected(loan.id)
                        // 正常可选时显示复选框；提交中/确认框打开时保留已选图书的勾选态（禁用），便于看清正在提交哪些书。
                        val showCheck = loan.renewEligible && !state.outcomes.containsKey(loan.id) &&
                            (state.canSelect || selected)
                        val submitting = state.renewing?.ids?.contains(loan.id) == true
                        LoanCard(
                            loan = loan,
                            today = today,
                            outcome = outcome,
                            quickRenew = state.selectedIds.isEmpty() || (selected && state.selectedIds.size == 1),
                            onRenew = {
                                // 单本也必须走原选择和确认流程；不替换其它选择，不自动提交。
                                val live = machine.state.value
                                if (live.snapshot === snapshot && live.canSelect) {
                                    if (live.selectedIds.isEmpty()) machine.toggleSelection(loan.id)
                                    if (machine.state.value.selectedIds == listOf(loan.id)) machine.requestRenewConfirmation()
                                }
                            },
                            selectable = showCheck,
                            enabled = state.canSelect,
                            selected = selected,
                            submitting = submitting,
                            onToggle = { machine.toggleSelection(loan.id) },
                        )
                    }
                }

                if (snapshot.truncated) item {
                    Text(
                        "列表仅显示最近同步的记录（在借共 ${snapshot.currentTotal} 本、历史共 ${snapshot.historyTotal} 条）。",
                        Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 20.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                TextButton(onClick = { showAbout = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("登录与借阅说明", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (showAbout) {
            AlertDialog(
                onDismissRequest = { showAbout = false },
                title = { Text("登录与借阅说明") },
                text = { Text("登录、验证和借阅数据均来自学校官方图书馆。本页不保存账号或密码；续借结果以馆方最新到期日为准。") },
                confirmButton = { TextButton(onClick = { showAbout = false }) { Text("知道了") } },
            )
        }

        val draft = state.confirmation
        if (draft != null) {
            AlertDialog(
                onDismissRequest = { machine.cancelRenewConfirmation() },
                title = { Text("确认续借") },
                text = {
                    Column(
                        Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "将向图书馆提交以下 ${draft.items.size} 本图书的续借申请：",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        for (item in draft.items) {
                            Column {
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "当前到期：${item.dueDate.ifBlank { "未提供" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            "续借是否成功以图书馆官方返回的到期日为准。提交后请等待结果，不要重复提交。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { machine.confirmRenew() },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("确认续借") }
                },
                dismissButton = {
                    TextButton(
                        onClick = { machine.cancelRenewConfirmation() },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("取消") }
                },
            )
        }
    }
}

@Composable
private fun SectionTitle(title: String, detail: String) {
    Row(
        Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun NoticeBanner(notice: LibraryNotice, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container = when (notice.tone) {
        LibraryNoticeTone.Success -> colors.primaryContainer
        LibraryNoticeTone.Warning -> colors.tertiaryContainer
        LibraryNoticeTone.Error -> colors.errorContainer
        LibraryNoticeTone.Info -> colors.surfaceVariant
    }
    val content = when (notice.tone) {
        LibraryNoticeTone.Success -> colors.onPrimaryContainer
        LibraryNoticeTone.Warning -> colors.onTertiaryContainer
        LibraryNoticeTone.Error -> colors.onErrorContainer
        LibraryNoticeTone.Info -> colors.onSurfaceVariant
    }
    Surface(
        Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(22.dp),
    ) {
        Row(
            Modifier.padding(start = 18.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(notice.message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("知道了") }
        }
    }
}

@Composable
private fun LoanCard(
    loan: LibraryLoan,
    today: LocalDate,
    quickRenew: Boolean,
    onRenew: () -> Unit,
    outcome: LibraryRenewOutcome?,
    selectable: Boolean,
    enabled: Boolean,
    selected: Boolean,
    submitting: Boolean,
    onToggle: () -> Unit,
) {
    val confirmedDue = outcome
        ?.takeIf { it.status == LibraryRenewStatus.Confirmed && it.dueDate.isNotBlank() }
        ?.dueDate
    val raw = confirmedDue ?: loan.dueDate
    val due = remember(raw, today) { libraryDue(raw, today) }
    ReadingCard {
        Column(
            Modifier.fillMaxWidth()
                .then(
                    if (selectable) {
                        Modifier.toggleable(
                            value = selected,
                            enabled = enabled,
                            role = Role.Checkbox,
                            onValueChange = { onToggle() },
                        )
                    } else {
                        Modifier
                    }
                )
                .heightIn(min = 48.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ClothCover(loan.title, Modifier.size(56.dp, 80.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(loan.title, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    val facts = listOfNotNull(loan.renewabilityLabel, loan.renewCountLabel).joinToString(" · ")
                    if (facts.isNotBlank()) {
                        Text(facts, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (selectable) {
                    Spacer(Modifier.width(6.dp))
                    Checkbox(checked = selected, onCheckedChange = null, enabled = enabled)
                }
            }
            LoanDuePanel(due, updated = confirmedDue != null)
            if (selectable && quickRenew) {
                TextButton(onClick = onRenew, enabled = enabled,
                    modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                    Text("续借")
                }
            }
            if (outcome != null) {
                Text(
                    renewOutcomeLabel(outcome),
                    style = MaterialTheme.typography.labelLarge,
                    color = when (outcome.status) {
                        LibraryRenewStatus.Confirmed -> MaterialTheme.colorScheme.primary
                        LibraryRenewStatus.Failed -> MaterialTheme.colorScheme.error
                        LibraryRenewStatus.Unknown -> MaterialTheme.colorScheme.tertiary
                    },
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (submitting) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "正在提交续借…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun LoanDuePanel(due: LibraryDue, updated: Boolean) {
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val days = due.days
    val (container, ink) = when {
        days == null -> colors.surfaceVariant to colors.onSurfaceVariant
        days < 0L -> colors.errorContainer to colors.onErrorContainer
        days <= 3L -> if (dark) Color(0xFF4B3018) to Color(0xFFFFC480)
            else Color(0xFFFFEDDB) to Color(0xFF84450D)
        else -> colors.primaryContainer to colors.onPrimaryContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = container,
        contentColor = ink,
    ) {
        Column(
            Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(if (updated) "续借后到期日期" else "到期日期",
                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(due.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.CenterVertically))
                due.remaining?.let { remaining ->
                    Text(remaining, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
                        modifier = Modifier.align(Alignment.CenterVertically))
                }
            }
        }
    }
}

private fun renewOutcomeLabel(outcome: LibraryRenewOutcome): String = when (outcome.status) {
    LibraryRenewStatus.Confirmed -> "续借成功，已按官方新到期日更新"
    LibraryRenewStatus.Failed -> "续借未成功，请刷新后查看最新到期日"
    LibraryRenewStatus.Unknown -> "结果尚未确认，请刷新后查看，不要重复提交"
}

private val syncTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("M月d日 HH:mm").withZone(campusZone)

private fun syncTime(readAt: Long): String =
    syncTimeFormatter.format(Instant.ofEpochMilli(readAt))
