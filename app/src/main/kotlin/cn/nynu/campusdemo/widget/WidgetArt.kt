package cn.nynu.campusdemo

import android.content.Context
import cn.nynu.campusdemo.designsystem.art
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import cn.nynu.campusdemo.feature.laundry.WasherScene
import cn.nynu.campusdemo.feature.laundry.machine
import cn.nynu.campusdemo.feature.water.dispenser
import kotlin.math.min
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.feature.power.dormCourtyard
import cn.nynu.campusdemo.feature.power.dormLightsOn

internal object WidgetArt {
    private fun draw(px: Int, units: Float, block: DrawScope.() -> Unit): Bitmap {
        val image = ImageBitmap(px, px)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(px.toFloat(),px.toFloat())) {
            scale(px / units, Offset.Zero, block)
        }
        return image.asAndroidBitmap()
    }

    fun glyph(path: String, ink: Int, back: Int? = null) = draw(96, if (back == null) 24f else 38f) {
        if (back != null) drawRoundRect(Color(back), size = Size(38f,38f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(13f))
        val pad = if (back == null) 0f else 7f
        translate(pad,pad) {
            drawPath(PathParser().parsePathString(path).toPath(), Color(ink),
                style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    fun illustration(panel: Panel, dark: Boolean, now: Long) = when (panel) {
        Panel.Power -> draw(156,180f) { translate(0f,6f) { dormCourtyard(dark || dormLightsOn(now)) } }
        Panel.Water -> draw(156,148f) { dispenser(dark) }
        else -> draw(156,122f) { translate(12f,6f) { machine(WasherScene.Unknown,0f) } }
    }

    fun chart(values: List<Double?>, ink: Int): Bitmap {
        val image = Bitmap.createBitmap(264,144,Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
        val peak = (values.filterNotNull().maxOrNull() ?: 1.0).coerceAtLeast(.01)
        values.forEachIndexed { i, point ->
            val left = i * 38f + 6f
            paint.alpha = if (point == null) 68 else if (i == 6) 255 else 156
            canvas.drawRoundRect(left, 136f - ((point ?: 0.0)/peak*124).toFloat(),left+24,142f,7f,7f,paint)
        }
        return image
    }

    // Keep the square artwork undistorted. The skyline stays right of the text and the foreground
    // is cropped only at the edges. Cap the transmitted layer independently of launcher density.
    fun scene(context: Context, scene: Scene, dark: Boolean, width: Int, height: Int): Bitmap {
        val scale = min(2.25f, min(680f / width, 350f / height))
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceAtLeast(1)
        val output = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(output)
        val sky = if (dark) 0xff132b45.toInt() else 0xffd4edff.toInt()
        canvas.drawColor(sky)
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(context.resources, scene.art(dark), opts)
        opts.inJustDecodeBounds = false
        opts.inSampleSize = 1
        while (opts.outWidth / opts.inSampleSize > 1400) opts.inSampleSize *= 2
        val art = BitmapFactory.decodeResource(context.resources,scene.art(dark),opts) ?: return output
        val side = maxOf(h * 1.13f, w * .67f)
        val y = (h - side) * (if (scene in listOf(Scene.Motto,Scene.Sakura,Scene.Gate)) .50f else .72f)
        canvas.drawBitmap(art,null,RectF(w-side,y,w.toFloat(),y+side), Paint(Paint.FILTER_BITMAP_FLAG))
        art.recycle()
        val veil = Paint().apply {
            shader = LinearGradient(0f,0f,w.toFloat(),0f,
                intArrayOf(sky,sky,sky and 0x00ffffff or 0xc8000000.toInt(),sky and 0x00ffffff),
                floatArrayOf(0f,.32f,.53f,.74f),Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f,0f,w.toFloat(),h.toFloat(),veil)
        return output
    }
}
