package cn.nynu.campusdemo.feature.cats

import cn.nynu.campusdemo.feature.map.CampusMapRegion
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import org.json.JSONObject

/** 最新照片区域与最近公开目击分开携带，未知与无记录不能互相替代。 */
internal data class MimiSightingsSummary(
    val latestPhotoArea: MimiSightingsArea?,
    val latestSighting: MimiPublicSighting?,
)

/** 公开轨迹只包含日期和区域；不携带、也不展示原始 GPS 或拍摄精度。 */
internal data class MimiPublicSighting(val date: LocalDate, val area: MimiSightingsArea) {
    fun toJson(): JSONObject = JSONObject().put("date", date.toString()).put("area", area.wire)

    companion object {
        fun read(raw: JSONObject?): MimiPublicSighting? {
            if (raw == null) return null
            val date = (raw.opt("date") as? String)?.let(::parseDate) ?: return null
            val area = MimiSightingsArea.parse(raw.opt("area")) ?: return null
            return MimiPublicSighting(date, area)
        }
    }
}

internal data class MimiSightingsPage(
    val catId: String,
    val version: String,
    val items: List<MimiPublicSighting>,
    val nextCursor: String?,
    val reset: Boolean,
)

/**
 * 分页合并规则：版本缺失、服务端声明 reset 或版本变化时整批替换，否则按「日期+区域」去重追加。
 * 会话层 `loadSightingsPage` 与本文件的 [MimiSightingsHistory] 共用此函数，避免两处口径漂移。
 */
internal fun mimiSightingsMerge(
    existing: List<MimiPublicSighting>,
    existingVersion: String?,
    page: MimiSightingsPage,
): List<MimiPublicSighting> =
    if (existingVersion == null || page.reset || page.version != existingVersion) page.items
    else (existing + page.items).distinctBy { it.date to it.area }

/** 与历史分页相同的合并规则：版本失效或 reset 时整批替换，否则去重追加。 */
internal data class MimiSightingsHistory(
    val version: String,
    val items: List<MimiPublicSighting>,
    val nextCursor: String?,
) {
    fun next(page: MimiSightingsPage): MimiSightingsHistory =
        MimiSightingsHistory(page.version, mimiSightingsMerge(items, version, page), page.nextCursor)
}

/** 历史目击按日期分组；同一天内按东、中、西区的固定顺序展示。 */
internal data class MimiSightingDay(val date: LocalDate, val rows: List<MimiPublicSighting>)

internal fun mimiSightingHistoryDays(items: List<MimiPublicSighting>): List<MimiSightingDay> =
    items.distinctBy { it.date to it.area }
        .sortedWith(compareByDescending<MimiPublicSighting> { it.date }.thenBy { it.area.ordinal })
        .groupBy { it.date }
        .map { (date, rows) -> MimiSightingDay(date, rows) }

internal const val MIMI_SIGHTING_UNKNOWN_AREA_LABEL = "未知"

internal fun mimiSightingAreaLabel(area: MimiSightingsArea?): String =
    area?.label ?: MIMI_SIGHTING_UNKNOWN_AREA_LABEL

internal fun mimiSightingDateLabel(date: LocalDate): String = date.toString()

internal fun mimiSightingLatestLabel(sighting: MimiPublicSighting): String =
    "${mimiSightingDateLabel(sighting.date)} · ${sighting.area.label}"

internal fun mimiDetailSightings(cat: JSONObject): MimiSightingsSummary {
    val area = MimiSightingsArea.parse(cat.opt("latest_photo_area"))
    val latest = MimiPublicSighting.read(cat.optJSONObject("latest_sighting"))
    return MimiSightingsSummary(area, latest)
}

internal fun mimiSightingsPage(data: JSONObject, expectedCat: String): MimiSightingsPage? {
    if (data.opt("cat_id") != expectedCat) return null
    val version = data.opt("sightings_version") as? String ?: return null
    if (version.isBlank() || data.opt("reset") !is Boolean) return null
    val rows = data.optJSONArray("items") ?: return null
    if (rows.length() > 100) return null
    val items = ArrayList<MimiPublicSighting>(rows.length())
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: return null
        items.add(MimiPublicSighting.read(row) ?: return null)
    }
    val cursor = when (val raw = data.opt("next_cursor")) {
        null, JSONObject.NULL -> null
        is String -> raw.takeIf { it.isNotBlank() && it.length <= 512 } ?: return null
        else -> return null
    }
    return MimiSightingsPage(expectedCat, version, items, cursor, data.optBoolean("reset"))
}

/** 区域链接只映射到现有本地地图的 zone id，不引入任何在线地图依赖。 */
internal fun mimiPublicAreaRegion(area: MimiSightingsArea): CampusMapRegion =
    CampusMapRegion.entries.single { it.zoneId == area.wire }

/**
 * 首屏请求只带 cat_id + limit + 详情返回的 sightings_version（无 cursor）；
 * 服务端对无 cursor 的请求按版本差异返回 reset，从而让首屏目击也能发出。
 * cursor 必须与 sightings_version 成对出现，版本失效时整批替换。
 */
internal fun mimiSightingsRequest(
    catId: String,
    limit: Int,
    cursor: String? = null,
    version: String? = null,
): JSONObject? {
    if (!catId.matches(Regex("[A-Za-z0-9_-]{1,64}")) || limit !in 1..100) return null
    if (version != null && (version.isBlank() || version.length > 512)) return null
    if (cursor != null && (cursor.isBlank() || cursor.length !in 1..512 || version == null)) return null
    return JSONObject().put("cat_id", catId).put("limit", limit).apply {
        version?.let { put("sightings_version", it) }
        cursor?.let { put("cursor", it) }
    }
}

/** 拍摄时间保留原始偏移；北京时间只用于公开日期口径，不把上传时间当作拍摄时间。 */
internal fun mimiCapturedAt(raw: String?): OffsetDateTime? = raw?.let {
    runCatching { OffsetDateTime.parse(it) }.getOrNull()
}

internal fun mimiCapturedDateBeijing(value: OffsetDateTime): LocalDate =
    value.atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDate()

private fun parseDate(value: String): LocalDate? = runCatching {
    LocalDate.parse(value).takeIf { it.toString() == value }
}.getOrNull()
