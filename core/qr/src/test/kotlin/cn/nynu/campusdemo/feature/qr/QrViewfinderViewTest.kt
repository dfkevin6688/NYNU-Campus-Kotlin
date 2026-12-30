package cn.nynu.campusdemo.feature.qr

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QrViewfinderViewTest {
    @Test
    fun elapsedTimeDefinesPhaseAt60Hz90HzAnd120Hz() {
        for (hz in listOf(60, 90, 120)) {
            val phases = (0..(hz * 3 / 2)).map { frame -> qrScanPhase(frame * 1_000L / hz) }
            assertEquals(0f, phases.first(), 0f)
            assertEquals(0.25f, phases[hz * 3 / 10], 0f)
            assertEquals(0.5f, phases[hz * 3 / 5], 0f)
            assertEquals(0f, phases[hz * 6 / 5], 0f)
            assertEquals(0.25f, phases.last(), 0f)
        }
        assertTrue(qrScanPhase(1_199L) > 0.99f)
        assertEquals(0f, qrScanPhase(-1L), 0f)
    }

    @Test
    fun detachedDrawKeepsTheScanLineStatic() {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val view = QrViewfinderView(controller.get())
            view.layout(0, 0, 400, 600)
            val before = render(view)
            ShadowSystemClock.advanceBy(Duration.ofMillis(300))
            assertTrue(before.sameAs(render(view)))
        }
    }

    @Test
    fun foregroundLoopStartsAtTopAndMovesByElapsedTime() {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val view = attachScanner(controller)
            val first = render(view)
            val start = scanLineRow(first)
            assertEquals(startingRow(view).toFloat(), start.toFloat(), 2f)
            assertTrue(first.sameAs(render(view)))
            ShadowSystemClock.advanceBy(Duration.ofMillis(600))
            assertEquals(view.height / 2 - view.height * 0.04f, scanLineRow(render(view)).toFloat(), 2f)
            ShadowSystemClock.advanceBy(Duration.ofMillis(600))
            assertEquals(start, scanLineRow(render(view)))
        }
    }

    @Test
    fun visibilityAndWindowChangesStopAndRestartFromTop() {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val view = attachScanner(controller)
            val parent = view.parent as FrameLayout
            view.onVisibilityAggregated(false)
            val start = scanLineRow(render(view))
            view.onVisibilityAggregated(true)
            ShadowSystemClock.advanceBy(Duration.ofMillis(300))
            assertTrue(scanLineRow(render(view)) > start)

            parent.visibility = View.INVISIBLE
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
            assertEquals(start, scanLineRow(render(view)))
            parent.visibility = View.VISIBLE
            assertEquals(start, scanLineRow(render(view)))
            ShadowSystemClock.advanceBy(Duration.ofMillis(300))
            assertTrue(scanLineRow(render(view)) > start)

            controller.pause().stop()
            // Deliver the visibility transition that ViewRoot dispatches when the window goes into the background.
            view.onVisibilityAggregated(false)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
            assertEquals(start, scanLineRow(render(view)))
            controller.restart().resume().visible()
            view.onVisibilityAggregated(true)
            assertEquals(start, scanLineRow(render(view)))

            parent.removeView(view)
            ShadowSystemClock.advanceBy(Duration.ofMillis(300))
            assertEquals(start, scanLineRow(render(view)))
        }
    }

    @Test
    fun resizeKeepsProgressAndZeroSizeIsSafe() {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val view = attachScanner(controller)
            ShadowSystemClock.advanceBy(Duration.ofMillis(600))
            view.layout(0, 0, 300, 500)
            assertEquals(230f, scanLineRow(render(view)).toFloat(), 2f)
            view.layout(0, 0, 0, 0)
            assertEquals(-1, scanLineRow(render(view)))
            view.layout(0, 0, 400, 600)
            assertEquals(startingRow(view).toFloat(), scanLineRow(render(view)).toFloat(), 2f)
        }
    }

    @Test
    fun systemAnimationOffKeepsStaticLineUntilReenabled() {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val view = attachScanner(controller)
            val resolver = controller.get().contentResolver
            val key = Settings.Global.ANIMATOR_DURATION_SCALE
            val previous = Settings.Global.getFloat(resolver, key, 1f)
            try {
                Settings.Global.putFloat(resolver, key, 0f)
                resolver.notifyChange(Settings.Global.getUriFor(key), null)
                shadowOf(Looper.getMainLooper()).idle()
                val start = scanLineRow(render(view))
                ShadowSystemClock.advanceBy(Duration.ofMillis(600))
                assertEquals(start, scanLineRow(render(view)))
                Settings.Global.putFloat(resolver, key, 1f)
                resolver.notifyChange(Settings.Global.getUriFor(key), null)
                shadowOf(Looper.getMainLooper()).idle()
                ShadowSystemClock.advanceBy(Duration.ofMillis(300))
                assertTrue(scanLineRow(render(view)) > start)
            } finally {
                Settings.Global.putFloat(resolver, key, previous)
            }
        }
    }

    private fun attachScanner(controller: ActivityController<Activity>): QrViewfinderView {
        val activity = controller.get()
        val parent = FrameLayout(activity)
        val view = QrViewfinderView(activity)
        parent.addView(view)
        activity.setContentView(parent)
        controller.setup()
        view.layout(0, 0, 400, 600)
        // Re-arm the scan-line clock right before measuring: in this module's Robolectric setup the
        // clock can advance between attach and the first draw, which would shift the first frame.
        view.onVisibilityAggregated(false)
        view.onVisibilityAggregated(true)
        return view
    }

    private fun startingRow(view: QrViewfinderView): Int =
        ((view.height - minOf(view.width, view.height) * 0.68f) / 2f -
            view.height * 0.04f + 10f * view.resources.displayMetrics.density).toInt()

    private fun scanLineRow(bitmap: Bitmap): Int =
        (0 until bitmap.height).firstOrNull { y ->
            val color = bitmap.getPixel(bitmap.width / 2, y)
            Color.green(color) > 100 && Color.red(color) < 30
        } ?: -1

    private fun render(view: QrViewfinderView): Bitmap =
        Bitmap.createBitmap(
            view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888,
        ).also { view.draw(Canvas(it)) }
}
