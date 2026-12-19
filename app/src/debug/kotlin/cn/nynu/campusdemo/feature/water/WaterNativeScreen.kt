package cn.nynu.campusdemo.feature.water

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import cn.nynu.campusdemo.CampusServiceAction
import cn.nynu.campusdemo.CampusServiceBackground
import cn.nynu.campusdemo.CampusServiceBar
import cn.nynu.campusdemo.CampusServiceCard
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.feature.qr.QrImage
import cn.nynu.campusdemo.feature.qr.rememberQrScanLauncher
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native 慧生活798 (喝水) page: terms → login (captcha + SMS) → scan/device → authorize → live
 * reading → today/bills/points/favorites. Water and settlement remain on the terminal.
 */
@Composable
internal fun WaterNativePage(onExit: () -> Unit) {
    val context = LocalContext.current
    val handler = remember { Handler(Looper.getMainLooper()) }
    var state by remember { mutableStateOf(WaterNativeState()) }
    var localError by remember { mutableStateOf("") }
    val controller = remember {
        WaterNativeController(context) { next -> handler.post { state = next } }
    }
    DisposableEffect(Unit) {
        controller.start()
        onDispose { controller.close() }
    }
    // Returning from the system camera/photo picker fires ON_RESUME before the QR image has
    // been decoded. That refresh sets busy, so scanDid() would silently drop the scanned device
    // ("扫码后没反应/不出现授权"). Skip the resume refresh while a scan result is in flight.
    var scanning by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (state.stage == WaterStage.READY && !state.authorized && !scanning) controller.refreshHome(silent = true)
        scanning = false
    }
    val scope = rememberCoroutineScope()
    val scanCamera = rememberQrScanLauncher(
        onScan = { qr -> scanning = false; controller.scan(qr) },
        onMessage = { message -> localError = message },
        onStart = { localError = ""; scanning = true },
        onEnd = { scanning = false },
    )
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) { scanning = false; return@rememberLauncherForActivityResult }
        localError = ""
        scope.launch {
            val qr = withContext(Dispatchers.IO) { QrImage.decode(context, uri) }
            scanning = false
            if (qr == null) localError = "没识别出二维码，请靠近屏幕并避开反光再拍"
            else controller.scan(qr)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, state.pointsDeadline) {
        val deadline = state.pointsDeadline
        if (deadline > 0L) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay((deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            controller.refreshPointsDeadline(deadline) // only local status, never claim automatically
        }
    }
    LaunchedEffect(lifecycle, state.authorized, state.did) {
        if (!state.authorized || state.did.isEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            controller.pollVisible(true)
            try {
                while (true) {
                    controller.poll()
                    delay(2000)
                }
            } finally { controller.pollVisible(false) }
        }
    }

    WaterPageLayout(state, localError, onExit, onRefresh = controller::refreshHome) { tick, toTop ->
        when (state.stage) {
            WaterStage.CHECKING -> Unit
            WaterStage.TERMS -> WaterPanel {
                TermsBlock(onAccept = { localError = ""; controller.acceptTerms() }, onDecline = onExit)
            }
            WaterStage.LOGIN -> WaterPanel { LoginBlock(state, controller) }
            WaterStage.READY -> WaterReadyContent(
                state = state, refreshTick = tick, toTop = toTop,
                actions = WaterReadyActions(
                    onSelectFavorite = controller::selectFavorite,
                    onRemoveFavorite = controller::removeFavorite,
                    onRenameFavorite = controller::renameFavorite,
                    onAuthorize = controller::authorize,
                    onPoll = controller::poll,
                    onResetScan = controller::resetScan,
                    onToggleFavorite = controller::toggleFavorite,
                    onOpenBill = controller::openBill,
                    onCloseBill = controller::closeBill,
                    onClaimPoints = controller::claimPoints,
                ),
                onPick = { localError = ""; scanning = true; picker.launch("image/*") },
                onCamera = scanCamera,
            )
        }
    }
}

@Composable
internal fun WaterPageLayout(
    state: WaterNativeState,
    localError: String,
    onExit: () -> Unit,
    onRefresh: () -> Unit,
    previewReset: (() -> Unit)? = null,
    content: @Composable ColumnScope.(Int, () -> Unit) -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    var refreshTick by remember { mutableStateOf(0) }
    val ready = state.stage == WaterStage.READY
    Column(
        Modifier.fillMaxSize().background(CampusServiceBackground()).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CampusServiceBar("喝水", onExit) {
            if (ready) CampusServiceAction("刷新", { refreshTick++; onRefresh() },
                enabled = !state.working, icon = "refresh")
        }
        if (previewReset != null) {
            Surface(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("离线演示 · 不联网、不扣费", Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    TextButton(onClick = previewReset, modifier = Modifier.heightIn(min = 48.dp)) { Text("重置") }
                }
            }
        }
        Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().height(if (previewReset == null) 4.dp else 12.dp)
            .padding(horizontal = 16.dp)) {
            if (state.working) LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent)
        }
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        LaunchedEffect(state.stage, state.did) { scroll.scrollTo(0) }
        Column(
            Modifier.widthIn(max = 580.dp).fillMaxWidth().verticalScroll(scroll)
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!ready) WaterCardHero(state, refreshTick)
            val error = localError.ifEmpty { state.error }
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            if (state.message.isNotEmpty() && !state.working && !(ready && state.did.isNotEmpty())) {
                Text(state.message, style = MaterialTheme.typography.bodyMedium)
            }
            content(refreshTick) { scope.launch { scroll.scrollTo(0) } }
        }
    }
}

@Composable
private fun TermsBlock(onAccept: () -> Unit, onDecline: () -> Unit) {
    val items = listOf(
        "这是什么" to "扫码授权是在慧生活798 的服务器上把你当前账户绑定到这台饮水机，代替「打开慧生活798 → 扫一扫」这一步。",
        "出水和结算在哪" to "都在饮水机上：按机器上的「启动」出水，按「结算」结束并扣款。本应用不发起任何放水指令。",
        "费用" to "按实际用量计费，走你的支付宝免密协议或钱包余额；积分抵扣按慧生活798 的账户设置执行。",
        "账号" to "登录需要手机号 + 图形码 + 短信码，登录凭证加密保存在本机。这是非官方实现，账号风险自负。",
    )
    Text("使用前请读一遍", style = MaterialTheme.typography.titleMedium)
    for ((title, body) in items) {
        Column(Modifier.fillMaxWidth()) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Button(onClick = onAccept, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("同意并继续") }
    OutlinedButton(onClick = onDecline, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("不同意") }
}

@Composable
private fun LoginBlock(state: WaterNativeState, controller: WaterNativeController) {
    var phone by remember { mutableStateOf(state.phone) }
    var captcha by remember { mutableStateOf("") }
    var sms by remember { mutableStateOf("") }
    LaunchedEffect(state.phone) { if (state.phone.isNotEmpty()) phone = state.phone }
    var captchaImage by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(state.captchaUrl) {
        captchaImage = if (state.captchaUrl.isEmpty()) null else withContext(Dispatchers.IO) {
            runCatching {
                URL(state.captchaUrl).openStream().use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    Text("登录慧生活798", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Text("只需一次，凭证存在本机", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(
        value = phone, onValueChange = { phone = it.filter(Char::isDigit).take(11) },
        label = { Text("手机号") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = captcha, onValueChange = { captcha = it.trim().take(6) },
            label = { Text("图形验证码") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(
            onClick = { controller.refreshCaptcha() },
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            val image = captchaImage
            if (image != null) Image(image, contentDescription = "图形验证码，点按更换", modifier = Modifier.height(40.dp).size(width = 96.dp, height = 40.dp))
            else Text("获取图形码")
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = sms, onValueChange = { sms = it.filter(Char::isDigit).take(6) },
            label = { Text("短信验证码") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(
            onClick = { controller.sendCode(phone, captcha) },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            enabled = !state.working,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("发送短信") }
    }
    Button(
        onClick = { controller.login(phone, sms) },
        enabled = !state.working,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) { Text("登录") }
}

internal data class WaterReadyActions(
    val onSelectFavorite: (String) -> Unit,
    val onRemoveFavorite: (String) -> Unit,
    val onRenameFavorite: (String, String) -> Unit,
    val onAuthorize: () -> Unit,
    val onPoll: () -> Unit,
    val onResetScan: () -> Unit,
    val onToggleFavorite: () -> Unit,
    val onOpenBill: (String) -> Unit,
    val onCloseBill: () -> Unit,
    val onClaimPoints: () -> Unit,
)

@Composable
internal fun WaterReadyContent(
    state: WaterNativeState,
    actions: WaterReadyActions,
    refreshTick: Int,
    toTop: () -> Unit,
    onPick: () -> Unit,
    onCamera: () -> Unit,
    previewControls: (@Composable RowScope.() -> Unit)? = null,
) {
    val isPreview = previewControls != null
    var editingFav by remember { mutableStateOf<WaterFav?>(null) }
    WaterDevicePanel(state, actions.onAuthorize, actions.onPoll, actions.onResetScan,
        actions.onToggleFavorite, previewControls, onCamera, onPick, refreshTick)
    WaterFavorites(
        state = state,
        onSelect = { toTop(); actions.onSelectFavorite(it.did) },
        onRename = { editingFav = it },
        onRemove = { actions.onRemoveFavorite(it.did) },
    )
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    var confirmPoints by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        WaterReceiptTile(state, Modifier.weight(1f).fillMaxHeight()) { historyOpen = true }
        WaterPoints(state, isPreview = isPreview, modifier = Modifier.weight(1f).fillMaxHeight()) { confirmPoints = true }
    }
    if (historyOpen) WaterHistoryPage(state, actions.onOpenBill) { historyOpen = false }
    if (confirmPoints) {
        AlertDialog(
            onDismissRequest = { confirmPoints = false },
            title = { Text("确认领取今日积分") },
            text = {
                Text(if (isPreview) "只增加本次演示中的积分，不会请求慧生活。"
                    else "接下来会逐条请求慧生活今日积分任务。请求成功不代表一定到账，是否继续？\n\n领取过程中请保持「南师一览」在前台，不要锁屏或切到其他应用；离开可能导致任务中断。")
            },
            confirmButton = {
                TextButton({ confirmPoints = false; actions.onClaimPoints() }) { Text("确认领取") }
            },
            dismissButton = { TextButton({ confirmPoints = false }) { Text("取消") } },
        )
    }
    state.billDetail?.let { detail ->
        AlertDialog(
            onDismissRequest = actions.onCloseBill,
            title = { Text(if (isPreview) "演示账单详情" else "账单详情") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (isPreview) "示例金额：${detail.amount}" else "金额：${detail.amount}（抵扣后）")
                    if (detail.discount.isNotBlank()) Text("优惠：${detail.discount}")
                    if (detail.deviceName.isNotBlank()) Text("设备：${detail.deviceName}")
                    if (detail.time.isNotBlank()) Text("时间：${detail.time}")
                    state.bills.firstOrNull { it.id == detail.id }?.volumeMl?.let {
                        Text("本机记录用水量：$it mL")
                    }
                    if (detail.msg.isNotBlank()) Text(detail.msg, style = MaterialTheme.typography.bodySmall)
                    state.bills.firstOrNull { it.id == detail.id }?.msg
                        ?.takeIf { it.isNotBlank() && it != detail.msg }
                        ?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Text(
                        if (isPreview) "只保留在本次演示中，未实际扣费。"
                         else "金额为抵扣后实付，0.00 可能由积分抵扣，以官方账单为准。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = { TextButton(actions.onCloseBill) { Text("关闭") } },
        )
    }
    editingFav?.let { fav ->
        var label by remember(fav.did) { mutableStateOf(fav.label) }
        AlertDialog(
            onDismissRequest = { editingFav = null },
            title = { Text("编辑收藏备注") },
            text = {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(40) },
                    label = { Text("备注名称（最多 40 字）") },
                    supportingText = { Text("备注中写「热」或「冷」可指定水温标签") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton({
                    actions.onRenameFavorite(fav.did, label)
                    editingFav = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton({ editingFav = null }) { Text("取消") } },
        )
    }
}

@Composable
internal fun WaterScanActions(
    enabled: Boolean = true,
    onScan: () -> Unit,
    onAlbum: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Row(Modifier.fillMaxWidth().fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = onScan, enabled = enabled, shape = shape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            modifier = Modifier.weight(1f).heightIn(min = 54.dp).fillMaxHeight(),
        ) {
            Mark("M3 9V5Q3 3 5 3H9M15 3H19Q21 3 21 5V9M21 15V19Q21 21 19 21H15M9 21H5Q3 21 3 19V15M5 12H19", 19.dp)
            Spacer(Modifier.width(5.dp))
            Text("扫码接水", fontWeight = FontWeight.SemiBold)
        }
        FilledTonalButton(
            onClick = onAlbum, enabled = enabled, shape = shape,
            colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.primaryContainer, contentColor = colors.primary),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            modifier = Modifier.weight(1f).heightIn(min = 54.dp).fillMaxHeight(),
        ) {
            Mark("M6 4H18Q21 4 21 7V17Q21 20 18 20H6Q3 20 3 17V7Q3 4 6 4ZM4 16L9 11L13 15L16 12L20 16M16 8H16.1", 19.dp)
            Spacer(Modifier.width(5.dp))
            Text("相册选码", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun WaterFavorites(
    state: WaterNativeState,
    onSelect: (WaterFav) -> Unit,
    onRename: (WaterFav) -> Unit,
    onRemove: (WaterFav) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    WaterPanel {
        var managing by remember(state.favorites.isEmpty()) { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("我的收藏", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold)
            if (state.favorites.isNotEmpty()) {
                TextButton({ managing = !managing }) { Text(if (managing) "完成" else "管理") }
            }
        }
        if (state.favorites.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(vertical = 3.dp)) {
                Box(Modifier.size(46.dp).background(colors.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Mark("M5 10H16L15 19Q15 20 13 20H8Q7 20 6.7 19ZM16 12H18A2.5 2.5 0 0 1 18 17H15.6M9 3C10.5 4.5 11 5.2 11 6.2A2 2 0 0 1 7 6.2C7 5.2 7.5 4.5 9 3Z",
                        26.dp, if (colors.background.luminance() < .4f) Color(0xFF91E5E5) else Color(0xFF087583))
                }
                Column(Modifier.weight(1f)) {
                    Text("还没有收藏的饮水机", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text("扫码后点「收藏这台」，下次就能直接选择。", style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
            }
        } else {
            Column {
                state.favorites.forEachIndexed { index, fav ->
                    val active = state.did == fav.did && (state.authorized || state.measuredMl == null && state.estimatedLiters == null && state.error.isBlank())
                    val enabled = !state.working && !state.authorized && !active && !managing
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                    Column {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(
                                enabled = enabled, role = Role.Button, onClickLabel = "选择饮水机"
                            ) { onSelect(fav) },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Mark(Glyph.pin, 18.dp, colors.primary)
                            Column(Modifier.weight(1f)) {
                                Text(fav.label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                val temp = waterTemperature(fav.deviceName, fav.label)
                                val detail = when {
                                    managing -> "设备编号 " + fav.did
                                    active && state.authorized -> "已授权"
                                    active -> "已选设备"
                                    state.authorized -> ""
                                    else -> "免扫码"
                                }
                                val subtitle = listOfNotNull(temp, detail.takeIf { it.isNotEmpty() }).joinToString(" · ")
                                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant)
                            }
                            if (!managing) {
                                FilledTonalButton({ onSelect(fav) }, enabled = enabled,
                                    contentPadding = PaddingValues(horizontal = 14.dp)) {
                                    Text(if (active) "已选择" else "去授权")
                                }
                            }
                        }
                        if (managing) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton({ onRename(fav) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("备注") }
                            TextButton({ onRemove(fav) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消收藏") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WaterPoints(
    state: WaterNativeState,
    isPreview: Boolean,
    modifier: Modifier = Modifier,
    onClaim: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val deadline = state.pointsDeadline
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var waitMinutes by remember(deadline) {
        mutableStateOf(waterRemainingMinutes(deadline, android.os.SystemClock.elapsedRealtime()))
    }
    LaunchedEffect(lifecycle, deadline) {
        if (deadline > 0L) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = android.os.SystemClock.elapsedRealtime()
                waitMinutes = waterRemainingMinutes(deadline, now)
                if (waitMinutes == 0L) break
                delay(((deadline - now - 1L) % 60_000L) + 1L)
            }
        }
    }
    val status = when {
        state.pointsBusy -> "正在领取，请保持页面在前台"
        state.pointsDone && state.pointsGained > 0 -> "领取完成，本次获得 ${state.pointsGained} 分"
        state.pointsDone && state.pointsItems.any { it.status !in setOf("ok", "skipped") } -> "部分任务未能领取"
        state.pointsDone -> "任务完成，本次没有新增积分"
        state.pointsDayLocked -> "今日已达领取上限"
        waitMinutes > 0 -> "${waitMinutes} 分钟后可再领"
        state.pointsNote.isNotBlank() -> "领取失败"
        else -> ""
    }
    var detailsOpen by remember { mutableStateOf(false) }
    val detailsAvailable = state.pointsItems.isNotEmpty() || state.pointsNote.isNotBlank()
    CampusServiceCard(modifier.heightIn(min = 134.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            WaterCoin(24.dp)
            Text("慧生活积分", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
        waterCardPoints(state.score)?.let {
            Text("$it 分", color = colors.primary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
        }
        if (status.isNotEmpty()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = if (status == "领取失败") colors.error else colors.primary)
        if (detailsAvailable) Text(
            "领取详情", Modifier.clickable(role = Role.Button) { detailsOpen = true }.padding(vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium, color = colors.primary,
        )
        Spacer(Modifier.weight(1f))
        FilledTonalButton(
            onClick = onClaim,
            enabled = !state.working && !state.pointsBusy && !state.pointsDayLocked && waitMinutes == 0L,
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 5.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(when {
            state.pointsBusy -> "领取中…"
            state.pointsDayLocked -> "明天再来"
            waitMinutes > 0 -> "稍后再领"
            else -> "领取今日积分"
        }, style = MaterialTheme.typography.labelMedium) }
    }
    if (detailsOpen && detailsAvailable) {
        AlertDialog(
            onDismissRequest = { detailsOpen = false },
            title = { Text("领取详情") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    for (item in state.pointsItems.takeLast(12)) {
                        Row(Modifier.fillMaxWidth()) {
                            Text(item.name + if (item.reason.isNotBlank()) "（${item.reason}）" else "",
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            Text(when (item.status) { "ok" -> "+${item.score}"; "skipped" -> "跳过"; else -> "失败" },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (item.status in setOf("ok", "skipped")) colors.onSurfaceVariant else colors.error)
                        }
                    }
                    if (state.pointsNote.isNotBlank()) Text(state.pointsNote, style = MaterialTheme.typography.bodySmall)
                    Text(if (isPreview) "演示积分不会加入真实账号。" else "实际到账以慧生活 App 为准。",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton({ detailsOpen = false }) { Text("关闭") } },
        )
    }
}

@Composable
private fun WaterCoin(size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            drawCircle(Color(0xFFB66D24), radius = this.size.minDimension * .39f, center = center + Offset(1.dp.toPx(), 2.dp.toPx()))
            drawCircle(Color(0xFFFFCE72), radius = this.size.minDimension * .39f)
            drawCircle(Color(0xFFF5A941), radius = this.size.minDimension * .30f, style = Stroke(1.dp.toPx()))
        }
        Mark("M12 4L14.2 9.5L20 10L15.5 13.8L17 20L12 16.7L7 20L8.5 13.8L4 10L9.8 9.5Z", 15.dp, Color(0xFF8C4D13))
    }
}

@Composable
internal fun WaterPanel(content: @Composable ColumnScope.() -> Unit) {
    CampusServiceCard(content = content)
}


@Composable
internal fun WaterDevicePanel(
    state: WaterNativeState,
    authorize: () -> Unit,
    poll: () -> Unit,
    resetScan: () -> Unit,
    toggleFavorite: () -> Unit,
    previewControls: (@Composable RowScope.() -> Unit)? = null,
    onScan: (() -> Unit)? = null,
    onAlbum: (() -> Unit)? = null,
    refreshTick: Int = 0,
) {
    var showInfo by remember(state.did) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val hasDevice = state.did.isNotEmpty()
    val canAct = hasDevice && !state.working
    val name = state.deviceName.ifBlank { "饮水机" }
    val volume = state.finishedVolume()
    var dismissed by remember(state.did, state.pourEnded) { mutableStateOf(false) }
    var more by remember(state.did, state.authorized) { mutableStateOf(false) }
    val controlsHeight = with(LocalDensity.current) { maxOf(54.dp, 40.sp.toDp() + 12.dp) }
    WaterCardHero(state, refreshTick) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp).height(controlsHeight)) {
            if (!hasDevice) {
                if (onScan != null && onAlbum != null) WaterScanActions(!state.working, onScan, onAlbum)
            } else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.authorized && previewControls != null) {
                    previewControls()
                } else {
                    Button(if (state.authorized) poll else authorize, enabled = canAct,
                        modifier = Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(when {
                            state.authorized -> "刷新接水状态"
                            state.pourEnded -> "再次授权接水"
                            else -> "授权接水"
                        }, fontWeight = FontWeight.SemiBold)
                    }
                    FilledTonalButton({ toggleFavorite() }, Modifier.fillMaxHeight().widthIn(min = 68.dp),
                        enabled = canAct, shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.primaryContainer,
                            contentColor = colors.primary)) {
                        Text(if (state.favorite) "已收藏" else "收藏", fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Box {
                        FilledTonalButton({ more = true }, Modifier.fillMaxHeight().widthIn(min = 62.dp),
                            shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(horizontal = 10.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.primaryContainer,
                                contentColor = colors.primary)) {
                            Text("更多")
                        }
                        DropdownMenu(expanded = more, onDismissRequest = { more = false },
                            shape = RoundedCornerShape(18.dp), containerColor = colors.surface) {
                            DropdownMenuItem(text = { Text("设备信息") }, onClick = { more = false; showInfo = true })
                            if (!state.authorized) DropdownMenuItem(text = { Text("换一台") },
                                enabled = canAct, onClick = { more = false; resetScan() })
                        }
                    }
                }
            }
        }
    }
    if (hasDevice && !state.working && state.message.isNotBlank() &&
        state.message != WATER_START_HINT && previewControls == null) {
        Text(state.message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    if (hasDevice && state.pourEnded && !state.authorized && !dismissed) {
        AlertDialog(
            onDismissRequest = { dismissed = true },
            containerColor = colors.surface,
            icon = { Mark(Glyph.drop, 32.dp, colors.primary) },
            title = { Text("本次饮水", fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(volume ?: "未获取到水量", color = colors.primary, fontWeight = FontWeight.Bold,
                        style = if (volume == null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineLarge)
                    Text(name, style = MaterialTheme.typography.bodyMedium)
                    Text(if (previewControls != null) "模拟接水，未扣费" else "请在饮水机上确认结算",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            },
            confirmButton = {
                Button({ dismissed = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("完成") }
            },
        )
    }
    if (hasDevice && showInfo) {
        AlertDialog(onDismissRequest = { showInfo = false }, containerColor = colors.surface,
            title = { Text("设备信息") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(name)
                    if (state.deviceAddress.isNotBlank()) Text(state.deviceAddress)
                    Text("设备编号 ${state.did}")
                    state.gift?.takeIf { it.isFinite() && it > 0 }?.let {
                        Text("礼品金 ¥" + String.format(Locale.ROOT, "%.2f", it))
                    }
                }
            },
            confirmButton = { TextButton({ showInfo = false }) { Text("关闭") } })
    }
}
