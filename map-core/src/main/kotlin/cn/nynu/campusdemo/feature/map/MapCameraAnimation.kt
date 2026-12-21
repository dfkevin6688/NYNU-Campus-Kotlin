package cn.nynu.campusdemo.feature.map

import androidx.compose.animation.core.AnimationVector3D
import androidx.compose.animation.core.TwoWayConverter

/** 相机状态 <-> 动画向量 的转换器（主应用与采集助手共用）。 */
val MapCameraConverter = TwoWayConverter<MapCamera, AnimationVector3D>(
    convertToVector = { AnimationVector3D(it.cx, it.cy, it.scale) },
    convertFromVector = { MapCamera(it.v1, it.v2, it.v3) },
)
