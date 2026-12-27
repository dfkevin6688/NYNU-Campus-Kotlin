package cn.nynu.campusdemo.feature.map

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

const val POINT_MARKER_VISIBLE_WIDTH = 1050f

/** 官方公共点位（86 条）：同时带矢量米制坐标与斜图栅格经纬度，用于图标叠加与点选提示。 */
data class PublicPoint(
    val id: Int,
    val name: String,
    val typeId: String,
    val typeName: String,
    val x: Float,
    val y: Float,
    val rasterLon: Double,
    val rasterLat: Double,
    val location: String,
    val memo: String,
    val brief: String,
    val icon2d: String,
    val icon3d: String,
    val order: Int,
    /** 原始点位是否允许被搜索（AED 等为 false，沿用原始限制）。 */
    val searchable: Boolean = true,
) {
    fun noticeText(): String = buildList {
        val seen = LinkedHashSet<String>()
        for (part in listOf(name, typeName, location, memo, brief.take(48))) {
            val text = part.trim()
            if (text.isNotEmpty() && seen.add(text)) add(text)
        }
    }.joinToString(" · ")
}

object CampusPointsParser {
    fun parse(text: String): List<PublicPoint> {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        if (root.optInt("schema", 0) != 1) return emptyList()
        val types = root.optJSONObject("types")
        val arr = root.optJSONArray("points") ?: return emptyList()
        val out = ArrayList<PublicPoint>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("id", 0)
            val name = o.optString("name").trim()
            if (id <= 0 || name.isEmpty()) continue
            val typeId = o.optString("type")
            val meta = types?.optJSONObject(typeId)
            val lon = o.optDouble("rlon", Double.NaN)
            val lat = o.optDouble("rlat", Double.NaN)
            if (!lon.isFinite() || !lat.isFinite()) continue
            out.add(PublicPoint(
                id = id, name = name, typeId = typeId,
                typeName = meta?.optString("name").orEmpty(),
                x = o.optDouble("x", 0.0).toFloat(), y = o.optDouble("y", 0.0).toFloat(),
                rasterLon = lon, rasterLat = lat,
                location = o.optString("loc"), memo = o.optString("memo"), brief = o.optString("brief"),
                icon2d = meta?.optString("icon2d").orEmpty(), icon3d = meta?.optString("icon3d").orEmpty(),
                order = o.optInt("order", 0),
                searchable = o.optBoolean("search", true),
            ))
        }
        return out
    }
}

/** 公共点官方图标（PNG）缓存：优先读取已安装基础地图的 campus-map/poi；开发构建未安装时回退 assets/campus-map/poi。 */
class PointIconStore(context: Context) {
    private val app = context.applicationContext
    private val baseStore = BaseMapStore(app.filesDir)
    private val cache = HashMap<String, ImageBitmap>()
    var version by mutableIntStateOf(0)
        private set

    suspend fun preload(names: Collection<String>) {
        val missing = names.filter { it.isNotBlank() && !cache.containsKey(it) }.distinct()
        if (missing.isEmpty()) return
        val loaded = withContext(Dispatchers.IO) {
            val pin = runCatching { baseStore.pinInstalled() }.getOrNull()
            try {
                val installedPoiDir = pin?.installed?.mapDir?.let { File(it, "poi") }?.takeIf { it.isDirectory }
                missing.mapNotNull { name ->
                    if (name.contains('/') || name.contains('\\') || name.contains("..")) return@mapNotNull null
                    val bytes = if (installedPoiDir != null) {
                        runCatching { File(installedPoiDir, name).takeIf { it.isFile }?.readBytes() }.getOrNull()
                    } else {
                        runCatching { app.assets.open("campus-map/poi/$name").use { it.readBytes() } }.getOrNull()
                    }
                    bytes?.let { data ->
                        BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap()?.let { name to it }
                    }
                }
            } finally {
                runCatching { pin?.close() }
            }
        }
        if (loaded.isNotEmpty()) {
            loaded.forEach { (name, bmp) -> cache[name] = bmp }
            version++
        }
    }

    fun get(name: String): ImageBitmap? = cache[name]

    fun close() {
        cache.clear()
    }
}

fun pointScreenPosition(
    point: PublicPoint,
    rasterMode: Boolean,
    georef: ObliqueGeoref?,
    cam: MapCamera,
    width: Float,
    height: Float,
): Offset? {
    val pos: FloatArray = if (rasterMode && georef != null) {
        georef.rasterLngLatToMeters(point.rasterLon, point.rasterLat)
    } else {
        if (rasterMode) return null
        floatArrayOf(point.x, point.y)
    }
    return Offset(
        MapCameraMath.screenX(pos[0], cam, width),
        MapCameraMath.screenY(pos[1], cam, height),
    )
}
