package cn.nynu.campusdemo.feature.laundry

import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.CampusServiceAction
import cn.nynu.campusdemo.CampusServiceBar
import cn.nynu.campusdemo.CampusServiceCard
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.UtilityPanel
import cn.nynu.campusdemo.feature.laundry.scan.LaundryScanPanel
import cn.nynu.campusdemo.feature.qr.rememberQrScanLauncher
import cn.nynu.campusdemo.washerAddress
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** U净的交互由 LaundrySliceMachine 持有；此处只做原生展示与选择。 */
@Composable
internal fun LaundrySliceScreen(
    state: LaundrySliceState,
    machine: LaundrySliceMachine,
    zone: ZoneId = LaundryServiceWindow.zone,
    offlineActions: LaundryOfflineActions? = null,
    onBack: () -> Unit = { machine.back() },
) {
    val gate = state.gate
    val screen = if (gate is LaundryGate.Ready) state.screen else LaundryScreen.HOME
    var accountOpen by remember(gate::class) { mutableStateOf(false) }
    var favoriteSelection by remember(gate::class) { mutableStateOf<String?>(null) }
    var choiceNotice by remember(screen) { mutableStateOf<String?>(null) }
    fun selectFavorite(entry: LaundryFavoriteItem) {
        choiceNotice = null
        if (offlineActions != null) {
            // The demo inventory is local and supplies a single concrete device for each saved tile.
            val ref = LaundryStoreRef(entry.storeId.ifBlank { entry.id }, entry.storeName, entry.deviceTypeId, entry.total)
            if (offlineActions.canUse(ref)) offlineActions.onCheckout(ref)
            else choiceNotice = "示例设备当前占用，请选择空闲设备。"
        } else if (entry.kind == LaundryFavoriteKind.WASHER) {
            if ((gate as? LaundryGate.Ready)?.checkoutEnabled == true) favoriteSelection = entry.id
            else choiceNotice = "当前不能使用洗衣机，请稍后重试。"
        } else {
            // A store bookmark is not a single washer and has no verified machine QR.
            if (screen == LaundryScreen.HOME) machine.openFavorites(entry.key) else machine.openFavorite(entry.key)
        }
    }
    val title = when (screen) {
        LaundryScreen.HOME -> "U净洗衣机"
        LaundryScreen.FAVORITES -> "收藏设备"
        LaundryScreen.NEARBY -> "附近设备"
        LaundryScreen.STORE -> "洗衣房"
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        CampusServiceBar(title, onBack) {
            when (screen) {
                LaundryScreen.HOME -> Unit
                LaundryScreen.NEARBY -> if (state.nearby.building.isNotBlank()) {
                    CampusServiceAction("刷新", { machine.refreshNearby() }, !state.nearby.loading, "refresh")
                }
                LaundryScreen.FAVORITES ->
                    CampusServiceAction("刷新", { machine.refreshFavorites() }, !state.favorites.loading, "refresh")
                LaundryScreen.STORE -> state.store?.let { store ->
                    CampusServiceAction("刷新", { machine.refreshStore() }, !store.loading, "refresh")
                }
            }
            if (offlineActions == null && (gate is LaundryGate.Ready || gate is LaundryGate.Unavailable && gate.legacy == null)) {
                CampusServiceAction("账号管理", { accountOpen = true }, icon = "account")
            }
        }
        if (offlineActions != null) {
            Surface(
                modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("离线演示 · 不联网、不扣费、不启动真实设备", Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        when (gate) {
            LaundryGate.Checking -> CheckingPage()
            is LaundryGate.SignedOut -> SignedOutPage(gate, state.notice, machine)
            LaundryGate.Authorizing -> AuthorizingPage(state.notice, machine)
            is LaundryGate.Unavailable -> UnavailablePage(gate, state.notice, machine)
            is LaundryGate.Failed -> FailedPage(gate, machine)
            is LaundryGate.Ready -> when (screen) {
                LaundryScreen.HOME -> HomePage(choiceNotice ?: state.notice, machine, state.nearby, state.favorites, offlineActions, ::selectFavorite)
                LaundryScreen.FAVORITES -> FavoritesPage(state.favorites, zone, choiceNotice, ::selectFavorite)
                LaundryScreen.NEARBY -> NearbyPage(state.nearby, zone, machine)
                LaundryScreen.STORE -> StorePage(state.store, offlineActions)
            }
        }
    }
    favoriteSelection?.let { device ->
        if (gate is LaundryGate.Ready && offlineActions == null) {
            LaundryScanPanel(favoriteDeviceId = device, onClose = {
                favoriteSelection = null
                if (screen == LaundryScreen.HOME) machine.refreshHomeFavorites()
                else if (screen == LaundryScreen.FAVORITES) machine.refreshFavorites()
            })
        }
    }
    if (accountOpen && (gate is LaundryGate.Ready || gate is LaundryGate.Unavailable && gate.legacy == null)) {
        AlertDialog(
            onDismissRequest = { accountOpen = false },
            title = { Text("账号管理") },
            text = {
                Text((gate as? LaundryGate.Ready)?.maskedPhone.orEmpty().ifBlank { "U净账号" })
            },
            dismissButton = {
                TextButton(onClick = { accountOpen = false }) { Text("关闭") }
            },
            confirmButton = {
                TextButton(onClick = { accountOpen = false; machine.signOut() }) { Text("退出登录") }
            },
        )
    }
}

@Composable
private fun LaundryPanel(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
        CampusServiceCard(content = content)
    }
}

@Composable
private fun Page(content: LazyListScope.() -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

@Composable
private fun LoadingLine(text: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = text })
    }
}

@Composable
private fun NoticeText(text: String, isError: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CheckingPage() {
    Page {
        item {
            LaundryPanel {
                Text("U净", style = MaterialTheme.typography.titleMedium)
                LoadingLine("正在读取 U净登录状态…")
            }
        }
    }
}

@Composable
private fun SignedOutPage(gate: LaundryGate.SignedOut, notice: String?, machine: LaundrySliceMachine) {
    var loginOpen by remember { mutableStateOf(false) }
    Page {
        item { LaundryHero("", "登录后查看附近设备") }
        item {
            LaundryPanel {
                Text("登录 U净", style = MaterialTheme.typography.titleMedium)
                if (gate.maskedPhone.isNotBlank()) {
                    Text("上次登录账号：${gate.maskedPhone}", style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    "使用 U净绑定的手机号和短信验证码登录，凭证仅保存在本机。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                notice?.let { NoticeText(it) }
                Button(
                    onClick = { loginOpen = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("手机号 + 短信验证码登录") }
                TextButton(
                    onClick = { machine.refreshSession() },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("重新检查登录状态") }
                if (loginOpen) {
                    UjingLoginPanel(
                        onClose = { loginOpen = false },
                        onLoggedIn = { machine.refreshSession() },
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthorizingPage(notice: String?, machine: LaundrySliceMachine) {
    Page {
        item {
            LaundryPanel {
                Text("等待完成 U净登录", style = MaterialTheme.typography.titleMedium)
                Text(
                    "请在已打开的 U净官方登录流程中完成登录，完成后返回本页并检查登录状态。只有宿主读到真实会话后才会进入 U净。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                notice?.let { NoticeText(it) }
                Button(
                    onClick = { machine.refreshSession() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("我已完成，检查登录状态") }
                OutlinedButton(
                    onClick = { machine.cancelSignIn() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("取消登录") }
            }
        }
    }
}

@Composable
private fun UnavailablePage(gate: LaundryGate.Unavailable, notice: String?, machine: LaundrySliceMachine) {
    Page {
        item { LaundryHero("", "U净暂不可用") }
        item {
            LaundryPanel {
                Text("U净暂不可用", style = MaterialTheme.typography.titleMedium)
                Text(gate.reason, style = MaterialTheme.typography.bodyMedium)
                if (gate.legacy == LaundryLegacyTarget.PendingOrder) {
                    Text(
                        "有进行中的订单：重新进入后到“扫码 / 设备”扫描机器二维码，可查询订单并继续支付；本页不会推断订单或付款结果。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                notice?.let { NoticeText(it) }
                OutlinedButton(
                    onClick = { machine.refreshSession() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("重新检查") }
            }
        }
    }
}

@Composable
private fun FailedPage(gate: LaundryGate.Failed, machine: LaundrySliceMachine) {
    Page {
        item {
            LaundryPanel {
                Text("登录状态读取失败", style = MaterialTheme.typography.titleMedium)
                NoticeText(gate.message, isError = true)
                Button(
                    onClick = { machine.refreshSession() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("重试") }
            }
        }
    }
}

@Composable
private fun HomePage(
    notice: String?, machine: LaundrySliceMachine, nearby: LaundryNearbyState, favorites: LaundryFavoritesState,
    offlineActions: LaundryOfflineActions?, openFavorite: (LaundryFavoriteItem) -> Unit,
) {
    var scanOpen by remember { mutableStateOf(false) }
    var pendingQr by remember { mutableStateOf<String?>(null) }
    var scanNotice by remember { mutableStateOf("") }
    val scanLauncher = rememberQrScanLauncher(
        onScan = { qr -> scanNotice = ""; pendingQr = qr; scanOpen = true },
        onMessage = { message -> scanNotice = message },
    )
    LaunchedEffect(machine) {
        if (!favorites.loaded && !favorites.loading && favorites.issue == null) machine.refreshHomeFavorites()
    }
    val place = listOf(nearby.area.title, nearby.building).filter { it.isNotBlank() }.joinToString(" · ")
    BoxWithConstraints(Modifier.widthIn(max = 580.dp).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val columns = laundryColumns(maxWidth, LocalDensity.current.fontScale)
        Page {
            item {
                LaundryHero(place, if (place.isEmpty()) "按校区查看附近设备"
                    else if (nearby.building.isNotEmpty() && !nearby.other) nearby.floorLabel else "")
            }
            // 扫码使用 goes straight to the camera scanner; no intermediate scan-choice dialog.
            item { LaundryScanAction(offlineActions?.onScan ?: { scanNotice = ""; scanLauncher() }) }
            if (scanNotice.isNotBlank()) {
                item {
                    Text(scanNotice, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }
            if (!notice.isNullOrBlank()) {
                item {
                    Text(notice, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("收藏设备", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { machine.openFavorites() }, enabled = !favorites.loading,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("管理") }
                }
            }
            if (favorites.items.isNotEmpty()) favoriteDeviceCards(favorites, columns, openFavorite)
            if (favorites.items.isEmpty() || favorites.issue != null) item {
                LaundryPanel {
                    when {
                        favorites.loading -> LoadingLine("正在读取收藏…")
                        favorites.issue != null -> {
                            NoticeText(favorites.issue, isError = true)
                            TextButton(onClick = { machine.refreshHomeFavorites() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("重试") }
                        }
                        favorites.loaded -> Text("还没有收藏设备。扫码后可收藏洗衣机。", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            item {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    NearbyLaundryEntry { machine.openNearby() }
                }
            }
        }
    }
    if (scanOpen) LaundryScanPanel(initialQr = pendingQr, onClose = {
        scanOpen = false; pendingQr = null; machine.refreshHomeFavorites()
    })
}

@Composable
private fun NearbyLaundryEntry(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        color = colors.surface) {
        Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(36.dp).background(colors.primaryContainer, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center) {
                Mark(Glyph.pin, 19.dp, colors.primary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("附近设备", style = MaterialTheme.typography.titleSmall)
                Text("按校区、楼栋和楼层查看", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            LaundrySymbol(LaundryGlyph.Next, colors.onSurfaceVariant, Modifier.size(14.dp))
        }
    }
}

@Composable
private fun LaundryScanAction(onScan: () -> Unit) {
    Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
        Button(
            onClick = onScan, shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
        ) { LaundryQuickLabel("扫码使用", LaundryGlyph.Scan) }
    }
}

@Composable
private fun LaundryQuickLabel(title: String, glyph: LaundryGlyph) {
    LaundrySymbol(glyph, LocalContentColor.current, Modifier.size(19.dp))
    Spacer(Modifier.width(5.dp))
    Text(title, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
}

@Composable
private fun LaundryDetailRow(title: String, detail: String, enabled: Boolean = true, onClick: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(12.dp),
        color = palette.surfaceVariant.copy(alpha = .55f)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = palette.onSurfaceVariant)
            }
            LaundrySymbol(LaundryGlyph.Next, palette.onSurfaceVariant, Modifier.size(14.dp))
        }
    }
}

private enum class LaundryGlyph { Scan, Next }

@Composable
private fun LaundrySymbol(glyph: LaundryGlyph, ink: Color, modifier: Modifier) {
    Canvas(modifier) {
        fun p(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        fun line(x: Float, y: Float, x2: Float, y2: Float) =
            drawLine(ink, p(x, y), p(x2, y2), 1.8.dp.toPx(), StrokeCap.Round)
        when (glyph) {
            LaundryGlyph.Scan -> {
                line(.13f,.35f,.13f,.13f); line(.13f,.13f,.35f,.13f)
                line(.65f,.13f,.87f,.13f); line(.87f,.13f,.87f,.35f)
                line(.87f,.65f,.87f,.87f); line(.87f,.87f,.65f,.87f)
                line(.35f,.87f,.13f,.87f); line(.13f,.87f,.13f,.65f)
                line(.32f,.50f,.68f,.50f)
            }
            LaundryGlyph.Next -> {
                line(.33f,.19f,.64f,.50f); line(.64f,.50f,.33f,.81f)
            }
        }
    }
}

@Composable
private fun FavoritesPage(favorites: LaundryFavoritesState, zone: ZoneId, notice: String?, open: (LaundryFavoriteItem) -> Unit) {
    BoxWithConstraints(Modifier.widthIn(max = 580.dp).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val columns = laundryColumns(maxWidth, LocalDensity.current.fontScale)
        Page {
            if (favorites.loaded || favorites.loading || favorites.issue != null) {
                item {
                    LaundryPanel {
                        if (favorites.loaded) {
                            val updated = favorites.updatedAt?.let { " · 更新于 ${timeText(it, zone)}" }.orEmpty()
                            Text("共 ${favorites.items.size} 项$updated", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        favorites.issue?.let { NoticeText(it, isError = true) }
                        notice?.let { NoticeText(it) }
                        if (favorites.loading && favorites.items.isEmpty()) LoadingLine("正在读取收藏…")
                    }
                }
            }
            if (favorites.loaded && favorites.items.isEmpty() && !favorites.loading) {
                item {
                    LaundryPanel {
                        Text("暂无收藏", style = MaterialTheme.typography.titleSmall)
                        Text("可在扫码后的设备详情中收藏洗衣机。", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            favoriteDeviceCards(favorites, columns, open)
        }
    }
}

private fun LazyListScope.favoriteDeviceCards(
    favorites: LaundryFavoritesState, columns: Int, open: (LaundryFavoriteItem) -> Unit,
) {
    items(favorites.items.chunked(columns), key = { "saved:${it.first().key}" }) { pair ->
        LaundryDeviceRow(pair.size, columns) {
            for (entry in pair) {
                val raw = favorites.statuses[entry.key] ?: entry.defaultStatus
                // 收藏设备卡片直接显示状态文案，不再加「所在洗衣房 · 」前缀。
                val status = if (raw == "请在原页面查看设备状态") "请扫码查看设备状态" else raw
                LaundryDeviceCard(entry.title, status, Modifier.weight(1f).fillMaxHeight(),
                    enabled = !favorites.loading) { open(entry) }
            }
        }
    }
}

private enum class LaundryPicker { Area, Building, Floor }

@Composable
private fun NearbyPage(nearby: LaundryNearbyState, zone: ZoneId, machine: LaundrySliceMachine) {
    val context = LocalContext.current
    var favoriteRevision by remember { mutableStateOf(0) }
    val favoriteStores = remember(nearby.rows, favoriteRevision) {
        nearby.rows.filter { UjingFavoritesStore.isStoreFavorite(context, it.storeId) }.map { it.storeId }.toSet()
    }
    var picker by remember { mutableStateOf<LaundryPicker?>(null) }
    var unit by androidx.compose.runtime.saveable.rememberSaveable(nearby.buildingLabel) { mutableStateOf("") }
    val sections = remember(nearby.rows, nearby.other) { laundrySections(nearby.rows, nearby.other) }
    val units = sections.map { it.unit }.filter { it.endsWith("A") || it.endsWith("B") }.distinct()
    val inUnit = sections.filter { unit.isEmpty() || unit == it.unit }
    val shown = inUnit.filter { nearby.floor.isEmpty() || nearby.floor == it.floor }
    val floorOptions = if (unit.isEmpty()) nearby.floors else
        nearby.floors.filter { floor -> inUnit.any { it.floor == floor } || floor == nearby.floor }
    val canPickFloor = nearby.loaded && !nearby.other && floorOptions.isNotEmpty()
    val place = listOf(nearby.area.title, unit.ifEmpty { nearby.building }).filter { it.isNotEmpty() }.joinToString(" · ")
    val hint = when {
        nearby.area == LaundryArea.NONE -> "选择校区，查看空闲设备"
        nearby.building.isEmpty() -> "请选择宿舍楼"
        nearby.other -> "距东区宿舍区中心"
        else -> nearby.floorLabel
    }
    BoxWithConstraints(Modifier.widthIn(max = 580.dp).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val columns = laundryColumns(maxWidth, LocalDensity.current.fontScale)
        Page {
            item { LaundryHero(place, hint) }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    LocationButton(nearby.area.title.ifEmpty { "校区" }, "校区", true) { picker = LaundryPicker.Area }
                    LocationButton(unit.ifEmpty { nearby.building }.ifEmpty { "楼栋" }, "楼栋", nearby.area != LaundryArea.NONE) {
                        picker = LaundryPicker.Building
                    }
                    if (!nearby.other) LocationButton(if (canPickFloor) nearby.floorLabel else "楼层", "楼层", canPickFloor) {
                        picker = LaundryPicker.Floor
                    }
                }
            }
            if (nearby.building.isNotBlank()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val stamp = nearby.updatedAt
                            Text(
                                when {
                                    nearby.loading -> "查询中…"
                                    stamp != null -> "更新于 ${timeText(stamp, zone)}"
                                    else -> "暂无结果"
                                }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (nearby.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        nearby.issue?.let { NoticeText(it, isError = true) }
                    }
                }
            }
            if (nearby.loaded && !nearby.loading && shown.isEmpty()) {
                item { LaundryPanel { Text(emptyNearbyText(nearby), style = MaterialTheme.typography.bodyMedium) } }
            }
            laundryDeviceSections(shown, nearby, columns, favoriteStores, onFavorite = { row ->
                UjingFavoritesStore.toggleStore(context, JSONObject().put("id", row.storeId)
                    .put("name", row.name).put("total", row.total ?: 0))
                favoriteRevision++
            }) { machine.openNearbyStore(it) }
        }
    }
    val choosing = picker ?: return
    val options = when (choosing) {
        LaundryPicker.Area -> LaundryCampusBuildings.areas.map { it.title }
        LaundryPicker.Building -> LaundryCampusBuildings.buildings(nearby.area).flatMap {
            if (it == nearby.building) listOf(it) + units else listOf(it)
        }
        LaundryPicker.Floor -> listOf("") + floorOptions
    }
    val current = when (choosing) {
        LaundryPicker.Area -> nearby.area.title
        LaundryPicker.Building -> unit.ifEmpty { nearby.building }
        LaundryPicker.Floor -> nearby.floor
    }
    AlertDialog(
        onDismissRequest = { picker = null },
        title = { Text(when (choosing) {
            LaundryPicker.Area -> "选择校区"
            LaundryPicker.Building -> "选择楼栋"
            LaundryPicker.Floor -> "选择楼层"
        }) },
        confirmButton = { TextButton({ picker = null }, Modifier.heightIn(min = 48.dp)) { Text("取消") } },
        text = {
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                items(options, key = { it }) { option ->
                    val label = if (choosing == LaundryPicker.Floor) laundryFloorName(option) else option
                    TextButton(
                        onClick = {
                            picker = null
                            when (choosing) {
                                LaundryPicker.Area -> machine.selectArea(LaundryCampusBuildings.areas.first { it.title == option })
                                LaundryPicker.Building -> {
                                    if (option in units || option == nearby.building && unit.isNotEmpty()) {
                                        val next = option.takeIf { it in units }.orEmpty()
                                        if (next != unit && nearby.floor.isNotEmpty()) machine.selectFloor("")
                                        unit = next
                                    } else machine.selectBuilding(option)
                                }
                                LaundryPicker.Floor -> machine.selectFloor(option)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { selected = option == current },
                    ) { Text(if (option == current) "✓ $label" else label) }
                }
            }
        },
    )
}

private fun laundryColumns(width: Dp, fontScale: Float): Int =
    if (width.value - 32f < 250f * fontScale.coerceAtLeast(1f)) 1 else 2

@Composable
private fun LaundryDeviceRow(
    count: Int, columns: Int, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content()
        if (count < columns) Spacer(Modifier.weight(1f))
    }
}

private fun LazyListScope.laundryDeviceSections(
    sections: List<LaundrySection>, nearby: LaundryNearbyState, columns: Int,
    favoriteStores: Set<String> = emptySet(), onFavorite: ((LaundryNearbyRow) -> Unit)? = null,
    open: (String) -> Unit,
) {
    for (section in sections) {
        val group = "${nearby.buildingLabel}:${section.unit}:${section.floor}:${nearby.floor}"
        item(key = "title:$group") {
            Text(section.title, Modifier.fillMaxWidth().padding(horizontal = 16.dp).semantics { heading() },
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(section.rows.chunked(columns), key = { "row:$group:${it.first().storeId}" }) { pair ->
            LaundryDeviceRow(
                pair.size, columns,
                Modifier.animateItem(fadeInSpec = tween(290), placementSpec = null, fadeOutSpec = tween(165)),
            ) {
                for (row in pair) {
                    val title = if (nearby.other) listOf(row.name, row.detail).filter { it.isNotBlank() }.joinToString(" · ")
                        else row.point.ifBlank { row.name }
                    LaundryDeviceCard(title, row.status, Modifier.weight(1f).fillMaxHeight(),
                        enabled = !nearby.loading, favorite = row.storeId in favoriteStores,
                        onFavorite = onFavorite?.let { toggle -> { toggle(row) } }) { open(row.storeId) }
                }
            }
        }
    }
}

@Composable
private fun RowScope.LocationButton(label: String, field: String, enabled: Boolean, click: () -> Unit) {
    OutlinedButton(
        onClick = click, enabled = enabled, shape = RoundedCornerShape(17.dp),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
        modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = "选择$field" },
    ) {
        Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(4.dp))
        val ink = LocalContentColor.current
        Canvas(Modifier.size(10.dp)) {
            val stroke = 1.6.dp.toPx()
            drawLine(ink, Offset(0f, size.height * .3f), Offset(center.x, size.height * .76f), stroke, StrokeCap.Round)
            drawLine(ink, Offset(center.x, size.height * .76f), Offset(size.width, size.height * .3f), stroke, StrokeCap.Round)
        }
    }
}

private fun laundryFloorName(floor: String): String = when (floor) {
    "" -> "全部楼层"
    "unknown" -> "楼层待确认"
    else -> "${floor}楼"
}

internal data class LaundrySection(
    val unit: String, val floor: String, val title: String, val rows: List<LaundryNearbyRow>,
)

/** Group by the returned unit before the floor, including buildings queried with two indices. */
internal fun laundrySections(rows: List<LaundryNearbyRow>, other: Boolean): List<LaundrySection> {
    if (rows.isEmpty()) return emptyList()
    if (other) return listOf(LaundrySection("", "", "其他洗衣点", rows))
    return rows.groupBy { washerAddress(it.name).building to it.floor }
        .entries.sortedWith(compareBy({ it.key.first }, { it.key.second.toIntOrNull() ?: Int.MAX_VALUE }))
        .map { (key, entries) ->
            val (unit, floor) = key
            val address = washerAddress(entries.first().name)
            val label = listOf(address.area, unit, laundryFloorName(floor)).filter { it.isNotBlank() }.joinToString(" · ")
            LaundrySection(unit, floor, label, entries.sortedWith { a, b -> naturalCompare(a.point, b.point) })
        }
}

private fun emptyNearbyText(nearby: LaundryNearbyState): String = when {
    nearby.other -> "暂未查到其他洗衣点。"
    nearby.floor.isNotEmpty() && nearby.floor != "unknown" -> "${nearby.floor} 楼暂未查到洗衣点，可切换楼层或扫码查看。"
    nearby.floor == "unknown" -> "楼层待确认的洗衣点暂未查到，可切换楼层或扫码查看。"
    else -> "当前条件下暂未查到洗衣点，可换一栋楼或扫码查看。"
}

@Composable
private fun StorePage(store: LaundryStoreState?, offlineActions: LaundryOfflineActions?) {
    if (store == null) return
    Page {
        item {
            LaundryPanel {
                Text("洗衣房状态", style = MaterialTheme.typography.titleMedium)
                if (store.store.name.isNotBlank()) {
                    Text(store.store.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (store.loading && store.display == null) LoadingLine("正在查询设备状态…")
                store.issue?.let { NoticeText(it, isError = true) }
            }
        }
        store.display?.let { view ->
            item { LaundryPanel { UtilityPanel(view.place, view.title, view.status, view.lines) } }
        }
        if (store.loaded && !store.loading && offlineActions != null) {
            item {
                LaundryPanel {
                    val canUse = offlineActions.canUse(store.store)
                    Button(onClick = { offlineActions.onCheckout(store.store) }, enabled = canUse,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(if (canUse) "选择此设备" else "设备占用")
                    }
                }
            }
        }
    }
}

private val sliceTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

private fun timeText(at: Long, zone: ZoneId = LaundryServiceWindow.zone): String =
    sliceTime.format(Instant.ofEpochMilli(at).atZone(zone))
