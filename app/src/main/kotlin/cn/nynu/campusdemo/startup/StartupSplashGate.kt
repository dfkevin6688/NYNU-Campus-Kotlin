package cn.nynu.campusdemo.startup

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ViewTreeObserver
import android.view.Window
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On Android 12+ holds the system starting window (splash) until the first real screen is ready.
 * CampusActivity attaches its ComposeView immediately, but this pre-draw gate returns false while
 * session restore is still running, so the starting window stays instead of an in-app loading page
 * briefly replacing it. release() is called once the restored state is published (or on timeout);
 * cancel() releases the callback/listener with the Activity.
 */
internal class StartupSplashGate(
    private val window: Window,
    private val timeoutMs: Long = 3_000L,
) : ViewTreeObserver.OnPreDrawListener {
    private val handler = Handler(Looper.getMainLooper())
    private val done = AtomicBoolean(false)
    private var observing = false
    private val timeout = Runnable { release() }

    fun install() {
        if (Build.VERSION.SDK_INT < 31 || done.get()) return
        // Called after setContentView while the system splash is still the visible window.
        window.decorView.viewTreeObserver.addOnPreDrawListener(this)
        observing = true
        handler.postDelayed(timeout, timeoutMs)
    }

    fun release() {
        if (!done.compareAndSet(false, true)) return
        handler.removeCallbacks(timeout)
        if (observing) {
            runCatching {
                val observer = window.decorView.viewTreeObserver
                if (observer.isAlive) observer.removeOnPreDrawListener(this)
            }
            observing = false
        }
    }

    fun cancel() = release()

    override fun onPreDraw(): Boolean = done.get()
}
