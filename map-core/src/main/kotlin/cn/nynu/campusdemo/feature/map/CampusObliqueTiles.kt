package cn.nynu.campusdemo.feature.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.content.ComponentCallbacks2
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * 45° 斜视底图（官方公开栅格瓦片，固定视角）的离线包读取。
 * 基础包 z14–z19（WebP）优先读取已安装的在线分发基础地图（`files/campus-map/base/current.json`
 * 指向的 `campus-map/oblique`）；仅开发构建无安装包时回退 `assets/campus-map/oblique`。
 * 高清扩展包 z20（zip，约 11.6MB）不随 APK 或 assets 分发，用户下载/导入后
 * 保存到 files/campus-map/oblique-hd.zip；损坏或删除后都回退到基础底图。
 */
data class ObliqueTileKey(val z: Int, val x: Int, val y: Int)

data class ObliqueTilePlan(
    val zoom: Int,
    val tileWorldMeters: Float,
    val keys: List<ObliqueTileKey>,
)

class ObliqueZoomGrid(val zoom: Int, val xmin: Int, val xmax: Int, val ymin: Int, val ymax: Int)

/** 已安装高清扩展包的展示信息。 */
data class HdPackInfo(
    val zooms: List<Int>,
    val tileCount: Int,
    val bytes: Long,
    val fileBytes: Long,
)

data class HdImportResult(val ok: Boolean, val message: String)

const val MAX_HD_PACK_BYTES: Long = 64L * 1024 * 1024
const val HD_MANIFEST_ENTRY = "oblique-hd/manifest.json"

/**
 * 校验高清扩展包 zip：必须含 oblique-hd/manifest.json（schema=1），每个层级的瓦片齐全、
 * 字节数与排序拼接后的 SHA-256 与包内 manifest 一致。通过返回 null，否则返回用户可读的原因。
 * 只读 zip 条目、不做解压落盘，因此不存在路径穿越问题，也便于 JVM 单测。
 */
fun validateHdPackZip(file: File): String? {
    if (!file.isFile) return "找不到文件"
    if (file.length() <= 0L) return "文件为空"
    if (file.length() > MAX_HD_PACK_BYTES) return "文件过大，不是校园地图高清扩展包"
    var zip: ZipFile? = null
    try {
        zip = ZipFile(file)
        val entry = zip.getEntry(HD_MANIFEST_ENTRY) ?: return "不是校园地图高清扩展包（缺少 manifest）"
        val root = JSONObject(zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) })
        if (root.optInt("schema", 0) != 1) return "高清扩展包版本不兼容"
        val zooms = root.optJSONObject("zooms") ?: return "高清扩展包缺少层级信息"
        var tileSum = 0
        var zoomCount = 0
        for (key in zooms.keys()) {
            val z = key.toIntOrNull() ?: continue
            if (z !in 1..24) return "高清扩展包层级无效"
            val o = zooms.optJSONObject(key) ?: continue
            val xmin = o.optInt("xmin", Int.MIN_VALUE); val xmax = o.optInt("xmax", Int.MIN_VALUE)
            val ymin = o.optInt("ymin", Int.MIN_VALUE); val ymax = o.optInt("ymax", Int.MIN_VALUE)
            if (xmin == Int.MIN_VALUE || xmax < xmin || ymin == Int.MIN_VALUE || ymax < ymin) return "高清扩展包网格无效"
            val cols = (xmax - xmin + 1).toLong(); val rows = (ymax - ymin + 1).toLong()
            if (cols * rows > 20000L) return "高清扩展包网格过大"
            val digest = MessageDigest.getInstance("SHA-256")
            var zoomTiles = 0
            var zoomBytes = 0L
            // 瓦片哈希按构建脚本一致的 (x 升序、y 升序) 顺序拼接。
            for (tx in xmin..xmax) for (ty in ymin..ymax) {
                val tile = zip.getEntry("oblique-hd/$z/$tx/$ty.webp") ?: return "高清扩展包缺少瓦片（z$z $tx,$ty）"
                val data = zip.getInputStream(tile).use { it.readBytes() }
                if (data.isEmpty()) return "高清扩展包瓦片为空（z$z $tx,$ty）"
                digest.update(data)
                zoomTiles++; zoomBytes += data.size
            }
            val expectedTiles = o.optInt("tiles", -1)
            if (expectedTiles >= 0 && expectedTiles != zoomTiles) return "高清扩展包校验失败（瓦片数不符）"
            val expectedBytes = o.optLong("webpBytes", -1L)
            if (expectedBytes >= 0 && expectedBytes != zoomBytes) return "高清扩展包校验失败（大小不符）"
            val expectedHash = o.optString("sha256", "")
            if (expectedHash.isNotEmpty() && !expectedHash.equals(digest.digest().toHex(), ignoreCase = true)) {
                return "高清扩展包校验失败（内容损坏）"
            }
            tileSum += zoomTiles
            zoomCount++
        }
        if (zoomCount == 0) return "高清扩展包没有可用层级"
        val totalTiles = root.optInt("tileCount", -1)
        if (totalTiles >= 0 && totalTiles != tileSum) return "高清扩展包校验失败（瓦片数不符）"
        return null
    } catch (_: Exception) {
        return "高清扩展包无法读取或已损坏"
    } finally {
        runCatching { zip?.close() }
    }
}

private fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = digits[v ushr 4]
        out[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(out)
}

/**
 * 校园局部米制坐标（x 向东、y 向北，与校园地图矢量数据同一原点）→ 45° 栅格底图的经纬度坐标。
 * 由本机 GIS 资料里的漫游点成对样本 (lngLat ↔ rasterLngLat) 拟合（中位误差约 15m，用于标注与粗定位）。
 */
class ObliqueGeoref(
    private val offsetLon: Double,
    private val offsetLat: Double,
    private val a: Double,
    private val b: Double,
    private val c: Double,
    private val d: Double,
    private val rasterOriginX: Double,
    private val rasterOriginY: Double,
) {
    private val det: Double = a * d - b * c

    /** 栅格局部米制（WebMercator 米）→ 地面米的比例；修正屋面轮廓直接按栅格距离量测时使用。 */
    val groundMetersPerRasterMeter: Float get() = kotlin.math.cos(Math.toRadians(offsetLat)).toFloat()

    fun toRasterLngLat(east: Float, north: Float): DoubleArray {
        val e = east.toDouble(); val n = north.toDouble()
        return doubleArrayOf(offsetLon + a * e + b * n, offsetLat + c * e + d * n)
    }

    /** 矢量世界坐标 → 栅格底图局部米制坐标（减去内容中心，避免大数 Float 精度丢失导致瓦片缝隙/抖动）。 */
    fun toRasterMeters(east: Float, north: Float): FloatArray {
        val ll = toRasterLngLat(east, north)
        return floatArrayOf((mercatorX(ll[0]) - rasterOriginX).toFloat(), (mercatorY(ll[1]) - rasterOriginY).toFloat())
    }

    /** 栅格经纬度（官方公共点 rasterLngLatString）→ 斜图局部米制坐标。 */
    fun rasterLngLatToMeters(lon: Double, lat: Double): FloatArray =
        floatArrayOf((mercatorX(lon) - rasterOriginX).toFloat(), (mercatorY(lat) - rasterOriginY).toFloat())

    fun rasterMetersToVector(rx: Float, ry: Float): FloatArray {
        val lon = Math.toDegrees((rx + rasterOriginX) / MERCATOR_R)
        val lat = Math.toDegrees(2.0 * atan(exp((ry + rasterOriginY) / MERCATOR_R)) - PI / 2.0)
        val u = lon - offsetLon; val v = lat - offsetLat
        val e = (d * u - b * v) / det
        val n = (-c * u + a * v) / det
        return floatArrayOf(e.toFloat(), n.toFloat())
    }

    /** 把矢量世界里的一个矩形范围映射为栅格底图坐标里的外包矩形（用于相机适配）。 */
    fun boundsToRaster(bounds: MapBounds): MapBounds {
        if (!bounds.isValid) return bounds
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for ((x, y) in arrayOf(bounds.minX to bounds.minY, bounds.maxX to bounds.minY,
            bounds.maxX to bounds.maxY, bounds.minX to bounds.maxY)) {
            val p = toRasterMeters(x, y)
            if (p[0] < minX) minX = p[0]; if (p[0] > maxX) maxX = p[0]
            if (p[1] < minY) minY = p[1]; if (p[1] > maxY) maxY = p[1]
        }
        return MapBounds(minX, minY, maxX, maxY)
    }

    companion object {
        const val MERCATOR_R = 6378137.0
        const val MERCATOR_HALF_WORLD = Math.PI * MERCATOR_R

        fun mercatorX(lon: Double): Double = Math.toRadians(lon) * MERCATOR_R
        fun mercatorY(lat: Double): Double = MERCATOR_R * ln(tan(PI / 4.0 + Math.toRadians(lat) / 2.0))

        fun parse(obj: JSONObject?, originX: Double, originY: Double): ObliqueGeoref? {
            obj ?: return null
            val offset = obj.optJSONArray("offset") ?: return null
            val matrix = obj.optJSONArray("matrix") ?: return null
            if (offset.length() < 2 || matrix.length() < 4) return null
            val lon = offset.optDouble(0, Double.NaN)
            val lat = offset.optDouble(1, Double.NaN)
            val a = matrix.optDouble(0, Double.NaN); val b = matrix.optDouble(1, Double.NaN)
            val c = matrix.optDouble(2, Double.NaN); val d = matrix.optDouble(3, Double.NaN)
            if (!lon.isFinite() || !lat.isFinite() || !a.isFinite() || !b.isFinite() || !c.isFinite() || !d.isFinite()) return null
            if (kotlin.math.abs(a * d - b * c) < 1e-18) return null
            return ObliqueGeoref(lon, lat, a, b, c, d, originX, originY)
        }
    }
}

/** 按设备内存等级、低内存标记与当前可用内存估算 45° 瓦片解码缓存预算（字节）。与 2.5D 预算共同封顶总体地图内存。 */
fun obliqueCacheBudgetBytes(context: Context): Long {
    val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
    val mc = am?.memoryClass ?: 128
    val low = am?.isLowRamDevice == true
    val tier = when {
        low || mc < 128 -> 16L
        mc < 192 -> 32L
        mc < 256 -> 48L
        mc < 384 -> 72L
        else -> 96L
    } * 1024 * 1024
    // 结合系统当前可用内存动态收缩：可用内存紧张时主动降一档，避免与 2.5D 静态底图/系统争抢。
    val info = android.app.ActivityManager.MemoryInfo()
    val avail = runCatching {
        am?.getMemoryInfo(info)
        if (info.totalMem > 0L) info.availMem else Long.MAX_VALUE
    }.getOrDefault(Long.MAX_VALUE)
    val scaled = when {
        info.lowMemory -> tier / 2
        avail < 512L * 1024 * 1024 -> tier * 3 / 4
        else -> tier
    }
    return scaled.coerceAtLeast(12L * 1024 * 1024)
}

/** 单帧绘制使用的稳定瓦片快照：避免同帧多次读取缓存期间被 LRU 并发淘汰造成半屏缺失。 */
class ObliqueFrameSnapshot internal constructor(
    private val tiles: Map<ObliqueTileKey, ImageBitmap>,
    private val zooms: List<Int>,
    private val grids: Map<Int, ObliqueZoomGrid>,
) {
    fun get(key: ObliqueTileKey): ImageBitmap? = tiles[key]
    val entries: List<Pair<ObliqueTileKey, ImageBitmap>> =
        tiles.entries.map { it.key to it.value }

    fun fallback(key: ObliqueTileKey): Pair<ObliqueTileKey, ImageBitmap>? {
        var z = key.z - 1
        val minZ = zooms.firstOrNull() ?: return null
        while (z >= minZ) {
            val shift = key.z - z
            val px = key.x shr shift
            val py = key.y shr shift
            val grid = grids[z]
            if (grid != null && px in grid.xmin..grid.xmax && py in grid.ymin..grid.ymax) {
                val parent = ObliqueTileKey(z, px, py)
                tiles[parent]?.let { return parent to it }
            }
            z--
        }
        return null
    }
}

/**
 * 按真实解码位图字节计量的线程安全 LRU：
 *  - [protectedKeys] 为当前视口瓦片及其祖先/上一视口瓦片；淘汰时先跳过受保护项，
 *    避免新层级解码把仍作为父级/子级回落来源的旧瓦片挤掉而造成空白帧；
 *  - 受保护工作集本身超过预算时允许临时超出一个预算，但超过硬顶（1.75x）仍按最旧顺序淘汰防 OOM。
 */
private class ObliqueTileCache(budgetBytes: Long) {
    private val lock = Any()
    private val map = LinkedHashMap<ObliqueTileKey, ImageBitmap>(64, 0.75f, true)
    private var bytes = 0L
    private var peak = 0L
    private var evicted = 0L
    private var mutations = 0L
    private var maxBytes = budgetBytes.coerceAtLeast(1L)

    @Volatile
    var protectedKeys: Set<ObliqueTileKey> = emptySet()

    fun sizeBytes(): Long = synchronized(lock) { bytes }
    fun entryCount(): Int = synchronized(lock) { map.size }
    fun peakBytes(): Long = synchronized(lock) { peak }
    fun evictionCount(): Long = synchronized(lock) { evicted }
    fun mutation(): Long = synchronized(lock) { mutations }
    fun contains(key: ObliqueTileKey): Boolean = synchronized(lock) { map.containsKey(key) }
    fun peek(key: ObliqueTileKey): ImageBitmap? = synchronized(lock) { map[key] }

    fun put(key: ObliqueTileKey, value: ImageBitmap) {
        synchronized(lock) {
            val old = map.remove(key)
            if (old != null) bytes -= sizeOf(old)
            map[key] = value
            bytes += sizeOf(value)
            if (bytes > peak) peak = bytes
            mutations++
            if (bytes > maxBytes) {
                evictUnprotectedLocked()
                val hardCap = maxBytes + maxBytes * 3 / 4
                if (bytes > hardCap) evictOldestLocked(hardCap)
            }
        }
    }

    fun remove(key: ObliqueTileKey): ImageBitmap? = synchronized(lock) {
        val old = map.remove(key)
        if (old != null) {
            bytes -= sizeOf(old)
            mutations++
        }
        old
    }

    fun removeKeys(keys: Set<ObliqueTileKey>): Int {
        if (keys.isEmpty()) return 0
        var removed = 0
        synchronized(lock) {
            for (key in keys) {
                val old = map.remove(key) ?: continue
                bytes -= sizeOf(old)
                removed++
            }
            if (removed > 0) mutations++
        }
        return removed
    }

    /** 仅收缩到 [targetBytes]（不永久降低缓存上限，切回 45° 后可重新增长回完整预算）。返回移除的瓦片数。 */
    fun trimTo(targetBytes: Long): Int {
        synchronized(lock) {
            val target = targetBytes.coerceIn(0L, maxBytes)
            if (bytes <= target) return 0
            val before = map.size
            evictOldestLocked(target)
            if (map.size != before) mutations++
            return before - map.size
        }
    }

    fun clear(): Int = synchronized(lock) {
        val n = map.size
        map.clear()
        bytes = 0
        if (n > 0) mutations++
        n
    }

    fun entriesSnapshot(): List<Pair<ObliqueTileKey, ImageBitmap>> = synchronized(lock) {
        ArrayList<Pair<ObliqueTileKey, ImageBitmap>>(map.size).also { out ->
            for ((k, v) in map) out.add(k to v)
        }
    }

    /** 第一轮跳过受保护瓦片；仅当仍超预算且受保护集合本身过大时，按最旧顺序淘汰到硬顶。 */
    private fun evictUnprotectedLocked() {
        val prot = protectedKeys
        if (bytes <= maxBytes) return
        val it = map.entries.iterator()
        while (it.hasNext() && bytes > maxBytes) {
            val e = it.next()
            if (e.key in prot) continue
            bytes -= sizeOf(e.value)
            it.remove()
            evicted++
        }
    }

    private fun evictOldestLocked(target: Long) {
        val it = map.entries.iterator()
        while (it.hasNext() && bytes > target) {
            val e = it.next()
            bytes -= sizeOf(e.value)
            it.remove()
            evicted++
        }
    }

    private fun sizeOf(value: ImageBitmap): Long {
        val allocated = runCatching { value.asAndroidBitmap().allocationByteCount.toLong() }.getOrDefault(0L)
        return if (allocated > 0L) allocated else value.width.toLong() * value.height * 4L
    }
}

class ObliqueTileLoader(context: Context, private val baseVersion: String? = null) {
    private val app = context.applicationContext
    private val baseStore = BaseMapStore(app.filesDir)
    // 已安装基础地图的 campus-map/oblique 目录；null 表示未安装（开发构建回退 assets）。
    @Volatile private var baseObliqueDir: File? = null
    private var baseReaderPin: BaseMapReadPin? = null
    // 高内存设备优先使用 64–96MiB 动态解码字节预算；低内存/可用内存不足自动缩减。缓存按真实位图字节数计量。
    private val cacheBudgetBytes: Long = obliqueCacheBudgetBytes(app)
    val maxCacheBytes: Long get() = cacheBudgetBytes
    private val cache = ObliqueTileCache(cacheBudgetBytes)
    private val hits = AtomicLong()
    private val misses = AtomicLong()
    private val uncoveredFrames = AtomicLong()
    private val uncoveredTiles = AtomicLong()

    // 解析优先级：LOD 父级兜底 > 当前视口中心区目标瓦片 > 视口外圈预取 > 相邻缩放层级预取。
    private val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val baseGrids = HashMap<Int, ObliqueZoomGrid>()
    private val hdGrids = HashMap<Int, ObliqueZoomGrid>()
    private var hdZip: ZipFile? = null
    private var initialized = false
    @Volatile private var available = false

    var georef: ObliqueGeoref? = null
        private set
    var contentBounds: MapBounds? = null
        private set
    var rasterOriginX: Double = 0.0
        private set
    var rasterOriginY: Double = 0.0
        private set
    /** 已安装的高清扩展包信息；null 表示未安装（只用基础底图）。 */
    var hdInfo by mutableStateOf<HdPackInfo?>(null)
        private set
    /** 瓦片缓存版本：每解码一块瓦片 +1，用于触发重绘。 */
    var version by mutableIntStateOf(0)
        private set
    /** 底图包结构版本：导入/删除/关闭高清包时 +1，用于重算瓦片计划与缩放上限。 */
    var packGeneration by mutableIntStateOf(0)
        private set

    val isAvailable: Boolean get() = available
    val hasHdPack: Boolean get() = hdInfo != null

    // ---- 稳定快照缓存（仅瓦片集合变化时重建，手势平移每帧不再复制整张缓存表） ----
    private val snapshotLock = Any()
    private var snapshotCache: ObliqueFrameSnapshot? = null
    private var snapshotMutation = -1L
    private var lastFocusPlan: ObliqueTilePlan? = null

    // ---- 优先级解码队列：4 个固定工作协程按优先级取任务，可取消尚未开始的过期请求 ----
    private class PendingTile(
        val key: ObliqueTileKey,
        val priority: Int,
        val order: Long,
        val prunable: Boolean,
    ) {
        val deferred = CompletableDeferred<ImageBitmap?>()
        var running = false
        @Volatile var cancelled = false
    }

    private val decodeLock = Any()
    private val pendingQueue = PriorityQueue<PendingTile>(
        compareByDescending<PendingTile> { it.priority }.thenBy { it.order },
    )
    private val pendingByKey = HashMap<ObliqueTileKey, PendingTile>()
    private var orderSeq = 0L
    private val wakeup = Channel<Unit>(Channel.UNLIMITED)
    private var workersStarted = false

    suspend fun init(): Boolean = withContext(Dispatchers.IO) {
        if (initialized) return@withContext available
        initialized = true
        // 正式版不内置地图资源：45° 基础底图来自已安装的在线分发基础包（与 CampusMapRepository 同源）；
        // 仅开发构建未安装基础包时才回退 APK assets 里的真实/合成样例。
        val pin = runCatching { baseStore.pinInstalled() }.getOrNull()
        val installedOblique = runCatching {
            pin?.installed?.mapDir?.let { File(it, "oblique") }
        }.getOrNull()?.takeIf { File(it, "manifest.json").isFile }
        if (installedOblique != null) {
            baseReaderPin = pin
        } else {
            runCatching { pin?.close() }
        }
        baseObliqueDir = installedOblique
        val text = runCatching {
            val installedManifest = installedOblique?.let { File(it, "manifest.json") }
            if (installedManifest != null) installedManifest.readText(Charsets.UTF_8)
            else app.assets.open("$ASSET_DIR/manifest.json").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return@withContext false
        runCatching {
            val root = JSONObject(text)
            if (root.optInt("schema", 0) != 1) return@runCatching
            var rawBounds: MapBounds? = null
            root.optJSONArray("contentBounds")?.let { arr ->
                if (arr.length() >= 4) {
                    val b = MapBounds(
                        arr.optDouble(0, Double.NaN).toFloat(), arr.optDouble(1, Double.NaN).toFloat(),
                        arr.optDouble(2, Double.NaN).toFloat(), arr.optDouble(3, Double.NaN).toFloat(),
                    )
                    if (b.isValid) rawBounds = b
                }
            }
            rawBounds?.let { b ->
                rasterOriginX = (b.minX.toDouble() + b.maxX.toDouble()) / 2.0
                rasterOriginY = (b.minY.toDouble() + b.maxY.toDouble()) / 2.0
                contentBounds = MapBounds(
                    (b.minX - rasterOriginX).toFloat(), (b.minY - rasterOriginY).toFloat(),
                    (b.maxX - rasterOriginX).toFloat(), (b.maxY - rasterOriginY).toFloat(),
                )
            }
            georef = ObliqueGeoref.parse(root.optJSONObject("georef"), rasterOriginX, rasterOriginY)
            root.optJSONObject("zooms")?.let { zooms ->
                for (key in zooms.keys()) {
                    val z = key.toIntOrNull() ?: continue
                    val o = zooms.optJSONObject(key) ?: continue
                    baseGrids[z] = ObliqueZoomGrid(
                        z, o.optInt("xmin"), o.optInt("xmax"), o.optInt("ymin"), o.optInt("ymax"),
                    )
                }
            }
            if (baseGrids.isEmpty()) return@runCatching
            available = true
            synchronized(this@ObliqueTileLoader) { openHdZipLocked() }
        }
        available
    }

    private fun hdFile(): File = File(app.filesDir, HD_RELATIVE_PATH)

    /** 在持有 this 锁的前提下关闭并清空已打开的高清包。 */
    private fun closeHdZipLocked() {
        runCatching { hdZip?.close() }
        hdZip = null
        hdGrids.clear()
        hdInfo = null
    }

    /**
     * 读取 files/campus-map/oblique-hd.zip（须持有 this 锁）；坏包/缺包时静默按未安装处理，基础底图仍可用。
     * 高清扩展包依赖基础包版本：安装记录声明的 baseVersion 与当前基础地图不一致时保留 zip 但停用，
     * 直到基础版本重新匹配（由界面明确提示“高清包与当前基础地图不兼容”）。
     */
    private fun openHdZipLocked() {
        closeHdZipLocked()
        val file = hdFile()
        if (!file.isFile) return
        if (baseVersion != null) {
            val record = File(app.filesDir, "campus-map/oblique-hd.installed.json")
            if (record.isFile) {
                val recorded = runCatching {
                    JSONObject(record.readText(Charsets.UTF_8)).optString("baseVersion", "")
                }.getOrDefault("")
                if (recorded.isNotEmpty() && recorded != baseVersion) return
            }
        }
        try {
            val zip = ZipFile(file)
            val entry = zip.getEntry(HD_MANIFEST_ENTRY) ?: run { zip.close(); return }
            val root = JSONObject(zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) })
            if (root.optInt("schema", 0) != 1) { zip.close(); return }
            val zooms = root.optJSONObject("zooms") ?: run { zip.close(); return }
            val grids = HashMap<Int, ObliqueZoomGrid>()
            for (key in zooms.keys()) {
                val z = key.toIntOrNull() ?: continue
                val o = zooms.optJSONObject(key) ?: continue
                if (o.optInt("xmax") < o.optInt("xmin") || o.optInt("ymax") < o.optInt("ymin")) continue
                grids[z] = ObliqueZoomGrid(z, o.optInt("xmin"), o.optInt("xmax"), o.optInt("ymin"), o.optInt("ymax"))
            }
            if (grids.isEmpty()) { zip.close(); return }
            hdZip = zip
            hdGrids.putAll(grids)
            hdInfo = HdPackInfo(
                zooms = grids.keys.sorted(),
                tileCount = root.optInt("tileCount", 0),
                bytes = root.optLong("bytes", 0L),
                fileBytes = file.length(),
            )
        } catch (_: Exception) {
            closeHdZipLocked()
        }
    }

    /**
     * 本机导入高清扩展包：完整校验（见 [validateHdPackZip]）通过后原子替换
     * files/campus-map/oblique-hd.zip 并立即启用；失败时恢复旧包（没有旧包就用基础底图）。
     */
    suspend fun importHdPack(open: () -> InputStream?): HdImportResult {
        val dir = File(app.filesDir, "campus-map")
        val tmp = File(dir, "oblique-hd.tmp")
        val failure = withContext(Dispatchers.IO) {
            dir.mkdirs()
            tmp.delete()
            val input = try { open() } catch (_: Exception) { null } ?: return@withContext "无法读取所选文件"
            try {
                input.use { ins ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            copied += n
                            if (copied > MAX_HD_PACK_BYTES) return@withContext "文件过大，不是校园地图高清扩展包"
                            out.write(buf, 0, n)
                        }
                    }
                }
            } catch (_: Exception) {
                tmp.delete()
                return@withContext "读取所选文件失败"
            }
            validateHdPackZip(tmp)
        }
        if (failure != null) {
            tmp.delete()
            return HdImportResult(false, failure)
        }
        return installValidatedHdTemp(tmp)
    }

    /**
     * 原子安装已经过 [validateHdPackZip] 校验的临时高清包（临时文件须位于 files/campus-map/ 内）。
     * 与 [importHdPack] 共用：旧包先备份，替换或启用失败时恢复旧包并保留基础底图；
     * 成功后清除瓦片缓存并递增 [packGeneration] 让渲染侧刷新缩放上限。
     */
    fun installValidatedHdTemp(tmp: File, lease: MapResourceLease? = null): HdImportResult {
        val target = hdFile()
        val backup = File(File(app.filesDir, "campus-map"), "oblique-hd.bak")
        try {
            synchronized(this) {
                closeHdZipLocked()
                backup.delete()
                val publish: () -> Unit = {
                    if (target.exists() && !target.renameTo(backup)) throw IOException("无法备份旧高清包")
                    if (!tmp.renameTo(target)) {
                        if (backup.exists()) backup.renameTo(target)
                        throw IOException("保存高清包失败")
                    }
                }
                if (lease == null) publish()
                else if (!lease.publishIfActive(publish)) {
                    openHdZipLocked()
                    return HdImportResult(false, "高清包安装任务已失效")
                }
                openHdZipLocked()
                if (hdInfo == null) {
                    target.delete()
                    if (backup.exists()) backup.renameTo(target)
                    openHdZipLocked()
                    throw IOException("高清扩展包校验失败")
                }
                backup.delete()
                cache.clear()
                dropSnapshot()
                packGeneration++
                version++
            }
            return HdImportResult(true, "高清扩展包已启用")
        } catch (e: Exception) {
            tmp.delete()
            return HdImportResult(false, e.message ?: "导入失败，已保留原底图")
        }
    }

    /**
     * 异步生成图层预览用的小尺寸底图：按中心与跨度取当前可用（基础/高清）的 45° 瓦片绘制，
     * 只解码覆盖该小区域的少量瓦片；失败返回 null，由调用方显示占位。
     */
    suspend fun renderThumbnail(
        width: Int, height: Int, centerX: Float, centerY: Float, spanMeters: Float,
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!available || width <= 0 || height <= 0 || spanMeters <= 0f) return@withContext null
        val scale = width / spanMeters
        val plan = plan(MapCamera(centerX, centerY, scale), width.toFloat(), height.toFloat()) ?: return@withContext null
        val bitmap = runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }.getOrNull()
            ?: return@withContext null
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.rgb(219, 231, 237))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
        val half = ObliqueGeoref.MERCATOR_HALF_WORLD
        val ox = synchronized(this@ObliqueTileLoader) { rasterOriginX }
        val oy = synchronized(this@ObliqueTileLoader) { rasterOriginY }
        val tileWorld = plan.tileWorldMeters.toDouble()
        for (key in plan.keys) {
            val tile = request(key)?.asAndroidBitmap() ?: continue
            val left = key.x * tileWorld - half - ox
            val right = left + tileWorld
            val top = half - key.y * tileWorld - oy
            val bottom = top - tileWorld
            val dst = RectF(
                (width / 2f + (left - centerX) * scale).toFloat(),
                (height / 2f - (top - centerY) * scale).toFloat(),
                (width / 2f + (right - centerX) * scale).toFloat(),
                (height / 2f - (bottom - centerY) * scale).toFloat(),
            )
            canvas.drawBitmap(tile, null, dst, paint)
        }
        bitmap
    }

    /** 删除已安装的高清扩展包并回到基础底图；本来就不存在也算成功。 */
    suspend fun removeHdPack(): Boolean {
        val ok = withContext(Dispatchers.IO) {
            runCatching { val f = hdFile(); !f.exists() || f.delete() }.getOrDefault(false)
        }
        if (ok) {
            synchronized(this) {
                closeHdZipLocked()
                cache.clear()
                dropSnapshot()
                packGeneration++
                version++
            }
        }
        return ok
    }

    @Synchronized
    private fun gridOf(zoom: Int): ObliqueZoomGrid? = baseGrids[zoom] ?: hdGrids[zoom]

    @Synchronized
    private fun availableZooms(): List<Int> = (baseGrids.keys + hdGrids.keys).sorted()

    val maxTilePxPerMeter: Float
        get() = synchronized(this) { availableZooms().maxOrNull() }?.let { z ->
            val tileWorld = 2.0 * ObliqueGeoref.MERCATOR_HALF_WORLD / (1L shl z)
            (256.0 / tileWorld).toFloat()
        } ?: 3.3f

    /** 不更新命中统计/访问顺序的查询（用于视口计划与回落检测）。 */
    fun cached(key: ObliqueTileKey): ImageBitmap? = cache.peek(key)

    /** 生成当前帧的稳定缓存快照（仅在瓦片集合变化时重建；一次性读取引用，绘制期间不受淘汰影响）。 */
    fun frameSnapshot(plan: ObliqueTilePlan? = null): ObliqueFrameSnapshot {
        if (plan != null) updateFocus(plan)
        val mut = cache.mutation()
        val cur = snapshotCache
        if (cur != null && snapshotMutation == mut) return cur
        synchronized(snapshotLock) {
            val m = cache.mutation()
            val existing = snapshotCache
            if (existing != null && snapshotMutation == m) return existing
            val (zooms, grids) = synchronized(this) {
                availableZooms() to (HashMap(baseGrids) + hdGrids)
            }
            val tiles = HashMap<ObliqueTileKey, ImageBitmap>(cache.entryCount().coerceAtLeast(16))
            for ((k, v) in cache.entriesSnapshot()) tiles[k] = v
            val snap = ObliqueFrameSnapshot(tiles, zooms, grids)
            snapshotCache = snap
            snapshotMutation = m
            return snap
        }
    }

    /**
     * 记录当前视口计划并保护其瓦片及祖先链（加上上一视口计划），
     * 让新层级解码时的 LRU 淘汰优先清理真正过期的瓦片，保证父子层级可相互补位不露底。
     */
    fun updateFocus(plan: ObliqueTilePlan) {
        if (plan == lastFocusPlan) return
        val minZ = minAvailableZoom()
        val keys = HashSet<ObliqueTileKey>(plan.keys.size * 2)
        fun addPlan(p: ObliqueTilePlan) {
            for (k in p.keys) {
                keys.add(k)
                var z = k.z - 1
                while (z >= minZ) {
                    val shift = k.z - z
                    val px = k.x shr shift
                    val py = k.y shr shift
                    val g = gridOf(z)
                    if (g != null && px in g.xmin..g.xmax && py in g.ymin..g.ymax) {
                        keys.add(ObliqueTileKey(z, px, py))
                    }
                    z--
                }
            }
        }
        addPlan(plan)
        lastFocusPlan?.let { addPlan(it) }
        lastFocusPlan = plan
        cache.protectedKeys = keys
    }

    /** 瓦片在校园局部米制坐标系（与 georef.toRasterMeters 同一原点）中的外包范围。 */
    fun tileWorldBounds(key: ObliqueTileKey): MapBounds {
        val tileWorld = 2.0 * ObliqueGeoref.MERCATOR_HALF_WORLD / (1L shl key.z)
        val half = ObliqueGeoref.MERCATOR_HALF_WORLD
        val (ox, oy) = synchronized(this) { rasterOriginX to rasterOriginY }
        val left = (-half + key.x * tileWorld - ox).toFloat()
        val top = (half - key.y * tileWorld - oy).toFloat()
        val right = (left + tileWorld).toFloat()
        val bottom = (top - tileWorld).toFloat()
        return MapBounds(left, bottom, right, top)
    }

    fun minAvailableZoom(): Int = synchronized(this) { availableZooms().firstOrNull() ?: 1 }

    /** 住宅片区 LOD 使用的低清父级键（优先降低 1–2 级，不低于最低可用层级）。 */
    fun lodAncestorKey(key: ObliqueTileKey, dropLevels: Int): ObliqueTileKey? {
        val minZ = minAvailableZoom()
        var z = (key.z - dropLevels.coerceAtLeast(1)).coerceAtLeast(minZ)
        if (z >= key.z) return null
        while (z < key.z) {
            val shift = key.z - z
            val g = gridOf(z)
            val px = key.x shr shift
            val py = key.y shr shift
            if (g != null && px in g.xmin..g.xmax && py in g.ymin..g.ymax) return ObliqueTileKey(z, px, py)
            z++
        }
        return null
    }

    /**
     * 区域级缓存优先级：优先淘汰住宅片区内的高倍瓦片（非活跃视角/内存回收时），
     * 再收缩到目标字节预算（不永久降低缓存上限）。返回本次移除的瓦片数。
     */
    fun trimResidentialHighZoom(
        regionRaster: MapBounds,
        minZoom: Int = 18,
        targetBytes: Long = cacheBudgetBytes,
    ): Int {
        if (!regionRaster.isValid) return 0
        // 先在缓存锁外计算命中键（tileWorldBounds 需要读取 loader 的栅格原点，避免与包安装的锁顺序相反）。
        val doomed = HashSet<ObliqueTileKey>()
        for ((k, _) in cache.entriesSnapshot()) {
            if (k.z >= minZoom && isObliqueTileWhollyResidential(tileWorldBounds(k), regionRaster)) doomed.add(k)
        }
        val removed = cache.removeKeys(doomed)
        val trimmed = cache.trimTo(targetBytes.coerceIn(0L, cacheBudgetBytes))
        if (removed > 0 || trimmed > 0) {
            dropSnapshot()
            version++
        }
        return removed + trimmed
    }

    /** 非活跃模式（切回 2.5D / 低内存）释放部分瓦片缓存；保留部分热点以加速切回 45°，但保留完整预算上限。 */
    fun trimInactive(keepBytes: Long = cacheBudgetBytes / 4) {
        if (cache.trimTo(keepBytes.coerceIn(0L, cacheBudgetBytes)) > 0) {
            dropSnapshot()
            version++
        }
    }

    /** 系统低内存回调：按等级分档释放瓦片缓存（离屏/后台更积极，回到 45° 后按需重新解码）。 */
    fun onTrimMemory(level: Int) {
        val target = when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> 0L
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> cacheBudgetBytes / 6
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> cacheBudgetBytes / 4
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> cacheBudgetBytes / 3
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> cacheBudgetBytes / 3
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> cacheBudgetBytes / 2
            else -> return
        }
        if (cache.trimTo(target) > 0) {
            dropSnapshot()
            version++
        }
    }

    fun cacheStats(): String =
        "cacheKB=${cache.sizeBytes() / 1024} peakKB=${cache.peakBytes() / 1024} tiles=${cache.entryCount()} " +
            "budgetKB=${cacheBudgetBytes / 1024} hits=${hits.get()} misses=${misses.get()} evict=${cache.evictionCount()} " +
            "uncovFrames=${uncoveredFrames.get()} uncovTiles=${uncoveredTiles.get()}"

    /** 绘制帧统计：本帧缺失且无父级/自身/子级可补位的瓦片数（0 表示整帧有覆盖）。 */
    fun noteUncovered(count: Int) {
        if (count <= 0) return
        uncoveredFrames.incrementAndGet()
        uncoveredTiles.addAndGet(count.toLong())
    }

    /** 丢弃当前稳定快照引用，让 trim/clear 后的位图可被 GC 回收。 */
    private fun dropSnapshot() {
        synchronized(snapshotLock) {
            snapshotCache = null
            snapshotMutation = -1L
        }
    }

    /** 相邻可用缩放层级（优先 zoom+direction，否则取最近的上/下一档）。 */
    fun adjacentZoom(zoom: Int, direction: Int): Int? {
        val zooms = availableZooms()
        val next = zoom + direction
        return when {
            next in zooms -> next
            direction > 0 -> zooms.firstOrNull { it > zoom }
            else -> zooms.lastOrNull { it < zoom }
        }
    }

    /** 某层级 256px 瓦片的屏幕像素/米。 */
    fun pxPerMeter(zoom: Int): Float {
        val tileWorld = 2.0 * ObliqueGeoref.MERCATOR_HALF_WORLD / (1L shl zoom)
        return (256.0 / tileWorld).toFloat()
    }

    /** 相邻缩放层级中心附近的预取键（最多 [limit] 个，按距中心由近到远）。 */
    fun prefetchKeys(plan: ObliqueTilePlan, cam: MapCamera, direction: Int, limit: Int = 4): List<ObliqueTileKey> {
        val zooms = availableZooms()
        val nextZoom = plan.zoom + direction
        val zoom = when {
            nextZoom in zooms -> nextZoom
            direction > 0 -> zooms.firstOrNull { it > plan.zoom } ?: return emptyList()
            else -> zooms.lastOrNull { it < plan.zoom } ?: return emptyList()
        }
        val grid = gridOf(zoom) ?: return emptyList()
        val tileWorld = 2.0 * ObliqueGeoref.MERCATOR_HALF_WORLD / (1L shl zoom)
        val half = ObliqueGeoref.MERCATOR_HALF_WORLD
        val cx = cam.cx.toDouble() + rasterOriginX
        val cy = cam.cy.toDouble() + rasterOriginY
        val tx = kotlin.math.floor((cx + half) / tileWorld).toInt()
        val ty = kotlin.math.floor((half - cy) / tileWorld).toInt()
        val out = ArrayList<ObliqueTileKey>()
        for (ring in 0..2) {
            for (dy in -ring..ring) for (dx in -ring..ring) {
                if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != ring) continue
                val x = tx + dx; val y = ty + dy
                if (x in grid.xmin..grid.xmax && y in grid.ymin..grid.ymax) out.add(ObliqueTileKey(zoom, x, y))
                if (out.size >= limit) return out
            }
        }
        return out
    }

    fun plan(cam: MapCamera, viewW: Float, viewH: Float, overscan: Float = 0f): ObliqueTilePlan? {
        if (!available || cam.scale <= 0f || viewW <= 1f || viewH <= 1f) return null
        val zooms = availableZooms()
        if (zooms.isEmpty()) return null
        val neededPxPerMeter = cam.scale * 0.9f
        var zoom = zooms.last()
        for (z in zooms) {
            val tileWorld = 2.0 * ObliqueGeoref.MERCATOR_HALF_WORLD / (1L shl z)
            val pxPerMeter = 256.0 / tileWorld
            if (pxPerMeter >= neededPxPerMeter) { zoom = z; break }
        }
        val grid = gridOf(zoom) ?: return null
        val tileWorldD = 2.0 * ObliqueGeoref.MERCATOR_HALF_WORLD / (1L shl zoom)
        val expand = 1.0 + overscan.coerceIn(0f, 1.5f).toDouble()
        val halfViewW = viewW.toDouble() * expand / (2.0 * cam.scale)
        val halfViewH = viewH.toDouble() * expand / (2.0 * cam.scale)
        val cx = cam.cx.toDouble() + rasterOriginX
        val cy = cam.cy.toDouble() + rasterOriginY
        val left = cx - halfViewW; val right = cx + halfViewW
        val bottom = cy - halfViewH; val top = cy + halfViewH
        val half = ObliqueGeoref.MERCATOR_HALF_WORLD
        val txMin = maxOf(grid.xmin, floor((left + half) / tileWorldD).toInt())
        val txMax = minOf(grid.xmax, floor((right + half) / tileWorldD).toInt())
        val tyMin = maxOf(grid.ymin, floor((half - top) / tileWorldD).toInt())
        val tyMax = minOf(grid.ymax, floor((half - bottom) / tileWorldD).toInt())
        if (txMin > txMax || tyMin > tyMax) return null
        val keys = ArrayList<ObliqueTileKey>((txMax - txMin + 1) * (tyMax - tyMin + 1))
        for (ty in tyMin..tyMax) for (tx in txMin..txMax) keys.add(ObliqueTileKey(zoom, tx, ty))
        return ObliqueTilePlan(zoom, tileWorldD.toFloat(), keys)
    }

    private fun ensureWorkersLocked() {
        if (workersStarted) return
        workersStarted = true
        repeat(DECODE_WORKERS) {
            decodeScope.launch { decodeWorker() }
        }
    }

    private suspend fun decodeWorker() {
        try {
            while (true) {
                // close() closes the wakeup channel to stop workers; that is a normal shutdown,
                // never an app-fatal uncaught exception on a Dispatchers.IO worker thread.
                try {
                    wakeup.receive()
                } catch (_: ClosedReceiveChannelException) {
                    break
                }
                while (true) {
                    val item = synchronized(decodeLock) {
                        var picked: PendingTile? = null
                        while (pendingQueue.isNotEmpty()) {
                            val p = pendingQueue.poll()!!
                            if (p.cancelled || pendingByKey[p.key] !== p) continue
                            p.running = true
                            picked = p
                            break
                        }
                        picked
                    } ?: break
                    var bitmap: ImageBitmap? = null
                    try {
                        val bytes = readBytes(item.key)
                        if (bytes != null) {
                            bitmap = runCatching {
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                            }.getOrNull()
                            if (bitmap != null && !item.cancelled) {
                                cache.put(item.key, bitmap)
                                version++
                            }
                        }
                    } catch (_: Throwable) {
                        // 读包/解码异常按缺图处理，保留旧层级与父级补位。
                    } finally {
                        val result = if (item.cancelled) null else bitmap
                        synchronized(decodeLock) {
                            if (pendingByKey[item.key] === item) pendingByKey.remove(item.key)
                            item.running = false
                        }
                        item.deferred.complete(result)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 瓦片解码是尽力而为：任何后台异常都不得逃逸并终止整个应用进程。
        }
    }

    /**
     * 将瓦片读取排入优先级队列（不挂起）：缓存命中返回 null；相同键的在途请求会合并。
     * [prunable] 为 true 的视口/预取请求会在 [retainDemand] 时被取消，避免过期层级占满解码线程。
     */
    fun enqueue(
        key: ObliqueTileKey,
        priority: Int = PRIORITY_VISIBLE,
        prunable: Boolean = true,
    ): CompletableDeferred<ImageBitmap?>? {
        cache.peek(key)?.let {
            hits.incrementAndGet()
            return null
        }
        misses.incrementAndGet()
        synchronized(decodeLock) {
            val existing = pendingByKey[key]
            if (existing != null && !existing.cancelled && !existing.deferred.isCompleted) return existing.deferred
            val item = PendingTile(key, priority, orderSeq++, prunable)
            pendingByKey[key] = item
            pendingQueue.add(item)
            ensureWorkersLocked()
            wakeup.trySend(Unit)
            return item.deferred
        }
    }

    suspend fun request(
        key: ObliqueTileKey,
        priority: Int = PRIORITY_VISIBLE,
        prunable: Boolean = false,
    ): ImageBitmap? {
        val deferred = enqueue(key, priority, prunable) ?: return cache.peek(key)
        return deferred.await()
    }

    /** 仅保留 [keep] 中的待解码/在途可裁剪请求，取消其余过期请求（已缓存的不受影响）。 */
    fun retainDemand(keep: Set<ObliqueTileKey>) {
        val cancelled = ArrayList<PendingTile>()
        synchronized(decodeLock) {
            val it = pendingByKey.entries.iterator()
            while (it.hasNext()) {
                val p = it.next().value
                if (!p.prunable || p.key in keep) continue
                p.cancelled = true
                it.remove()
                if (!p.running) pendingQueue.remove(p)
                cancelled.add(p)
            }
        }
        for (p in cancelled) p.deferred.complete(null)
    }

    private fun readBytes(key: ObliqueTileKey): ByteArray? {
        synchronized(this) {
            val zip = hdZip
            if (zip != null && key.z in hdGrids) {
                val entry = zip.getEntry("oblique-hd/${key.z}/${key.x}/${key.y}.webp") ?: return null
                return runCatching { zip.getInputStream(entry).use { it.readBytes() } }.getOrNull()
            }
        }
        val installedDir = baseObliqueDir
        if (installedDir != null) {
            return runCatching {
                File(installedDir, "${key.z}/${key.x}/${key.y}.webp").takeIf { it.isFile }?.readBytes()
            }.getOrNull()
        }
        return try {
            app.assets.open("$ASSET_DIR/${key.z}/${key.x}/${key.y}.webp").use { it.readBytes() }
        } catch (_: IOException) {
            null
        }
    }

    fun close() {
        // 取消/唤醒所有等待者，再停止解码工作协程并释放缓存。
        synchronized(decodeLock) {
            for (p in pendingByKey.values) {
                p.cancelled = true
                p.deferred.complete(null)
            }
            pendingByKey.clear()
            pendingQueue.clear()
            runCatching { wakeup.close() }
        }
        decodeScope.cancel()
        synchronized(this) {
            closeHdZipLocked()
            cache.clear()
        }
        runCatching { baseReaderPin?.close() }
        baseReaderPin = null
        baseObliqueDir = null
        dropSnapshot()
        version++
    }

    companion object {
        const val ASSET_DIR = "campus-map/oblique"
        const val HD_RELATIVE_PATH = "campus-map/oblique-hd.zip"
        const val DECODE_WORKERS = 4
        const val PRIORITY_LOD_ANCESTOR = 240
        const val PRIORITY_VISIBLE = 200
        const val PRIORITY_RING = 100
        const val PRIORITY_PREFETCH = 50
    }
}
