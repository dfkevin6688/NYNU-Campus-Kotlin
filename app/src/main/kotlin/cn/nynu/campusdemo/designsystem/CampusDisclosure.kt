package cn.nynu.campusdemo.designsystem

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.Dp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

private const val disclosureMillis = 280

internal fun <T> campusDisclosureTween() = tween<T>(disclosureMillis, easing = LinearEasing)

@Composable
internal fun CampusDisclosureMark(expanded: Boolean, size: Dp) {
    val angle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = campusDisclosureTween(),
        label = "CampusDisclosure",
    )
    Box(Modifier.rotate(angle)) {
        Mark(Glyph.chevronDown, size, MaterialTheme.colorScheme.onSurface.copy(alpha = .73f))
    }
}
