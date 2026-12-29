package cn.nynu.campusdemo.feature.qr

import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import com.journeyapps.barcodescanner.ViewfinderView

private const val SCAN_PERIOD_MS = 1_200L

internal fun qrScanPhase(elapsedMillis: Long): Float =
    (elapsedMillis.coerceAtLeast(0L) % SCAN_PERIOD_MS) / SCAN_PERIOD_MS.toFloat()

/**
 * WeChat-style portrait QR frame: camera fills the screen, only the square opening is clear,
 * four white corner brackets mark it, and a green scan line moves inside the square.
 */
class QrViewfinderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewfinderView(context, attrs) {
    private val density = resources.displayMetrics.density
    private val frame = RectF()
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 0, 0, 0) }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.WHITE
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lineColors = intArrayOf(Color.TRANSPARENT, 0xff07c160.toInt(), Color.TRANSPARENT)
    private val lineStops = floatArrayOf(0f, 0.5f, 1f)
    private val inset = 10f * density
    private var visibleToUser = false
    private var animationsEnabled = true
    private var animationStart: Long? = null
    private val animationScaleObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            updateAnimationScale()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        visibleToUser = isShown && windowVisibility == VISIBLE
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, animationScaleObserver,
        )
        updateAnimationScale()
    }

    override fun onDetachedFromWindow() {
        context.contentResolver.unregisterContentObserver(animationScaleObserver)
        visibleToUser = false
        animationStart = null
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleToUser = isVisible
        updateAnimation()
    }

    private fun updateAnimationScale() {
        animationsEnabled = Settings.Global.getFloat(
            context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        ) != 0f
        updateAnimation()
    }

    private fun updateAnimation() {
        val shouldAnimate = isAttachedToWindow && visibleToUser && animationsEnabled && linePaint.shader != null
        if (shouldAnimate == (animationStart != null)) return
        animationStart = if (shouldAnimate) SystemClock.uptimeMillis() else null
        if (visibleToUser) invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val side = minOf(w, h) * 0.68f
        val left = (w - side) / 2f
        val top = (h - side) / 2f - h * 0.04f
        frame.set(left, top, left + side, top + side)
        // A horizontal shader depends on X alone, so moving the rectangle in Y can reuse it.
        linePaint.shader = if (side > inset * 2f) {
            LinearGradient(frame.left + inset, 0f, frame.right - inset, 0f, lineColors, lineStops, Shader.TileMode.CLAMP)
        } else {
            null
        }
        updateAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.drawRect(0f, 0f, width.toFloat(), frame.top, maskPaint)
        canvas.drawRect(0f, frame.bottom, width.toFloat(), height.toFloat(), maskPaint)
        canvas.drawRect(0f, frame.top, frame.left, frame.bottom, maskPaint)
        canvas.drawRect(frame.right, frame.top, width.toFloat(), frame.bottom, maskPaint)

        val corner = 24f * density
        drawBracket(canvas, frame.left, frame.top, corner, corner)
        drawBracket(canvas, frame.right, frame.top, -corner, corner)
        drawBracket(canvas, frame.left, frame.bottom, corner, -corner)
        drawBracket(canvas, frame.right, frame.bottom, -corner, -corner)

        if (linePaint.shader == null) return
        val start = animationStart
        val phase = if (start != null) qrScanPhase(SystemClock.uptimeMillis() - start) else 0f
        val y = frame.top + inset + phase * (frame.height() - inset * 2f)
        val halfThickness = 1.2f * density
        canvas.drawRect(frame.left + inset, y - halfThickness, frame.right - inset, y + halfThickness, linePaint)
        if (start != null) postInvalidateOnAnimation()
    }

    private fun drawBracket(canvas: Canvas, x: Float, y: Float, dx: Float, dy: Float) {
        canvas.drawLine(x, y, x + dx, y, bracketPaint)
        canvas.drawLine(x, y, x, y + dy, bracketPaint)
    }
}
