package cn.nynu.campusdemo.feature.map

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * P4.3 动态导航原型逻辑（纯 Kotlin，可用模拟位置单测；不宣称真实GPS/室内精度）。
 *
 * - 把用户位置投影到路线折线得到已走/剩余距离与剩余时间；
 * - 通过精度感知阈值 + 连续帧滞回检测偏航，避免 GPS 漂移造成频繁误判；
 * - 到达判定同样带滞回；行进方向按路线前方朝向与用户航向差做直行/左/右/掉头提示。
 */
internal enum class NavDirection(val label: String) {
    STRAIGHT("直行"), LEFT("向左"), RIGHT("向右"), TURN_BACK("掉头"), UNKNOWN("—")
}

internal data class NavProgress(
    val progressM: Float,
    val remainingM: Float,
    val remainingSec: Int,
    val distanceToRouteM: Float,
    val offRoute: Boolean,
    val offRouteDurationMs: Long,
    val arrived: Boolean,
    val direction: NavDirection,
    val projectedX: Float,
    val projectedY: Float,
    val walkedPoints: FloatArray,
    val remainingPoints: FloatArray,
) {
    val remainingMetersRounded: Int get() = kotlin.math.ceil(remainingM).toInt().coerceAtLeast(0)
}

internal class NavProgressTracker(
    private val routePoints: FloatArray,
    private val speedMps: Float = NAV_WALK_SPEED_MPS,
) {
    val totalLengthM: Float
    private val cum: FloatArray

    init {
        val n = routePoints.size / 2
        cum = FloatArray(n)
        var acc = 0f
        for (i in 1 until n) {
            acc += hypot(routePoints[i * 2] - routePoints[(i - 1) * 2],
                routePoints[i * 2 + 1] - routePoints[(i - 1) * 2 + 1])
            cum[i] = acc
        }
        totalLengthM = acc
    }

    private var offCount = 0
    private var onCount = 0
    private var offSinceMs = -1L
    private var arriveCount = 0
    private var lastProgress = 0f
    // P4.12.4 方向/进度稳定：原地站立保持方向、阈值附近抖动用连续帧滞回、相邻平行路段用连续性代价抑制跳变
    private var stableDirection: NavDirection? = null
    private var pendingDirection: NavDirection? = null
    private var pendingDirCount = 0
    private var hasLastPos = false
    private var lastX = 0f
    private var lastY = 0f

    fun reset() {
        offCount = 0; onCount = 0; offSinceMs = -1L; arriveCount = 0; lastProgress = 0f
        stableDirection = null; pendingDirection = null; pendingDirCount = 0; hasLastPos = false
    }

    /** 将地面位置投影到路线；返回 (沿线里程, 到路线距离, 投影点x, 投影点y, 当前段方向角deg)。 */
    fun project(x: Float, y: Float): FloatArray {
        val n = routePoints.size / 2
        if (n < 2) return floatArrayOf(0f, Float.MAX_VALUE, x, y, Float.NaN)
        var bestD = Float.MAX_VALUE
        var bestS = 0f
        var bestX = x; var bestY = y
        var bestBearing = Float.NaN
        for (i in 0 until n - 1) {
            val ax = routePoints[i * 2]; val ay = routePoints[i * 2 + 1]
            val bx = routePoints[(i + 1) * 2]; val by = routePoints[(i + 1) * 2 + 1]
            val vx = bx - ax; val vy = by - ay
            val l2 = vx * vx + vy * vy
            val segLen = kotlin.math.sqrt(l2)
            if (segLen <= 1e-6f) continue
            val t = (((x - ax) * vx + (y - ay) * vy) / l2).coerceIn(0f, 1f)
            // 局部搜索：避免在回环路线中跳到远处平行段？先取全局最近，再允许沿前进方向
            val px = ax + vx * t; val py = ay + vy * t
            val d = hypot(x - px, y - py)
            val s = cum[i] + segLen * t
            // 连续性代价：近似等距的相邻/平行路段优先靠近上一进度；小幅倒退加罚，避免在相邻道路间来回跳进度
            var adjusted = d + kotlin.math.abs(s - lastProgress) * 0.015f
            if (s < lastProgress - 2f) adjusted += 0.35f
            if (adjusted < bestD) {
                bestD = adjusted
                bestS = s; bestX = px; bestY = py
                // 屏幕 y 向北为正，方位角 0=北，顺时针
                bestBearing = Math.toDegrees(atan2(vx.toDouble(), vy.toDouble())).toFloat()
            }
        }
        return floatArrayOf(bestS, hypot(x - bestX, y - bestY), bestX, bestY, bestBearing)
    }

    /**
     * @param accuracyM 定位精度（米），unknown 时传 null
     * @param headingDeg 真北航向角（0=北，顺时针）；不可靠传 null
     * @param nowMs 当前单调/系统毫秒
     */
    fun update(
        x: Float, y: Float, accuracyM: Float?, headingDeg: Float?, nowMs: Long,
        offRouteMinM: Float = 14f, arrivalMinM: Float = 10f, @Suppress("UNUSED_PARAMETER") confirmMs: Long = 2200L,
    ): NavProgress {
        val p = project(x, y)
        val s = p[0]; val dRoute = p[1]; val px = p[2]; val py = p[3]; val bearing = p[4]
        val acc = (accuracyM ?: 25f).coerceIn(3f, 300f)
        lastProgress = s
        // 偏航阈值：至少 14m 或 精度*1.3；精度差时提高门槛避免误判
        val offThreshold = maxOf(offRouteMinM, acc * 1.3f)
        val onThreshold = maxOf(offRouteMinM * 0.65f, acc * 0.8f)
        val offNow = dRoute > offThreshold
        if (offNow) {
            onCount = 0
            offCount++
            if (offSinceMs < 0L) offSinceMs = nowMs
        } else {
            offCount = 0
            if (dRoute < onThreshold) {
                onCount++
                if (onCount >= 2) offSinceMs = -1L
            }
        }
        val offDuration = if (offSinceMs >= 0L) nowMs - offSinceMs else 0L
        // 连续 ≥2 帧超阈值且持续一小段时间才判定偏航，抑制单帧 GPS 漂移
        val offRoute = offSinceMs >= 0L && offCount >= 2 && offDuration >= 300L

        val remaining = (totalLengthM - s).coerceAtLeast(0f)
        // A clamped projection at the last vertex does not imply physical proximity.
        val arriveThreshold = maxOf(arrivalMinM, minOf(acc, offRouteMinM))
        val reliable = accuracyM != null && accuracyM > 0f &&
            accuracyM <= MapLocationTuning.GOOD_ACCURACY_M
        val nearEnd = reliable && totalLengthM > 0f && !offNow &&
            remaining <= arriveThreshold && hypot(
                x - routePoints[routePoints.size - 2], y - routePoints.last(),
            ) <= arriveThreshold
        if (nearEnd) arriveCount++ else arriveCount = 0
        val arrived = arriveCount >= 2

        val movedM = if (hasLastPos) hypot(x - lastX, y - lastY) else Float.MAX_VALUE
        val rawDir: NavDirection
        val rawDiffAbs: Float
        when {
            headingDeg == null || !headingDeg.isFinite() || bearing.isNaN() -> { rawDir = NavDirection.UNKNOWN; rawDiffAbs = Float.NaN }
            arrived -> { rawDir = NavDirection.STRAIGHT; rawDiffAbs = 0f }
            else -> {
                // 看前方 6m 的路段走向，避免在短折线拐角处过早提示
                val aheadBearing = bearingAhead(s, 6f, bearing)
                // 有符号夹角：(-180,180]，正=向右，负=向左
                val diff = ((aheadBearing - headingDeg + 540f) % 360f) - 180f
                rawDiffAbs = abs(diff)
                rawDir = when {
                    diff in -35f..35f -> NavDirection.STRAIGHT
                    diff > 35f && diff <= 135f -> NavDirection.RIGHT
                    diff < -35f && diff >= -135f -> NavDirection.LEFT
                    else -> NavDirection.TURN_BACK
                }
            }
        }
        val prevDir = stableDirection
        val dir: NavDirection = when {
            rawDir == NavDirection.UNKNOWN -> {
                pendingDirCount = 0
                stableDirection = NavDirection.UNKNOWN
                NavDirection.UNKNOWN
            }
            // 原地站立（位移很小）时保持上一可靠方向，避免指南针/朝向抖动导致左右反复变化
            prevDir != null && prevDir != NavDirection.UNKNOWN && movedM < 1.0f && !arrived -> prevDir
            prevDir == null || prevDir == NavDirection.UNKNOWN || rawDir == prevDir -> {
                pendingDirCount = 0
                stableDirection = rawDir
                rawDir
            }
            else -> {
                // 靠近 35°/135° 方向切换边界时要求连续两帧一致再切换（避免路口附近提示过度变化）；大幅转向立即生效
                val d35 = abs(rawDiffAbs - 35f)
                val d135 = abs(rawDiffAbs - 135f)
                val nearBoundary = minOf(d35, d135) <= 10f
                if (!nearBoundary) {
                    pendingDirCount = 0
                    stableDirection = rawDir
                    rawDir
                } else {
                    if (rawDir == pendingDirection) pendingDirCount++ else { pendingDirection = rawDir; pendingDirCount = 1 }
                    if (pendingDirCount >= 2) {
                        pendingDirCount = 0
                        stableDirection = rawDir
                        rawDir
                    } else prevDir
                }
            }
        }
        hasLastPos = true; lastX = x; lastY = y

        val walked = subPoints(0f, s)
        val remainingPts = subPoints(s, totalLengthM)
        return NavProgress(
            progressM = s, remainingM = remaining,
            remainingSec = if (speedMps <= 0f) 0 else kotlin.math.ceil(remaining / speedMps).toInt(),
            distanceToRouteM = dRoute, offRoute = offRoute && !arrived, offRouteDurationMs = offDuration,
            arrived = arrived, direction = dir, projectedX = px, projectedY = py,
            walkedPoints = walked, remainingPoints = remainingPts,
        )
    }

    private fun bearingAhead(progressM: Float, lookAheadM: Float, fallback: Float): Float {
        val n = routePoints.size / 2
        if (n < 2) return fallback
        val target = (progressM + lookAheadM).coerceAtMost(totalLengthM)
        for (i in 0 until n - 1) {
            val segStart = cum[i]; val segEnd = cum[i + 1]
            if (segEnd >= target && segEnd > segStart) {
                val vx = routePoints[(i + 1) * 2] - routePoints[i * 2]
                val vy = routePoints[(i + 1) * 2 + 1] - routePoints[i * 2 + 1]
                if (hypot(vx, vy) > 1e-4f) return Math.toDegrees(atan2(vx.toDouble(), vy.toDouble())).toFloat()
            }
        }
        return fallback
    }

    private fun subPoints(s0: Float, s1: Float): FloatArray {
        val n = routePoints.size / 2
        if (n < 2) return FloatArray(0)
        val a = s0.coerceIn(0f, totalLengthM)
        val b = s1.coerceIn(0f, totalLengthM)
        if (b - a <= 0.01f) return FloatArray(0)
        val out = ArrayList<Float>(32)
        out.add(pointAt(a)[0]); out.add(pointAt(a)[1])
        for (i in 0 until n) {
            val c = cum[i]
            if (c > a + 1e-3f && c < b - 1e-3f) {
                if (hypot(routePoints[i * 2] - out[out.size - 2], routePoints[i * 2 + 1] - out[out.size - 1]) > 1e-4f) {
                    out.add(routePoints[i * 2]); out.add(routePoints[i * 2 + 1])
                }
            }
        }
        val end = pointAt(b)
        if (hypot(end[0] - out[out.size - 2], end[1] - out[out.size - 1]) > 1e-4f) {
            out.add(end[0]); out.add(end[1])
        }
        return out.toFloatArray()
    }

    private fun pointAt(s: Float): FloatArray {
        val n = routePoints.size / 2
        if (s <= 0f) return floatArrayOf(routePoints[0], routePoints[1])
        if (s >= totalLengthM) return floatArrayOf(routePoints[(n - 1) * 2], routePoints[(n - 1) * 2 + 1])
        for (i in 0 until n - 1) {
            if (cum[i + 1] >= s) {
                val seg = cum[i + 1] - cum[i]
                val t = if (seg <= 1e-6f) 0f else (s - cum[i]) / seg
                return floatArrayOf(
                    routePoints[i * 2] + (routePoints[(i + 1) * 2] - routePoints[i * 2]) * t,
                    routePoints[i * 2 + 1] + (routePoints[(i + 1) * 2 + 1] - routePoints[i * 2 + 1]) * t,
                )
            }
        }
        return floatArrayOf(routePoints[(n - 1) * 2], routePoints[(n - 1) * 2 + 1])
    }
}
