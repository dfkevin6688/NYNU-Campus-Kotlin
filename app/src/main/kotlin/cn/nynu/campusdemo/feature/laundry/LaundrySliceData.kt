package cn.nynu.campusdemo.feature.laundry

import cn.nynu.campusdemo.LaundryAvailabilityView
import cn.nynu.campusdemo.LaundryWasherSnapshot
import cn.nynu.campusdemo.campusZone
import cn.nynu.campusdemo.laundryAvailabilityView
import cn.nynu.campusdemo.laundryModels
import cn.nynu.campusdemo.laundrySaved
import cn.nynu.campusdemo.laundryStores
import cn.nynu.campusdemo.nearbyAvailability
import cn.nynu.campusdemo.washerAddress
import java.text.Collator
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * 附近寝室选择的既有静态口径：片区与各片区可查的宿舍楼页签。
 * 这些是 U净页面已有的选择项，不是上游请求、权限或新接口；「其他」只出现在东区。
 */
internal object LaundryCampusBuildings {
    const val OTHER = "其他"

    /** 可选择的片区（顺序沿用现有片区页签）。 */
    val areas: List<LaundryArea> = listOf(LaundryArea.EAST, LaundryArea.CENTER, LaundryArea.WEST)

    fun buildings(area: LaundryArea): List<String> = when (area) {
        LaundryArea.NONE -> emptyList()
        // Only buildings that actually have U净 machines (legacy U净 list aligned to the current
        // dorm directory: 7B/西7 does not exist; 西8-11 / 中7 / 东4,6,7,8 have stores).
        LaundryArea.EAST -> listOf("4号楼", "6号楼", "7号楼", "8号楼", OTHER)
        LaundryArea.CENTER -> listOf("7号楼")
        LaundryArea.WEST -> listOf("8号楼", "9号楼", "10号楼", "11号楼")
    }
}

/**
 * 宿舍楼 → 真实 `buildingStores` 查询关键词（纯计算，不联网）。
 *
 * 沿用现有两种索引口径：普通楼栋先查 `东区8`，为空时才补查 `东区-8`；带 A/B 单元的楼栋
 * （如 `西区 7B`）先查 `西区-7B`，随后总是以 `西区7B` 的结果为准。控制器为每次选择都真实发起
 * 这些查询，不在本地用旧数据代替；关键词不再由旧 JS 生成，故迁到原生。
 */
internal data class LaundryBuildingQuery(
    val primary: String,
    val fallback: String?,
    /** true：主查询后总是补查回退关键词，并以回退结果为准（带 A/B 单元楼栋）。 */
    val fallbackAlways: Boolean,
)

internal fun laundryBuildingQuery(area: LaundryArea, tab: String): LaundryBuildingQuery? {
    if (area == LaundryArea.NONE || tab.isEmpty() || tab == LaundryCampusBuildings.OTHER) return null
    val match = Regex("^([1-9][0-9]{0,2})(?:号楼|([AB]))$").matchEntire(tab) ?: return null
    val number = match.groupValues[1]
    val unit = match.groupValues[2]
    val section = area.title
    return if (unit.isEmpty()) {
        // Measured against the live U净 index: 西9 returns 11 rows for `西区9` and 17 for `西区-9`,
        // 西10 returns 19/12; for those two buildings both keywords are read and merged so no
        // machine is lost. Other buildings keep the original "fallback only when primary is empty".
        LaundryBuildingQuery(primary = section + number, fallback = "$section-$number",
            fallbackAlways = section == LaundryArea.WEST.title && (number == "9" || number == "10"))
    } else {
        LaundryBuildingQuery(primary = "$section-$number$unit", fallback = section + number + unit, fallbackAlways = true)
    }
}

/** 与既有位置标签相同的分隔符规则：`西区-7B5楼1` → `西区 · 7B5楼1`。 */
private val placeSeparator = Regex("\\s*[-—－]\\s*")

internal fun laundryPlaceLabel(raw: String): String = raw.trim().replace(placeSeparator, " · ")

/** 只展示手机号掩码；原始手机号不进入状态。非 11 位大陆手机号一律不展示。 */
internal fun laundryPhoneMask(phone: String): String {
    val value = phone.trim()
    return if (Regex("^1[0-9]{10}$").matches(value)) value.take(3) + "****" + value.takeLast(4) else ""
}

/**
 * 既有服务时段口径（22:30–次日 06:00 停止服务，与 `CampusServiceMessages` 的 2005 文案一致）。
 * 这是发布的服务时间，不是设备或订单状态推断；上游 2005/已停用回包同样会进入不可用。
 */
internal object LaundryServiceWindow {
    const val CLOSED_REASON = "每日 22:30 至次日 06:00 停止服务，请 06:00 后再使用。"

    val zone: ZoneId get() = campusZone

    fun closedAt(nowMillis: Long, zone: ZoneId = this.zone): Boolean {
        val time = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalTime()
        val minutes = time.hour * 60 + time.minute
        return minutes >= 22 * 60 + 30 || minutes < 6 * 60
    }
}

private val nearbyFloorOrder: (String) -> Int = { it.toIntOrNull() ?: Int.MAX_VALUE }
private val naturalTokens = Regex("[0-9]+|[^0-9]+")

internal fun naturalCompare(left: String, right: String): Int {
    val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
    val a = naturalTokens.findAll(left).map { it.value }.toList()
    val b = naturalTokens.findAll(right).map { it.value }.toList()
    for (index in 0 until minOf(a.size, b.size)) {
        val x = a[index]
        val y = b[index]
        val difference = if (x.first() in '0'..'9' && y.first() in '0'..'9') {
            val u = x.trimStart('0')
            val v = y.trimStart('0')
            if (u.length != v.length) u.length.compareTo(v.length) else u.compareTo(v)
        } else {
            collator.compare(x, y)
        }
        if (difference != 0) return difference
    }
    return a.size.compareTo(b.size)
}

private fun intField(row: JSONObject, key: String): Int? {
    if (row.isNull(key)) return null
    val number = when (val value = row.opt(key)) {
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull() ?: return null
        else -> return null
    }
    return if (number.isFinite() && number >= 0.0 && number <= Int.MAX_VALUE.toDouble() && number % 1.0 == 0.0) {
        number.toInt()
    } else null
}

/**
 * 把真实 `buildingStores`/`eastNearbyStores` 回包中的 `storeList` 投影成附近行。
 * 复用现有 `laundryStores`（分栋/其他筛选、重复 id 合并、计数汇总、距离换算）与
 * `WasherAddress`（楼栋/楼层/点位）、`nearbyAvailability`（空闲/占用文案）；不补造扫描设备行。
 */
internal fun laundryNearbyRows(
    buildingLabel: String,
    other: Boolean,
    storeList: JSONArray,
): List<LaundryNearbyRow> {
    val projected = laundryStores(
        JSONObject().put("building", buildingLabel).put("other", other).put("stores", storeList)
    ).optJSONArray("rows") ?: JSONArray()
    val mapped = ArrayList<Pair<LaundryNearbyRow, cn.nynu.campusdemo.WasherAddress>>(projected.length())
    for (index in 0 until projected.length()) {
        val row = projected.optJSONObject(index) ?: continue
        val id = row.optString("id")
        if (id.isEmpty()) continue
        val name = row.optString("name")
        val address = washerAddress(name)
        val free = intField(row, "free")
        val total = intField(row, "total")
        val distance = intField(row, "distance")
        val floor = address.floor?.toString() ?: "unknown"
        val title = if (other) name else address.label().ifBlank { name }
        val detail = if (other) distance?.let { "约 $it 米" }.orEmpty() else ""
        mapped += LaundryNearbyRow(
            storeId = id,
            name = name,
            title = title,
            detail = detail,
            status = nearbyAvailability(free, total),
            floor = floor,
            point = address.point,
            free = free,
            total = total,
            distance = distance,
        ) to address
    }
    if (other) return mapped.map { it.first }
    return mapped.sortedWith { left, right ->
        val floor = nearbyFloorOrder(left.second.floor?.toString() ?: "unknown")
            .compareTo(nearbyFloorOrder(right.second.floor?.toString() ?: "unknown"))
        if (floor != 0) floor else naturalCompare(left.second.point, right.second.point)
    }.map { it.first }
}

/** 当前楼栋的楼层选项：结果里的楼层 + 已选楼层（若它暂时没有结果）；其他洗衣点不提供楼层。 */
internal fun laundryNearbyFloors(rows: List<LaundryNearbyRow>, selectedFloor: String, other: Boolean): List<String> {
    if (other) return emptyList()
    val floors = linkedSetOf<String>()
    for (row in rows) floors += row.floor
    if (selectedFloor.isNotEmpty()) floors += selectedFloor
    return floors.sortedBy(nearbyFloorOrder)
}

private fun arrayField(payload: JSONObject, key: String): Pair<JSONArray?, Boolean> {
    val raw = payload.opt(key)
    return when (raw) {
        null, JSONObject.NULL -> null to false
        is JSONArray -> raw to false
        is String -> {
            if (raw.isBlank()) null to false
            else runCatching { JSONArray(raw) }.getOrNull()?.let { it to false } ?: (null to true)
        }
        else -> null to true
    }
}

private fun cleanId(value: Any?): String? {
    val id = value as? String ?: return null
    if (id.length !in 1..128 || id.isBlank() || id.any(Char::isISOControl)) return null
    return id
}

private fun textOf(value: Any?): String = value as? String ?: ""

internal data class LaundryFavoritesDecode(
    val items: List<LaundryFavoriteItem>,
    /** 本地收藏数据无法解析时为 true；按空收藏展示并提示，不猜测内容。 */
    val malformed: Boolean,
)

/**
 * 只读解析旧页 `nynu-ujing-washers-v1` / `nynu-ujing-stores-v1`（或宿主迁移后的同形状数据）。
 * 只取展示与真实查询需要的字段；二维码永远不进入原生状态。与现有 `readSaved` 一致：非法条目丢弃；
 * 店铺收藏的可见性复用现有 [laundrySaved] 口径（被洗衣机收藏覆盖的店铺不重复列出，与旧页 `favoriteItems`
 * 及 `LaundryFavoriteShelf` 一致）。同名/同 id 的隐藏规则只此一份，不在本文件重写。
 */
internal fun decodeLaundryLegacyFavorites(payload: JSONObject): LaundryFavoritesDecode {
    val (washers, washersBad) = arrayField(payload, "washers")
    val (stores, storesBad) = arrayField(payload, "stores")

    fun washerItem(raw: JSONObject): LaundryFavoriteItem? {
        val id = cleanId(raw.opt("id")) ?: return null
        val name = raw.opt("name") as? String ?: return null
        val store = textOf(raw.opt("store"))
        val storeId = cleanId(raw.opt("storeId")).orEmpty()
        val title = washerAddress(store).label().ifBlank { laundryPlaceLabel(store).ifBlank { "洗衣机" } }
        val detail = when {
            store.isNotBlank() && store != title -> store
            store.isBlank() && name.isNotBlank() -> name
            else -> ""
        }
        return LaundryFavoriteItem(
            kind = LaundryFavoriteKind.WASHER,
            id = id,
            title = title,
            detail = detail,
            storeName = store,
            storeId = storeId,
            deviceName = name,
        )
    }

    fun storeItem(raw: JSONObject): LaundryFavoriteItem? {
        val id = cleanId(raw.opt("id")) ?: return null
        val name = raw.opt("name") as? String ?: return null
        if (name.isBlank()) return null
        val title = washerAddress(name).label().ifBlank { laundryPlaceLabel(name).ifBlank { "洗衣房" } }
        val total = intField(raw, "total")
        val deviceTypeId = intField(raw, "deviceTypeId")
        return LaundryFavoriteItem(
            kind = LaundryFavoriteKind.STORE,
            id = id,
            title = title,
            detail = if (name != title) name else "",
            storeName = name,
            storeId = id,
            deviceTypeId = deviceTypeId,
            total = total,
        )
    }

    val washerRows = ArrayList<LaundryFavoriteItem>()
    val storeRows = ArrayList<LaundryFavoriteItem>()
    washers?.let { array ->
        for (index in 0 until minOf(array.length(), 500)) {
            val raw = array.optJSONObject(index) ?: continue
            washerItem(raw)?.let(washerRows::add)
        }
    }
    stores?.let { array ->
        for (index in 0 until minOf(array.length(), 500)) {
            val raw = array.optJSONObject(index) ?: continue
            storeItem(raw)?.let(storeRows::add)
        }
    }
    // 复用既有投影：washers 覆盖的 store 列入 visible；stores 按原顺序取 visible 子集。
    val savedInput = JSONObject()
        .put("washers", JSONArray().apply {
            for (item in washerRows) {
                put(JSONObject().put("id", item.id).put("storeId", item.storeId).put("store", item.storeName))
            }
        })
        .put("stores", JSONArray().apply {
            for (item in storeRows) {
                put(JSONObject().put("id", item.id).put("name", item.storeName).put("total", item.total ?: JSONObject.NULL))
            }
        })
    val visible = laundrySaved(savedInput).optJSONArray("visible")
    val visibleStores = (0 until (visible?.length() ?: 0)).map { visible!!.getInt(it) }.toSet()
    val items = ArrayList<LaundryFavoriteItem>(washerRows.size + storeRows.size)
    items.addAll(washerRows)
    for ((index, item) in storeRows.withIndex()) {
        if (index in visibleStores) items.add(item)
    }
    return LaundryFavoritesDecode(items, malformed = washersBad || storesBad)
}

/** 真正回填 `storeAvailability` 时复用现有 `LaundryModels` 的设备投影（过滤烘干机等既有规则）。 */
internal data class LaundryDeviceModel(
    val name: String,
    val free: Int?,
    val total: Int?,
    val wait: Int?,
)

private fun nullableInt(value: Any?): Int? = (value as? Number)?.toDouble()?.let { number ->
    if (number.isFinite() && number in 0.0..Int.MAX_VALUE.toDouble() && number % 1.0 == 0.0) number.toInt() else null
}

/** 返回 null 表示回包缺少 `devices` 数组（不是「没有设备」，不能当作空结果展示）。 */
internal fun laundryDeviceModels(data: JSONObject): List<LaundryDeviceModel>? {
    val devices = data.optJSONArray("devices") ?: return null
    val rows = laundryModels(JSONObject().put("devices", devices)).optJSONArray("rows") ?: JSONArray()
    return (0 until rows.length()).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        LaundryDeviceModel(
            name = row.optString("name"),
            free = nullableInt(row.opt("free")),
            total = nullableInt(row.opt("total")),
            wait = nullableInt(row.opt("wait")),
        )
    }
}

/** 设备状态的展示投影：复用现有 `LaundryAvailabilityView`（分组、等待时间、上次刷新时间）。 */
internal fun laundryStoreDisplay(
    storeName: String,
    models: List<LaundryDeviceModel>,
    now: Long,
    zone: ZoneId = LaundryServiceWindow.zone,
): LaundryAvailabilityView? {
    val rows = JSONArray()
    for (model in models) {
        rows.put(
            JSONObject()
                .put("group", true)
                .put("name", model.name)
                .put("free", model.free ?: JSONObject.NULL)
                .put("total", model.total ?: JSONObject.NULL)
                .put("wait", model.wait ?: JSONObject.NULL)
        )
    }
    val input = JSONObject()
        .put("mode", "store")
        .put("place", storeName)
        .put("title", "设备状态")
        .put("updatedAt", now)
        .put("rows", rows)
    return laundryAvailabilityView(input, zone)
}

/** Shared validated counts for store-level observations (never an individual machine lookup). */
internal data class LaundryRoomCounts(val free: Int, val total: Int)
internal fun laundryRoomCounts(models: List<LaundryDeviceModel>): LaundryRoomCounts? {
    if (models.isEmpty() || models.any { it.free == null || it.total == null || it.free > it.total }) return null
    val free = models.sumOf { it.free!!.toLong() }
    val total = models.sumOf { it.total!!.toLong() }
    return if (total <= Int.MAX_VALUE) LaundryRoomCounts(free.toInt(), total.toInt()) else null
}

private fun aggregateStatus(models: List<LaundryDeviceModel>): String? =
    laundryRoomCounts(models)?.let { nearbyAvailability(it.free, it.total) }

/** 店铺收藏的真实状态：缺失数据或计数异常时只给「状态待确认」，不推断空闲。 */
internal fun laundryStoreFavoriteStatus(data: JSONObject): String {
    val models = laundryDeviceModels(data) ?: return "状态待确认"
    return aggregateStatus(models) ?: "状态待确认"
}

/**
 * 洗衣机收藏的真实状态：旧语义先查所属店铺的汇总；没有设备回包时，本片不借二维码猜设备状态，
 * 提示到原页面查看（扫码/设备详情属第二片）。
 */
internal fun laundryWasherFavoriteStatus(data: JSONObject): String {
    // Reference washerStatus payload: {deviceId, hasOrder, createOrderEnabled, reason} — the
    // legacy favorites path falls back to this when the room summary is unavailable (1614).
    if (data.has("deviceId") && data.has("createOrderEnabled") && !data.has("devices")) {
        return LaundryWasherSnapshot.from(data, data.optBoolean("hasOrder"))?.optString("status")
            ?: "状态待确认"
    }
    val models = laundryDeviceModels(data) ?: return "请在原页面查看设备状态"
    if (models.isEmpty()) return "请在原页面查看设备状态"
    return aggregateStatus(models) ?: "状态待确认"
}

/** 收藏项需要发起的真实 `storeAvailability` 查询；无可用真实查询时返回 null。 */
internal data class LaundryFavoriteQuery(
    val key: String,
    val storeId: String,
    val deviceTypeId: Int,
    val name: String,
    /** true：洗衣机收藏的店铺级汇总（无设备回包时提示到原页面查看）。 */
    val washer: Boolean,
    /** true：已确认该收藏有可用二维码，本次为单机扫码查询；false 时只能按房间汇总，不得写成单机状态。 */
    val machineScan: Boolean = false,
)

internal fun laundryFavoriteQuery(item: LaundryFavoriteItem): LaundryFavoriteQuery? = when {
    item.kind == LaundryFavoriteKind.STORE ->
        LaundryFavoriteQuery(item.key, item.id, item.deviceTypeId ?: 0, item.storeName, washer = false)
    item.storeId.isNotEmpty() ->
        LaundryFavoriteQuery(item.key, item.storeId, 0, item.storeName, washer = true)
    else -> null
}

/** 收藏项真实查询的初始状态表：需要查询的标为「查询中…」，其余保持「请在原页面查看设备状态」。 */
internal fun laundryFavoriteInitialStatuses(items: List<LaundryFavoriteItem>): Map<String, String> =
    items.associate { it.key to it.defaultStatus }
