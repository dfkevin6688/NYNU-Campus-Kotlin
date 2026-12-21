package cn.nynu.campusdemo.feature.map

/** 搜索命中结果：地点（有室内资料的楼栋/其它楼栋）、教室、校园服务（公共点位）。 */
sealed interface PlaceHit {
    val title: String
    val subtitle: String

    data class BuildingHit(
        val building: MapBuildingInfo,
        override val title: String,
        override val subtitle: String,
    ) : PlaceHit

    /** 没有室内资料、只可定位的普通楼栋（来自 outdoor 全部楼栋）。 */
    data class OutdoorHit(
        val building: OutdoorBuilding,
        override val title: String,
        override val subtitle: String,
    ) : PlaceHit

    data class RoomHit(
        val building: MapBuildingInfo,
        val roomName: String,
        val level: Int,
        override val title: String,
        override val subtitle: String,
        /** P3 稳定房间键（联合标识；旧数据为空）。 */
        val roomKey: String = "",
    ) : PlaceHit

    /** 校园服务：官方公共点位（分类/搜索后选中并聚焦）。 */
    data class PointHit(
        val point: PublicPoint,
        val groupId: String,
        val groupTitle: String,
        override val title: String,
        override val subtitle: String,
    ) : PlaceHit
}

/** 直达解析的四种明确结果（另加“楼匹配但房未收录”）。 */
sealed interface PlaceResolution {
    data class Room(val hit: PlaceHit.RoomHit) : PlaceResolution
    data class Building(val building: MapBuildingInfo) : PlaceResolution
    data class Candidates(val hits: List<PlaceHit>) : PlaceResolution
    data class BuildingWithoutRoom(val building: MapBuildingInfo, val room: String) : PlaceResolution
    data object None : PlaceResolution
}

data class PlaceSearchResult(
    val buildings: List<PlaceHit.BuildingHit> = emptyList(),
    val rooms: List<PlaceHit.RoomHit> = emptyList(),
    val points: List<PlaceHit.PointHit> = emptyList(),
    val otherBuildings: List<PlaceHit.OutdoorHit> = emptyList(),
) {
    val isEmpty: Boolean
        get() = buildings.isEmpty() && rooms.isEmpty() && points.isEmpty() && otherBuildings.isEmpty()
    val total: Int get() = buildings.size + rooms.size + points.size + otherBuildings.size
}

/** 只做本地文本归一化：全半角、大小写、空格与常见括号；不改用户原词。 */
object PlaceText {
    fun normalize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            var c = ch
            if (c in '\uFF01'..'\uFF5E') c = (c.code - 0xFEE0).toChar()
            if (c == '\u3000' || c.isWhitespace()) continue
            when (c) {
                '(', ')', '[', ']', '{', '}', '·', '・', '•', '。', '_', '-', '—', '–' -> {}
                else -> sb.append(c.lowercaseChar())
            }
        }
        return sb.toString()
    }

    fun clean(raw: String): String = raw.trim().replace(Regex("\\s+"), " ")
}

/**
 * 纯 Kotlin 的地点匹配器：搜索页、课程详情直达、空教室入口共用同一套规则。
 * 规则：先认楼名/别名，再认房号；确定楼栋后只在该楼内找；唯一才直达，多条候选交用户选。
 * P1：搜索额外覆盖全部户外楼栋（名称/别名）、公共点位（名称/类型/用途分组/区域/位置）。
 */
class PlaceResolver(
    private val manifest: CampusMapManifest,
    private val points: List<PublicPoint> = emptyList(),
    private val outdoor: OutdoorMap? = null,
    private val extras: Map<Int, BuildingExtra> = emptyMap(),
) {
    private val order: Map<Int, Int> = manifest.buildings.withIndex().associate { it.value.id to it.index }

    /** 有室内资料的楼栋：manifest 名称/别名 + P1 扩展别名。用于直达解析与“有室内资料”搜索。 */
    private val buildingKeys: List<Pair<String, MapBuildingInfo>> = buildList {
        val seen = HashSet<String>()
        for (b in manifest.buildings) {
            val keys = b.searchKeys + extras[b.id]?.aliases.orEmpty()
            for (key in keys) {
                val norm = PlaceText.normalize(key)
                if (norm.isNotEmpty() && seen.add(b.id.toString() + "|" + norm)) add(norm to b)
            }
        }
    }.sortedByDescending { it.first.length }

    /** 同名户外楼栋（如两栋“实训科技大楼”），搜索副标题补地图编号以区分。 */
    private val outdoorDupNames: Set<String> = outdoor?.buildings
        ?.groupingBy { it.name }?.eachCount()?.filter { it.value > 1 }?.keys ?: emptySet()

    /** 没有室内资料的户外楼栋：只参与搜索（OutdoorHit），不参与课程直达。 */
    private val outdoorEntries: List<Pair<List<String>, OutdoorBuilding>> = run {
        val out = outdoor ?: return@run emptyList()
        out.buildings.filter { it.pkg == 0 }.map { b ->
            val keys = LinkedHashSet<String>()
            keys.add(b.name.trim())
            keys.add(b.rawName.trim())
            extras[b.id]?.aliases.orEmpty().forEach { keys.add(it.trim()) }
            val norm = keys.filter { it.isNotEmpty() }.map { PlaceText.normalize(it) }.filter { it.isNotEmpty() }
            norm to b
        }
    }

    private val pointKeys: List<Pair<PublicPoint, List<String>>> = points.filter { PointGroups.indexable(it) }.map { p ->
        val group = PointGroups.groupOf(p.typeId)?.title.orEmpty()
        val zone = PointGroups.zoneOf(p, manifest)
        val loc = p.location.trim()
        val keys = LinkedHashSet<String>()
        fun add(vararg parts: String) {
            val s = parts.filter { it.isNotBlank() }.joinToString("")
            val n = PlaceText.normalize(s)
            if (n.isNotEmpty()) keys.add(n)
        }
        add(p.name); add(p.typeName); add(group); add(zone); add(loc)
        add(zone, p.name); add(zone, p.typeName); add(p.typeName, p.name); add(zone, p.typeName, p.name)
        add(zone, loc)
        p to keys.toList()
    }

    private val normalizedRooms: List<Triple<String, RoomIndexEntry, Int>> = manifest.roomIndex.mapNotNull { row ->
        val norm = PlaceText.normalize(row.name)
        if (norm.isEmpty()) null else Triple(norm, row, order[row.buildingId] ?: Int.MAX_VALUE)
    }

    fun resolve(query: String): PlaceResolution {
        val norm = PlaceText.normalize(query)
        if (norm.isEmpty()) return PlaceResolution.None
        // 1) 楼名 + 房号（张衡楼304 / 逸夫楼南S307 / 张衡教学楼 520）
        val lead = buildingKeys.firstOrNull { norm.length > it.first.length && norm.startsWith(it.first) }
        if (lead != null) {
            val rest = norm.substring(lead.first.length)
            val hits = roomsMatching(rest, lead.second, 8)
            if (hits.size == 1) return PlaceResolution.Room(hits[0])
            if (hits.size > 1) return PlaceResolution.Candidates(hits)
            // 楼名/别名前缀可能只是某栋楼的别称（如“图书馆”是西区图书馆别名，但东区图书馆也含“图书馆”）。
            // 当前楼未收录该教室时，回退到名称/别名同样含该前缀的其它楼栋中查房号；唯一才直达。
            val relatedIds = manifest.buildings.filter { b ->
                b.id != lead.second.id && allKeys(b).any { PlaceText.normalize(it).contains(lead.first) }
            }.map { it.id }.toSet()
            val altHits = if (relatedIds.isEmpty()) emptyList() else roomsMatching(rest, null, 8, onlyIds = relatedIds)
            return when {
                altHits.size == 1 -> PlaceResolution.Room(altHits[0])
                altHits.size > 1 -> PlaceResolution.Candidates(altHits)
                else -> PlaceResolution.BuildingWithoutRoom(lead.second, rest)
            }
        }
        // 2) 楼名/别名恰好匹配
        val exactBuildings = buildingKeys.filter { it.first == norm }.map { it.second }.distinctBy { it.id }
        if (exactBuildings.size == 1) return PlaceResolution.Building(exactBuildings[0])
        if (exactBuildings.size > 1) return PlaceResolution.Candidates(exactBuildings.map(::buildingHit))
        // 3) 房号恰好匹配（如 304：张衡、博睿、东区图书馆）
        val exactRooms = roomsMatching(norm, null, 12, exactOnly = true)
        if (exactRooms.size == 1) return PlaceResolution.Room(exactRooms[0])
        if (exactRooms.size > 1) return PlaceResolution.Candidates(exactRooms)
        // 4) 楼名/别名包含（图书馆 → 西区图书馆、东区图书馆；博睿 → 博睿教学楼）
        val containing = manifest.buildings.filter { b ->
            (b.searchKeys + extras[b.id]?.aliases.orEmpty()).any { PlaceText.normalize(it).contains(norm) }
        }
        if (containing.size == 1) return PlaceResolution.Building(containing[0])
        if (containing.size > 1) return PlaceResolution.Candidates(containing.map(::buildingHit))
        // 5) 房号前缀/包含（至少 2 个字符，结果过多时只给候选）
        if (norm.length >= 2) {
            val fuzzy = roomsMatching(norm, null, 12)
            if (fuzzy.size == 1) return PlaceResolution.Room(fuzzy[0])
            if (fuzzy.size > 1) return PlaceResolution.Candidates(fuzzy)
        }
        return PlaceResolution.None
    }

    fun search(query: String, limit: Int = 24): PlaceSearchResult {
        val norm = PlaceText.normalize(query)
        if (norm.isEmpty()) return PlaceSearchResult()
        // 楼名 + 房号前缀：结果收窄到该楼
        val lead = buildingKeys.firstOrNull { norm.length > it.first.length && norm.startsWith(it.first) }
        if (lead != null) {
            val rest = norm.substring(lead.first.length)
            return PlaceSearchResult(listOf(buildingHit(lead.second)), roomsMatching(rest, lead.second, limit))
        }
        // 1) 有室内资料楼栋（名称/别名/扩展别名）：精确 0 > 前缀 1 > 包含 2
        val buildings = manifest.buildings.mapNotNull { b ->
            val keys = (b.searchKeys + extras[b.id]?.aliases.orEmpty()).map { PlaceText.normalize(it) }
            val rank = rankOf(keys, norm)
            if (rank < 0) null else Triple(rank, order[b.id] ?: Int.MAX_VALUE, buildingHit(b))
        }.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }.take(limit)

        // 2) 其它楼栋（仅可定位）：同样精确 > 前缀 > 包含；同名楼栋副标题带编号
        val other = outdoorEntries.mapNotNull { (keys, b) ->
            val rank = rankOf(keys, norm)
            if (rank < 0) null else Triple(rank, b.id, outdoorHit(b))
        }.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }.take(limit)

        // 3) 教室
        val rooms = roomsMatching(norm, null, limit)

        // 4) 校园服务（公共点位）：名称/类型/分组/区域/位置及常见组合；精确 > 前缀 > 包含
        val pointHits = pointKeys.mapNotNull { (p, keys) ->
            val rank = rankOf(keys, norm)
            if (rank < 0) null else Triple(rank, p.order * 1000 + p.id, pointHit(p))
        }.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }.take(limit)

        return PlaceSearchResult(buildings, rooms, pointHits, other)
    }

    private fun rankOf(keys: List<String>, norm: String): Int = when {
        keys.any { it == norm } -> 0
        keys.any { it.startsWith(norm) } -> 1
        keys.any { it.contains(norm) } -> 2
        else -> -1
    }

    private fun allKeys(b: MapBuildingInfo): List<String> =
        (b.searchKeys + extras[b.id]?.aliases.orEmpty()).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun roomsMatching(
        key: String, only: MapBuildingInfo?, limit: Int, exactOnly: Boolean = false,
        onlyIds: Set<Int>? = null,
    ): List<PlaceHit.RoomHit> {
        if (key.isEmpty()) return emptyList()
        val scored = ArrayList<Triple<Int, Triple<String, RoomIndexEntry, Int>, PlaceHit.RoomHit>>()
        val groupIds: Set<Int>? = only?.let { b ->
            if (b.indoorGroup.isNotEmpty()) b.indoorGroup.toSet() else setOf(b.id)
        }
        for ((norm, row, order) in normalizedRooms) {
            if (only != null && row.buildingId !in groupIds!!) continue
            if (onlyIds != null && row.buildingId !in onlyIds) continue
            val rank = when {
                norm == key -> 0
                exactOnly -> -1
                norm.startsWith(key) -> 1
                key.length >= 2 && norm.contains(key) -> 2
                else -> -1
            }
            if (rank < 0) continue
            val hit = roomHit(row) ?: continue
            scored.add(Triple(rank, Triple(norm, row, order), hit))
        }
        scored.sortWith(compareBy({ it.first }, { it.second.third }, { it.second.second.level }, { it.third.roomName }))
        val out = ArrayList<PlaceHit.RoomHit>()
        val seenRooms = HashSet<String>()
        for (item in scored) {
            val hit = item.third
            val roomId = hit.roomKey.ifEmpty { "${hit.building.id}|${hit.roomName}|${hit.level}" }
            if (seenRooms.add(roomId)) out.add(hit)
            if (out.size >= limit) break
        }
        return out
    }

    fun buildingHit(b: MapBuildingInfo): PlaceHit.BuildingHit {
        val zone = manifest.zoneName(b.zone)
        val sub = buildString {
            if (zone.isNotEmpty()) append(zone)
            if (b.floors.isNotEmpty()) {
                if (isNotEmpty()) append(" · ")
                append("可查看楼层")
            }
        }
        return PlaceHit.BuildingHit(b, b.name, sub)
    }

    private fun outdoorHit(b: OutdoorBuilding): PlaceHit.OutdoorHit {
        val parts = ArrayList<String>()
        val zone = manifest.zoneName(b.zone)
        if (zone.isNotBlank()) parts.add(zone)
        parts.add("仅显示楼栋位置")
        if (b.name in outdoorDupNames) parts.add("地图编号 ${b.id}")
        return PlaceHit.OutdoorHit(b, b.name.ifBlank { b.rawName }, parts.joinToString(" · "))
    }

    private fun pointHit(p: PublicPoint): PlaceHit.PointHit {
        val group = PointGroups.groupOf(p.typeId)
        return PlaceHit.PointHit(
            point = p,
            groupId = group?.id.orEmpty(),
            groupTitle = group?.title.orEmpty(),
            title = p.name,
            subtitle = PointGroups.subtitle(p, manifest),
        )
    }

    private fun roomHit(row: RoomIndexEntry): PlaceHit.RoomHit? {
        val b = manifest.buildingById[row.buildingId] ?: return null
        val floor = b.floors.firstOrNull { it.level == row.level }?.label ?: if (row.level < 0) "地下${-row.level}层" else "${row.level + 1}楼"
        val title = row.label.ifBlank { row.name }
        val alt = row.alt.takeIf { it.isNotBlank() && it != title }
        val sub = listOf(manifest.zoneName(b.zone), b.name, floor, alt.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" · ")
        return PlaceHit.RoomHit(b, title, row.level, title, sub, row.key)
    }
}
