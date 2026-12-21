package cn.nynu.campusdemo.feature.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round

/**
 * 图层选择面板用的 2.5D 示意小缩略图：在后台线程用独立的 OutdoorRenderCache 绘制静态地面/道路/楼体，
 * 不接触 UI 线程的路径缓存，也不在每帧重复绘制；调用方按尺寸/数据版本/主题缓存结果。
 */
fun renderOutdoorThumbnail(
    outdoor: OutdoorMap,
    bounds: MapBounds,
    widthPx: Int,
    heightPx: Int,
    palette: MapPalette,
): Bitmap? {
    if (!bounds.isValid || bounds.width <= 0f || bounds.height <= 0f || widthPx <= 0 || heightPx <= 0) return null
    val bitmap = try {
        Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    } catch (_: OutOfMemoryError) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    val scale = minOf(widthPx / bounds.width, heightPx / bounds.height)
    if (!scale.isFinite() || scale <= 0f) return null
    val cam = MapCamera(bounds.centerX, bounds.centerY, scale)
    val render = OutdoorRenderCache(outdoor)
    val canvas = Canvas(bitmap)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    fun fillPath(path: androidx.compose.ui.graphics.Path, color: androidx.compose.ui.graphics.Color) {
        fill.color = color.toArgb()
        canvas.drawPath(path.asAndroidPath(), fill)
    }
    fun strokePath(path: androidx.compose.ui.graphics.Path, color: androidx.compose.ui.graphics.Color, width: Float) {
        stroke.color = color.toArgb()
        stroke.strokeWidth = width
        canvas.drawPath(path.asAndroidPath(), stroke)
    }
    canvas.drawColor(palette.land.toArgb())
    canvas.save()
    canvas.translate(widthPx / 2f, heightPx / 2f)
    canvas.scale(cam.scale, -cam.scale)
    canvas.translate(-cam.cx, -cam.cy)
    val strokeScale = 2.0.pow(round(log2(cam.scale.toDouble()) * 4.0) / 4.0).toFloat()
    val hair = 2.6f / strokeScale.coerceAtLeast(0.01f)
    if (!render.pavingPath.isEmpty) fillPath(render.pavingPath, palette.paving)
    if (!render.parkingPath.isEmpty) fillPath(render.parkingPath, palette.parking)
    if (!render.greenPath.isEmpty) fillPath(render.greenPath, palette.green)
    if (!render.sportPath.isEmpty) fillPath(render.sportPath, palette.sport)
    if (!render.waterPath.isEmpty) fillPath(render.waterPath, palette.water)
    render.roadWide?.let {
        strokePath(it, palette.roadEdge, 9f * hair)
        strokePath(it, palette.road, 7f * hair)
    }
    render.roadNormal?.let {
        strokePath(it, palette.roadEdge, 4.6f * hair)
        strokePath(it, palette.road, 3.2f * hair)
    }
    val visible = MapBounds(bounds.minX - 400f, bounds.minY - 400f, bounds.maxX + 400f, bounds.maxY + 400f)
    for (i in render.extrudeBounds.indices) {
        if (!render.extrudeBounds[i].intersects(visible)) continue
        fillPath(render.shadowPaths[i], palette.buildingShadow)
    }
    for (index in render.buildingOrder) {
        if (!render.extrudeBounds[index].intersects(visible)) continue
        if (!render.wallPaths[index].isEmpty) fillPath(render.wallPaths[index], palette.buildingSide)
        fillPath(render.roofPaths[index], palette.building)
        strokePath(render.roofPaths[index], palette.buildingEdge, 0.9f * hair)
    }
    canvas.restore()
    return bitmap
}

/**
 * 两个缩略图（45° 实景 / 2.5D 示意）共用的取景区域：围绕当前逻辑范围中心裁出约 2.05:1 的横向窗口，
 * 宽度不超过原范围，保证两种底图显示同一片校园区域。
 */
fun thumbnailFocusBounds(bounds: MapBounds, aspect: Float = 2.05f): MapBounds {
    if (!bounds.isValid || bounds.width <= 0f || bounds.height <= 0f) return bounds
    val cx = bounds.centerX
    val cy = bounds.centerY
    val width = bounds.width
    val height = width / aspect
    if (height >= bounds.height) {
        return MapBounds(cx - width / 2f, cy - bounds.height / 2f, cx + width / 2f, cy + bounds.height / 2f)
    }
    return MapBounds(cx - width / 2f, cy - height / 2f, cx + width / 2f, cy + height / 2f)
}
