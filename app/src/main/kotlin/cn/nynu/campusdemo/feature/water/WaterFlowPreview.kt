package cn.nynu.campusdemo.feature.water

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val demoMachines = listOf(
    WaterFav("demo-water-east", "演示宿舍楼 · 2楼东1"),
    WaterFav("demo-water-west", "演示宿舍楼 · 2楼西2"),
    WaterFav("demo-water-library", "演示图书馆 · 一楼"),
)
private val demoZone = ZoneId.of("Asia/Shanghai")
private val demoTime = DateTimeFormatter.ofPattern("HH:mm").withZone(demoZone)

internal var demoWaterPours by mutableStateOf("")
    private set

private fun initialWaterDemo() = WaterNativeState(
    stage = WaterStage.READY,
    score = 5,
    favorites = demoMachines.take(2),
    bills = listOf(1, 2).map { daysAgo ->
        val millis = System.currentTimeMillis() - daysAgo * 86_400_000L
        WaterBillRow("demo-history-" + daysAgo, if (daysAgo == 1) "¥0.03" else "¥0.05",
            demoTime.format(Instant.ofEpochMilli(millis)), demoMachines[daysAgo - 1].label,
            millis, volumeMl = if (daysAgo == 1) 210 else 420)
    },
    billsLoaded = true,
    todayCents = 0L,
)

// Uses the READY UI with in-memory sample state. Never constructs WaterNativeController.
@Composable
internal fun WaterFlowPreview(onExit: () -> Unit) {
    var state by remember { mutableStateOf(initialWaterDemo()) }
    var scanMode by remember { mutableStateOf<String?>(null) }
    var confirmAuthorization by remember { mutableStateOf(false) }
    var resetCount by remember { mutableIntStateOf(0) }

    fun clearDevice() {
        state = state.copy(did = "", deviceName = "", favorite = false, online = null,
            running = null, authorized = false, pourEnded = false, measuredMl = null, estimatedLiters = null, message = "")
    }

    fun select(device: WaterFav) {
        if (state.authorized) return
        state = state.copy(
            did = device.did, deviceName = device.deviceName, online = 1, running = 99,
            favorite = state.favorites.any { it.did == device.did },
            authorized = false, pourEnded = false, measuredMl = null, estimatedLiters = null, message = "",
        )
    }

    val back: () -> Unit = { if (state.did.isEmpty()) onExit() else clearDevice() }
    BackHandler(onBack = back)
    key(resetCount) {
        WaterPageLayout(
            state = state,
            localError = "",
            onExit = back,
            onRefresh = {}, // Shared hero refresh animation only; the fixture is already local.
            previewReset = {
                demoWaterPours = ""
                state = initialWaterDemo()
                scanMode = null
                confirmAuthorization = false
                resetCount++
            },
        ) { tick, toTop ->
            WaterReadyContent(
                state = state, refreshTick = tick, toTop = toTop,
                actions = WaterReadyActions(
                    onSelectFavorite = { id -> state.favorites.firstOrNull { it.did == id }?.let(::select) },
                    onRemoveFavorite = { id ->
                        state = state.copy(favorites = state.favorites.filterNot { it.did == id },
                            favorite = state.favorite && state.did != id)
                    },
                    onRenameFavorite = { id, label ->
                        val title = label.trim().ifEmpty { demoMachines.first { it.did == id }.label }
                        state = state.copy(favorites = state.favorites.map { if (it.did == id) it.copy(label = title) else it })
                    },
                    onAuthorize = { confirmAuthorization = true },
                    onPoll = {},
                    onResetScan = ::clearDevice,
                    onToggleFavorite = {
                        val newFavorite = !state.favorite
                        val favorites = state.favorites.filterNot { it.did == state.did }
                        state = state.copy(favorite = newFavorite,
                            favorites = if (newFavorite) favorites + WaterFav(state.did, state.deviceName) else favorites)
                    },
                    onOpenBill = { id ->
                        state.bills.firstOrNull { it.id == id }?.let { row ->
                            state = state.copy(billDetail = WaterBillDetail(row.id, row.amount, "", "",
                                row.msg, row.time))
                        }
                    },
                    onCloseBill = { state = state.copy(billDetail = null) },
                    onClaimPoints = {
                        if (!state.pointsDayLocked) state = state.copy(score = (state.score ?: 0) + 1,
                            pointsDayLocked = true, pointsGained = 1, pointsDone = true)
                    },
                ),
                onPick = { scanMode = "相册选码" },
                onCamera = { scanMode = "扫码接水" },
                previewControls = {
                    if (state.running != 1) {
                        Button(onClick = { state = state.copy(running = 1, measuredMl = 210, message = "") },
                            modifier = Modifier.weight(1f).fillMaxHeight()) { Text("模拟启动") }
                    } else {
                        FilledTonalButton(onClick = { state = state.copy(measuredMl = (state.measuredMl ?: 0) + 210) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            enabled = (state.measuredMl ?: 0) < 2100) { Text("+210 mL") }
                        Button(onClick = {
                            if (state.authorized && state.running == 1) {
                                val instant = Instant.now()
                                val date = instant.atZone(demoZone).toLocalDate()
                                val previous = demoWaterPours.split('|').takeIf { it.first() == date.toString() }
                                val ml = (previous?.getOrNull(1)?.toLongOrNull() ?: 0L) + (state.measuredMl ?: 0)
                                val count = (previous?.getOrNull(2)?.toIntOrNull() ?: 0) + 1
                                demoWaterPours = "$date|$ml|$count"
                                val id = "demo-water-receipt-" + (state.bills.size + 1)
                                val row = WaterBillRow(id, "¥0.03", demoTime.format(instant), state.deviceName,
                                    instant.toEpochMilli(), did = state.did, volumeMl = state.measuredMl)
                                state = state.copy(authorized = false, running = 99, pourEnded = true,
                                    message = "模拟结算完成，可在下方「消费记录」查看对应水量。",
                                    bills = listOf(row) + state.bills, todayCents = (state.todayCents ?: 0L) + 3L)
                            }
                        }, modifier = Modifier.weight(1f).fillMaxHeight()) { Text("模拟结算") }
                    }
                },
            )
        }
    }

    scanMode?.let { mode ->
        AlertDialog(onDismissRequest = { scanMode = null },
            title = { Text("演示$mode") },
            text = { Text("使用内置的图书馆设备示例码，不会打开相机或读取照片。") },
            confirmButton = { TextButton(onClick = { scanMode = null; select(demoMachines.last()) }) { Text("使用示例码") } },
            dismissButton = { TextButton(onClick = { scanMode = null }) { Text("取消") } })
    }
    if (confirmAuthorization) {
        AlertDialog(onDismissRequest = { confirmAuthorization = false },
            title = { Text("模拟授权接水") },
            text = { Text("选择的是「${state.deviceName}」。授权仅在当前页面内模拟，不会连接设备。") },
            confirmButton = { TextButton(onClick = {
                confirmAuthorization = false
                state = state.copy(authorized = true, pourEnded = false, running = 99, measuredMl = null,
                    message = "已模拟授权。请点击下方按钮，模拟在饮水机上启动。")
            }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { confirmAuthorization = false }) { Text("取消") } })
    }
}
