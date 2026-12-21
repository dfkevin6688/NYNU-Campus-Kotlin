package cn.nynu.campusdemo.feature.map

import android.content.res.AssetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest

/**
 * 读取离线地图数据：优先 assets/campus-map（显式带入的真实数据），
 * 不存在时回退 assets/campus-map-sample（仓库自带的合成样例）。
 * 校验 manifest 中记录的 SHA-256，损坏/被改动时拒绝加载并保留可读的错误原因。
 */
class CampusMapRepository(private val assets: AssetManager) {
    private var bundle: CampusMapBundle? = null
    private var baseDir: String = REAL_DIR
    private var navNetwork: NavNetwork? = null
    private var navLoaded = false

    private val floorCache = object : LinkedHashMap<String, Map<Int, IndoorFloor>>(6, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<Int, IndoorFloor>>?): Boolean = size > 6
    }

    /** 原始室内包缓存（按文件，一包只读取/校验/解析一次；共享包多栋楼复用）。 */
    private val packageCache = object : LinkedHashMap<String, Map<Int, IndoorFloor>>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<Int, IndoorFloor>>?): Boolean = size > 4
    }

    suspend fun load(): CampusMapBundle = withContext(Dispatchers.IO) {
        bundle?.let { return@withContext it }
        val (dir, manifestText) = readManifestWithFallback()
        baseDir = dir
        val manifest = CampusMapParser.parseManifest(manifestText)
        val outdoorText = readVerified(dir, "outdoor.json", manifest)
        val outdoor = CampusMapParser.parseOutdoor(outdoorText, manifest)
        if (!outdoor.bounds.isValid) throw IOException("地图数据为空")
        // 公共点位为可选数据：损坏/缺失/校验不符时局部降级为空，不拖垮地图。
        val points = runCatching { CampusPointsParser.parse(readVerified(dir, "points.json", manifest)) }.getOrDefault(emptyList())
        // 屋顶锚点只负责显示（可选文件；样例包没有）。损坏/缺校验时不显示锚点，退回普通楼名，不影响点选。
        val roofs = runCatching {
            RoofAnchorsParser.parse(readVerified(dir, "roof-anchors.json", manifest))
        }.getOrDefault(emptyList())
        // 方案 D 密集区修正屋面轮廓（可选文件；白名单外楼栋走通用规则）。缺文件/校验失败则整体按 A 基线运行。
        val correctedRoofs = runCatching {
            RoofAnchorsParser.parse(readVerified(dir, "roof-corrections.json", manifest))
        }.getOrDefault(emptyList())
        // P1：楼栋别名/官方简介（可选；缺失或校验失败时为空，不影响基础地图与搜索）。
        val extras = runCatching {
            BuildingExtrasParser.parse(readVerified(dir, "building-extras.json", manifest))
        }.getOrDefault(emptyMap())
        // P2.5：官方在线全景/航拍场景索引（可选；缺失/损坏时界面无入口，不影响离线地图）。
        val panoramas = if (!PANORAMA_ONLINE_ENABLED) PanoramaCatalog() else runCatching {
            PanoramaParser.parse(readVerified(dir, "panorama.json", manifest))
        }.getOrDefault(PanoramaCatalog())
        val loaded = CampusMapBundle(
            manifest, outdoor, PlaceResolver(manifest, points, outdoor, extras),
            points, roofs, correctedRoofs, extras, panoramas,
        )
        bundle = loaded
        loaded
    }

    /**
     * P3 室内楼层：同一室内文件只读取/校验/解析一次（packageCache），再按楼栋的楼翼/选中翼筛选。
     * - info.wings 为空：整包（共享楼群如实训楼群直接复用同一平面）
     * - wing != null：只取该楼翼房间（空白 buildname 的公共设施各翼共用）
     * - wing == null：取该楼栋声明的全部楼翼 + 公共设施
     */
    suspend fun loadFloors(info: MapBuildingInfo, wing: String? = null): Map<Int, IndoorFloor> = withContext(Dispatchers.IO) {
        val cacheKey = "${info.id}|${wing.orEmpty()}|${info.indoorFile}"
        synchronized(floorCache) { floorCache[cacheKey] }?.let { return@withContext it }
        val file = info.indoorFile
        if (file.isBlank()) throw IOException("该楼暂无室内平面")
        val raw = synchronized(packageCache) { packageCache[file] } ?: run {
            val manifest = bundle?.manifest ?: throw IOException("地图尚未加载")
            val text = readVerified(baseDir, file, manifest)
            val parsed = CampusMapParser.parseIndoor(text)
            if (parsed.isEmpty()) throw IOException("该楼暂无室内平面")
            synchronized(packageCache) { packageCache[file] = parsed }
            parsed
        }
        val floors = filterIndoorFloors(raw, info, wing)
        if (floors.isEmpty()) throw IOException("该楼暂无室内平面")
        synchronized(floorCache) { floorCache[cacheKey] = floors }
        floors
    }

    /**
     * P4.1 离线步行路网（可选、本机生成目录）：entry 缺失/校验失败/格式异常返回 null，
     * 界面禁用导航原型但基础地图不受影响。
     */
    suspend fun loadNavigationNetwork(): NavNetwork? = withContext(Dispatchers.IO) {
        if (navLoaded) return@withContext navNetwork
        navLoaded = true
        val m = bundle?.manifest ?: return@withContext null
        navNetwork = runCatching {
            NavNetwork.parse(readVerified(baseDir, "navigation-v2.json", m))
        }.getOrNull()
        navNetwork
    }

    /** P4.7 建筑入口白名单（可选文件；缺失/损坏返回空，所有 emergency 候选保持未核实）。 */
    suspend fun loadEntrances(): EntranceRegistry = withContext(Dispatchers.IO) {
        val m = bundle?.manifest ?: return@withContext EntranceRegistry.EMPTY
        runCatching { EntranceParser.parse(readVerified(baseDir, "entrances-v1.json", m)) }
            .getOrDefault(EntranceRegistry.EMPTY)
    }

    private fun readManifestWithFallback(): Pair<String, String> {
        val candidates = listOf(REAL_DIR, SAMPLE_DIR)
        var lastError: Throwable? = null
        for (dir in candidates) {
            try {
                return dir to readAsset("$dir/manifest.json")
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw IOException("找不到地图数据文件", lastError)
    }

    private fun readVerified(dir: String, name: String, manifest: CampusMapManifest): String {
        val bytes = readAssetBytes("$dir/$name")
        val expected = manifest.checksums[name]
        if (expected != null) {
            val actual = sha256(bytes)
            if (!actual.equals(expected, ignoreCase = true)) throw IOException("地图数据校验失败：$name")
        }
        return bytes.toString(Charsets.UTF_8)
    }

    private fun readAsset(path: String): String = readAssetBytes(path).toString(Charsets.UTF_8)

    private fun readAssetBytes(path: String): ByteArray = assets.open(path).use { it.readBytes() }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append("%02x".format(b))
        return sb.toString()
    }

    companion object {
        const val REAL_DIR = "campus-map"
        const val SAMPLE_DIR = "campus-map-sample/campus-map"
    }
}

/** P3 室内楼翼/共享包筛选（纯函数，便于单测）：弯曲无 buildname 的公共设施在各翼共用。 */
fun filterIndoorFloors(
    raw: Map<Int, IndoorFloor>, info: MapBuildingInfo, wing: String?,
): Map<Int, IndoorFloor> {
    val allowed: Set<String> = when {
        wing != null -> setOf(wing)
        info.wings.isNotEmpty() -> info.wings.toSet()
        else -> emptySet()
    }
    if (allowed.isEmpty()) return raw
    val out = LinkedHashMap<Int, IndoorFloor>()
    for ((level, floor) in raw.toSortedMap()) {
        // 只保留确有该楼翼房间的楼层；该层的空白楼翼公共设施（走廊/楼梯/卫生间等）随层保留
        if (floor.rooms.none { it.wing in allowed }) continue
        val rooms = floor.rooms.filter { it.wing.isBlank() || it.wing in allowed }
        if (rooms.isEmpty()) continue
        var bounds = MapBounds.EMPTY
        for (r in rooms) bounds = bounds.union(r.shape.bounds)
        out[level] = IndoorFloor(level, floor.label, rooms, floor.elevators, bounds)
    }
    return out
}
