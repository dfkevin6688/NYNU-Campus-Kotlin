package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.Offset
import org.json.JSONObject
import kotlin.math.hypot

/**
 * P2.5 官方在线全景/航拍：只保存官方公开作品（720 云）的场景索引与坐标，不打包任何图片/瓦片/媒体。
 *
 * 入口约束：
 *  - 场景必须来自本机生成的 panorama.json（真实数据目录），公开合成样例包没有该文件，因此不显示入口；
 *  - 进入播放器只允许 sceneId（纯数字），URL 由 [officialPanoramaUrl] 用固定 https 官方作品地址拼出，
 *    不接收调用方传入的任何 URL/脚本；
 *  - 目录中不在官方作品配置内的场景 available=false，不显示点位、不出入口；
 *  - 页面为独立 WebView Activity，不加载学校账号、Cookie 或实时位置，不与教务 WebView 混用认证环境。
 */
enum class PanoramaKind(val key: String, val title: String) {
    GROUND("ground", "地面全景"),
    AERIAL("aerial", "航拍全景"),
}

data class PanoramaScene(
    val id: String,
    val kind: PanoramaKind,
    val name: String,
    val aliases: List<String> = emptyList(),
    val location: String = "",
    val x: Float,
    val y: Float,
    val available: Boolean = true,
    val reason: String = "",
    val order: Int = 0,
) {
    val displayName: String get() = name.ifBlank { "全景场景" }
    val searchableText: String get() = (listOf(name, location) + aliases).filter { it.isNotBlank() }.joinToString(" ")
}

data class PanoramaCatalog(
    val scenes: List<PanoramaScene> = emptyList(),
    /** 楼栋 → 主场景 id（只登记可确认对应的白名单楼栋）。 */
    val buildingLinks: Map<Int, String> = emptyMap(),
    val workUrl: String = OFFICIAL_PANORAMA_WORK,
) {
    val availableScenes: List<PanoramaScene> get() = scenes.filter { it.available }
    val groundScenes: List<PanoramaScene> get() = availableScenes.filter { it.kind == PanoramaKind.GROUND }
    val aerialScenes: List<PanoramaScene> get() = availableScenes.filter { it.kind == PanoramaKind.AERIAL }
    val isEmpty: Boolean get() = availableScenes.isEmpty()

    fun sceneById(id: String): PanoramaScene? = availableScenes.firstOrNull { it.id == id }
    fun sceneForBuilding(buildingId: Int): PanoramaScene? = buildingLinks[buildingId]?.let(::sceneById)
    fun visible(showGround: Boolean, showAerial: Boolean): List<PanoramaScene> = availableScenes.filter {
        (it.kind == PanoramaKind.GROUND && showGround) || (it.kind == PanoramaKind.AERIAL && showAerial)
    }
}

const val OFFICIAL_PANORAMA_WORK = "https://www.720yun.com/t/a4vkz77m5fl"

/**
 * 官方在线全景/航拍真实入口总开关：关闭时不加载 panorama.json，界面不显示任何入口与点位
 * （已打包的地图/定位功能不受影响）。当前依据：官方公开作品页可直接访问、无需登录，使用公开链接进入，
 * 未绕过任何访问控制；如权利方后续要求关闭，将此常量改为 false 即可。
 */
const val PANORAMA_ONLINE_ENABLED = true
private val panoramaSceneIdRegex = Regex("^[0-9]{4,20}$")

/** 仅接受纯数字 sceneId，拼固定官方 https 作品地址；任何其他形式返回 null。 */
fun officialPanoramaUrl(sceneId: String?): String? {
    val id = sceneId?.trim().orEmpty()
    if (!panoramaSceneIdRegex.matches(id)) return null
    return "$OFFICIAL_PANORAMA_WORK?scene_id=$id"
}

object PanoramaParser {
    fun parse(text: String): PanoramaCatalog {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return PanoramaCatalog()
        if (root.optInt("schema", 0) != 1 || root.optString("kind") != "nynu-campus-panorama") return PanoramaCatalog()
        val arr = root.optJSONArray("scenes") ?: return PanoramaCatalog()
        val scenes = ArrayList<PanoramaScene>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (!panoramaSceneIdRegex.matches(id) || !seen.add(id)) continue
            val kind = when (o.optString("kind")) {
                PanoramaKind.GROUND.key -> PanoramaKind.GROUND
                PanoramaKind.AERIAL.key -> PanoramaKind.AERIAL
                else -> continue
            }
            val x = o.optDouble("x", Double.NaN).toFloat()
            val y = o.optDouble("y", Double.NaN).toFloat()
            if (!x.isFinite() || !y.isFinite()) continue
            if (x < -5000f || x > 5000f || y < -5000f || y > 5000f) continue
            val aliases = ArrayList<String>()
            o.optJSONArray("aliases")?.let { a ->
                for (k in 0 until a.length()) {
                    val s = a.optString(k).trim()
                    if (s.isNotEmpty() && s !in aliases && s != o.optString("name")) aliases.add(s)
                }
            }
            scenes.add(
                PanoramaScene(
                    id = id,
                    kind = kind,
                    name = o.optString("name").trim(),
                    aliases = aliases,
                    location = o.optString("location").trim(),
                    x = x,
                    y = y,
                    available = o.optBoolean("available", false),
                    reason = o.optString("reason").trim(),
                    order = o.optInt("order", i),
                ),
            )
        }
        val byId = scenes.associateBy { it.id }
        val links = LinkedHashMap<Int, String>()
        root.optJSONArray("buildingLinks")?.let { arr2 ->
            for (i in 0 until arr2.length()) {
                val o = arr2.optJSONObject(i) ?: continue
                val bid = o.optInt("buildingId", 0)
                val sid = o.optString("sceneId").trim()
                val scene = byId[sid] ?: continue
                if (bid > 0 && scene.available && bid !in links) links[bid] = sid
            }
        }
        return PanoramaCatalog(scenes = scenes.sortedWith(compareBy({ if (it.kind == PanoramaKind.GROUND) 0 else 1 }, { it.order }, { it.id })), buildingLinks = links)
    }
}

/** 全景点位：地面点使用 WGS84 投影局部米制；实景栅格下经 georef 转为栅格米制（与定位同链路，不做屋顶抬升）。 */
fun panoramaScreenPosition(
    scene: PanoramaScene,
    rasterMode: Boolean,
    georef: ObliqueGeoref?,
    cam: MapCamera,
    w: Float,
    h: Float,
): Offset {
    val pos = if (rasterMode && georef != null) georef.toRasterMeters(scene.x, scene.y) else floatArrayOf(scene.x, scene.y)
    return Offset(MapCameraMath.screenX(pos[0], cam, w), MapCameraMath.screenY(pos[1], cam, h))
}

/** 本帧实际画出的全景标记（绘制与命中共用同一结果）。 */
data class PlacedPanoramaMarker(
    val scene: PanoramaScene,
    val x: Float,
    val y: Float,
    val radiusPx: Float,
    val selected: Boolean,
)

/**
 * 规划本帧全景标记：选中项优先；同屏密集时按占用半径跳过互相重叠的低优先级标记
 * （避免全图视图铺满 360 圆点；放大后自然分开，列表里始终可选全部点位），
 * 顶部/底部浮层区域与屏幕外的不画、不参与命中。
 */
fun planPanoramaMarkers(
    scenes: List<PanoramaScene>,
    selectedId: String,
    rasterMode: Boolean,
    georef: ObliqueGeoref?,
    cam: MapCamera,
    w: Float,
    h: Float,
    dp: Float,
    avoidTop: Float = 0f,
    avoidBottom: Float = 0f,
): List<PlacedPanoramaMarker> {
    if (scenes.isEmpty()) return emptyList()
    val ordered = scenes.filter { it.available }.sortedWith(
        // 选中优先；其后航拍（仅 7 处）优先占位，避免被密集地面点遮住；再按目录顺序
        compareBy({ if (it.id == selectedId) 0 else 1 }, { if (it.kind == PanoramaKind.AERIAL) 0 else 1 }, { it.order }, { it.id }),
    )
    val placed = ArrayList<PlacedPanoramaMarker>(ordered.size)
    for (s in ordered) {
        val selected = s.id == selectedId
        val pos = panoramaScreenPosition(s, rasterMode, georef, cam, w, h)
        val radius = (if (selected) 12.5f else 9f) * dp
        if (pos.x < -radius || pos.x > w + radius || pos.y < -radius || pos.y > h + radius) continue
        if (pos.y < avoidTop + radius + 2f * dp || pos.y > h - avoidBottom - radius - 2f * dp) continue
        if (!selected) {
            val minGap = radius * 2f + 1.5f * dp
            if (placed.any { kotlin.math.hypot(it.x - pos.x, it.y - pos.y) < minGap }) continue
        }
        placed.add(PlacedPanoramaMarker(s, pos.x, pos.y, radius, selected))
    }
    return placed
}

/** 命中最接近的全景标记：只认本帧计划中实际画出的标记。 */
fun panoramaSceneAtTap(plan: List<PlacedPanoramaMarker>, tap: Offset, extraPx: Float = 0f): PanoramaScene? {
    var best: PanoramaScene? = null
    var bestD = Float.MAX_VALUE
    for (m in plan) {
        val r = m.radiusPx + extraPx
        val dx = m.x - tap.x
        val dy = m.y - tap.y
        val d2 = dx * dx + dy * dy
        if (d2 <= r * r && d2 < bestD) { bestD = d2; best = m.scene }
    }
    return best
}
