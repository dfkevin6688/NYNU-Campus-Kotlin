package cn.nynu.campusdemo

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal const val serviceRefreshIcon = "M20 4V9H15M20 9A8 8 0 0 0 5 7M4 20V15H9M4 15A8 8 0 0 0 19 17"
private const val serviceBackIcon = "M20 12H4M11 5L4 12L11 19"

private val dayBackground = Color(0xFFE3EFFD)
private val nightBackground = Color(0xFF102338)
private val dayGradientEnd = Color(0xFFF5F8FF)
private val nightGradientEnd = Color(0xFF13283D)
private val daySurface = Color.White
private val nightSurface = Color(0xFF192F46)
private val dayText = Color(0xFF133550)
private val nightText = Color(0xFFE6F4FF)
private val dayMuted = Color(0xFF526D85)
private val nightMuted = Color(0xFFA9C1D7)
private val dayPrimary = Color(0xFF0864AC)
private val nightPrimary = Color(0xFF9ED1FF)
private val daySelection = Color(0xFFD4E8FC)
private val nightSelection = Color(0xFF254967)
private val dayLine = Color(0xFFDFEAF4)
private val nightLine = Color(0xFF304860)

internal fun campusServiceScheme(dark: Boolean): ColorScheme {
    val background = if (dark) nightBackground else dayBackground
    val surface = if (dark) nightSurface else daySurface
    val text = if (dark) nightText else dayText
    val muted = if (dark) nightMuted else dayMuted
    val primary = if (dark) nightPrimary else dayPrimary
    val onPrimary = if (dark) Color(0xFF133550) else Color.White
    val selected = if (dark) nightSelection else daySelection
    val line = if (dark) nightLine else dayLine
    val containerLow = if (dark) Color(0xFF162B40) else Color(0xFFF7FBFF)
    val containerHigh = if (dark) Color(0xFF1E3953) else Color(0xFFF1F7FF)
    val error = if (dark) Color(0xFFFFB4AD) else Color(0xFFA82D3A)
    val errorContainer = if (dark) Color(0xFF542C38) else Color(0xFFFCE9EB)
    val onError = if (dark) Color(0xFF5B1925) else Color.White
    val reversedSurface = if (dark) daySurface else nightSurface
    val reversedText = if (dark) dayText else nightText
    val factory = if (dark) darkColorScheme() else lightColorScheme()
    return factory.copy(
        primary = primary, onPrimary = onPrimary, primaryContainer = selected, onPrimaryContainer = text,
        inversePrimary = if (dark) dayPrimary else nightPrimary,
        secondary = primary, onSecondary = onPrimary, secondaryContainer = selected, onSecondaryContainer = text,
        tertiary = primary, onTertiary = onPrimary, tertiaryContainer = selected, onTertiaryContainer = text,
        background = background, onBackground = text,
        surface = surface, onSurface = text, surfaceTint = surface,
        surfaceVariant = containerHigh, onSurfaceVariant = muted,
        surfaceDim = background, surfaceBright = surface,
        surfaceContainerLowest = surface, surfaceContainerLow = containerLow, surfaceContainer = surface,
        surfaceContainerHigh = containerHigh, surfaceContainerHighest = containerHigh,
        inverseSurface = reversedSurface, inverseOnSurface = reversedText,
        error = error, onError = onError, errorContainer = errorContainer, onErrorContainer = error,
        outline = muted, outlineVariant = line, scrim = Color(0xFF0B2033),
        primaryFixed = daySelection, primaryFixedDim = nightPrimary,
        onPrimaryFixed = dayText, onPrimaryFixedVariant = dayPrimary,
        secondaryFixed = daySelection, secondaryFixedDim = nightPrimary,
        onSecondaryFixed = dayText, onSecondaryFixedVariant = dayPrimary,
        tertiaryFixed = daySelection, tertiaryFixedDim = nightPrimary,
        onTertiaryFixed = dayText, onTertiaryFixedVariant = dayPrimary,
    )
}

@Composable
internal fun CampusServicePalette(content: @Composable () -> Unit) {
    val scheme = campusServiceScheme(isSystemInDarkTheme())
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
    }
}

@Composable
internal fun CampusServiceBackground(): Brush {
    val start = MaterialTheme.colorScheme.background
    val end = if (start.luminance() < .45f) nightGradientEnd else dayGradientEnd
    return Brush.verticalGradient(listOf(start, end))
}

private val entranceEasing = CubicBezierEasing(.22f, 1f, .36f, 1f)

/**
 * Unified campus-module entrance: every module page fades/slides in once when opened, so water,
 * laundry, power, library, learning, academic pages and the rest feel the same. Honors the system
 * animator duration scale via Compose animation; content stays interactive during the reveal.
 */
@Composable
internal fun CampusServiceEntrance(content: @Composable () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(durationMillis = 420, easing = entranceEasing))
    }
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            val value = progress.value
            alpha = value
            translationY = (1f - value) * 22.dp.toPx()
            val scale = .985f + .015f * value
            scaleX = scale
            scaleY = scale
        }
    ) { content() }
}

@Composable
internal fun CampusServiceBar(
    title: String, onBack: () -> Unit, modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalIconButton(
            onClick = onBack, modifier = Modifier.size(48.dp).semantics { contentDescription = "返回" },
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = colors.primaryContainer, contentColor = colors.primary,
            ),
        ) { Mark(serviceBackIcon, 21.dp) }
        Text(title, Modifier.weight(1f), color = colors.onSurface, style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold)
        actions()
    }
}

@Composable
internal fun CampusServiceAction(
    label: String, onClick: () -> Unit, enabled: Boolean = true, icon: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val path = when (icon) {
        "refresh" -> serviceRefreshIcon
        "account" -> Glyph.user
        else -> icon
    }
    FilledTonalButton(
        onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = colors.primaryContainer, contentColor = colors.primary,
        ),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
    ) {
        path?.let {
            Mark(it, 16.dp)
            Spacer(Modifier.width(5.dp))
        }
        Text(label, maxLines = 1)
    }
}

@Composable
internal fun CampusServiceCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape)
            .then(modifier).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        val column = this
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) { column.content() }
    }
}
