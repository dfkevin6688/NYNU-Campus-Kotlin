package cn.nynu.campusdemo.feature.water

import cn.nynu.campusdemo.core.model.campusZone
import java.time.Instant

fun waterReceiptGroups(bills: List<WaterBillRow>) = bills.groupBy { row ->
    if (row.millis > 0) Instant.ofEpochMilli(row.millis).atZone(campusZone).toLocalDate() else null
}

// Only normalize the known complete provider message; an unknown location stays as reported.
private val waterLocation = """([东中西]区[1-9][0-9]{0,2}号)楼?([1-9][0-9]?楼[东西南北][1-9][0-9]?)"""
private val providerReceipt = Regex("""水控/直饮机设备(?:\($waterLocation\)|（$waterLocation）)消费""")

fun waterReceiptTitle(raw: String): String {
    val match = providerReceipt.matchEntire(raw.trim())
    if (match != null) {
        val building = match.groups[1]?.value ?: match.groups[3]?.value
        val machine = match.groups[2]?.value ?: match.groups[4]?.value
        if (building != null && machine != null) return "${building}楼 · $machine"
    }
    return raw.takeUnless { it.isBlank() || it.trim() == "null" } ?: "饮水消费"
}
