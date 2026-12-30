package cn.nynu.campusdemo.startup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos

/**
 * Becomes true after the first composed frame has been drawn. Heavy pages use it to keep the
 * first frame to their above-the-fold shell, then mount off-screen/secondary sections in the
 * next frame instead of measuring and drawing everything in one long frame.
 */
@Composable
internal fun rememberFirstFramePassed(): Boolean {
    var passed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        passed = true
    }
    return passed
}

/**
 * Returns 0 during the first composed frame, then 1..stages on each following frame. Heavy pages
 * use it to mount their content in small batches instead of one long measure/layout/draw pass.
 */
@Composable
internal fun rememberFirstFrameStage(stages: Int = 2): Int {
    var stage by remember(stages) { mutableIntStateOf(0) }
    LaunchedEffect(stages) {
        repeat(stages) {
            withFrameNanos { }
            stage++
        }
    }
    return stage
}
