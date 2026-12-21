package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput

/**
 * P4.11.2 统一地图手势：单指拖动、双指缩放（手势立即取消自动动画并退出/暂停跟随）。
 * 点击/双击由 [MapStageContent] 的 pointerInput 结合当前交互模式（[handleCampusMapTap]）分发，
 * 同一时刻只由一种模式处理点击（普通浏览 / 路线选点 / 校准标点）。
 */
fun Modifier.campusTransformGestures(
    minS: Float,
    maxS: Float,
    viewBounds: MapBounds,
    mapWidth: Float,
    height: Float,
    controller: MapCameraController,
    extra: Float = 70f,
    onUserGesture: () -> Unit,
): Modifier = pointerInput(minS, maxS, viewBounds, mapWidth, height, extra) {
    detectTransformGestures { centroid, pan, zoom, _ ->
        if (pan != Offset.Zero || zoom != 1f) {
            onUserGesture()
            controller.userGesture()
        }
        val cur = controller.camera.value
        var next = if (zoom != 1f) {
            MapCameraMath.zoomAbout(cur, centroid.x, centroid.y, zoom, mapWidth, height, minS, maxS)
        } else cur
        if (pan != Offset.Zero) next = MapCameraMath.panBy(next, pan.x, pan.y)
        next = MapCameraMath.clamp(next, viewBounds, minS, maxS, extra = extra)
        // 手动静止：直接吸附（不带动画），与实时手势保持同一帧跟随
        controller.snapManual(next)
    }
}
