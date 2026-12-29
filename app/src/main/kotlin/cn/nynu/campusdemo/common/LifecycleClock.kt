package cn.nynu.campusdemo.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.time.Instant

/**
 * A clock that only ticks while the owning Activity is RESUMED. Use this instead of a bare
 * LaunchedEffect/while(true)/delay loop so screen-local clocks do not wake the process while
 * it is in the background. [alignToMinute] aligns ticks to wall-clock minutes.
 */
@Composable
internal fun rememberResumedNow(
    intervalMillis: Long = 30_000L,
    alignToMinute: Boolean = false,
): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(initialValue = Instant.now(), lifecycle, intervalMillis, alignToMinute) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = Instant.now()
                val wait = if (alignToMinute) {
                    60_000L - System.currentTimeMillis() % 60_000L
                } else intervalMillis
                delay(wait.coerceAtLeast(250L))
            }
        }
    }.value
}
