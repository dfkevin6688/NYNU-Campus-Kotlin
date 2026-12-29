package cn.nynu.campusdemo.feature.hot

import androidx.compose.runtime.Composable

/** Debug-only bridge for the app showcase; keeps preview-only helpers inside the hot feature module. */
@Composable
fun HotShowcaseSeedPanel(onExit: () -> Unit) {
    HotSeedDemoPanel(onExit)
}
