package cn.nynu.campusdemo.feature.map

import android.content.res.AssetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * 读取离线校园地图数据，数据来源按优先级：
 *  1. 应用私有目录 `files/campus-map/base/current.json` 指向的在线分发基础包（正式用户唯一来源，demo 必须为 false）；
 *  2. 仅开发构建（allowDevAssets=true）：显式注入的 assets/campus-map 真实数据；
 *  3. 仅开发构建（allowDevAssets=true）：仓库自带的 assets/campus-map-sample 合成样例（用于开发验证）。
 *
 * 正式 Release 构建 allowDevAssets=false：未下载基础地图时抛出 [MapDataMissingException]，
 * 绝不展示合成虚拟校园、测试楼栋或样例页面。
 * 校验 manifest 中记录的 SHA-256，损坏/被改动时拒绝加载并保留可读的错误原因。
 */
class MapDataMissingException : IOException("尚未下载校园地图")

class CampusMapRepository(
    private val assets: AssetManager,
    filesDir: File? = null,
    private val allowDevAssets: Boolean = true,
) {
    private interface MapSource {
        val id: String
        fun read(name: String): ByteArray
        fun exists(name: String): Boolean
    }

    private inner class AssetSource(private val dir: String) : MapSource {
        override val id: String get() = "assets:$dir"
        override fun read(name: String): ByteArray = assets.open("$dir/$name").use { it.readBytes() }
        override fun exists(name: String): Boolean =
            runCatching { assets.open("$dir/$name").close() }.isSuccess
    }

    private class FileSource(private val root: File, override val id: String) : MapSource {
        override fun read(name: String): ByteArray {
            if (name.contains("..") || name.startsWith("/") || name.contains('\\')) throw IOException("地图数据路径无效")
            val file = File(root, name)
            if (!file.isFile) throw IOException("地图数据文件缺失：$name")
            return file.readBytes()
        }
        override fun exists(name: String): Boolean {
            if (name.contains("..") || name.startsWith("/") || name.contains('\\')) return false
            return File(root, name).isFile
        }
    }

    private val baseStore = filesDir?.let { BaseMapStore(it) }
    private var bundle: CampusMapBundle? = null
    private var source: MapSource? = null
    private var readerPin: BaseMapReadPin? = null
    private var navNetwork: NavNetwork? = null
    private var navLoaded = false

    private val floorCache = object : LinkedHashMap<String, Map<Int, IndoorFloor>>(6, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<Int, IndoorFloor>>?): Boolean = size > 6
    }

    /** 原始室内包缓存（按文件，一包只读取/校验/解析一次；共享包多栋楼复用）。 */
    private val packageCache = object : LinkedHashMap<String, Map<Int, IndoorFloor>>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<Int, IndoorFloor>>?): Boolean = size > 4
    }

    /** 清除已加载的清单与缓存；用于基础地图安装/更新/删除后重新读取数据源。 */
    suspend fun reload() = withContext(Dispatchers.IO) {
        bundle = null
        source = null
        runCatching { readerPin?.close() }
        readerPin = null
        navNetwork = null
        navLoaded = false
        synchronized(floorCache) { floorCache.clear() }
        synchronized(packageCache) { packageCache.clear() }
    }

    /** 当前是否存在可加载的数据源（已安装基础包或开发构建内置数据）。 */
    suspend fun hasDataSource(): Boolean = withContext(Dispatchers.IO) {
        if (baseStore?.installed() != null) return@withContext true
        if (!allowDevAssets) return@withContext false
        AssetSource(REAL_DIR).exists("manifest.json") || AssetSource(SAMPLE_DIR).exists("manifest.json")
    }

    /** 当前基础地图是否来自在线分发（已安装基础包）。 */
    suspend fun usesInstalledBase(): Boolean = withContext(Dispatchers.IO) {
        baseStore?.installed() != null
    }

    private fun openSource(): MapSource? {
        val pin = baseStore?.pinInstalled()
        if (pin != null) {
            val installed = pin.installed
            if (File(installed.mapDir, "manifest.json").isFile) {
                runCatching { readerPin?.close() }
                readerPin = pin
                return FileSource(installed.mapDir, "installed:${installed.version}")
            }
            runCatching { pin.close() }
        }
        if (!allowDevAssets) return null
        val real = AssetSource(REAL_DIR)
        if (real.exists("manifest.json")) return real
        val sample = AssetSource(SAMPLE_DIR)
        if (sample.exists("manifest.json")) return sample
        return null
    }

    suspend fun load(): CampusMapBundle = withContext(Dispatchers.IO) {
        bundle?.let { return@withContext it }
        val src = openSource() ?: throw MapDataMissingException()
        source = src
        val manifest = CampusMapParser.parseManifest(src.read("manifest.json").toString(Charsets.UTF_8))
        // 正式数据来源（在线分发基础包）不接受合成样例包。
        if (src.id.startsWith("installed:") && manifest.demo) throw IOException("地图数据不可用：合成样例不能作为正式校园地图")
        val outdoorText = readVerified(src, "outdoor.json", manifest)
        val outdoor = CampusMapParser.parseOutdoor(outdoorText, manifest)
        if (!outdoor.bounds.isValid) throw IOException("地图数据为空")
        // 公共点位为可选数据：损坏/缺失/校验不符时局部降级为空，不拖垮地图。
        val points = runCatching { CampusPointsParser.parse(readVerified(src, "points.json", manifest)) }.getOrDefault(emptyList())
        // 屋顶锚点只负责显示（可选文件；样例包没有）。损坏/缺校验时不显示锚点，退回普通楼名，不影响点选。
        val roofs = runCatching {
            RoofAnchorsParser.parse(readVerified(src, "roof-anchors.json", manifest))
        }.getOrDefault(emptyList())
        // 方案 D 密集区修正屋面轮廓（可选文件；白名单外楼栋走通用规则）。缺文件/校验失败则整体按 A 基线运行。
        val correctedRoofs = runCatching {
            RoofAnchorsParser.parse(readVerified(src, "roof-corrections.json", manifest))
        }.getOrDefault(emptyList())
        // P1：楼栋别名/官方简介（可选；缺失或校验失败时为空，不影响基础地图与搜索）。
        val extras = runCatching {
            BuildingExtrasParser.parse(readVerified(src, "building-extras.json", manifest))
        }.getOrDefault(emptyMap())
        // P2.5：官方在线全景/航拍场景索引（可选；缺失、损坏时界面无入口，不影响离线地图）。
        val panoramas = if (!PANORAMA_ONLINE_ENABLED) PanoramaCatalog() else runCatching {
            PanoramaParser.parse(readVerified(src, "panorama.json", manifest))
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
            val src = source ?: throw IOException("地图尚未加载")
            val text = readVerified(src, file, manifest)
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
        val src = source ?: return@withContext null
        navNetwork = runCatching {
            NavNetwork.parse(readVerified(src, "navigation-v2.json", m))
        }.getOrNull()
        navNetwork
    }

    /** P4.7 建筑入口白名单（可选文件；缺失/损坏返回空，所有 emergency 候选保持未核实）。 */
    suspend fun loadEntrances(): EntranceRegistry = withContext(Dispatchers.IO) {
        val m = bundle?.manifest ?: return@withContext EntranceRegistry.EMPTY
        val src = source ?: return@withContext EntranceRegistry.EMPTY
        runCatching { EntranceParser.parse(readVerified(src, "entrances-v1.json", m)) }
            .getOrDefault(EntranceRegistry.EMPTY)
    }

    private fun readVerified(src: MapSource, name: String, manifest: CampusMapManifest): String {
        val bytes = try {
            src.read(name)
        } catch (e: IOException) {
            throw IOException("地图数据文件缺失：$name", e)
        }
        val expected = manifest.checksums[name]
        if (expected != null) {
            val actual = sha256(bytes)
            if (!actual.equals(expected, ignoreCase = true)) throw IOException("地图数据校验失败：$name")
        }
        return bytes.toString(Charsets.UTF_8)
    }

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
