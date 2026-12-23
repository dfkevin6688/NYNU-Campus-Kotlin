package cn.nynu.campusdemo.feature.laundry

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.sin

internal enum class WasherScene(val trim: Color, val label: Color, val lightLabel: Color) {
    Free(Color(0xFF49C6A2), Color(0xFF00624F), Color(0xFF8CF2D0)),
    Busy(Color(0xFF66BFF1), Color(0xFF005D91), Color(0xFFA4DCFF)),
    Soon(Color(0xFFFFB751), Color(0xFF8E4500), Color(0xFFFFD29B)),
    Fault(Color(0xFFF88488), Color(0xFFA42640), Color(0xFFFFB5BD)),
    Offline(Color(0xFF8294AA), Color(0xFF44586D), Color(0xFFBBCADA)),
    Unknown(Color(0xFFAAC4CF), Color(0xFF41576B), Color(0xFFD7E6EF));

    val running get() = this == Busy || this == Soon
}

// Only explicit single-device messages are eligible for the countdown. Store waitTime is queue time.
private val remaining = Regex("""剩余\s*([1-9][0-9]*)\s*分(?:钟)?""")
private val summary = Regex("""空闲 ([0-9]+) 占用 ([0-9]+)""")
internal fun washerScene(status: String): WasherScene {
    // Washer favourites display "所在洗衣房 · 占用"; strip that label before matching so the
    // occupied/free illustration keeps its running animation.
    val label = status.trim().removePrefix("所在洗衣房 · ").trim()
    val minutes = remaining.matchEntire(label)?.groupValues?.get(1)?.toIntOrNull()
    val counts = summary.matchEntire(label)
    val available = counts?.groupValues?.get(1)?.toIntOrNull()
    val occupied = counts?.groupValues?.get(2)?.toIntOrNull()
    return when {
        label == "空闲" || (available != null && available > 0) -> WasherScene.Free
        label == "故障" || label == "设备故障" -> WasherScene.Fault
        label == "离线" || label == "设备离线" -> WasherScene.Offline
        label == "即将结束" || minutes != null && minutes <= 5 -> WasherScene.Soon
        label == "使用中" || label == "占用" || (available == 0 && (occupied ?: 0) > 0) || minutes != null -> WasherScene.Busy
        else -> WasherScene.Unknown
    }
}

@Composable
internal fun LaundryHero(place: String, floor: String) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .45f
    val colors = if (dark) listOf(Color(0xFF13334A), Color(0xFF154652), Color(0xFF1D625D))
        else listOf(Color(0xFFE0F4FF), Color(0xFFCDF1FD), Color(0xFFBDEEDD))
    val ink = if (dark) Color(0xFFE6FFF9) else Color(0xFF0C4259)
    Row(
        Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)
            .background(Brush.linearGradient(colors), RoundedCornerShape(24.dp))
            .padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1.16f).padding(vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("我的洗衣房", Modifier.semantics { heading() }, color = ink,
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (place.isNotBlank()) Text(place, color = ink, style = MaterialTheme.typography.titleMedium)
            if (floor.isNotBlank()) Text(floor, color = ink.copy(alpha = .87f), style = MaterialTheme.typography.bodyMedium)
        }
        WasherArt(WasherScene.Free, Modifier.weight(1f).height(146.dp), hero = true)
    }
}

@Composable
internal fun LaundryDeviceCard(
    title: String, status: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    favorite: Boolean? = null, onFavorite: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val scene = remember(status) { washerScene(status) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < .45f
    Surface(
        onClick = onClick, enabled = enabled, modifier = modifier,
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center)
            WasherArt(scene, Modifier.fillMaxWidth().height(84.dp), animate = enabled)
            Text(status, Modifier.background(scene.trim.copy(alpha = if (dark) .13f else .17f),
                RoundedCornerShape(16.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
                color = if (dark) scene.lightLabel else scene.label, style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            if (onFavorite != null) {
                FilledTonalButton(onClick = onFavorite, enabled = enabled,
                    modifier = Modifier.heightIn(min = 42.dp), shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(if (favorite == true) "已收藏" else "收藏", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
internal fun WasherArt(scene: WasherScene, modifier: Modifier, hero: Boolean = false, animate: Boolean = true) {
    var visible by remember { mutableStateOf(false) }
    // No animation owner for prefetched rows or background windows. Compose follows system duration scale.
    val phase = if (animate && visible && LocalWindowInfo.current.isWindowFocused && (scene.running || scene == WasherScene.Free)) {
        rememberInfiniteTransition(label = "laundry").animateFloat(0f, 1f,
            infiniteRepeatable(tween(if (scene.running) 5900 else 9700, easing = LinearEasing)), label = "drum")
    } else null
    Canvas(modifier.onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }) {
        val f = phase?.value ?: 0f
        val w = if (hero) 160f else 126f
        val h = if (hero) 148f else 108f
        val s = minOf(size.width / w, size.height / h)
        withTransform({
            translate((size.width - w * s) / 2f, (size.height - h * s) / 2f)
            scale(s, s, Offset.Zero)
        }) {
            if (hero) {
                drawCircle(Color(0x77FFEDAE), 44f, Offset(90f, 70f))
                bubble(23f, 62f, 9f)
                bubble(137f, 27f, 6f)
                bubble(31f, 41f, 4f)
                drawOval(Color(0x33447E91), Offset(13f, 127f), Size(136f, 14f))
                translate(31f, 34f) { machine(scene, f) }
                // A folded peach towel, a mint striped hand towel and a lemon detergent jug.
                box(38f, 24f, 61f, 12f, 6f, Color(0xFFE89176))
                box(38f, 22f, 59f, 11f, 5f, Color(0xFFFFB794))
                box(84f, 23f, 5f, 10f, 1f, Color(0xFFFFEBC1))
                box(43f, 12f, 49f, 10f, 5f, Color(0xFF53BBAA))
                box(43f, 12f, 48f, 7f, 4f, Color(0xFF92E2BF))
                box(53f, 12f, 4f, 10f, 1f, Color(0xFFEDFFF6))
                box(105f, 6f, 11f, 10f, 2f, Color(0xFF197797))
                box(102f, 13f, 17f, 14f, 4f, Color(0xFFFFE399))
                box(100f, 18f, 25f, 18f, 5f, Color(0xFFFFC454))
                drawCircle(Color(0xFFFFF6CE), 5.4f, Offset(111f, 26f))
                drawCircle(Color(0xFF4EB899), 2.5f, Offset(111f, 26f))
                drawCircle(Color(0xABFFFFFF), 2f, Offset(121f, 22f))
                bubble(138f, 102f, 10f)
            } else {
                drawOval(scene.trim.copy(alpha = .22f), Offset(6f, 92f), Size(114f, 13f))
                translate(13f, 0f) { machine(scene, f) }
            }
            if (scene == WasherScene.Free) {
                val t = ((f + if (hero) .16f else .04f) % 1f)
                val x = w - if (hero) 21f else 11f
                bubble(x, h * .54f - t * 54f, 6.5f * sin(t * Math.PI).toFloat())
                bubble(x - 10f, h * .48f - t * 40f, 3.7f * sin(t * Math.PI).toFloat())
            }
        }
    }
}

private fun DrawScope.box(x: Float, y: Float, w: Float, h: Float, radius: Float, color: Color) =
    drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(radius))

private fun DrawScope.bubble(x: Float, y: Float, r: Float) {
    if (r < .7f) return
    val p = Offset(x, y)
    drawCircle(Color(0x7779DFFF), r, p)
    drawCircle(Color(0xDFFFFFFF), r, p, style = Stroke(1f))
    drawCircle(Color.White, r * .24f, Offset(x - r * .35f, y - r * .42f))
}

internal fun DrawScope.machine(scene: WasherScene, phase: Float) {
    val dim = scene == WasherScene.Offline
    val shell = if (dim) Color(0xFFCAD7DE) else Color(0xFFFFFDF3)
    val ink = Color(0xFF245269)
    val trim = scene.trim
    val p = Offset(49f, 57f)
    box(17f, 91f, 14f, 10f, 3f, ink)
    box(70f, 91f, 14f, 10f, 3f, ink)
    box(7f, 2f, 87f, 96f, 16f, trim)
    box(9f, 3f, 80f, 90f, 14f, shell)
    box(10f, 21f, 78f, 2f, 1f, trim.copy(alpha = .35f))
    box(18f, 10f, 23f, 7f, 3f, trim)
    box(22f, 11f, 15f, 2f, 1f, Color(0x9CFFFFFF))
    box(56f, 10f, 13f, 7f, 2f, ink)
    if (!dim) box(58f, 12f, 8f, 2f, 1f, trim)
    drawCircle(trim, 5.4f, Offset(77f, 13f))
    drawCircle(shell, 2.7f, Offset(77f, 13f))
    drawCircle(trim, 31f, p)
    drawCircle(ink, 26.5f, p)
    drawCircle(if (dim) Color(0xFF7D93AA) else Color(0xFFBBE8F4), 23f, p)
    if (scene.running) {
        rotate(phase * 360f, p) {
            repeat(3) { i ->
                rotate(i * 120f, p) {
                    drawCircle(shell, 1.8f, Offset(49f, 28.5f))
                    box(38f, 59f, 20f, 15f, 5f,
                        when (i) { 0 -> Color(0xFFFF915F); 1 -> Color(0xFF378BD5); else -> Color(0xFF3CBDAD) })
                }
            }
        }
        drawPath(Path().apply {
            moveTo(26.5f, 60f)
            cubicTo(42f, 72f, 55f, 53f, 71.4f, 61f)
            cubicTo(66f, 86f, 31f, 86f, 26.5f, 60f)
        }, Color(0xC746ACE2))
        bubble(58f, 64f, 4f)
        bubble(50f, 70f, 2f)
    } else if (scene == WasherScene.Free) {
        drawCircle(Color(0xFF9AE9DE), 20.5f, p)
        drawArc(Color(0xFF73CEC9), 24f, 123f, false, Offset(31f, 39f), Size(36f, 36f),
            style = Stroke(4f, cap = StrokeCap.Round))
    }
    drawArc(Color(0xCCFFFFFF), 205f, 52f, false, Offset(31f, 39f), Size(36f, 36f),
        style = Stroke(4f, cap = StrokeCap.Round))
    if (scene == WasherScene.Fault || dim) {
        drawCircle(trim, 14f, p)
        if (dim) drawLine(shell, Offset(42f, 57f), Offset(56f, 57f), 3.5f, StrokeCap.Round)
        else {
            drawLine(shell, Offset(43f, 63f), Offset(53f, 53f), 4f, StrokeCap.Round)
            drawCircle(shell, 5f, Offset(53f, 53f))
            drawCircle(trim, 4f, Offset(56f, 50f))
        }
    }
}
