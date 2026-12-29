package cn.nynu.campusdemo.feature.laundry

import java.text.Normalizer


internal data class WasherAddress(
    val area: String,
    val building: String,
    val floor: Int?,
    val point: String,
    val original: String
) {
    internal fun label(): String {
        val parts = mutableListOf<String>()
        if (area.isNotEmpty()) parts.add(area)
        if (building.isNotEmpty()) parts.add(building)
        if (floor != null) parts.add(floor.toString() + "楼")
        if (point.isNotEmpty()) parts.add(point)
        return if (parts.isEmpty()) original else parts.joinToString(" ")
    }
}

private val anchored =
    Regex("^([东中西]区)[\\s-]*(\\d+)([AB])?(?:号楼洗衣房|号洗衣房|号楼|号?公寓|号?宿舍楼|栋)?[\\s-]*(.*)$")

private fun nfkc(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC)

private fun firstInt(s: String): Int? = Regex("\\d+").find(s)?.value?.toIntOrNull()

internal fun washerAddress(raw: String): WasherAddress {
    val normalized = nfkc(raw).trim().replace('－','-').replace('—','-').uppercase()
    val m = anchored.matchEntire(normalized) ?: return WasherAddress("", "", null, "", raw)
    val (area, number, unit, tail) = m.destructured
    val compact = Regex("""(\d{1,2})([AB])(?:洗衣房)?[\s-]*(\d+)(?:号机)?""").matchEntire(tail)
    if (unit.isEmpty() && compact != null) {
        val (floor, block, machine) = compact.destructured
        return WasherAddress(area, number + block, floor.toInt(), machine + "号机", raw)
    }
    val parts = Regex("""([东西南北]?)(\d{1,2})[楼层]([东西南北]?)(.*)""").matchEntire(tail)
        ?: return WasherAddress(area, number + unit, null, tail, raw)
    val (before, floor, after, point) = parts.destructured
    val side = (before + after).takeIf { it.isNotEmpty() }?.plus("侧")
    val machine = Regex("""(\d+)(?:号机)?""").matchEntire(point.trim())?.groupValues?.get(1)?.plus("号机")
    return WasherAddress(area, number + unit, floor.toInt(), listOfNotNull(side, machine ?: point.trim())
        .filter { it.isNotBlank() }.joinToString(" "), raw)
}

internal fun sortWashers(names: List<String>): List<WasherAddress> {
    val areaOrder = mapOf("西区" to 0, "中区" to 1, "东区" to 2)
    val list = names.map { washerAddress(it) }
    return list.sortedWith(compareBy<WasherAddress> {
        areaOrder[it.area] ?: 99
    }.thenBy {
        Regex("\\d+").find(it.building)?.value?.toIntOrNull() ?: Int.MAX_VALUE
    }.thenBy {
        when {
            it.building.endsWith("A") -> 0
            it.building.endsWith("B") -> 1
            else -> 2
        }
    }.thenBy { it.floor ?: Int.MAX_VALUE }
        .thenBy { firstInt(it.point) ?: Int.MAX_VALUE }
        .thenBy { it.original })
}
