package cn.nynu.campusdemo.feature.laundry.scan

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cn.nynu.campusdemo.feature.qr.QrImage
import cn.nynu.campusdemo.feature.qr.rememberQrScanLauncher
import cn.nynu.campusdemo.feature.laundry.LaundryProgramList
import cn.nynu.campusdemo.feature.laundry.LaundryProgramRow
import cn.nynu.campusdemo.feature.laundry.UjingFavoritesStore
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.feature.laundry.UjingVaultSessionBackend
import androidx.core.net.toUri

/**
 * Native U净 scan → device/program → order → Alipay handoff panel.
 *
 * Picks a QR photo with the system picker (no camera permission), decodes it locally, sends the
 * raw QR text to the server `scan`, creates the order and opens the Alipay mini-program payment
 * link. Payment/start happen in Alipay; the result shown here only comes from server
 * `payStatus`/`orderDetail` — nothing is inferred locally. The old page stays reachable from
 * U净's “完整功能” when needed.
 */
@Composable
internal fun LaundryScanPanel(
    favoriteDeviceId: String? = null,
    initialQr: String? = null,
    onClose: () -> Unit,
    /** 订单终态清理并持久化成功后回调一次（收起面板并回到原页面）；为 null 时退回 onClose。 */
    onOrderCompleted: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val handler = remember { Handler(Looper.getMainLooper()) }
    var state by remember { mutableStateOf(LaundryScanState()) }
    var localError by remember { mutableStateOf("") }
    var favorite by remember { mutableStateOf(false) }
    val finishedEvents = remember { mutableIntStateOf(0) }
    LaunchedEffect(state.deviceId) {
        favorite = state.deviceId.isNotEmpty() && UjingFavoritesStore.isFavorite(context, state.deviceId)
    }
    val controller = remember {
        LaundryScanController(
            context,
            { url -> openAlipayUrl(context, url) },
            { next -> handler.post { state = next } },
        ) { _, _ ->
            handler.post { finishedEvents.intValue += 1 }
        }
    }
    DisposableEffect(Unit) {
        controller.start()
        if (favoriteDeviceId != null) controller.useFavorite(favoriteDeviceId)
        onDispose { controller.close() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { controller.onResume() }
    LaunchedEffect(finishedEvents.intValue) {
        if (finishedEvents.intValue > 0) {
            if (onOrderCompleted != null) onOrderCompleted() else onClose()
        }
    }
    val scope = rememberCoroutineScope()
    val scanCamera = rememberQrScanLauncher(
        onScan = { qr -> localError = ""; controller.scan(qr) },
        onMessage = { localError = it },
        onStart = { localError = "" },
    )
    // Opened directly from 首页「扫码使用」: the system scanner has already returned this QR.
    // Wait for any startup order refresh to finish so the scan is not dropped as busy.
    var initialConsumed by remember(initialQr) { mutableStateOf(false) }
    LaunchedEffect(initialQr, state.busy) {
        if (initialQr != null && !initialConsumed && !state.busy) {
            initialConsumed = true
            localError = ""
            controller.scan(initialQr)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        localError = ""
        scope.launch {
            val qr = withContext(Dispatchers.IO) { QrImage.decode(context, uri) }
            if (qr == null) localError = "没识别出二维码，请靠近一点重拍或换一张清晰照片"
            else controller.scan(qr)
        }
    }
    LaundryScanOrderPolling(controller, state)
    // 洗衣倒计时：仅在前台计时，按服务端换算出的截止时间每分钟刷新；归零只触发一次状态复查。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val remainUntil = state.remainUntil
    val remainStatus = state.orderStatus
    val nowState = remember(remainUntil, remainStatus) { mutableLongStateOf(System.currentTimeMillis()) }
    val now = nowState.longValue
    LaunchedEffect(remainUntil, remainStatus, lifecycle) {
        if (remainUntil <= 0L || remainStatus != 40) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val current = System.currentTimeMillis()
                nowState.longValue = current
                val remaining = remainUntil - current
                if (remaining <= 0L) {
                    controller.refreshOrder(silent = true)
                    break
                }
                delay((remaining - 1L) % 60_000L + 1L)
            }
        }
    }
    val remainingText = laundryScanRemainingText(remainUntil, remainStatus, now)
    // 收藏洗衣机入口：不再显示「扫码/重新扫码/相册选择」——空闲时直接进入档位与下单付款，
    // 被占用时只展示设备详情与取消收藏。
    val favoriteFlow = favoriteDeviceId != null
    val panelTitle = when {
        !favoriteFlow -> "扫码洗衣"
        state.orderId.isNotEmpty() -> "洗衣机订单"
        state.scanned && (state.available || state.requiresSupplies) && state.programs.isNotEmpty() -> "选择洗衣档位"
        state.scanned -> "设备详情"
        else -> "洗衣机"
    }
    Dialog(onDismissRequest = { controller.close(); onClose() }) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier.widthIn(max = 560.dp),
        ) {
            Column(
                Modifier.padding(18.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(panelTitle, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton({ controller.close(); onClose() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("关闭") }
                }
                if (!favoriteFlow) {
                    Text(
                        "二维码只提供设备信息；付款与启动在支付宝小程序完成，返回后以 U净 服务端状态为准。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = scanCamera,
                            enabled = !state.busy,
                            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        ) { Text(if (state.scanned) "重新扫码" else "扫码") }
                        OutlinedButton(
                            onClick = { picker.launch("image/*") },
                            enabled = !state.busy,
                            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        ) { Text("相册选择") }
                    }
                }
                val error = localError.ifEmpty { state.error }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                if (state.message.isNotEmpty() && !state.busy) {
                    Text(state.message, style = MaterialTheme.typography.bodyMedium)
                }
                if (state.scanned) {
                    Text(
                        listOf(state.deviceLabel, state.storeName).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                            .ifBlank { "已识别二维码" },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (state.originalDeviceName.isNotBlank() && !state.deviceLabel.endsWith(state.originalDeviceName)) {
                        Text(state.originalDeviceName, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (state.deviceId.isNotEmpty() && state.qrCode.isNotEmpty() && state.orderId.isEmpty()) {
                        OutlinedButton(
                            onClick = {
                                val owner = cn.nynu.campusdemo.feature.laundry.ujingFavoriteOwner(
                                    cn.nynu.campusdemo.feature.laundry.UjingVaultSessionBackend(context).session().phone,
                                )
                                val next = UjingFavoritesStore.toggleWasher(
                                    context,
                                    JSONObject().put("id", state.deviceId)
                                        .put("name", state.deviceLabel.ifBlank { state.storeName.ifBlank { "洗衣机" } })
                                        .put("store", state.storeName)
                                        .put("storeId", state.storeId)
                                        .put("qrCode", state.qrCode),
                                    owner,
                                )
                                favorite = next
                                // 从收藏进入并取消收藏后，直接关闭面板回到列表。
                                if (favoriteFlow && !next) {
                                    controller.close()
                                    onClose()
                                }
                            },
                            enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(if (favorite) "取消收藏这台" else "收藏这台") }
                    }
                    if (state.orderId.isEmpty() && state.available && !state.requiresSupplies && state.programs.isNotEmpty()) {
                        Text("洗衣档位", style = MaterialTheme.typography.titleSmall)
                        LaundryProgramList(
                            entries = state.programs.map { program ->
                                LaundryProgramRow(
                                    program.name,
                                    if (program.minutes.isNotBlank()) "${program.minutes} 分钟" else "",
                                    if (program.cents > 0) "¥" + String.format(java.util.Locale.ROOT, "%.2f", program.cents / 100.0) else "",
                                )
                            },
                            selectedIndex = state.selected,
                            enabled = !state.busy,
                            onChoose = controller::selectProgram,
                        )
                        if (state.temperatureEnabled) {
                            Text("水温", style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val labels = listOf(0 to "默认", 1 to "常温", 2 to "30℃", 3 to "40℃", 4 to "60℃")
                                for ((value, label) in labels) {
                                    TextButton(
                                        { controller.selectTemperature(value) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(if (state.temperature == value) "✓ $label" else label) }
                                }
                            }
                        }
                        Button(
                            onClick = { controller.createOrder() },
                            enabled = !state.busy && state.selected >= 0,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        ) { Text("确认下单") }
                    }
                    if (state.requiresSupplies) {
                        Text("这台机器需要现场准备洗涤用品，请到原页面或机器旁按提示操作。")
                    }
                }
                // 订单区只依赖本会话有效订单号：恢复已有订单时无需扫码，也不伪造 scanned/设备资料。
                if (laundryScanOrderVisible(state)) {
                    Spacer(Modifier.heightIn(min = 2.dp))
                    Text("订单 ${state.orderId}", style = MaterialTheme.typography.titleSmall)
                    if (state.orderTitle.isNotBlank()) Text(state.orderTitle, style = MaterialTheme.typography.bodySmall)
                    state.orderStatus.takeIf { it >= 0 }?.let {
                        Text("当前状态：${laundryScanStatusLabel(it, state.checkedPay)}", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (remainingText != null) {
                        Text(remainingText, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    // 仅明确待付且没有付款确认时展示付款入口；已确认付款后只保留查询核对。
                    if (laundryScanPayVisible(state)) {
                        Button(
                            onClick = { controller.pay() },
                            enabled = laundryScanPayEnabled(state),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        ) { Text(if (state.awaitingPay) "等待支付确认…" else "去支付宝付款") }
                    }
                    if (laundryScanReopenVisible(state)) {
                        Button(
                            onClick = { controller.reopenAlipay() },
                            enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        ) { Text("返回支付宝启动") }
                        Text(
                            "已支付：请在支付宝小程序中启动洗衣机；如果退出了，点上方按钮返回。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (state.awaitingPay) controller.checkPay() else controller.refreshOrder()
                        },
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text("查询支付 / 订单状态") }
                }
                if (!favoriteFlow) {
                    Text(
                        "若设备未就绪、需要准备用品或要用原页面，可关闭后从 U净 页右上角“完整功能”进入原页面。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Mirrors the old host handoff allow-list (alipays scheme or https *.alipay.com). */
private fun openAlipayUrl(context: Context, raw: String): Boolean {
    if (raw.length > 8192) return false
    return runCatching {
        val uri = raw.toUri()
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        when {
            scheme == "alipays" -> {
                context.packageManager.getPackageInfo("com.eg.android.AlipayGphone", 0)
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, uri).setPackage("com.eg.android.AlipayGphone")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }
            scheme == "https" && host.endsWith(".alipay.com") -> {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }
            else -> false
        }
    }.getOrDefault(false)
}

/**
 * 订单查单的唯一节奏驱动（由已挂载的订单面板或待处理页各自挂载一份，二者不会同时存在）：
 * - 支付等待：约 2.5 秒短轮询、最多 24 次；
 * - 支付确认中（17，即使本机尚无付款确认）与待启动等阶段 6 秒、洗衣中 20 秒或服务端截止点提前复查，
 *   失败按节奏重试；10 待支付且无本机付款确认时不自动轮询；
 * - 仅 RESUMED 前台运行，回到前台由 LifecycleEventEffect 立即触发一次 controller.onResume()；
 * - 同一订单的并发由控制器在途标记与 busy 合并，不会叠加请求。
 */
@Composable
internal fun LaundryScanOrderPolling(controller: LaundryScanController, state: LaundryScanState) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(controller, state.awaitingPay, state.orderId) {
        if (!state.awaitingPay) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            repeat(LAUNDRY_SCAN_PAY_POLL_MAX_ATTEMPTS) {
                delay(LAUNDRY_SCAN_PAY_POLL_INTERVAL_MS)
                controller.checkPay()
            }
        }
    }
    val latest by rememberUpdatedState(state)
    LaunchedEffect(controller, state.orderId, state.orderStatus, state.checkedPay, state.awaitingPay, state.remainUntil) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val current = latest
                if (!laundryScanShouldPollOrder(current)) break
                val wait = laundryScanOrderPollDelayMs(current, System.currentTimeMillis()) ?: break
                delay(wait)
                val next = latest
                if (!laundryScanShouldPollOrder(next)) break
                controller.refreshOrder(silent = true)
            }
        }
    }
}

/**
 * 待处理订单页在订单弹窗关闭后接管查单：复用同一控制器与轮询节奏，只看本会话订单；
 * 仅在服务端明确返回终态并清理持久化成功后回调 onOrderCompleted，让宿主刷新会话回到原页面。
 */
@Composable
internal fun LaundryPendingOrderWatcher(onOrderCompleted: () -> Unit) {
    val context = LocalContext.current
    val handler = remember { Handler(Looper.getMainLooper()) }
    var state by remember { mutableStateOf(LaundryScanState()) }
    val finishedEvents = remember { mutableIntStateOf(0) }
    val controller = remember {
        LaundryScanController(
            context,
            { false },
            { next -> handler.post { state = next } },
        ) { _, _ ->
            handler.post { finishedEvents.intValue += 1 }
        }
    }
    DisposableEffect(controller) {
        controller.start()
        onDispose { controller.close() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { controller.onResume() }
    LaunchedEffect(finishedEvents.intValue) {
        if (finishedEvents.intValue > 0) onOrderCompleted()
    }
    LaundryScanOrderPolling(controller, state)
}
