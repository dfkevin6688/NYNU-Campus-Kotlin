package cn.nynu.campusdemo.feature.laundry

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.CampusServiceBar
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal data class LaundryOfflineActions(
    val onScan: () -> Unit,
    val canUse: (LaundryStoreRef) -> Boolean,
    val onCheckout: (LaundryStoreRef) -> Unit,
)

@Composable
internal fun LaundryFlowPreview(onExit: () -> Unit) {
    val demo = remember { OfflineLaundry() }
    val machine = demo.machine
    var checkout by remember { mutableStateOf<DemoRoom?>(null) }
    var scanner by remember { mutableStateOf(false) }
    fun back() { if (!machine.back()) onExit() }
    DisposableEffect(machine) { onDispose { machine.close() } }
    BackHandler(enabled = checkout == null && !scanner) { back() }
    if (scanner) {
        OfflineLaundryScan(onDismiss = { scanner = false }) {
            scanner = false
            checkout = demo.scanRoom
        }
    }
    val current = checkout
    if (current == null) {
        LaundrySliceScreen(
            state = demo.state,
            machine = machine,
            offlineActions = LaundryOfflineActions(
                onScan = { scanner = true },
                canUse = { demo.find(it.id)?.free == true },
                onCheckout = { store -> checkout = demo.find(store.id)?.takeIf { it.free } },
            ),
            onBack = { back() },
        )
    } else {
        OfflineLaundryCheckout(current) {
            checkout = null
            if (machine.state.screen == LaundryScreen.STORE) machine.refreshStore()
        }
    }
}

@Composable
private fun OfflineLaundryScan(onDismiss: () -> Unit, onDecoded: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("模拟扫码") },
        text = { Text("使用内置的洗衣机样例码，不调用相机或相册。") },
        confirmButton = { TextButton(onClick = onDecoded) { Text("识别样例码") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

internal var demoWasherUntil by mutableStateOf(0L)
    private set

private enum class CheckoutStep { PROGRAM, CONFIRM, PAYMENT, PAID, RUNNING, DONE }

private data class DemoCycle(val name: String, val minutes: Int, val fee: String)
private val demoCycles = listOf(DemoCycle("标准洗", 40, "3.00"), DemoCycle("快速洗", 20, "2.00"), DemoCycle("单脱水", 5, "1.00"))

@Composable
private fun OfflineLaundryCheckout(room: DemoRoom, onClose: () -> Unit) {
    var step by remember(room) { mutableStateOf(CheckoutStep.PROGRAM) }
    var cycleIndex by remember(room) { mutableIntStateOf(0) }
    var progress by remember(room) { mutableIntStateOf(0) }
    var cancelled by remember(room) { mutableStateOf(false) }
    val cycle = demoCycles[cycleIndex]
    fun back() {
        when (step) {
            CheckoutStep.PROGRAM, CheckoutStep.PAID, CheckoutStep.RUNNING, CheckoutStep.DONE -> onClose()
            CheckoutStep.CONFIRM -> step = CheckoutStep.PROGRAM
            CheckoutStep.PAYMENT -> { cancelled = true; step = CheckoutStep.CONFIRM }
        }
    }
    BackHandler { back() }
    val heading = when (step) {
        CheckoutStep.PROGRAM -> "选择洗衣程序"
        CheckoutStep.CONFIRM -> "确认模拟订单"
        CheckoutStep.PAYMENT -> "模拟支付宝收银台"
        CheckoutStep.PAID -> "已模拟支付"
        CheckoutStep.RUNNING -> "洗衣进度"
        CheckoutStep.DONE -> "本次洗衣完成"
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        CampusServiceBar(if (step == CheckoutStep.PROGRAM) heading else "U净洗衣机", { back() }) {}
        Column(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(color = colors.primaryContainer, contentColor = colors.onPrimaryContainer, shape = RoundedCornerShape(16.dp)) {
                Text("离线演示 · 不联网、不扣费、不启动真实设备",
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
            }
            key(step) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (step == CheckoutStep.PROGRAM) {
                        Surface(color = colors.surface, shape = RoundedCornerShape(18.dp)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                WasherArt(WasherScene.Free, Modifier.size(48.dp), hero = false, animate = false)
                                Text(room.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else Surface(color = colors.surface, shape = RoundedCornerShape(20.dp)) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(heading, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text(room.name, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                            }
                            WasherArt(if (step == CheckoutStep.RUNNING) WasherScene.Busy else WasherScene.Free,
                                Modifier.width(78.dp).height(76.dp), hero = true, animate = false)
                        }
                    }
                    when (step) {
                        CheckoutStep.PROGRAM -> LaundryProgramList(
                            entries = demoCycles.map { LaundryProgramRow(it.name, "${it.minutes} 分钟", "¥${it.fee}") },
                            onChoose = { index -> cycleIndex = index; cancelled = false; step = CheckoutStep.CONFIRM },
                        )
                        CheckoutStep.CONFIRM -> {
                            Text("${cycle.name} · ${cycle.minutes} 分钟")
                            Text("模拟订单金额  ¥${cycle.fee}", style = MaterialTheme.typography.titleMedium)
                            if (cancelled) Text("已取消模拟支付，尚未扣费或启动。", color = colors.onSurfaceVariant)
                            Button(onClick = { cancelled = false; step = CheckoutStep.PAYMENT },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("模拟下单，前往支付") }
                        }
                        CheckoutStep.PAYMENT -> {
                            Text("模拟支付 ¥${cycle.fee}", style = MaterialTheme.typography.headlineSmall)
                            Text("此页代替支付宝小程序，不会打开支付宝。")
                            Button(onClick = { step = CheckoutStep.PAID },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("模拟支付成功") }
                            TextButton(onClick = { back() }) { Text("取消模拟支付") }
                        }
                        CheckoutStep.PAID -> {
                            Text("模拟订单已支付，1 号机待启动。")
                            Button(onClick = {
                                progress = 0
                                demoWasherUntil = System.currentTimeMillis() + cycle.minutes * 60_000L
                                step = CheckoutStep.RUNNING
                            },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("模拟启动洗衣机") }
                        }
                        CheckoutStep.RUNNING -> {
                            val minutes = (cycle.minutes * (100 - progress) + 99) / 100
                            Text("${cycle.name} · 剩余 ${minutes} 分钟", style = MaterialTheme.typography.titleMedium)
                            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                            Text("模拟进度 $progress% · 点击快进，无需等待实际洗衣时间。")
                            Button(onClick = {
                                progress = (progress + 25).coerceAtMost(100)
                                demoWasherUntil = if (progress == 100) 0L else
                                    System.currentTimeMillis() + cycle.minutes * (100 - progress) * 600L
                                if (progress == 100) step = CheckoutStep.DONE
                            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text(if (progress == 75) "快进至完成" else "快进 25%")
                            }
                        }
                        CheckoutStep.DONE -> {
                            Text("${cycle.name} · ${cycle.minutes} 分钟 · 模拟支付 ¥${cycle.fee}")
                            Text("设备已恢复空闲。示例不写入真实订单。")
                            Button(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text("返回洗衣机")
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class DemoRoom(
    val building: String, val unit: String, val floor: Int, val free: Boolean,
) {
    val id = "demo-$building$unit-$floor"
    val name = "$building$unit ${floor}楼 1号机"
}

private object DemoLaundryInventory {
    val rooms = LaundryCampusBuildings.areas.flatMap { area ->
        LaundryCampusBuildings.buildings(area).filterNot { it == LaundryCampusBuildings.OTHER }.flatMap { tab ->
            val building = area.title + tab.removeSuffix("号楼")
            val units = if (building == "东区8") listOf("A", "B") else listOf("")
            units.flatMap { unit -> (4..5).map { floor -> DemoRoom(building, unit, floor, free = floor == 5) } }
        }
    }
    val favorites = listOfNotNull(rooms.find { it.id == "demo-西区11-5" }, rooms.find { it.id == "demo-东区8B-4" })
}

internal fun offlineLaundryHomeSnapshot() = HomeLaundrySnapshot(
    rows = DemoLaundryInventory.favorites.map { HomeLaundryRow(it.name, LaundryRoomCounts(if (it.free) 1 else 0, 1)) },
    notice = "离线演示",
)

/** Every read and user action stays local; this class does not construct a real U净 host or HTTP adapter. */
private class OfflineLaundry : LaundryReadGateway {
    private val rooms get() = DemoLaundryInventory.rooms
    private val favorites get() = DemoLaundryInventory.favorites
    val scanRoom get() = favorites.first()
    private val sampledAt = Instant.parse("2026-12-18T04:00:00Z").toEpochMilli() // 12:00 campus time, independent of real service hours.
    private var ready = false
    var state by mutableStateOf(LaundrySliceState())
        private set
    val machine = LaundrySliceMachine(
        host = DemoLaundrySession,
        reads = this,
        clock = { sampledAt },
        onState = { if (ready) state = it },
    )

    init {
        machine.start()
        machine.openFavorites() // Synchronous fixtures, seed normal HOME cards before first composition.
        machine.back()
        state = machine.state
        ready = true
    }

    fun find(id: String) = rooms.firstOrNull { it.id == id }

    override fun readBuilding(keyword: String, sink: LaundryReadSink): Boolean =
        reply(sink, "storeList", rooms.filter { it.building == keyword.replace("-", "") }.map { room ->
            JSONObject().put("id", room.id).put("name", room.name)
                .put("storeInfo", JSONArray().put(JSONObject().put("category", 1).put("num", 1)
                    .put("access", if (room.free) 1 else 0)))
        })

    override fun readEastNearby(sink: LaundryReadSink): Boolean = reply(sink, "storeList", emptyList())

    override fun readStoreAvailability(storeId: String, deviceTypeId: Int, name: String, sink: LaundryReadSink): Boolean {
        val room = find(storeId)
        if (room == null) {
            sink.complete(LaundryReadReply.Failed("找不到该示例设备。"))
            return true
        }
        val device = JSONObject().put("deviceTypeName", "滚筒洗衣机").put("free", if (room.free) 1 else 0).put("total", 1)
        return reply(sink, "devices", listOf(JSONObject().put("device", device)))
    }

    override fun readFavorites(sink: LaundryReadSink): Boolean =
        reply(sink, "stores", favorites.map { JSONObject().put("id", it.id).put("name", it.name).put("total", 1).put("deviceTypeId", 0) })

    private fun reply(sink: LaundryReadSink, key: String, rows: List<JSONObject>): Boolean {
        sink.complete(LaundryReadReply.Ok(JSONObject().put(key, JSONArray(rows))))
        return true
    }
}

private object DemoLaundrySession : LaundryHostPort {
    override fun session() = LaundryHostSession(signedIn = true)
    override fun openOfficialSignIn() = false
    override fun cancelOfficialSignIn() = false
    override fun signOut() = false
    override fun openLegacy(target: LaundryLegacyTarget) = false
}
