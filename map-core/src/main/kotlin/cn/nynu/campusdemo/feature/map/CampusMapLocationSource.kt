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

class MapLocationSource(context: Context) {
    private val app = context.applicationContext
    private val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private var listener: LocationListener? = null

    fun permissionLevel(): LocationPermissionLevel {
        val fine = runCatching {
            app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (fine) return LocationPermissionLevel.FINE
        val coarse = runCatching {
            app.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return if (coarse) LocationPermissionLevel.COARSE else LocationPermissionLevel.NONE
    }

    fun isSystemEnabled(): Boolean {
        val manager = lm ?: return false
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
            else manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)
    }

    /**
     * 开始前台定位更新（约 1.7s/1m）；返回是否至少有一个可用提供者并成功注册。
     * 不注册后台服务；调用方离开地图/页面暂停时必须 [stop]。
     */
    fun start(onFix: (WgsFix) -> Unit, onProviderStateChanged: () -> Unit = {}): Boolean {
        val manager = lm ?: return false
        stop()
        if (permissionLevel() != LocationPermissionLevel.FINE || !isSystemEnabled()) return false
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { p -> runCatching { manager.isProviderEnabled(p) }.getOrDefault(false) }
        if (providers.isEmpty()) return false
        val l = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                toFix(location)?.let(onFix)
            }
            override fun onProviderEnabled(provider: String) { onProviderStateChanged() }
            override fun onProviderDisabled(provider: String) { onProviderStateChanged() }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        return try {
            for (p in providers) {
                @Suppress("MissingPermission")
                manager.requestLocationUpdates(p, MapLocationTuning.UPDATE_INTERVAL_MS, MapLocationTuning.MIN_DISTANCE_M, l, Looper.getMainLooper())
            }
            listener = l
            // 旧缓存只接受 5s 内且精度可用的最近一条；更旧的一律不用
            val now = System.currentTimeMillis()
            val last = providers.mapNotNull { p ->
                @Suppress("MissingPermission")
                runCatching { manager.getLastKnownLocation(p) }.getOrNull()
            }.filter { loc ->
                val age = now - loc.time
                age in 0..MapLocationTuning.MAX_LAST_KNOWN_AGE_MS && loc.hasAccuracy() && loc.accuracy in 0f..MapLocationTuning.MAX_USABLE_ACCURACY_M
            }.maxByOrNull { it.time }
            last?.let { toFix(it)?.let(onFix) }
            true
        } catch (_: SecurityException) {
            stop(); false
        } catch (_: Exception) {
            stop(); false
        }
    }

    fun stop() {
        val l = listener ?: return
        listener = null
        runCatching { lm?.removeUpdates(l) }
    }

    private fun toFix(location: Location): WgsFix? {
        if (!location.longitude.isFinite() || !location.latitude.isFinite()) return null
        val accuracy = if (location.hasAccuracy()) location.accuracy else 999f
        val mock = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 31) location.isMock
            else @Suppress("DEPRECATION") location.isFromMockProvider
        }.getOrDefault(false)
        return WgsFix(
            lon = location.longitude, lat = location.latitude, accuracyM = accuracy,
            timestampMs = location.time, source = location.provider ?: "unknown", mock = mock,
        )
    }
}

/**
 * 系统方向传感器：优先旋转矢量（TYPE_ROTATION_VECTOR），否则加速度计+磁力计；
 * 输出磁北顺时针方位角。不可用或精度不可靠时不回调角度，由 UI 隐藏方向扇形。
 */
class MapHeadingSensor(context: Context, private val onHeading: (Float?, Boolean) -> Unit) {
    private val sm = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotation = sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magnet = sm?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private var started = false
    private val rm = FloatArray(9)
    private val orient = FloatArray(3)
    private val gravity = FloatArray(3)
    private val geomag = FloatArray(3)
    private var lastDispatchMs = 0L
    private var lastSentDeg = Float.NaN
    private var reliable = true

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val ok = when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(rm, event.values)
                    reliable = event.accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE
                    true
                }
                Sensor.TYPE_ACCELEROMETER -> { System.arraycopy(event.values, 0, gravity, 0, 3); false }
                Sensor.TYPE_MAGNETIC_FIELD -> { System.arraycopy(event.values, 0, geomag, 0, 3); false }
                else -> false
            }
            if (!ok && accel != null && magnet != null) {
                val matrixOk = SensorManager.getRotationMatrix(rm, null, gravity, geomag)
                if (matrixOk) {
                    reliable = event.accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE
                    SensorManager.getOrientation(rm, orient)
                    emit(orient[0])
                }
                return
            }
            if (ok) {
                SensorManager.getOrientation(rm, orient)
                emit(orient[0])
            }
        }

        private fun emit(azimuthRad: Float) {
            val deg = normalizeDeg(Math.toDegrees(azimuthRad.toDouble()).toFloat())
            val now = System.currentTimeMillis()
            if (!reliable) {
                if (lastSentDeg == lastSentDeg) { lastSentDeg = Float.NaN; onHeading(null, false) }
                return
            }
            var diff = abs(deg - lastSentDeg)
            if (diff > 180f) diff = 360f - diff
            if (now - lastDispatchMs < 90L && diff < 1.5f) return
            lastDispatchMs = now; lastSentDeg = deg
            onHeading(deg, true)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
            if (sensor?.type == Sensor.TYPE_ROTATION_VECTOR || sensor?.type == Sensor.TYPE_MAGNETIC_FIELD) {
                reliable = accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE
                if (!reliable && lastSentDeg == lastSentDeg) { lastSentDeg = Float.NaN; onHeading(null, false) }
            }
        }
    }

    fun start(): Boolean {
        val manager = sm ?: return false
        if (started) return true
        started = true
        lastSentDeg = Float.NaN
        if (rotation != null) {
            val ok = manager.registerListener(listener, rotation, SensorManager.SENSOR_DELAY_UI)
            if (ok) return true
        }
        if (accel != null && magnet != null) {
            val a = manager.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
            val m = manager.registerListener(listener, magnet, SensorManager.SENSOR_DELAY_UI)
            if (a || m) return true
        }
        started = false
        onHeading(null, false)
        return false
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { sm?.unregisterListener(listener) }
        onHeading(null, false)
    }

    companion object {
        /** 校园中心磁偏角（度，东偏为正）；仅影响方向扇形，不影响定位点。 */
        fun campusDeclination(lon: Double, lat: Double): Float {
            if (!lon.isFinite() || !lat.isFinite() || (lon == 0.0 && lat == 0.0)) return 0f
            return runCatching { GeomagneticField(lat.toFloat(), lon.toFloat(), 120f, System.currentTimeMillis()).declination }.getOrDefault(0f)
        }
    }
}
