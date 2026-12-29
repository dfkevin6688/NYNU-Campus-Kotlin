package cn.nynu.campusdemo.feature.home

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cn.nynu.campusdemo.feature.laundry.HomeLaundryRow
import cn.nynu.campusdemo.feature.laundry.HomeLaundrySnapshot
import cn.nynu.campusdemo.feature.laundry.HomeLaundrySource
import cn.nynu.campusdemo.feature.laundry.LaundryServiceWindow
import cn.nynu.campusdemo.feature.laundry.UjingSessionRules
import cn.nynu.campusdemo.feature.laundry.WasherArt
import cn.nynu.campusdemo.feature.laundry.WasherScene
import cn.nynu.campusdemo.feature.laundry.demoWasherUntil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.simulatorFlowsVisible
import cn.nynu.campusdemo.feature.power.powerTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeLaundryAvailabilityCard(editing: Boolean, compact: Boolean = false) {
    val ctx = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val refresh = remember { Channel<Unit>(Channel.CONFLATED) }
    var visible by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf<HomeLaundrySnapshot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val prefs = remember(ctx) { ctx.getSharedPreferences(UjingSessionRules.PREFS, 0) }
    DisposableEffect(ctx, refresh) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
            if (k == null || k.startsWith("nativeFavorites") || k == "serviceSubjectId" ||
                k == "orderId" || k == "homeOrder" || k == cn.nynu.campusdemo.feature.laundry.UJING_ORDER_OWNER) revision++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener); refresh.close() }
    }
    val backend = remember(ctx) { cn.nynu.campusdemo.feature.laundry.UjingVaultSessionBackend(ctx) }
    val deadline by androidx.compose.runtime.produceState(0L, compact, editing, revision) {
        value = when {
            !compact || editing -> 0L
            simulatorFlowsVisible(ctx) -> demoWasherUntil
            else -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { backend.activeOrderUntil() }
        }
    }
    var countdown by remember(deadline) { mutableStateOf(washerCountdown(deadline, System.currentTimeMillis())) }
    LaunchedEffect(lifecycle, visible, deadline) {
        if (!visible || deadline <= 0) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = System.currentTimeMillis()
                countdown = washerCountdown(deadline, now)
                if (countdown == null) break
                kotlinx.coroutines.delay((deadline - now - 1L) % 60_000L + 1L)
            }
        }
    }
    LaunchedEffect(lifecycle, visible, editing, revision, compact, countdown != null) {
        if (editing || !visible || countdown != null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            refresh.tryReceive()
            var manual = false
            try {
                while (true) {
                    busy = true
                    snapshot = null
                    val result = try { HomeLaundrySource.read(ctx, manual, compact) { partial ->
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) { snapshot = partial }
                    } }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { HomeLaundrySnapshot(notice = "查询失败，请刷新") }
                    snapshot = result
                    busy = false
                    // A close/open boundary must not continue showing daytime availability overnight.
                    val now = java.time.Instant.now().atZone(LaundryServiceWindow.zone)
                    val opens = now.toLocalDate().atTime(6, 0).atZone(now.zone)
                    val closes = now.toLocalDate().atTime(22, 30).atZone(now.zone)
                    val boundary = when { now < opens -> opens; now < closes -> closes; else -> opens.plusDays(1) }
                    val untilBoundary = (boundary.toInstant().toEpochMilli() - now.toInstant().toEpochMilli()).coerceAtLeast(1)
                    manual = withTimeoutOrNull(minOf(result.nextCheck, untilBoundary)) { refresh.receive(); true } ?: false
                }
            } finally { busy = false; snapshot = null }
        }
    }

    // A slow/in-flight read cannot extend the freshness of the previous observation.
    LaunchedEffect(snapshot, busy) {
        val value = snapshot ?: return@LaunchedEffect
        if (busy && value.updated != null) {
            kotlinx.coroutines.delay(value.nextCheck)
            if (busy && snapshot === value) snapshot = value.copy(
                rows=value.rows.map { it.copy(counts=null) },updated=null,notice="正在更新")
        }
    }
    val current = snapshot
    val rows = current?.rows.orEmpty()
    val palette = MaterialTheme.colorScheme
    val tint = if (palette.surface.luminance() < .4f) Color(0xff82dfcc) else Color(0xff117362)
    Column(Modifier.fillMaxSize().onGloballyPositioned {
        val bounds = it.boundsInWindow()
        visible = bounds.width > 0 && bounds.height > 0
    }.background(Brush.linearGradient(listOf(tint.copy(alpha = .10f), Color.Transparent)))
        .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.SpaceBetween) {
        if (compact) {
            val remaining = countdown
            val row = rows.firstOrNull().takeUnless { editing || remaining != null }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Mark(Glyph.washer, 17.dp, tint)
                Text(if (remaining == null) "洗衣机" else "洗衣中", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp)
                if (row != null && (row.counts?.total ?: 0) <= 1) {
                    Text(row.label, color = laundryStatusColor(row), fontSize = 13.sp, lineHeight = 18.sp,
                        fontWeight = FontWeight.Bold)
                }
            }
            val detail = when {
                remaining != null -> remaining
                editing -> "洗衣倒计时或空闲状态"
                row == null -> current?.notice?.ifBlank { "状态未知" } ?: "读取收藏中…"
                (row.counts?.total ?: 0) > 1 -> row.label + " · " + row.title
                else -> row.title
            }
            Text(detail, color = if (remaining == null) palette.onSurfaceVariant else tint,
                fontWeight = if (remaining == null) FontWeight.Normal else FontWeight.Bold,
                fontSize = if (remaining == null) 13.sp else 17.sp, lineHeight = if (remaining == null) 17.sp else 22.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            return@Column
        }
        val showMore = rows.size > 2 && !editing
        Row(Modifier.fillMaxWidth().then(if (showMore) Modifier.clickable(onClickLabel = "查看全部收藏洗衣房") { more = true } else Modifier)
            .heightIn(min = if (showMore) 48.dp else 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("洗衣机", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp)
                if (showMore) Text("更多 · ${rows.size} 处 ›", color = tint, fontSize = 12.sp, lineHeight = 16.sp)
            }
            WasherArt(WasherScene.Unknown, Modifier.size(40.dp), hero = true, animate = false)
        }
        if (rows.isEmpty()) {
            Text(if (editing) "多台收藏设备的空闲状态" else current?.notice?.ifBlank { "状态未知" } ?: "读取收藏中…",
                color = palette.onSurfaceVariant, fontSize = 14.sp, lineHeight = 19.sp,
                modifier = Modifier.padding(vertical = 5.dp))
        } else {
            Column(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                rows.take(2).forEach { HomeLaundryLine(it, large = rows.size == 1) }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val stamp = current?.updated?.let { powerTime(it).takeLast(5) + " 更新" }
            Text(if (rows.isNotEmpty() && current?.notice?.isNotEmpty() == true) current.notice else stamp.orEmpty(),
                Modifier.weight(1f), color = palette.onSurfaceVariant, fontSize = 11.sp, lineHeight = 14.sp)
            if (editing) Text("刷新", Modifier.heightIn(min = 32.dp), color = tint, fontSize = 12.sp)
            else TextButton(onClick = { refresh.trySend(Unit) }, enabled = !busy && visible,
                colors = ButtonDefaults.textButtonColors(contentColor = tint),
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                Text(if (busy) "读取中" else "刷新", fontSize = 12.sp)
            }
        }
    }
    if (more && !editing && rows.isNotEmpty()) {
        ModalBottomSheet(onDismissRequest = { more = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("收藏洗衣房", style = MaterialTheme.typography.titleLarge)
                rows.forEach { HomeLaundryLine(it, false) }
            }
        }
    }
}

@Composable
private fun laundryStatusColor(row: HomeLaundryRow): Color {
    val palette = MaterialTheme.colorScheme
    val dark = palette.surface.luminance() < .4f
    return when (row.priority) {
        0 -> if (dark) Color(0xff83deb3) else Color(0xff176b49)
        1 -> if (dark) Color(0xffffbd85) else Color(0xff9a4c13)
        else -> palette.onSurfaceVariant
    }
}

@Composable
private fun HomeLaundryLine(row: HomeLaundryRow, large: Boolean) {
    val palette = MaterialTheme.colorScheme
    val tint = laundryStatusColor(row)
    if (large) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(row.label, color = tint, fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 25.sp)
            Text(row.title, color = palette.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(row.title, Modifier.weight(1f), fontSize = 13.sp,
            fontWeight = FontWeight.Normal,
            lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(row.label, color = tint, fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
            lineHeight = 16.sp)
    }
}
