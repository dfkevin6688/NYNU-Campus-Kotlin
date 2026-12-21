package cn.nynu.campusdemo

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Pure theme definitions shared by modules (no Android preference or app host dependency).
 * App layers read their own preferences and pass the resolved dark flag in.
 */
fun campusServiceDarkMode(appearance: String, systemDark: Boolean): Boolean = when (appearance) {
    "深色" -> true
    "浅色" -> false
    else -> systemDark
}

/** Root shell scheme (home/shell chrome); service pages use [campusServiceScheme]. */
fun campusRootScheme(dark: Boolean): ColorScheme =
    if (dark) darkColorScheme(primary = Color(0xff9ed1ff),
        background = Color(0xff102338), surface = Color(0xff192f46), onSurface = Color(0xffe6f4ff))
    else lightColorScheme(primary = Color(0xff0864ac), background = Color(0xffe3effd),
        surface = Color.White, onSurface = Color(0xff133550))
