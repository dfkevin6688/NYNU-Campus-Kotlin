package cn.nynu.campusdemo.feature.qr

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import com.journeyapps.barcodescanner.ViewfinderView

/**
 * WeChat-style portrait QR frame: camera fills the screen, only the square opening is clear,
 * four white corner brackets mark it, and a green scan line moves inside the square.
 */
class QrViewfinderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewfinderView(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var phase = 0f

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val side = minOf(w, h) * 0.68f
        val left = (w - side) / 2f
        val top = (h - side) / 2f - h * 0.04f
        val right = left + side
        val bottom = top + side
        // Dim everything outside the square.
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = Color.argb(170, 0, 0, 0)
        canvas.drawRect(0f, 0f, w, top, paint)
        canvas.drawRect(0f, bottom, w, h, paint)
        canvas.drawRect(0f, top, left, bottom, paint)
        canvas.drawRect(right, top, w, bottom, paint)
        // Four white corner brackets, like WeChat's scan frame.
        val corner = 24f * density
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3.5f * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Color.WHITE
        fun bracket(x: Float, y: Float, dx: Float, dy: Float) {
            canvas.drawLine(x, y, x + dx, y, paint)
            canvas.drawLine(x, y, x, y + dy, paint)
        }
        bracket(left, top, corner, corner)
        bracket(right, top, -corner, corner)
        bracket(left, bottom, corner, -corner)
        bracket(right, bottom, -corner, -corner)
        // Moving green scan line.
        phase += 0.014f
        if (phase > 1f) phase = 0f
        val inset = 10f * density
        val y = top + inset + phase * (side - inset * 2f)
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            left + inset, y, right - inset, y,
            intArrayOf(Color.TRANSPARENT, Color.parseColor("#FF07C160"), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(left + inset, y - 1.2f * density, right - inset, y + 1.2f * density, paint)
        paint.shader = null
        postInvalidateOnAnimation()
    }
}
