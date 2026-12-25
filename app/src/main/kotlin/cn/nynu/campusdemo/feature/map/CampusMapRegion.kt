package cn.nynu.campusdemo.feature.map

/** District identifiers for opening the campus map. */
internal enum class CampusMapRegion(val zoneId: String, val label: String) {
    East("east", "东区"),
    Central("central", "中区"),
    West("west", "西区");

    companion object {
        fun fromZoneId(id: String?): CampusMapRegion? = entries.firstOrNull { it.zoneId == id }
    }
}
