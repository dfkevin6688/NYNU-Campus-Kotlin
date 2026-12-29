package cn.nynu.campusdemo.designsystem

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs
import cn.nynu.campusdemo.Destination
import cn.nynu.campusdemo.Mark

internal object TabGeometry {
    fun lens(width: Float, padding: Float, anchor: Float, trail: Float, rtl: Boolean): Pair<Float, Float> {
        if (width <= padding * 2) return width * .5f to 0f
        val step = (width - 2 * padding) / Destination.entries.size
        val index = anchor.coerceIn(0f, Destination.entries.lastIndex.toFloat())
        val center = padding + (index + .5f) * step
        // The slow edge follows the fast edge, elongating the selection during a jump.
        val half = step * (.50f + abs(anchor - trail).coerceAtMost(.8f) * .32f)
        return (if (rtl) width - center else center) to half.coerceAtMost(minOf(center, width - center) - padding * .75f)
    }
}

@Composable
internal fun GlassNavigation(
    target: Destination, backdrop: GraphicsLayer, dark: Boolean, go: (Destination) -> Unit,
    onAnimating: (Boolean) -> Unit = {},
) {
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val accelerated = LocalView.current.isHardwareAccelerated
    val filter: GlassFilter? = remember(density.density, accelerated, dark) {
        if (Build.VERSION.SDK_INT >= 33 && accelerated) {
            try { GlassOptics(density.density, dark) } catch (_: IllegalArgumentException) {
                android.util.Log.w("CampusGlass", "Optical filter unavailable, using compatibility surface")
                null
            }
        } else null
    }
    // Only a committed tab selection moves the glass. Retarget from the current position on rapid taps.
    val desired = target.ordinal.toFloat()
    // Keep the animated values as State and read them only inside draw/layer lambdas: during the
    // spring the nav then invalidates draw, not composition, so high-refresh animation does not
    // recompose the tabs/Canvas each frame.
    val anchor = animateFloatAsState(desired, spring(.86f, 540f, .001f), label = "选中位置")
    val trail = animateFloatAsState(desired, spring(.91f, 310f, .001f), label = "玻璃尾缘")
    val reportAnimating by rememberUpdatedState(onAnimating)
    // The caller may skip its full-page backdrop recording while only the glass itself is moving.
    // Report only start/end transitions, never per-frame.
    LaunchedEffect(desired) {
        snapshotFlow { anchor.value != desired || trail.value != desired }
            .distinctUntilChanged()
            .collect { reportAnimating(it) }
    }
    fun motion() = ((anchor.value - trail.value) * (if (rtl) -2f else 2f)).coerceIn(-1f, 1f)
    var origin by remember { mutableStateOf(Offset.Zero) }
    // 胶囊底栏：64dp 基准（默认 110% 字体约 65dp），只在字体放大时小幅增高并封顶，避免显得过高。
    val height = 64.dp + 12.dp * (density.fontScale - 1f).coerceIn(0f, .5f)
    val inset = 4.dp
    val modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth().height(height)
        .onGloballyPositioned { origin = it.positionInRoot() }
        .shadow(12.dp, CircleShape, ambientColor = Color(0xff528fc5), spotColor = Color(0xff3775aa))
        .clip(CircleShape)

    Box(modifier) {
        val canBlur = accelerated && Build.VERSION.SDK_INT >= 31
        if (canBlur) {
            val optics = if (Build.VERSION.SDK_INT >= 33 && filter != null) Modifier.graphicsLayer {
                val (center, half) = TabGeometry.lens(size.width, inset.toPx(), anchor.value, trail.value, rtl)
                renderEffect = filter.frame(size.width, size.height, center, half, motion())
            } else Modifier
            // Keep the blur on a separate layer so moving the lens can reuse the blurred page.
            Canvas(Modifier.matchParentSize().then(optics).blur(if (filter == null) 7.dp else 5.5.dp)) {
                translate(-origin.x, -origin.y) { drawLayer(backdrop) }
            }
        }
        if (filter == null) Canvas(Modifier.matchParentSize()) {
            val (center, half) = TabGeometry.lens(size.width, inset.toPx(), anchor.value, trail.value, rtl)
            val white = Color.White.copy(if (dark) .28f else .82f)
            val base = if (dark) Color(0xff193650) else Color(0xffdaeeff)
            // Without blur, keep more tint so text scrolling underneath stays subdued.
            drawRect(base.copy(if (canBlur) .36f else .84f))
            val sheen = Brush.verticalGradient(listOf(white, Color.Transparent, Color.Transparent, white.copy(if (dark) .20f else .29f)))
            drawRect(sheen)
            drawRoundRect(sheen, cornerRadius = CornerRadius(size.height / 2f), style = Stroke(3.dp.toPx()))
            val y = (3.5f + 1.2f * abs(motion())).dp.toPx()
            val pos = Offset(center - half, y)
            val rect = Size(half * 2, size.height - y * 2)
            val radius = CornerRadius(rect.height * .5f)
            val tint = if (dark) Color(0xff1a527a) else Color(0xff99cdfc)
            drawRoundRect(Brush.linearGradient(listOf(white, tint.copy(.66f), base.copy(.42f)), pos, pos + Offset(rect.width, rect.height)),
                pos, rect, radius)
            drawRoundRect(white, pos, rect, radius, style = Stroke(1.2.dp.toPx()))
        }
        Row(Modifier.fillMaxSize().padding(horizontal = inset).selectableGroup()) {
            Destination.entries.forEach { tab ->
                val selected = target == tab
                val source = remember { MutableInteractionSource() }
                val focused by source.collectIsFocusedAsState()
                val tint by animateColorAsState(when {
                    dark && selected -> Color(0xfff1fbff)
                    dark -> Color(0xffd0e6fa)
                    selected -> Color(0xff005796)
                    else -> Color(0xff294961)
                }, label = "图标色")
                Column(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                    .background(if (focused) MaterialTheme.colorScheme.primary.copy(.12f) else Color.Transparent)
                    .selectable(selected, source, indication = null, role = Role.Tab, onClick = { if (!selected) go(tab) }),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.graphicsLayer {
                        val proximity = (1f - abs(anchor.value - tab.ordinal)).coerceIn(0f, 1f)
                        scaleX = 1f + proximity * .045f
                        scaleY = scaleX
                    }) { Mark(tab.path, 21.dp, tint) }
                    Spacer(Modifier.height(3.dp))
                    Text(tab.title, fontSize = 12.sp, lineHeight = 16.sp, color = tint,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}
