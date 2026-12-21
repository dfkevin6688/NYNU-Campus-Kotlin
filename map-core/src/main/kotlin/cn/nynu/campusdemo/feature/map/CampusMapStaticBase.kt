package cn.nynu.campusdemo.feature.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round

/**
 * 2.5D 静态底图缓存策略。静态层只包含地面、道路、楼体、侧墙、阴影等昂贵几何；
 * 选中高亮、点位、楼名、路线与定位等动态层始终按当前相机和状态实时绘制。
 */
data class StaticBasePolicy(
    val enabled: Boolean = true,
    /** 四周预绘边距占视口的比例（每边）。 */
    val marginFraction: Float = 0.15f,
    /** 单张静态底图硬上限。 */
    val maxBaseBytes: Long = 20L * 1024 * 1024,
    /** 旧底图 + 构建中新底图 + 简化底图的总硬上限。 */
    val maxTotalBytes: Long = 44L * 1024 * 1024,
    /** 简化（整校区）底图最长边像素。 */
    val coarseMaxDim: Int = 640,
    /** 相机稳定多久后请求新底图（抬手后合并连续请求）。 */
    val debounceMs: Long = 100L,
    /** 手势期间允许的低频重建间隔；0 表示低内存设备不在手势中重建（抬手后仍按 debounceMs 重建）。 */
    val gestureIntervalMs: Long = 100L,
)

/**
 * 按设备内存等级 / 低内存标记 / 屏幕最大边动态选择 2.5D 静态底图预算。
 *
 * 高内存设备初始实验参数：margin 0.30、单图 40MiB、总预算 96MiB、整校粗图 1536px、手势 90–110ms；
 * 低内存设备保守回退到小边距/小单图（并禁用手势内重建），避免内存紧张时与 45° 缓存争抢导致 OOM。
 */
fun deviceStaticBasePolicy(
    memoryClassMb: Int,
    lowRamDevice: Boolean,
    screenMaxDimPx: Int,
): StaticBasePolicy {
    val longEdge = screenMaxDimPx.coerceAtLeast(1)
    return when {
        lowRamDevice || memoryClassMb in 1..127 -> StaticBasePolicy(
            enabled = true, marginFraction = 0.12f,
            maxBaseBytes = 12L * 1024 * 1024, maxTotalBytes = 28L * 1024 * 1024,
            coarseMaxDim = 512, debounceMs = 120L, gestureIntervalMs = 0L,
        )
        memoryClassMb in 128..191 -> StaticBasePolicy(
            enabled = true, marginFraction = 0.20f,
            maxBaseBytes = 22L * 1024 * 1024, maxTotalBytes = 52L * 1024 * 1024,
            coarseMaxDim = if (longEdge <= 2800) 1024 else 896,
            debounceMs = 70L, gestureIntervalMs = 120L,
        )
        memoryClassMb in 192..255 -> StaticBasePolicy(
            enabled = true, marginFraction = 0.26f,
            maxBaseBytes = 32L * 1024 * 1024, maxTotalBytes = 76L * 1024 * 1024,
            coarseMaxDim = if (longEdge <= 2800) 1280 else 1024,
            debounceMs = 60L, gestureIntervalMs = 110L,
        )
        longEdge <= 3200 -> StaticBasePolicy(
            enabled = true, marginFraction = 0.30f,
            maxBaseBytes = 40L * 1024 * 1024, maxTotalBytes = 96L * 1024 * 1024,
            coarseMaxDim = 1536, debounceMs = 50L, gestureIntervalMs = 100L,
        )
        else -> StaticBasePolicy(
            enabled = true, marginFraction = 0.24f,
            maxBaseBytes = 36L * 1024 * 1024, maxTotalBytes = 88L * 1024 * 1024,
            coarseMaxDim = 1280, debounceMs = 55L, gestureIntervalMs = 110L,
        )
    }
}

/**
 * 已完成的底图在环境一致、缩放一致时是否仍覆盖相机 [cam] 的视口（预留 [safetyFraction] 视口的安全边）。
 * 用于手势期间的中间结果复用与"视口接近缓存边界时提前重建"：不满足时才安排新图。
 */
fun staticBaseCovers(
    baseKey: StaticBaseKey,
    baseW: Int,
    baseH: Int,
    cam: MapCamera,
    viewW: Int,
    viewH: Int,
    envKey: StaticBaseKey,
    safetyFraction: Float = 0.04f,
): Boolean {
    if (!baseKey.sameEnvironment(envKey)) return false
    val scale = baseKey.scale
    if (scale <= 0f) return false
    if (kotlin.math.abs(cam.scale - scale) > scale * 0.002f) return false
    val maxDx = (baseW / 2f - viewW / 2f - viewW * safetyFraction) / scale
    val maxDy = (baseH / 2f - viewH / 2f - viewH * safetyFraction) / scale
    if (maxDx < 0f || maxDy < 0f) return false
    return kotlin.math.abs(cam.cx - baseKey.cx) <= maxDx && kotlin.math.abs(cam.cy - baseKey.cy) <= maxDy
}

/**
 * 手势期间缩放中间帧是否仍值得发布：不要求与最新相机完全一致，只要相对当前已显示底图在缩放
 * 比例上明显更接近最新相机，就允许发布复用，避免连续缩放手势中所有在途渲染都因 0.2% 的严格
 * 比例匹配被丢弃、整段手势一直停留在旧比例底图上而发糊。
 * 环境（数据版本/主题/尺寸/密度/边距）必须一致；偏差过大（旧任务落后太多）或仅中心更近时不发布。
 */
fun staticBaseImproves(
    newKey: StaticBaseKey,
    currentKey: StaticBaseKey?,
    cam: MapCamera,
    viewW: Int,
    viewH: Int,
    envKey: StaticBaseKey,
    maxScaleError: Float = 0.45f,
    maxCenterDistance: Float = 2.0f,
): Boolean {
    if (!newKey.sameEnvironment(envKey)) return false
    if (newKey.scale <= 0f || cam.scale <= 0f || viewW <= 0 || viewH <= 0) return false
    val scaleErr = abs(ln(newKey.scale / cam.scale))
    if (!scaleErr.isFinite() || scaleErr > maxScaleError) return false
    val dist = staticBaseViewDistance(newKey, cam, viewW, viewH)
    if (dist > maxCenterDistance) return false
    if (currentKey == null || !currentKey.sameEnvironment(envKey) || currentKey.scale <= 0f) return true
    val curScaleErr = abs(ln(currentKey.scale / cam.scale))
    // 只有比例明显更接近当前相机（误差改善 >0.8%）时才替换已显示底图；
    // 纯平移时中心更近不足以替代“完整覆盖视口”的判定，仍由 covers() 决定，避免快速拖动时频繁换图抖动。
    return scaleErr < curScaleErr - 0.008f
}

/** 底图中心相对当前相机在屏幕坐标中的偏移（单位：视口宽高的比例，越小越贴合视口）。 */
fun staticBaseViewDistance(key: StaticBaseKey, cam: MapCamera, viewW: Int, viewH: Int): Float {
    val dx = (key.cx - cam.cx) * cam.scale / viewW
    val dy = (key.cy - cam.cy) * cam.scale / viewH
    return hypot(dx, dy)
}

data class StaticBaseSize(
    val marginX: Int,
    val marginY: Int,
    val bitmapW: Int,
    val bitmapH: Int,
    val bytes: Long,
)

data class StaticBaseKey(
    val dataVersion: String,
    val palette: MapPalette,
    val viewW: Int,
    val viewH: Int,
    val density: Float,
    val cx: Float,
    val cy: Float,
    val scale: Float,
    val marginX: Int,
    val marginY: Int,
) {
    fun sameEnvironment(other: StaticBaseKey): Boolean =
        dataVersion == other.dataVersion && palette == other.palette &&
            viewW == other.viewW && viewH == other.viewH && density == other.density &&
            marginX == other.marginX && marginY == other.marginY
}

class StaticBaseImage(
    val image: ImageBitmap,
    val bitmap: Bitmap,
    val key: StaticBaseKey,
    val marginX: Int,
    val marginY: Int,
) {
    val cam: MapCamera = MapCamera(key.cx, key.cy, key.scale)
    val bitmapW: Int get() = bitmap.width
    val bitmapH: Int get() = bitmap.height

    /** 与当前运行环境（数据版本、主题、尺寸、密度）一致时才可复用。 */
    fun matches(dataVersion: String, palette: MapPalette, viewW: Int, viewH: Int, density: Float): Boolean =
        key.dataVersion == dataVersion && key.palette == palette &&
            key.viewW == viewW && key.viewH == viewH && key.density == density
}

class CoarseBaseImage(
    val image: ImageBitmap,
    val bitmap: Bitmap,
    val bounds: MapBounds,
    val palette: MapPalette,
    val dataVersion: String,
)

class StaticBaseRequest(
    val dataVersion: String,
    val palette: MapPalette,
    val viewW: Int,
    val viewH: Int,
    val density: Float,
    val cam: MapCamera,
    val coarseBounds: MapBounds,
    val outdoor: OutdoorMap,
)

/** 简化底图按整校区范围等比缩放，用于静态底图尚未覆盖的区域兜底。 */
fun coarseBitmapSize(bounds: MapBounds, maxDim: Int = 640): IntArray? {
    if (!bounds.isValid || bounds.width <= 0f || bounds.height <= 0f || maxDim <= 0) return null
    val aspect = bounds.width / bounds.height
    if (!aspect.isFinite() || aspect <= 0f) return null
    return if (aspect >= 1f) {
        intArrayOf(maxDim, ceil(maxDim / aspect).toInt().coerceIn(16, maxDim))
    } else {
        intArrayOf(ceil(maxDim * aspect).toInt().coerceIn(16, maxDim), maxDim)
    }
}

/** 计算带外扩边距的位图尺寸；超出硬预算时逐步收缩边距，必要时返回 null 走回退路径。 */
fun staticBaseSize(viewW: Int, viewH: Int, policy: StaticBasePolicy, coarseBytes: Long = 0L): StaticBaseSize? {
    if (!policy.enabled || viewW <= 0 || viewH <= 0) return null
    val viewBytes = viewW.toLong() * viewH * 4L
    val allowed = minOf(policy.maxBaseBytes, ((policy.maxTotalBytes - coarseBytes).coerceAtLeast(0L)) / 2L)
    if (viewBytes > allowed) return null
    var marginX = ceil(viewW * policy.marginFraction).toInt().coerceAtLeast(0)
    var marginY = ceil(viewH * policy.marginFraction).toInt().coerceAtLeast(0)
    while (true) {
        val w = viewW + 2 * marginX
        val h = viewH + 2 * marginY
        val bytes = w.toLong() * h * 4L
        if (bytes <= allowed) return StaticBaseSize(marginX, marginY, w, h, bytes)
        if (marginX == 0 && marginY == 0) return null
        marginX = marginX * 9 / 10
        marginY = marginY * 9 / 10
    }
}

data class StaticDstRect(val x: Float, val y: Float, val width: Float, val height: Float)

/**
 * 静态底图（按 [baseCam] 与像素尺寸 [bitmapW]×[bitmapH] 渲染）在当前相机 [cam] 下的屏幕落点。
 * 平移按相机中心在屏幕的投影差，缩放比例为当前 scale / 缓存 scale；世界坐标与位图像素的
 * 映射严格一致，因此双指缩放焦点不会漂移。
 */
fun staticBaseDstRect(
    cam: MapCamera, baseCam: MapCamera, bitmapW: Int, bitmapH: Int, viewW: Float, viewH: Float,
): StaticDstRect {
    val ratio = if (baseCam.scale > 0f) cam.scale / baseCam.scale else 1f
    val width = bitmapW * ratio
    val height = bitmapH * ratio
    val x = viewW / 2f + (baseCam.cx - cam.cx) * cam.scale - width / 2f
    val y = viewH / 2f - (baseCam.cy - cam.cy) * cam.scale - height / 2f
    return StaticDstRect(x, y, width, height)
}

fun coarseBaseDstRect(cam: MapCamera, bounds: MapBounds, viewW: Float, viewH: Float): StaticDstRect =
    StaticDstRect(
        x = viewW / 2f + (bounds.minX - cam.cx) * cam.scale,
        y = viewH / 2f - (bounds.maxY - cam.cy) * cam.scale,
        width = bounds.width * cam.scale,
        height = bounds.height * cam.scale,
    )

/**
 * 2.5D 静态底图缓存：调度逻辑委托给 [StaticBaseScheduler]（单后台任务、立即意图失效、
 * 发布前校验环境/代次/生命周期），本类只负责 Android 位图适配、独立几何缓存与 Compose 状态。
 *
 * 几何线程安全：后台渲染不在 UI 的 [OutdoorRenderCache] 上调用 asAndroidPath()；缓存按
 * (OutdoorMap 实例, dataVersion) 在后台线程单独构建并复用专属 [OutdoorRenderCache]，与 UI 的
 * 高亮/冷启动回退路径完全分离；切换数据版本或 trim/release 时丢弃引用（不每帧重建）。
 */
class StaticBaseCache(
    private val scope: CoroutineScope,
    val policy: StaticBasePolicy = StaticBasePolicy(),
    private val perf: (String) -> Unit = {},
) {
    /** 底图/简化底图更新时递增，Canvas 在绘制阶段读取它以触发重绘。 */
    var version by mutableStateOf(0)
        private set
    /** 清理（切模式/低内存）时递增，供请求侧识别并跳过本次重建。 */
    var trimTick by mutableStateOf(0)
        private set
    var base: StaticBaseImage? = null
        private set
    var coarse: CoarseBaseImage? = null
        private set

    @Volatile
    private var released = false
    private val geometryLock = Any()
    private var renderOutdoor: OutdoorMap? = null
    private var renderDataVersion: String? = null
    private var renderGeometry: OutdoorRenderCache? = null

    private val driver = object : StaticBaseRenderDriver<Bitmap, Bitmap> {
        override fun coarseMatches(entry: StaticBaseCoarseEntry<Bitmap>, work: StaticBaseWork): Boolean =
            entry.dataVersion == work.request.dataVersion && entry.palette == work.request.palette &&
                entry.bounds == work.coarseBounds &&
                (work.coarseDims == null || entry.dims.contentEquals(work.coarseDims))

        override suspend fun renderCoarse(work: StaticBaseWork, cancelled: () -> Boolean): Bitmap? =
            withContext(Dispatchers.Default) {
                val render = geometryFor(work.request, cancelled) ?: return@withContext null
                val dims = work.coarseDims ?: return@withContext null
                renderCoarseBase(work.request, render, work.coarseBounds, dims, cancelled)
            }

        override suspend fun renderBase(work: StaticBaseWork, cancelled: () -> Boolean): Bitmap? =
            withContext(Dispatchers.Default) {
                val render = geometryFor(work.request, cancelled) ?: return@withContext null
                renderStaticBase(work.request, render, work.key, work.size, cancelled)
            }

        override fun onGeometryReleased() = clearGeometry()
    }

    private val scheduler = StaticBaseScheduler<Bitmap, Bitmap>(
        scope = scope,
        policy = policy,
        driver = driver,
        clock = { android.os.SystemClock.elapsedRealtime() },
        onChanged = { syncImagesFromScheduler() },
        onPerf = perf,
    )

    /** 立即记录最新相机/环境意图并失效不匹配的待发布任务（不启动绘制）。 */
    fun observe(req: StaticBaseRequest) = scheduler.observe(req)

    /** 相机稳定防抖后安排构建；同目标不重复工作，底图已命中时不构建。 */
    fun request(req: StaticBaseRequest) = scheduler.request(req)

    /** 手势期间低频请求（约 80–120ms）：只保留最新意图，允许覆盖当前视口的中间结果被复用。 */
    fun requestGesture(req: StaticBaseRequest) = scheduler.requestGesture(req)

    /** 释放底图与任务（切模式、退出页面、低内存）；不主动回收仍被 UI 引用的位图。 */
    fun trim() {
        if (released) return
        scheduler.trim()
        trimTick++
    }

    fun release() {
        if (released) return
        released = true
        scheduler.release()
    }

    private fun syncImagesFromScheduler() {
        val b = scheduler.baseEntry
        val oldBase = base
        base = when {
            b == null -> null
            oldBase != null && oldBase.bitmap === b.payload && oldBase.key == b.key -> oldBase
            else -> StaticBaseImage(b.payload.asImageBitmap(), b.payload, b.key, b.size.marginX, b.size.marginY)
        }
        val c = scheduler.coarseEntry
        val oldCoarse = coarse
        coarse = when {
            c == null -> null
            oldCoarse != null && oldCoarse.bitmap === c.payload && oldCoarse.bounds == c.bounds &&
                oldCoarse.palette == c.palette && oldCoarse.dataVersion == c.dataVersion -> oldCoarse
            else -> CoarseBaseImage(c.payload.asImageBitmap(), c.payload, c.bounds, c.palette, c.dataVersion)
        }
        version++
    }

    private fun geometryFor(req: StaticBaseRequest, cancelled: () -> Boolean): OutdoorRenderCache? {
        synchronized(geometryLock) {
            val existing = renderGeometry
            if (existing != null && renderOutdoor === req.outdoor && renderDataVersion == req.dataVersion) {
                return existing
            }
        }
        if (cancelled() || released) return null
        val started = android.os.SystemClock.elapsedRealtime()
        val created = OutdoorRenderCache(req.outdoor)
        val elapsed = android.os.SystemClock.elapsedRealtime() - started
        synchronized(geometryLock) {
            if (cancelled() || released) return null
            renderOutdoor = req.outdoor
            renderDataVersion = req.dataVersion
            renderGeometry = created
        }
        perf("geomMs=$elapsed buildings=${req.outdoor.buildings.size} roads=${req.outdoor.roads.size} " +
            "dataVersion=${req.dataVersion}")
        return created
    }

    private fun clearGeometry() {
        synchronized(geometryLock) {
            renderGeometry = null
            renderOutdoor = null
            renderDataVersion = null
        }
    }
}

private fun renderStaticBase(
    req: StaticBaseRequest,
    render: OutdoorRenderCache,
    key: StaticBaseKey,
    size: StaticBaseSize,
    cancelled: () -> Boolean,
): Bitmap? = renderStaticScene(
    req, render, MapCamera(key.cx, key.cy, key.scale), req.density, size.bitmapW, size.bitmapH, cancelled,
)

private fun renderCoarseBase(
    req: StaticBaseRequest,
    render: OutdoorRenderCache,
    bounds: MapBounds,
    dims: IntArray,
    cancelled: () -> Boolean,
): Bitmap? {
    if (!bounds.isValid || bounds.width <= 0f || bounds.height <= 0f) return null
    val scale = minOf(dims[0] / bounds.width, dims[1] / bounds.height)
    if (!scale.isFinite() || scale <= 0f) return null
    val cam = MapCamera(bounds.centerX, bounds.centerY, scale)
    return renderStaticScene(req, render, cam, req.density, dims[0], dims[1], cancelled)
}

/**
 * 只绘制静态底层（地面、道路、楼体、侧墙、阴影），顺序与 [drawOutdoorScene] 完全一致；
 * 选中高亮由动态层按当前状态叠加。可在后台线程运行：只读取不可变几何缓存与值类型配色。
 */
private fun renderStaticScene(
    req: StaticBaseRequest,
    render: OutdoorRenderCache,
    cam: MapCamera,
    density: Float,
    bitmapW: Int,
    bitmapH: Int,
    cancelled: () -> Boolean,
): Bitmap? {
    val palette = req.palette
    if (cancelled() || bitmapW <= 0 || bitmapH <= 0) return null
    val bitmap = try {
        Bitmap.createBitmap(bitmapW, bitmapH, Bitmap.Config.ARGB_8888)
    } catch (_: OutOfMemoryError) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    val canvas = Canvas(bitmap)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    fun fillPath(path: Path, color: Color) {
        fill.color = color.toArgb()
        canvas.drawPath(path.asAndroidPath(), fill)
    }
    fun strokePath(path: Path, color: Color, width: Float) {
        stroke.color = color.toArgb()
        stroke.strokeWidth = width
        canvas.drawPath(path.asAndroidPath(), stroke)
    }
    canvas.drawColor(palette.land.toArgb())
    canvas.save()
    canvas.translate(bitmapW / 2f, bitmapH / 2f)
    canvas.scale(cam.scale, -cam.scale)
    canvas.translate(-cam.cx, -cam.cy)
    // 与前台绘制相同的四分之一倍频量化，保证静态层与动态层描边观感一致。
    val strokeScale = 2.0.pow(round(log2(cam.scale.toDouble()) * 4.0) / 4.0).toFloat()
    val hair = density / strokeScale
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
    val visible = MapCameraMath.visibleBounds(cam, bitmapW.toFloat(), bitmapH.toFloat())
    // 区域级 LOD（2.5D 静态底图离屏缓存）：低倍率全景下对专家公寓住宅片区省略侧墙挤出，
    // 保留屋顶、阴影与细描边以维持完整建筑轮廓和整体明暗一致，避免出现突兀的浅色块/分界线；
    // 高倍率进入片区（或搜索/定位/导航/选中该片区）后恢复完整挤出与细节。
    // 复用后台专属 OutdoorRenderCache 中已缓存的片区结果，不在每次渲染时重新扫描全部楼栋。
    val region = render.expertApartment
    val lodActive = residentialLodActive(cam, req.viewW.toFloat(), req.viewH.toFloat(), region.bounds)
    val simplifiedIds = if (lodActive) region.buildingIds else emptySet()
    for (i in render.extrudeBounds.indices) {
        if ((i and 7) == 0 && cancelled()) return null
        if (!render.extrudeBounds[i].intersects(visible)) continue
        fillPath(render.shadowPaths[i], palette.buildingShadow)
    }
    var counter = 0
    for (index in render.buildingOrder) {
        if ((counter++ and 7) == 0 && cancelled()) return null
        if (!render.extrudeBounds[index].intersects(visible)) continue
        val simplified = req.outdoor.buildings[index].id in simplifiedIds
        if (!simplified && !render.wallPaths[index].isEmpty) fillPath(render.wallPaths[index], palette.buildingSide)
        fillPath(render.roofPaths[index], palette.building)
        strokePath(render.roofPaths[index], palette.buildingEdge, 0.9f * hair)
    }
    canvas.restore()
    return bitmap
}
