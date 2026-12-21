package cn.nynu.campusdemo.feature.map

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * P1.5 校园地图实时定位核心（纯逻辑 + 系统原生定位/方向封装）。
 *
 * 坐标链路（详见 docs/校园地图-P1.5定位实现与验收报告.md）：
 *  - 校园矢量 `location` 坐标经独立地名/校门对照确认与 WGS84 一致（不是 GCJ-02；见报告证据），
 *    Android GNSS 原始 WGS84 可直接进入校园局部米制坐标，无需火星坐标纠偏；
 *  - 与 build_map_data.py 的 Projector 完全一致：等距圆柱近似，原点 = manifest.origin；
 *  - 2.5D：局部米制 → 屏幕；45° 实景：局部米制 → georef 仿射 → 栅格 WebMercator 局部米 → 屏幕；
 *  - 用户在地面：绝不使用屋顶抬升 / D 屋面修正 / 最近楼栋吸附；
 *  - 绝对地面精度尚未经实地控制点验证，待《实地定位校准计划》执行后评估。
 */
enum class LocationPermissionLevel { NONE, COARSE, FINE }

enum class MapLocationStatus(val label: String) {
    NOT_REQUESTED("尚未请求定位权限"),
    DENIED("定位权限被拒绝"),
    COARSE_ONLY("仅获得大致位置权限"),
    SYSTEM_DISABLED("系统定位已关闭"),
    LOCATING("正在定位"),
    ACTIVE("已获得有效位置"),
    LOW_ACCURACY("定位精度较低"),
    SIGNAL_LOST("定位信号暂时丢失"),
    OUT_OF_CAMPUS("当前位置不在校园地图范围内"),
    UNAVAILABLE("定位暂时不可用"),
}

object MapLocationTuning {
    /** 前台正常更新间隔（1.7s，处于建议 1–3s 内；兼顾步行跟随与耗电）。 */
    const val UPDATE_INTERVAL_MS = 1700L
    /** 不按位移过滤更新：否则站立不动时系统不再回调，会被误判成“信号丢失”。 */
    const val MIN_DISTANCE_M = 0f
    /** 优于该精度视为正常定位；更差时明确标为“精度较低”。 */
    const val GOOD_ACCURACY_M = 40f
    /** 超过该精度的定位不用于移动蓝点（避免异常漂移），保持上一有效位置/丢失状态。 */
    const val MAX_USABLE_ACCURACY_M = 150f
    /** 超过 10s 的旧定位缓存不接受（首次用 lastKnown 仅接受 5s 内）。 */
    const val MAX_FIX_AGE_MS = 10_000L
    const val MAX_LAST_KNOWN_AGE_MS = 5_000L
    /** 超过 12s 没有新定位视为信号暂时丢失；不把过期位置当当前位置展示。 */
    const val STALE_AFTER_MS = 12_000L
    /** 校园范围边缘容差（米）：按精度放宽，避免边缘抖动；离开后再进入有额外回滞。 */
    const val CAMPUS_EDGE_MARGIN_MAX_M = 60f
    const val CAMPUS_EDGE_HYSTERESIS_M = 25f
    /** 异常跳变过滤：超过 90m 或 30m/s 的跳变先挂起，连续第二个一致点才接受。 */
    const val JUMP_BASE_M = 90f
    const val JUMP_SPEED_MPS = 30f
    /** 平滑：静止小抖动 alpha=0.20，正常步行 alpha=0.45，大跨度/长时间间隔 alpha=0.85。 */
    const val STATIONARY_RADIUS_M = 2.5f
    const val SMOOTH_STATIONARY = 0.20f
    const val SMOOTH_NORMAL = 0.45f
    const val SMOOTH_FAST = 0.85f
    /** 点击定位后的步行观察视野宽度（米），避免直接跳到最大缩放。 */
    const val WALKING_VISIBLE_WIDTH_M = 520f
    /** 方向扇形半角与屏幕长度。 */
    const val HEADING_HALF_ANGLE_DEG = 24f
    const val HEADING_LENGTH_DP = 42f
}

data class WgsFix(
    val lon: Double,
    val lat: Double,
    val accuracyM: Float,
    val timestampMs: Long,
    val source: String = "",
    /** P4.10 系统/模拟位置标记（仅记录来源，不参与定位算法）。 */
    val mock: Boolean = false,
)

data class MapLocationSnapshot(
    val status: MapLocationStatus = MapLocationStatus.NOT_REQUESTED,
    /** 平滑后的展示位置（WGS84）。 */
    val fix: WgsFix? = null,
    /** 最近一次被接受（未平滑）的原始定位，供 Debug 诊断。 */
    val rawFix: WgsFix? = null,
    val localX: Float? = null,
    val localY: Float? = null,
    val accuracyM: Float? = null,
    val fixTimestampMs: Long = 0L,
    val smoothed: Boolean = false,
    val follow: Boolean = false,
    val headingDeg: Float? = null,
    val headingReliable: Boolean = false,
) {
    val markerVisible: Boolean
        get() = (status == MapLocationStatus.ACTIVE || status == MapLocationStatus.LOW_ACCURACY) &&
            localX != null && localY != null
    val hasLocal: Boolean get() = localX != null && localY != null
}

/** WGS84 经纬度 ↔ 校园局部米制（与 build_map_data.py 的 Projector 同一公式与原点）。 */
class CampusLocationProjector(private val originLon: Double, private val originLat: Double) {
    val valid: Boolean = originLon.isFinite() && originLat.isFinite() &&
        originLon != 0.0 && originLat != 0.0 && originLat in -80.0..80.0 && originLon in -180.0..180.0
    private val kx: Double = 111320.0 * cos(Math.toRadians(if (originLat.isFinite()) originLat else 0.0))
    private val ky: Double = 110540.0

    fun wgsToLocal(lon: Double, lat: Double): DoubleArray? {
        if (!valid || !lon.isFinite() || !lat.isFinite()) return null
        return doubleArrayOf((lon - originLon) * kx, (lat - originLat) * ky)
    }

    fun localToWgs(x: Float, y: Float): DoubleArray? {
        if (!valid || !x.isFinite() || !y.isFinite()) return null
        return doubleArrayOf(originLon + x / kx, originLat + y / ky)
    }
}

class CampusCoverage(private val bounds: MapBounds) {
    val valid: Boolean get() = bounds.isValid

    /** 到校园覆盖范围（外包框）外的最近距离；范围内为 0。 */
    fun distanceOutside(x: Float, y: Float): Float {
        if (!valid || !x.isFinite() || !y.isFinite()) return Float.POSITIVE_INFINITY
        val dx = when {
            x < bounds.minX -> bounds.minX - x
            x > bounds.maxX -> x - bounds.maxX
            else -> 0f
        }
        val dy = when {
            y < bounds.minY -> bounds.minY - y
            y > bounds.maxY -> y - bounds.maxY
            else -> 0f
        }
        return hypot(dx, dy)
    }
}

class MapLocationTracker(
    private val goodAccuracyM: Float = MapLocationTuning.GOOD_ACCURACY_M,
    private val maxUsableAccuracyM: Float = MapLocationTuning.MAX_USABLE_ACCURACY_M,
    private val staleAfterMs: Long = MapLocationTuning.STALE_AFTER_MS,
    private val maxFixAgeMs: Long = MapLocationTuning.MAX_FIX_AGE_MS,
) {
    private var permission: LocationPermissionLevel = LocationPermissionLevel.NONE
    private var asked: Boolean = false
    private var systemEnabled: Boolean = true
    private var sourceAvailable: Boolean = true
    private var smoothed: DoubleArray? = null
    private var smoothedAccuracy: Float = 0f
    private var lastFixWallMs: Long = 0L
    private var lastFixTimestampMs: Long = Long.MIN_VALUE
    private var lastRawLocal: DoubleArray? = null
    private var lastRawAccuracy: Float = 0f
    private var pendingJump: DoubleArray? = null
    private var outside: Boolean = false
    private var rawFix: WgsFix? = null
    private var smoothedFix: WgsFix? = null
    private var lastRawTimestampMs: Long = Long.MIN_VALUE
    private var headingDeg: Float? = null
    private var headingReliable: Boolean = false
    private var follow: Boolean = false

    fun setPermission(level: LocationPermissionLevel, requested: Boolean) {
        permission = level
        if (requested || level != LocationPermissionLevel.NONE) asked = true
        if (level != LocationPermissionLevel.FINE) resetFix()
    }

    fun setSystemEnabled(enabled: Boolean) {
        systemEnabled = enabled
        if (!enabled) pendingJump = null
    }

    fun setSourceAvailable(available: Boolean) {
        sourceAvailable = available
    }

    fun setFollow(enabled: Boolean) { follow = enabled }

    fun setHeading(deg: Float?, reliable: Boolean) {
        headingDeg = if (deg != null && deg.isFinite()) normalizeDeg(deg) else null
        headingReliable = reliable && headingDeg != null
    }

    private fun resetFix() {
        smoothed = null; smoothedAccuracy = 0f; lastFixWallMs = 0L; lastFixTimestampMs = Long.MIN_VALUE
        lastRawLocal = null; pendingJump = null; outside = false; rawFix = null; smoothedFix = null
        lastRawTimestampMs = Long.MIN_VALUE
    }

    /**
     * 接收一条 WGS84 原始定位。精度越界、时间过期/乱序、单次异常跳变会被忽略；
     * 接受后做静止抑制/步行平滑，并用精度相关的边缘容差判断是否在校园范围外。
     */
    fun onFix(fix: WgsFix, nowMs: Long, projector: CampusLocationProjector, coverage: CampusCoverage): MapLocationSnapshot {
        if (permission != LocationPermissionLevel.FINE || !systemEnabled || !sourceAvailable) return snapshot(nowMs)
        if (!projector.valid || !fix.lon.isFinite() || !fix.lat.isFinite()) return snapshot(nowMs)
        if (!fix.accuracyM.isFinite() || fix.accuracyM <= 0f || fix.accuracyM > maxUsableAccuracyM) return snapshot(nowMs)
        if (nowMs - fix.timestampMs > maxFixAgeMs) return snapshot(nowMs)
        if (fix.timestampMs < lastFixTimestampMs) return snapshot(nowMs)
        val raw = projector.wgsToLocal(fix.lon, fix.lat) ?: return snapshot(nowMs)

        // 异常跳变：先挂起，连续第二个相近点才接受（应对真实瞬移/信号恢复）
        val prevRaw = lastRawLocal
        if (prevRaw != null) {
            val dtSec = ((fix.timestampMs - lastRawTimestampMs).coerceAtLeast(0L)) / 1000.0
            val dist = hypot(raw[0] - prevRaw[0], raw[1] - prevRaw[1])
            val limit = maxOf(
                MapLocationTuning.JUMP_BASE_M.toDouble(),
                MapLocationTuning.JUMP_SPEED_MPS * dtSec + maxOf(fix.accuracyM, lastRawAccuracy).toDouble(),
            )
            if (dist > limit) {
                val pending = pendingJump
                if (pending != null && hypot(raw[0] - pending[0], raw[1] - pending[1]) <= limit) {
                    pendingJump = null
                } else {
                    pendingJump = raw
                    return snapshot(nowMs)
                }
            } else {
                pendingJump = null
            }
        }

        // 平滑：静止抑制抖动、步行低延迟、远跳/长间隔快速靠近
        val cur = smoothed
        val next = if (cur == null) {
            raw
        } else {
            val d = hypot(raw[0] - cur[0], raw[1] - cur[1])
            val gap = (fix.timestampMs - lastFixTimestampMs).coerceAtLeast(0L)
            val alpha = when {
                d > 30.0 || gap > 5000L -> MapLocationTuning.SMOOTH_FAST
                d < MapLocationTuning.STATIONARY_RADIUS_M -> MapLocationTuning.SMOOTH_STATIONARY
                else -> MapLocationTuning.SMOOTH_NORMAL
            }
            doubleArrayOf(cur[0] + (raw[0] - cur[0]) * alpha, cur[1] + (raw[1] - cur[1]) * alpha)
        }
        smoothedAccuracy = if (lastFixWallMs == 0L) fix.accuracyM else smoothedAccuracy * 0.5f + fix.accuracyM * 0.5f
        smoothed = next
        lastRawLocal = raw
        lastRawAccuracy = fix.accuracyM
        lastRawTimestampMs = fix.timestampMs
        lastFixTimestampMs = fix.timestampMs
        lastFixWallMs = nowMs
        rawFix = fix
        smoothedFix = projector.localToWgs(next[0].toFloat(), next[1].toFloat())?.let { wgs ->
            WgsFix(wgs[0], wgs[1], smoothedAccuracy, fix.timestampMs, fix.source)
        }

        // 校园范围 + 精度容差 + 回滞（避免边界来回切换）
        val dOut = coverage.distanceOutside(next[0].toFloat(), next[1].toFloat())
        val slack = fix.accuracyM.coerceIn(15f, MapLocationTuning.CAMPUS_EDGE_MARGIN_MAX_M)
        outside = if (outside) dOut > slack else dOut > slack + MapLocationTuning.CAMPUS_EDGE_HYSTERESIS_M
        return snapshot(nowMs)
    }

    fun onTick(nowMs: Long, coverage: CampusCoverage? = null): MapLocationSnapshot = snapshot(nowMs)

    fun snapshot(nowMs: Long = System.currentTimeMillis()): MapLocationSnapshot {
        val base = MapLocationSnapshot(
            follow = follow, headingDeg = headingDeg, headingReliable = headingReliable,
            rawFix = rawFix, fixTimestampMs = lastFixTimestampMs,
        )
        return when (permission) {
            LocationPermissionLevel.NONE -> base.copy(
                status = if (asked) MapLocationStatus.DENIED else MapLocationStatus.NOT_REQUESTED,
            )
            LocationPermissionLevel.COARSE -> base.copy(status = MapLocationStatus.COARSE_ONLY)
            LocationPermissionLevel.FINE -> {
                if (!systemEnabled) {
                    base.copy(status = MapLocationStatus.SYSTEM_DISABLED)
                } else if (lastFixWallMs == 0L || smoothed == null) {
                    base.copy(status = if (sourceAvailable) MapLocationStatus.LOCATING else MapLocationStatus.UNAVAILABLE)
                } else if (nowMs - lastFixWallMs > staleAfterMs) {
                    // 过期位置不再作为当前位置展示（保留 rawFix 仅用于诊断）
                    base.copy(status = MapLocationStatus.SIGNAL_LOST, smoothed = true)
                } else {
                    val local = smoothed!!
                    base.copy(
                        status = when {
                            outside -> MapLocationStatus.OUT_OF_CAMPUS
                            smoothedAccuracy > goodAccuracyM -> MapLocationStatus.LOW_ACCURACY
                            else -> MapLocationStatus.ACTIVE
                        },
                        fix = smoothedFix,
                        localX = local[0].toFloat(), localY = local[1].toFloat(),
                        accuracyM = smoothedAccuracy,
                        smoothed = true,
                    )
                }
            }
        }
    }
}

fun normalizeDeg(deg: Float): Float {
    var d = deg % 360f
    if (d < 0f) d += 360f
    return d
}

/** 磁北 → 真北（东偏为正）；方向传感器提供磁北角，需加校园处磁偏角。 */
fun headingToTrueNorth(magneticAzimuthDeg: Float, declinationDeg: Float): Float =
    normalizeDeg(magneticAzimuthDeg + declinationDeg)

class MapHeadingFilter(private val alpha: Float = 0.22f) {
    private var current: Float? = null

    fun update(deg: Float?): Float? {
        if (deg == null || !deg.isFinite()) return null
        val n = normalizeDeg(deg)
        val cur = current
        if (cur == null) {
            current = n
            return n
        }
        var delta = n - cur
        while (delta > 180f) delta -= 360f
        while (delta < -180f) delta += 360f
        val a = if (abs(delta) > 45f) 0.55f else alpha
        val next = normalizeDeg(cur + delta * a)
        current = next
        return next
    }

    fun reset() { current = null }
}

/** 用户地面位置/精度圈/朝向到各图层的显示坐标换算（2.5D 与 45° 实景分别计算）。 */
object MapLocationGeometry {
    /** 返回当前图层的显示点：2.5D = 矢量局部米制；45° = 栅格局部米制（经 georef 仿射，不做屋顶抬升）。 */
    fun displayPoint(localX: Float, localY: Float, rasterMode: Boolean, georef: ObliqueGeoref?): FloatArray =
        if (rasterMode && georef != null) georef.toRasterMeters(localX, localY)
        else floatArrayOf(localX, localY)

    /**
     * 精度范围在当前图层坐标系的点列（x,y 成对，可直接交给 screenX/screenY 或绘制 Path）。
     * 45° 实景下把地面圆按 georef 仿射变换为椭圆多边形，不能用平面圆代替。
     */
    fun accuracyRing(
        localX: Float, localY: Float, accuracyM: Float, rasterMode: Boolean, georef: ObliqueGeoref?, segments: Int = 48,
    ): FloatArray {
        if (accuracyM <= 0f || !accuracyM.isFinite() || segments < 8) return FloatArray(0)
        val out = FloatArray(segments * 2)
        for (i in 0 until segments) {
            val a = Math.PI * 2.0 * i / segments
            val dx = (accuracyM * cos(a)).toFloat()
            val dy = (accuracyM * sin(a)).toFloat()
            if (rasterMode && georef != null) {
                val r = georef.toRasterMeters(localX + dx, localY + dy)
                out[i * 2] = r[0]; out[i * 2 + 1] = r[1]
            } else {
                out[i * 2] = localX + dx; out[i * 2 + 1] = localY + dy
            }
        }
        return out
    }

    /**
     * 手机朝向（真北顺时针角度）→ 当前地图屏幕方向单位向量 (dx 向右, dy 向下)。
     * 45° 实景下用 georef 对地面方向向量做局部仿射，得到倾斜投影后的屏幕朝向。
     */
    fun headingScreenVector(
        headingDeg: Float, localX: Float, localY: Float, rasterMode: Boolean, georef: ObliqueGeoref?,
    ): FloatArray {
        val rad = Math.toRadians(headingDeg.toDouble())
        val east = sin(rad).toFloat()
        val north = cos(rad).toFloat()
        val dx: Float
        val dy: Float
        if (rasterMode && georef != null) {
            val o = georef.toRasterMeters(localX, localY)
            val p = georef.toRasterMeters(localX + east * 10f, localY + north * 10f)
            dx = p[0] - o[0]
            dy = -(p[1] - o[1])
        } else {
            dx = east
            dy = -north
        }
        val len = hypot(dx, dy)
        return if (len < 1e-4f) floatArrayOf(0f, -1f) else floatArrayOf(dx / len, dy / len)
    }
}

fun locationButtonDescription(
    status: MapLocationStatus, follow: Boolean, accuracyM: Float?,
): String = when {
    follow && (status == MapLocationStatus.ACTIVE || status == MapLocationStatus.LOW_ACCURACY) ->
        if (status == MapLocationStatus.LOW_ACCURACY) "正在跟随当前位置，定位精度较低" else "正在跟随当前位置"
    status == MapLocationStatus.NOT_REQUESTED -> "定位，点击后请求位置权限"
    status == MapLocationStatus.DENIED -> "定位权限被拒绝，点击重新授权"
    status == MapLocationStatus.COARSE_ONLY -> "仅获得大致位置权限"
    status == MapLocationStatus.SYSTEM_DISABLED -> "系统定位已关闭"
    status == MapLocationStatus.LOCATING -> "正在定位"
    status == MapLocationStatus.ACTIVE -> "已定位，点击" + (if (follow) "回到当前位置" else "查看我的位置")
    status == MapLocationStatus.LOW_ACCURACY ->
        "定位精度较低" + (accuracyM?.let { "，约正负${it.toInt()}米" } ?: "") + "，点击查看我的位置"
    status == MapLocationStatus.SIGNAL_LOST -> "定位信号暂时丢失，点击重试"
    status == MapLocationStatus.OUT_OF_CAMPUS -> "当前位置不在校园地图范围内"
    else -> "定位暂时不可用"
}

// ============================================================ Android 原生定位与方向传感器封装

/** 仅前台使用的系统原生定位来源：GPS/网络提供者，不依赖 Google Play Services 或第三方 SDK。 */
