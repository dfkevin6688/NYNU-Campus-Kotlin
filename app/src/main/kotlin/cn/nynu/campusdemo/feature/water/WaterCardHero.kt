package cn.nynu.campusdemo.feature.water

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import kotlin.math.PI
import kotlin.math.sin

internal val WaterNativeState.dispensing: Boolean
    get() = authorized && running == 1 && online != 0 && did.isNotEmpty()

internal fun WaterNativeState.finishedVolume(): String? {
    if (!pourEnded || authorized || did.isEmpty()) return null
    val measured = measuredMl?.takeIf { it > 0 }?.div(1000.0)
    val liters = measured ?: estimatedLiters?.takeIf { it.isFinite() && it > 0 } ?: return null
    val value = if (liters < .005) "< 0.01 L" else String.format(java.util.Locale.ROOT, "%.2f L", liters)
    return if (measured == null) "约 $value" else value
}

@Composable
internal fun WaterCardHero(
    state: WaterNativeState,
    refreshTick: Int = 0,
    actions: @Composable ColumnScope.() -> Unit = {},
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < .4f
    val ink = if (dark) Color(0xFFD4FFFF) else Color(0xFF133550)
    val accent = if (dark) Color(0xFF94F8EC) else Color(0xFF006E75)
    val selected = state.did.isNotEmpty() && state.stage == WaterStage.READY
    val flowing = selected && state.dispensing
    val saved = state.favorites.firstOrNull { it.did == state.did }
    val temperature = if (selected) waterTemperature(
        state.deviceName.ifBlank { saved?.deviceName.orEmpty() }, saved?.label.orEmpty()
    ) else null
    val title = when {
        !selected -> "校园饮水"
        flowing -> "正在接水"
        state.authorized -> "等待启动"
        state.pourEnded -> state.finishedVolume() ?: "接水结束"
        else -> state.deviceName.ifBlank { saved?.label ?: "饮水机" }
    }
    val status = when {
        !selected -> "慧生活798"
        state.authorized -> "已授权"
        state.pourEnded -> "本次饮水"
        state.online == 0 -> "设备离线"
        state.running == 1 -> "设备使用中"
        state.online == 1 && state.running == 99 -> "在线 · 空闲"
        else -> "已选饮水机"
    }
    val label = if (temperature == null) status else "$temperature · " + status.removePrefix("在线 · ")
    val hint = when {
        state.stage != WaterStage.READY -> "扫码授权 · 机器接水"
        !selected -> "扫码或从收藏选择设备"
        flowing -> "接完请按机器上的「结算」"
        state.authorized -> "请按饮水机上的「启动」"
        state.pourEnded -> state.deviceName
        state.online == 0 -> "请检查设备或重新选择"
        state.running == 1 -> "请等待设备空闲"
        else -> "确认设备后授权"
    }
    var inView by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val active = inView && resumed && scale > 0f
    val flow = if (flowing && active) rememberInfiniteTransition(label = "接水").animateFloat(
        0f, 1f, infiniteRepeatable(tween(850, easing = LinearEasing)), label = "流水",
    ) else null
    // Reserve the same two title and two hint lines for every machine and state.
    val headerHeight = with(LocalDensity.current) { maxOf(180.dp, 108.sp.toDp() + 38.dp) }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
        .onGloballyPositioned { inView = !it.boundsInWindow().isEmpty }
        .background(Brush.linearGradient(if (dark) listOf(Color(0xFF0A344F), Color(0xFF105461))
            else listOf(Color(0xFFDFF5FF), Color(0xFFB9F5ED))))) {
        WaterSurface(Modifier.matchParentSize(), dark, active, refreshTick)
        Column {
            Box(Modifier.fillMaxWidth().height(headerHeight), contentAlignment = Alignment.CenterStart) {
                Canvas(Modifier.align(Alignment.CenterEnd).fillMaxWidth(.48f)
                    .height(180.dp).padding(end = 4.dp).graphicsLayer {}) {
                    val s = minOf(size.width / 136f, size.height / 144f)
                    with(drawContext.canvas) {
                        save()
                        translate(size.width - 142f * s, (size.height - 144f * s) * .5f)
                        scale(s, s)
                        dispenser(dark, if (flowing) flow?.value ?: .45f else null, hot = temperature == "热水")
                        restore()
                    }
                }
                Column(Modifier.fillMaxWidth(.52f).padding(start = 16.dp, top = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Mark(Glyph.drop, 17.dp, accent)
                        Text(label, color = accent, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val font = if (title.length > 5) 18.sp else 23.sp
                    Text(title, color = ink, fontWeight = FontWeight.Bold, fontSize = font, lineHeight = font * 1.25f,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(hint, color = ink, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            actions()
        }
    }
}

@Composable
private fun WaterSurface(modifier: Modifier, dark: Boolean, active: Boolean, refreshTick: Int) {
    val cycle = if (active) rememberInfiniteTransition(label = "水面").animateFloat(
        0f, 1f, infiniteRepeatable(tween(9200, easing = LinearEasing)), label = "波纹与气泡",
    ) else null
    val ripple = remember { Animatable(1f) }
    var seen by remember { mutableIntStateOf(refreshTick) }
    LaunchedEffect(refreshTick, active) {
        if (active && seen != refreshTick) {
            seen = refreshTick
            ripple.snapTo(0f)
            ripple.animateTo(1f, tween(1050, easing = LinearEasing))
        } else {
            seen = refreshTick
            ripple.snapTo(1f)
        }
    }
    // Motion is read only in the draw phase; the static machine and text never recompose per frame.
    Box(modifier.graphicsLayer {}.drawWithCache {
        val path = Path()
        val w = size.width
        val h = size.height
        val rim = if (dark) Color(0xFF86FFE8) else Color.White
        val sea = if (dark) Color(0xFF27C9CE) else Color(0xFF2AC8C9)
        val line = Stroke(1.dp.toPx())
        onDrawBehind {
            val t = cycle?.value ?: .25f
            val bob = sin(2 * PI * t).toFloat() * 5.dp.toPx()
            fun wave(y: Float, d: Float, color: Color) {
                path.reset()
                path.moveTo(0f, y)
                path.cubicTo(w * .27f, y + d, w * .6f, y - d, w, y - h * .035f)
                path.lineTo(w, h)
                path.lineTo(0f, h)
                path.close()
                drawPath(path, color)
            }
            wave(h * .81f, -bob - h * .22f, rim.copy(alpha = if (dark) .13f else .5f))
            wave(h * .88f, bob + h * .19f, sea.copy(alpha = .3f))
            wave(h * .94f, -bob - h * .10f, sea.copy(alpha = .36f))
            fun bubble(x: Float, phase: Float, radius: Float) {
                val p = (phase + t) % 1f
                val center = Offset(w * x + bob * .4f, h * (.94f - .9f * p))
                val alpha = sin(PI * p).toFloat().coerceIn(0f, 1f)
                drawCircle(rim.copy(alpha = .17f * alpha), radius, center)
                drawCircle(rim.copy(alpha = .66f * alpha), radius, center, style = line)
                drawCircle(rim.copy(alpha = .8f * alpha), radius * .20f, center - Offset(radius * .3f, radius * .3f))
            }
            bubble(.55f, .05f, 7.dp.toPx())
            bubble(.59f, .48f, 4.dp.toPx())
            bubble(.94f, .26f, 9.dp.toPx())
            bubble(.97f, .72f, 4.dp.toPx())
            val p = ripple.value
            val x = w * .48f
            val y = h * .87f
            if (p < .36f) {
                drawCircle(sea, 3.dp.toPx(), Offset(x, y - h * .32f * (1f - p * p / .1296f)))
            } else if (p < 1f) {
                val spread = (p - .36f) / .64f
                val radius = 40.dp.toPx() * spread
                drawOval(rim.copy(alpha = 1f - spread), Offset(x - radius, y - radius * .23f),
                    Size(2 * radius, radius * .46f), style = line)
            }
        }
    })
}

/** Bright outline for the enamel cup under the tap (idle home icon and pouring state), near-white in both themes so it never blends into the panel. */
internal fun flowCupHalo(dark: Boolean): Color = if (dark) Color(0xFFF2FDFF) else Color(0xFFFBFFFF)

/** Original 148 × 148 illustration: clear carboy, smiling panel, two taps and an enamel mug. */
internal fun DrawScope.dispenser(dark: Boolean, flow: Float? = null, hot: Boolean = false) {
    val ocean = Color(0xFF125E77)
    val teal = Color(0xFF209EAD)
    val milk = if (dark) Color(0xFFB9E3EB) else Color(0xFFFBFFFF)
    val sky = Color(0xFF70DAEF)
    val sunny = Color(0xFFFFB862)
    fun box(x: Float, y: Float, w: Float, h: Float, r: Float, c: Color) =
        drawRoundRect(c, Offset(x, y), Size(w, h), CornerRadius(r))
    drawOval(ocean.copy(alpha = .14f), Offset(10f, 119f), Size(126f, 17f))
    box(39f, 10f, 52f, 49f, 14f, Color(0xFF47B4CF))
    box(40f, 10f, 47f, 43f, 13f, Color(0xFFB5F4FF))
    box(42f, 21f, 43f, 30f, 10f, sky)
    box(45f, 16f, 5f, 21f, 3f, Color.White.copy(alpha = .76f))
    drawCircle(milk, 3f, Offset(73f, 28f))
    drawCircle(milk, 1.7f, Offset(67f, 36f))
    box(25f, 47f, 84f, 80f, 13f, teal)
    box(25f, 44f, 84f, 78f, 12f, Color(0xFF85D4DC))
    box(23f, 43f, 73f, 79f, 12f, milk)
    box(30f, 50f, 59f, 18f, 8f, ocean)
    drawCircle(sky, 2f, Offset(50f, 58f))
    drawCircle(sky, 2f, Offset(68f, 58f))
    drawArc(sky, 12f, 156f, false, Offset(55f, 55f), Size(8f, 7f), style = Stroke(1.7f))
    box(32f, 73f, 55f, 38f, 7f, Color(0xFF73C3D2))
    box(36f, 79f, 48f, 30f, 5f, Color(0xFFB4E4ED))
    for (x in listOf(48f, 72f)) {
        box(x - 3f, 75f, 6f, 10f, 2f, ocean)
        box(x - 6f, 72f, 12f, 7f, 3f, if (x < 60f) Color(0xFFFF896F) else teal)
    }
    // Left tap is red. Move the cup and stream together when hot water is selected.
    val spout = if (hot) 48f else 72f
    // The cup sits inside the spout block, so the block's colour is what outlines it.
    // In dark mode `milk` is pale blue (#B9E3EB), almost the same as the recessed panel
    // (#B4E4ED), which erased the cup in both the idle home icon and the pouring state.
    // Always paint the cup with a bright near-white halo; when pouring, the water and cup
    // body are drawn over it.
    box(spout - 10f, 94f, 19f, 15f, 4f, flowCupHalo(dark))
    if (flow != null) {
        // No stream in the waiting state. These ripples are decorative, not a volume gauge.
        val water = Color(0xFF129DD0)
        val pulse = sin(2 * PI * flow).toFloat()
        box(spout - 2.4f, 84f, 4.8f, 13f, 2f, water)
        repeat(3) {
            val t = (flow * 2 + it / 3f) % 1f
            box(spout - 1.4f, 84f + 10f * t, 1.4f, 3f, .7f, Color.White)
        }
        box(spout - 8.5f, 98f + pulse, 16f, 9f - pulse, 3f, sky)
        drawOval(water, Offset(spout - 8.5f, 95f + pulse), Size(16f, 5f))
        repeat(6) { i ->
            val t = (flow + i * .17f) % 1f
            val dx = (if (i % 2 == 0) 1 else -1) * (4f + 13f * t)
            drawCircle(water.copy(alpha = 1f - t), 1.7f, Offset(spout + dx, 96f - 38f * t * (1f - t)))
        }
        repeat(4) { i ->
            val t = (flow + i / 4f) % 1f
            drawCircle(milk.copy(alpha = .8f * (1f - t)), 1.6f + t,
                Offset(53f + 7f * i + pulse, 41f - 19f * t), style = Stroke(.9f))
        }
    }
    box(30f, 109f, 59f, 5f, 2.5f, teal)
    repeat(3) { box(100f, 85f + it * 5f, 6f, 2f, 1f, teal) }
    drawCircle(sunny, 9f, Offset(125f, 113f), style = Stroke(5f))
    box(91f, 100f, 32f, 29f, 8f, sunny)
    box(91f, 100f, 25f, 29f, 8f, Color(0xFFFFDB88))
    drawOval(milk, Offset(91f, 96f), Size(32f, 10f))
    drawOval(sky, Offset(94f, 99f), Size(26f, 6f))
    box(96f, 108f, 3f, 12f, 2f, Color.White.copy(alpha = .72f))
}
