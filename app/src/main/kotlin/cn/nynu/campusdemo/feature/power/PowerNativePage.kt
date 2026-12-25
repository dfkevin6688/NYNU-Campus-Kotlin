package cn.nynu.campusdemo.feature.power

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.CampusServiceAction
import cn.nynu.campusdemo.CampusServiceBar
import cn.nynu.campusdemo.CampusServiceCard
import cn.nynu.campusdemo.DormGroup
import cn.nynu.campusdemo.NativeDormRefresh
import cn.nynu.campusdemo.NativePower
import cn.nynu.campusdemo.findDormRooms

/**
 * 宿舍电费原生页（Compose）：授权/就绪 → 刷新/详情，以及原生选房（校区→楼栋→楼层→房间→确认）。
 * 页面只读 [PowerNativeState]、只调用 [PowerNativeFlow] 动作；不碰网络/WebView/SharedPreferences。
 * 账本/图表/记录行继续复用既有 [NativePower]（`NativeDormRefresh.Display` 仅作为展示投影）。
 *
 * ServiceActivity 用原生页处理入口、返回、初始化失败与重试。PowerServiceHost 注册会话失效监听，
 * 并以同一个 owner/epoch/revision 作用域接入 NativeDormPreference、MeterCache 和首页摘要。
 * PowerOfficialReadHost 继续使用 AccountSync("power") 和 power-reader.js。内置目录缺失时，
 * 官方授权的 areas 回包同时提供校区和楼栋，选楼后才读房间目录。此入口沿用最低版本门禁。
 *
 * 触控区：返回/详情/选项/取消/上一步 ≥48dp；主按钮 ≥48dp；错误用 `error` 色且有文字；读取中显示进度与文字；
 * 房间搜索支持 24 条上限提示；弹层可用系统返回/点外取消（取消在途房间读）。
 */
@Composable
internal fun PowerNativePage(
    flow: PowerNativeFlow,
    state: PowerNativeState,
    onOpenOfficialLogin: (() -> Unit)? = null,
    onBack: () -> Unit = {},
    showHeader: Boolean = true,
) {
    LaunchedEffect(flow) { flow.start(entryRefresh = true) }
    DisposableEffect(flow) {
        onDispose { flow.reset() }
    }
    val display = remember(state.roomLabel, state.ledger, state.readingBusy, state.issue) {
        NativeDormRefresh.Display(
            busy = state.readingBusy,
            room = state.roomLabel,
            ledger = state.ledger,
            issue = state.issue,
        )
    }
    // Entry before the cached binding/reading is restored: show a neutral loading card instead of
    // the authorization card and the empty room placeholder.
    val entryLoading = state.entryRefreshPending && state.binding == null && state.ledger == null
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (showHeader) {
            CampusServiceBar(
                title = if (state.details) "查询记录" else "宿舍电量",
                onBack = { if (!flow.back()) onBack() },
            ) {
                CampusServiceAction(
                    label = if (state.showManualRefreshProgress) "刷新中" else "刷新",
                    onClick = { flow.refresh() }, enabled = state.canRefresh, icon = "refresh",
                )
            }
        }
        if (state.showAuthorizationCard) {
            Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
                PowerAuthorizationCard(
                    authorization = state.authorization,
                    onOpenOfficialLogin = onOpenOfficialLogin,
                    onRetry = { flow.checkAuthorization() },
                )
            }
        }
        if (entryLoading) {
            Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
                CampusServiceCard {
                    Text("正在读取宿舍电量…", style = MaterialTheme.typography.titleSmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        "正在读取宿舍电量，请稍候。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            NativePower(
                display = display,
                compatibilityBusy = false,
                compatibilityIssue = "",
                actionsReady = state.authorization.authorized,
                historyReady = state.historyReady,
                details = state.details,
                refreshInHeader = showHeader,
                action = { action ->
                    when (action) {
                        "pick" -> flow.openSelection()
                        "refresh" -> flow.refresh()
                        "detail" -> flow.openDetails()
                    }
                },
            )
        }
    }
    state.selection?.let { selection ->
        PowerDormPicker(
            flow = flow,
            selection = selection,
            onDismiss = { flow.closeSelection() },
        )
    }
}

@Composable
private fun PowerAuthorizationCard(
    authorization: PowerAuthorization,
    onOpenOfficialLogin: (() -> Unit)?,
    onRetry: () -> Unit,
) {
    CampusServiceCard {
        when (authorization) {
            PowerAuthorization.Unknown -> {
                Text("尚未确认电费官方授权", style = MaterialTheme.typography.titleSmall)
                Text(
                    "需要先通过学校统一认证访问官方电费工作区，才能刷新电量或选择宿舍。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("检查授权") }
            }
            PowerAuthorization.Checking -> {
                Text("正在确认电费官方授权…", style = MaterialTheme.typography.titleSmall)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    "正在通过学校统一认证打开官方电费工作区，请稍候。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is PowerAuthorization.LoginRequired -> {
                Text(
                    "电费需要重新登录学校账号",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(authorization.message, style = MaterialTheme.typography.bodyMedium)
                if (onOpenOfficialLogin != null) {
                    Button(
                        onClick = onOpenOfficialLogin,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text("去「我的」重新登录") }
                } else {
                    Text(
                        "请先到「我的」登录学校账号并勾选记住密码，再回来重新检查。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("已重新登录，重新检查") }
            }
            is PowerAuthorization.Unavailable -> {
                Text(
                    "暂时无法确认电费授权",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(authorization.message, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("重试检查") }
            }
            PowerAuthorization.Authorized -> Unit
        }
    }
}

@Composable
private fun PowerDormPicker(
    flow: PowerNativeFlow,
    selection: PowerSelectionState,
    onDismiss: () -> Unit,
) {
    val step = selection.step
    val title = when (step) {
        PowerSelectionStep.Areas -> "选择校区"
        is PowerSelectionStep.Buildings -> "选择楼栋"
        is PowerSelectionStep.Floors -> "选择楼层"
        is PowerSelectionStep.LoadingRooms -> "读取房间"
        is PowerSelectionStep.Rooms -> "选择房间"
        is PowerSelectionStep.RoomReadFailed -> "房间目录暂时不可用"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                selection.issue?.takeIf { it.isNotEmpty() }?.let { issue ->
                    Text(
                        issue,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                when (step) {
                    PowerSelectionStep.Areas -> {
                        Text(
                            "选房只保存查询偏好，不代表宿舍占用或授权；楼层/房间以官方目录读取结果为准。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val areas = flow.areas()
                        if (areas.isEmpty()) {
                            Text("暂无可选校区，请稍后重试", color = MaterialTheme.colorScheme.error)
                        } else {
                            PickerOptions(areas.map { it.name to it.id }) { id -> flow.selectArea(id) }
                        }
                    }
                    is PowerSelectionStep.Buildings -> {
                        Text(step.area.name, style = MaterialTheme.typography.titleSmall)
                        val buildings = flow.buildings(step.area)
                        if (buildings.isEmpty()) {
                            Text("该校区暂无楼栋", color = MaterialTheme.colorScheme.error)
                        } else {
                            PickerOptions(buildings.map { it.name to it.id }) { id -> flow.selectBuilding(id) }
                        }
                    }
                    is PowerSelectionStep.Floors -> {
                        Text(
                            "${step.building.area.name} · ${step.building.name}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            when (step.origin) {
                                PowerFloorOrigin.Bundled -> "已使用内置房间目录；选择楼层后直接选择房间。"
                                PowerFloorOrigin.Static -> "选择楼层后读取该层官方房间目录。"
                                PowerFloorOrigin.Official -> "已从官方目录读取楼层；选择楼层后直接选择房间。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (step.floors.isEmpty()) {
                            Text("暂无可选楼层，请重试", color = MaterialTheme.colorScheme.error)
                        } else {
                            PickerOptions(
                                step.floors.mapIndexed { index, choice ->
                                    val count = if (choice.rooms.isEmpty()) "" else " · ${choice.rooms.size} 间"
                                    (choice.floor.title + count) to index.toString()
                                },
                            ) { key ->
                                step.floors.getOrNull(key.toIntOrNull() ?: -1)?.let { flow.selectFloor(it.floor) }
                            }
                        }
                    }
                    is PowerSelectionStep.LoadingRooms -> {
                        val where = listOfNotNull(
                            step.building.area.name,
                            step.building.name,
                            step.floor?.title,
                        ).joinToString(" · ")
                        Text(where, style = MaterialTheme.typography.titleSmall)
                        Text("正在读取官方房间目录…", style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(
                            "读取的是官方房间目录，不代表宿舍占用或选房授权。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is PowerSelectionStep.RoomReadFailed -> {
                        Text(
                            "${step.building.area.name} · ${step.building.name}" +
                                (step.floor?.let { " · ${it.title}" } ?: ""),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(step.message, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(
                            onClick = { flow.retryRoomsRead() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("重试读取") }
                    }
                    is PowerSelectionStep.Rooms -> RoomsPicker(flow, step)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
        },
        dismissButton = if (step == PowerSelectionStep.Areas) null else ({
            TextButton(
                onClick = { flow.selectionBack() },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(if (step is PowerSelectionStep.LoadingRooms) "取消读取" else "上一步") }
        }),
    )
}

@Composable
private fun RoomsPicker(flow: PowerNativeFlow, step: PowerSelectionStep.Rooms) {
    var query by remember(step) { mutableStateOf("") }
    Text(
        "${step.building.area.name} · ${step.building.name} · ${step.floor.title}",
        style = MaterialTheme.typography.titleSmall,
    )
    OutlinedTextField(
        value = query,
        onValueChange = { query = it.take(32) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("按房号搜索") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    )
    val results = remember(step, query) { findDormRooms(DormGroup(step.floor, step.rooms), query) }
    if (results.total == 0) {
        Text("没有匹配的房间", color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        Text(
            if (results.total > 24) "找到 ${results.total} 间，可继续输入房号缩小范围" else "找到 ${results.total} 间",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PickerOptions(results.visible.map { it.name to it.id }) { id -> flow.chooseRoom(id) }
    }
}

@Composable
private fun PickerOptions(items: List<Pair<String, String>>, choose: (String) -> Unit) {
    if (items.isEmpty()) {
        Text("暂无可选项", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(items, key = { it.second }) { (label, key) ->
            OutlinedButton(
                onClick = { choose(key) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
