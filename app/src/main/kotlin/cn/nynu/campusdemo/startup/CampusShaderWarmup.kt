package cn.nynu.campusdemo

import android.os.Build
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.designsystem.GlassOptics

/**
 * Draws a single 1dp blurred gradient for one frame after the first frame has been presented.
 * This warms the RenderEffect blur path (API 31+) and, on API 33+, the GlassOptics RuntimeShader
 * path used by GlassNavigation, so the first tab switch does not pay the one-off shader compile.
 * The surface is removed immediately afterwards and never adds a permanent layer.
 */
@Composable
internal fun BoxScope.CampusShaderWarmup(enabled: Boolean) {
    if (!enabled || Build.VERSION.SDK_INT < 31) return
    var window by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        window = 1
        withFrameNanos { }
        window = 2
    }
    if (window != 1) return
    val density = LocalDensity.current.density
    val gradient = remember { Brush.linearGradient(listOf(Color.White, Color.Transparent)) }
    val optics = remember(density) {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                GlassOptics(density, false)
            } catch (_: IllegalArgumentException) {
                Log.w("CampusGlass", "Optical filter unavailable for warm-up")
                null
            }
        } else null
    }
    val surface = if (optics != null) {
        Modifier.align(Alignment.BottomStart).size(1.dp).alpha(.01f)
            .graphicsLayer {
                val edge = size.width
                if (Build.VERSION.SDK_INT >= 33) {
                    renderEffect = optics.frame(edge, size.height, edge * .5f, edge * .5f, 0f)
                }
            }
            .blur(5.5.dp)
    } else {
        Modifier.align(Alignment.BottomStart).size(1.dp).alpha(.01f).blur(7.dp)
    }
    Box(surface.background(gradient))
}
