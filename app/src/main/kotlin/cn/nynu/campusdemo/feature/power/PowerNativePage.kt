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
 * ## 宿主接线（task-15 已接入 `ServiceActivity` power 分支；以下为现有契约与后续清理说明）
 * 1. **入口**：`ServiceActivity` 的 power 启动分支已改为优先 `setupNativePower(revision)`：成功时不调用
 *    `openMainPage()`（旧页不加载、旧 WebView 不创建），`Panel()` 渲染 `PowerNativePage`；`goBack()` 先走
 *    `flow.back()`，再 `finish()`；`onDestroy`/退出监听 release（`flow.reset()` + `host.close()`）。
 *    原生初始化失败（如资产目录/root 不可用）时保留旧 `openMainPage()` 路径作为 Legacy/兼容回退；
 *    `fallback` 旧路径的 `powerCompatibility`/`NativeDormPicker` 代码仍在，但正常入口不再触发旧页 pick。
 *    `onOpenOfficialLogin` 启动现有 `CampusActivity`（「我的」/校园登录入口）；返回后重新进入电费会重新做
 *    官方授权读，或页面若仍存活可点「已重新登录，重新检查」。不需要新增 Activity/Manifest。
 * 2. **官方读端口**：`gateway = PowerOfficialReadHost(activity, requireNotNull(root), LearningVault(activity, "school"),
 *    current = { 页面存活 && owner/epoch/revision 未变 }, schoolAccount = { serviceOwner })`。它直接复用现有
 *    `AccountSync("power")` + `power-reader.js`，无需再经旧页 `powerQuery`/`DormPowerBridge`。授权确认复用既有
 *    `areas` 模式（`PowerReadContract` 已支持），`rooms`/`read` 同旧路径；不新增接口/模式/权限。
 * 3. **目录端口**：`BundledDormDirectory(DormDirectory.parse(assets.open("power-dorms.json")...),
 *    StaticDormLevels.parse(assets.open("power-static-floors.json")..., directory))`；资产仍在，只由原生加载。
 * 4. **持久化端口**：`PowerNativeBindingStore(NativeDormPreference(serviceOwner, epoch, read, gatedWrite))` 与
 *    `PowerNativeReadingStore(MeterCache(epoch, read, gatedWrite))`；沿用现有 `services()`/`NativeExit.gate`
 *    的 owner/epoch/revision/pendingLogout 写入门禁（参考 `ServiceActivity.DisplayBridge.meters/bindings`）。
 *    首页摘要：`publishPowerNative` 通过 `powerHomeSummary` 继续写现有 `nativeDormScope(owner, epoch) + ".summary"`
 *    （有读数为 `powerAmount(last)`；选房后尚无读数写空串以清掉旧房间摘要；未选房不写），与旧
 *    `publishNativePower` 语义一致。
 * 5. **页面**：`ServiceTheme { PowerNativePage(flow, state, onOpenOfficialLogin = { /* 现有官方登录流程 */ },
 *    onBack = { finish() }, showHeader = true) }`；宿主持有 `mutableStateOf(PowerNativeState())` 并在 flow 的
 *    `publish` 中更新。`onOpenOfficialLogin` 必须指向现有官方登录入口（如「我的」/学校账号登录），不得本地伪造成功；
 *    返回页面/恢复时宿主可调用 `flow.checkAuthorization()` 重新向官方确认。
 * 6. **旧桥/旧 JS 后续可删清单**（先切服务入口并真机验证；跨模块依赖未改前不要从 `index.html` 移除 `power-page.js`）：
 *    - 仅电费服务入口切到本页后即可停用/删除的旧路径：`native-services.js` 的 power 分支
 *      （`nynuReadDormRoomChoices`、`nynuAction("pick")`、`module==="power"` 快照）、`MainActivity.powerQuery/
 *      requestNativeDormRefresh/startDormRead/consumeNativeDormResult` 旧链路、`ServiceActivity` 中
 *      `powerCompatibility`/`nativePowerRefresh`/`dormFloorLookup`/`dormPick`/`legacyDormPicker`/`NativeDormPicker`/
 *      `NativeDormOverview`/`dormCache`/`readDorm` 及 `DisplayBridge` power 分支；`DormPowerBridge` 若仅剩旧 JS
 *      `powerQuery` 调用也可一并退役（回归测试同步改）。
 *    - 跨模块旧 `dormPower` 引用（删除 `power-page.js` 前必须先迁移，否则旧首页/登录页/U净报错）：`home-page.js:45`
 *      `dormPower.card()`、`school-login-page.js:41,52,100-103` 登录后自动刷电与步骤提示、`ujing.js:1149`
 *      `dormPower.washerLocation()`（U净默认洗衣房定位，可与 task-12 合并处理）、`academics.js:71` 与
 *      `diagnostics.js:161,215` 的 `dormPower.clear()/connected()`、`render-page.js:36` `dormPower.page`、
 *      `actions.js` 的 `power-*`/`dorm-room-search` 分发。未改这些引用前可保留 `power-page.js` 给旧
 *      Legacy/首页/登录页使用。
 *    - Kotlin 旧模型：`NativeDormFloorLookup`/`NativeDormOverview`/`LegacyDormSelection`/`NativeDormPicker` 可在无引用后删；
 *      `NativeDormRefresh` 的 `Display` 仍被 `NativePower` 与本页展示投影使用（删旧状态机时保留 `Display`，或把展示
 *      类型移入 `NativePower`）；`NativeDormLocalHistory` 仅旧 cold-history 分支使用，迁移后可删。
 *    - 保留复用：`NativeDormPreference`/`NativeDormBinding`/`StaticDormLevels`/`DormDirectory`/`DormFloorRooms`/
 *      `MeterCache`/`PowerLedger`/`PowerLedgerView`/`PowerReadContract`/`powerSettling`/`power-dorms.json`/
 *      `power-static-floors.json`（后两者继续作为原生目录资产）。
 * 7. **必须保留的官方边界**：学校统一认证/续登与 `dk.nynu.edu.cn` 官方工作区（`AccountSync("power")` +
 *    `power-reader.js`）；`PowerReadContract` 参数/回包校验；结算时段；选房只存偏好、不代表占用/授权；
 *    本地余额/缓存/偏好永远不能产生 `Authorized`；`login_required` 只引导现有官方流程。电费官方读不经过
 *    `CampusNetwork`（那是自建后端/OTA 传输），也不新增任何接口/模式/权限。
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
    // the "尚未确认电费官方授权" card and the empty "请先选择宿舍" placeholder.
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
                        "正在确认电费官方授权并读取上次电量，请稍候。",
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
                        val areas = flow.directory.areas
                        if (areas.isEmpty()) {
                            Text("暂无可选校区，请稍后重试", color = MaterialTheme.colorScheme.error)
                        } else {
                            PickerOptions(areas.map { it.name to it.id }) { id -> flow.selectArea(id) }
                        }
                    }
                    is PowerSelectionStep.Buildings -> {
                        Text(step.area.name, style = MaterialTheme.typography.titleSmall)
                        val buildings = flow.directory.buildings(step.area)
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
