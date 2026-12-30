package cn.nynu.campusdemo.feature.library

import org.json.JSONArray
import org.json.JSONObject

@ConsistentCopyVisibility
data class ShelfCopy internal constructor(
    val kind: String,
    val label: String,
    val note: String
) {
    /** Use the catalogue date verbatim; this is a holding, not the viewer's own loan. */
    val dueDate: String? get() = if (kind == "loaned") dueRe.find(note)?.groupValues?.get(1) else null
}

@ConsistentCopyVisibility
data class ShelfGroup internal constructor(
    val location: String,
    val callNo: String,
    val copies: List<ShelfCopy>
) {
    val available: Int get() = copies.count { it.kind == "available" }
    val loaned: Int get() = copies.count { it.kind == "loaned" }

    /** Show borrowable copies first; preserve the catalogue order within both groups. */
    fun copiesAvailableFirst(): List<ShelfCopy> {
        val (onShelf, remaining) = copies.partition { it.kind == "available" }
        return onShelf + remaining
    }
}

private class MutableShelfGroup(
    val location: String,
    val callNo: String,
    val copies: MutableList<ShelfCopy> = mutableListOf()
)

private val availableRe = Regex("^(在架|可借|在架可借)\$")
private val loanedRe = Regex("^(已?借出|已外借)(?:\$|\\s|[-－（(：:])")
private val dueRe = Regex("应还日期\\s*[:：]?\\s*(\\d{4}-\\d{2}-\\d{2})(?!\\d)")

internal fun groupShelves(rows: JSONArray): List<ShelfGroup> {
    val groups = LinkedHashMap<Pair<String, String>, MutableShelfGroup>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val locationValue = row.opt("locationName")
        val location = valueText(
            if (truthy(locationValue)) locationValue else row.opt("curLocationName")
        ).trim()
        val rawCallNo = row.opt("callNo")
        val callNoValue = if (rawCallNo is JSONArray) {
            if (rawCallNo.length() > 0) rawCallNo.opt(0) else null
        } else rawCallNo
        val callNo = valueText(callNoValue).trim()
        val key = location to callNo
        groups.getOrPut(key) { MutableShelfGroup(location, callNo) }
            .copies.add(copyStatus(row.opt("processType")))
    }
    return groups.values
        .sortedWith(compareByDescending<MutableShelfGroup> { g ->
            g.copies.any { it.kind == "available" }
        })
        .map { ShelfGroup(it.location, it.callNo, it.copies.toList()) }
}

private fun copyStatus(value: Any?): ShelfCopy {
    val text = valueText(value).trim()
    if (availableRe.matches(text)) return ShelfCopy("available", "在架可借", "")
    if (loanedRe.containsMatchIn(text)) {
        val due = dueRe.find(text)?.groupValues?.get(1)
        val note = when {
            due != null -> "应还日期 $due"
            text == "已借出" || text == "借出" -> ""
            else -> text
        }
        return ShelfCopy("loaned", "已借出", note)
    }
    return ShelfCopy("other", text.ifEmpty { "状态待确认" }, "")
}

private fun valueText(value: Any?): String =
    if (!truthy(value)) "" else if (value is String) value else value.toString()

private fun truthy(value: Any?): Boolean {
    if (value == null || value === JSONObject.NULL) return false
    return when (value) {
        is String -> value.isNotEmpty()
        is Boolean -> value
        is Number -> value.toDouble() != 0.0 && !value.toDouble().isNaN()
        else -> true
    }
}
