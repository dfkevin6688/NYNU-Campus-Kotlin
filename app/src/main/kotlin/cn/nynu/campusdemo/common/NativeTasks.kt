package cn.nynu.campusdemo.common

import cn.nynu.campusdemo.designsystem.CampusDisclosureMark
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.json.JSONObject
import cn.nynu.campusdemo.designsystem.CampusAnchoredOverflow
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.feature.learning.JournalAssignment
import cn.nynu.campusdemo.feature.learning.JournalFilter
import cn.nynu.campusdemo.feature.learning.JournalGroup
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.feature.learning.StudyJournal
import cn.nynu.campusdemo.feature.learning.StudyJournalCover
import cn.nynu.campusdemo.feature.learning.studyJournal
import cn.nynu.campusdemo.feature.academic.academicListMotion

private const val syncMark = "M4 11A8 8 0 0 1 18 7L20 10M20 5V10H15M20 13A8 8 0 0 1 6 17L4 14M4 19V14H9"

/** Both entry points and the home tile advance on the same boundaries, without polling the network. */
@Composable
internal fun rememberStudyJournal(data: JSONObject): StudyJournal {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var journal by remember(data) { mutableStateOf(studyJournal(data, System.currentTimeMillis())) }
    LaunchedEffect(data, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val current = studyJournal(data, System.currentTimeMillis())
                journal = current
                if (current.tasks.none { it.endAt != null }) break
                delay(current.wakeAfterMillis)
            }
        }
    }
    return journal
}

@Composable
internal fun NativeTasks(
    data: JSONObject, action: (String) -> Unit,
    primaryTab: Boolean = false, syncIssue: Boolean = false, status: String = "",
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val opening = data.optBoolean("cacheOpening")
    val connected = data.optBoolean("connected")
    val busy = data.optBoolean("busy") || opening
    val ready = connected && data.optBoolean("ready") && data.optJSONArray("items") != null &&
        (data.optInt("format") != 2 || data.optLong("synced") > 0L)
    val auth = data.optBoolean("authRequired")
    val journal = rememberStudyJournal(data)
    var detail by remember(data) { mutableStateOf<Int?>(null) }
    var filter by remember { mutableStateOf(JournalFilter.All) }
    val folded = remember { mutableStateMapOf<JournalGroup, Boolean>() }
    val scroll = rememberLazyListState()
    val groups = remember(journal.tasks, filter) { journal.visible(filter).groupBy { it.group } }
    val bg = if (dark) listOf(Color(0xff192b44), Color(0xff172838), Color(0xff252640))
        else listOf(Color(0xffe5f1ff), Color(0xfff5f8fd), Color(0xffedeafb))
    val insets = if (primaryTab) Modifier.statusBarsPadding().navigationBarsPadding() else Modifier
    Column(Modifier.fillMaxSize().background(Brush.linearGradient(bg)).then(insets)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 6.dp, end = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("待办", Modifier.weight(1f).semantics { heading() }, fontSize = 25.sp,
                lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
            IconButton({ action(if (auth || !connected) "login" else "sync") },
                Modifier.size(48.dp).semantics {
                    contentDescription = if (auth || !connected) "登录学习通" else "同步学习通待办"
                }, enabled = !busy) {
                if (busy) CircularProgressIndicator(Modifier.size(21.dp), strokeWidth = 2.dp)
                else Mark(syncMark, 22.dp, colors.primary)
            }
            CampusAnchoredOverflow("更多待办操作") { close ->
                fun dispatch(id: String) { close(); action(id) }
                JournalMenuItem("课程范围", Glyph.book, connected && !busy && !auth) { dispatch("scope") }
                JournalMenuItem("全量查找", Glyph.tasks, connected && !busy && !auth) { dispatch("full") }
                JournalMenuItem("学习通账号", Glyph.user, !busy) { dispatch("manage") }
            }
        }
        LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 13.dp, end = 13.dp, bottom = if (primaryTab) 100.dp else 24.dp)) {
            if (status.isNotBlank()) item("journal-status") {
                Text(status, Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                    color = if (syncIssue) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            item("journal-cover") {
                val note = when {
                    opening -> "正在读取本机待办"
                    auth -> "需要重新登录学习通"
                    !connected -> "未登录学习通"
                    busy -> "正在同步学习通"
                    syncIssue -> "同步未完成"
                    !ready -> "等待首次同步"
                    else -> null
                }
                StudyJournalCover(journal, ready, note, dark)
            }
            if (!opening && (!connected || auth || (!ready && !busy))) item("journal-start") {
                val login = !connected || auth
                Button({ action(if (login) "login" else "sync") }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp)) {
                    Text(if (login) "登录学习通" else "同步待办")
                }
            }
            if (ready && journal.tasks.isNotEmpty()) {
                item("journal-filter") {
                    JournalFilters(journal, filter) { filter = it }
                }
                if (groups.isEmpty()) item("journal-filter-empty") {
                    Text("这个分类暂时没有待办", Modifier.padding(12.dp), color = colors.onSurfaceVariant)
                }
                groups.forEach { (group, rows) ->
                    val expanded = folded[group] != true
                    item("journal-header-${group.name}") {
                        Row(academicListMotion().fillMaxWidth().heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button) {
                                if (scroll.layoutInfo.visibleItemsInfo.isNotEmpty())
                                    scroll.requestScrollToItem(scroll.firstVisibleItemIndex, scroll.firstVisibleItemScrollOffset)
                                folded[group] = expanded
                            }.semantics { heading(); stateDescription = if (expanded) "已展开" else "已收起" }
                            .padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(group.label, color = colors.onSurface, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text(rows.size.toString(), Modifier.padding(start = 8.dp), color = colors.onSurfaceVariant, fontSize = 14.sp)
                            Spacer(Modifier.weight(1f))
                            CampusDisclosureMark(expanded, 18.dp)
                        }
                    }
                    if (expanded) items(rows, key = { "assignment-${it.index}" }) { row ->
                        JournalCard(row, dark, academicListMotion().padding(bottom = 8.dp)) { detail = row.index }
                    }
                }
            }
        }
    }
    val selected = detail?.let { index -> journal.tasks.firstOrNull { it.index == index } }
    if (selected != null && ready) JournalSheet(selected.title, { detail = null }) {
        if (selected.course.isNotBlank()) Text(selected.course, color = colors.onSurfaceVariant)
        HorizontalDivider(Modifier.padding(vertical = 14.dp))
        Text("截止时间", fontSize = 13.sp, color = colors.onSurfaceVariant)
        Text(selected.deadline, fontWeight = FontWeight.SemiBold)
        if (selected.overdue) Text("已逾期", Modifier.padding(top = 12.dp), color = colors.error, fontWeight = FontWeight.SemiBold)
        if (selected.status.isNotBlank()) {
            Text("作业状态", Modifier.padding(top = 12.dp), fontSize = 13.sp, color = colors.onSurfaceVariant)
            Text(selected.status)
        }
        if (selected.previous) Text("上次查到的记录", Modifier.padding(top = 8.dp), color = colors.onSurfaceVariant)
    }
}

@Composable
private fun JournalFilters(journal: StudyJournal, active: JournalFilter, select: (JournalFilter) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        val compact = maxWidth < 310.dp
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            JournalFilter.entries.forEach { value ->
                val label = when (value) {
                    JournalFilter.All -> "全部 ${journal.tasks.size}"
                    JournalFilter.Today -> "今天 ${journal.today}"
                    else -> value.label
                }
                val checked = value == active
                val shape = RoundedCornerShape(50)
                Box(
                    (if (compact) Modifier.weight(1f) else Modifier).heightIn(min = 48.dp)
                        .clip(shape).selectable(checked, role = Role.Tab, onClick = { select(value) }),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        label,
                        Modifier.background(if (checked) colors.primary else colors.surface, shape)
                            .padding(horizontal = if (compact) 5.dp else 11.dp, vertical = 8.dp),
                        style = androidx.compose.ui.text.TextStyle(
                            fontSize = 14.sp, lineHeight = 19.sp,
                            fontWeight = if (checked) FontWeight.Bold else FontWeight.Medium,
                            color = if (checked) colors.onPrimary else colors.onSurface,
                        ),
                        maxLines = 1,
                        autoSize = if (compact) TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 14.sp) else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun JournalCard(row: JournalAssignment, dark: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (stripe, ink) = when (row.group) {
        JournalGroup.Overdue -> Color(0xffd64545) to Color(0xff9b1c1c)
        JournalGroup.Soon -> Color(0xffe96877) to Color(0xffb52c46)
        JournalGroup.Today -> Color(0xfff5a44d) to Color(0xff934b00)
        JournalGroup.Tomorrow -> Color(0xff3489da) to Color(0xff1564ab)
        JournalGroup.Later -> Color(0xff9483d8) to Color(0xff6551ac)
        JournalGroup.Undated -> Color(0xff8b9eb5) to Color(0xff506378)
    }
    val accent = if (dark) androidx.compose.ui.graphics.lerp(stripe, Color.White, .40f) else ink
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(19.dp)).background(colors.surface)
        .clickable(role = Role.Button, onClickLabel = "查看作业详情", onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(4.dp, 64.dp).background(stripe, RoundedCornerShape(3.dp)))
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.shortTitle, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                    lineHeight = 22.sp, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Mark(Glyph.arrow, 17.dp, colors.onSurfaceVariant)
            }
            val course = row.course.takeIf { it != row.shortTitle }.orEmpty()
            val subtitle = listOf(course, if (row.previous) "上次查到" else "").filter { it.isNotBlank() }.joinToString(" · ")
            if (subtitle.isNotBlank()) Text(subtitle, color = colors.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontSize = 13.sp, lineHeight = 18.sp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Mark(Glyph.clock, 14.dp, colors.onSurfaceVariant)
                Spacer(Modifier.width(4.dp))
                Text(row.dateLabel, Modifier.weight(1f), fontSize = 13.sp, lineHeight = 18.sp,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.remaining.isNotEmpty()) Text(row.remaining, Modifier.padding(start = 4.dp),
                    fontSize = 13.sp, lineHeight = 18.sp, color = accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun JournalSheet(title: String, dismiss: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surface, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Text(title, Modifier.padding(bottom = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            body()
        }
    }
}

@Composable
private fun JournalMenuItem(label: String, glyph: String, enabled: Boolean, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Mark(glyph, 20.dp, colors.primary.copy(alpha = if (enabled) 1f else .38f)) },
        onClick = click,
        enabled = enabled,
    )
}
