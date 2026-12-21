package cn.nynu.campusdemo.feature.map

import kotlin.math.min

/** 相机：cx/cy 是屏幕中心对应的世界坐标（米），scale 是每米多少像素。 */
data class MapCamera(val cx: Float, val cy: Float, val scale: Float)

object MapCameraMath {
    const val ZOOM_OUT_LIMIT = 0.84f
    const val OUTDOOR_ZOOM_IN = 16f
    const val INDOOR_ZOOM_IN = 10f

    /**
     * 以可用视口适配 bounds：topInset/bottomInset 是不应被内容盖住的像素高（顶栏、底部卡片）。
     */
    fun fit(
        bounds: MapBounds, viewW: Float, viewH: Float, padding: Float,
        topInset: Float = 0f, bottomInset: Float = 0f,
    ): MapCamera? {
        if (!bounds.isValid || viewW <= 1f || viewH <= 1f) return null
        val availW = (viewW - padding * 2f).coerceAtLeast(8f)
        val availH = (viewH - topInset - bottomInset - padding * 2f).coerceAtLeast(8f)
        val scale = min(availW / bounds.width.coerceAtLeast(1f), availH / bounds.height.coerceAtLeast(1f))
        if (!scale.isFinite() || scale <= 0f) return null
        val visibleCenterY = topInset + (viewH - topInset - bottomInset) / 2f
        val cy = bounds.centerY + (visibleCenterY - viewH / 2f) / scale
        return MapCamera(bounds.centerX, cy, scale)
    }

    /** 路线按整条折线取景。预留工具列和信息面板，缩放到上限时仍按剩余可用区域居中。 */
    fun fitRoute(
        bounds: MapBounds, viewW: Float, viewH: Float, padding: Float,
        top: Float, bottom: Float, right: Float, maxScale: Float,
    ): MapCamera? {
        if (viewW - right <= 1f || viewH - top - bottom <= 1f || maxScale <= 0f) return null
        val fit = fit(bounds, viewW - right, viewH, padding, top, bottom) ?: return null
        val scale = min(fit.scale, maxScale)
        return MapCamera(bounds.centerX + right / (2f * scale), bounds.centerY + (top - bottom) / (2f * scale), scale)
    }

    fun screenX(x: Float, cam: MapCamera, viewW: Float): Float = viewW / 2f + (x - cam.cx) * cam.scale
    fun screenY(y: Float, cam: MapCamera, viewH: Float): Float = viewH / 2f - (y - cam.cy) * cam.scale
    fun worldX(sx: Float, cam: MapCamera, viewW: Float): Float = cam.cx + (sx - viewW / 2f) / cam.scale
    fun worldY(sy: Float, cam: MapCamera, viewH: Float): Float = cam.cy - (sy - viewH / 2f) / cam.scale

    /** 以屏幕点 (focusX, focusY) 为中心缩放 factor 倍。 */
    fun zoomAbout(
        cam: MapCamera, focusX: Float, focusY: Float, factor: Float,
        viewW: Float, viewH: Float, minScale: Float, maxScale: Float,
    ): MapCamera {
        val newScale = (cam.scale * factor).coerceIn(minScale, maxScale)
        if (newScale == cam.scale) return cam
        val wx = worldX(focusX, cam, viewW)
        val wy = worldY(focusY, cam, viewH)
        val cx = wx - (focusX - viewW / 2f) / newScale
        val cy = wy + (focusY - viewH / 2f) / newScale
        return MapCamera(cx, cy, newScale)
    }

    /** 手指拖动 (dx, dy) 像素。 */
    fun panBy(cam: MapCamera, dx: Float, dy: Float): MapCamera =
        MapCamera(cam.cx - dx / cam.scale, cam.cy + dy / cam.scale, cam.scale)

    /** 限制比例，并把相机中心约束在 bounds（可外扩 extra 米）内，避免整图拖出屏幕。 */
    fun clamp(cam: MapCamera, bounds: MapBounds, minScale: Float, maxScale: Float, extra: Float = 0f): MapCamera {
        val scale = cam.scale.coerceIn(minScale, maxScale)
        val b = if (extra > 0f) bounds.expand(extra) else bounds
        if (!b.isValid) return MapCamera(cam.cx, cam.cy, scale)
        return MapCamera(cam.cx.coerceIn(b.minX, b.maxX), cam.cy.coerceIn(b.minY, b.maxY), scale)
    }

    /** 地图可视范围（米），用于按视口裁剪绘制对象。 */
    fun visibleBounds(cam: MapCamera, viewW: Float, viewH: Float): MapBounds =
        MapBounds(
            worldX(0f, cam, viewW), worldY(viewH, cam, viewH),
            worldX(viewW, cam, viewW), worldY(0f, cam, viewH),
        )
}
