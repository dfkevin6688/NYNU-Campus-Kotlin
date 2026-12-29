package cn.nynu.campusdemo.feature.academic

import org.json.JSONArray
import org.json.JSONObject

internal data class RoomFilter(
    val term: String,
    val campus: String = "1",
    val mode: String = "time",
    val week: Int = 1,
    val day: Int = 1,
    val from: Int = 1,
    val to: Int = 2,
    val building: String = "",
    val type: String = "",
    val room: String = ""
)

internal data class RoomAnswer(
    val free: List<Pair<String, String>> = emptyList(),
    val more: Boolean = false,
    val schedule: List<Pair<String, List<Boolean>>> = emptyList()
)

private fun JSONArray.pairsOfStrings(): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>(length())
    for (i in 0 until length()) {
        val arr = optJSONArray(i) ?: throw IllegalArgumentException("选项格式错误")
        if (arr.length() < 2) throw IllegalArgumentException("选项长度错误")
        out.add(arr.getString(0) to arr.getString(1))
    }
    return out
}

private fun campusNode(catalog: JSONObject, campus: String): JSONObject {
    val campuses = catalog.optJSONObject("campuses") ?: throw IllegalArgumentException("缺少校区数据")
    val node = campuses.optJSONObject(campus) ?: throw IllegalArgumentException("校区不存在")
    val opts = (catalog.optJSONArray("campusOptions") ?: throw IllegalArgumentException("缺少校区列表"))
        .pairsOfStrings()
    if (opts.none { it.first == campus }) throw IllegalArgumentException("校区不在选项内")
    return node
}

private fun verifyMember(opts: List<Pair<String, String>>, id: String) {
    if (opts.none { it.first == id }) throw IllegalArgumentException("选项不在目录内")
}

internal fun roomQuery(f: RoomFilter, catalog: JSONObject, catalogTerm: String = f.term): JSONObject {
    require(f.term.matches(Regex("20[0-9]{2},[01]")))
    if (f.campus.isBlank()) throw IllegalArgumentException("校区必填")
    val node = campusNode(catalog, f.campus)
    val mode = f.mode
    if (mode != "time" && mode != "room") throw IllegalArgumentException("模式错误")

    val output = JSONObject()
    output.put("op", "search")
    output.put("term", f.term)
    output.put("campus", f.campus)
    output.put("mode", mode)
    val checkSelection = catalogTerm != f.term
    if (checkSelection) output.put("verifySelection", true)

    if (mode == "time") {
        val timeCatalog = node.optJSONObject("timeCatalog")
            ?: throw IllegalArgumentException("该校区无时段模式")
        val buildings = (timeCatalog.optJSONArray("buildings")
            ?: throw IllegalArgumentException("缺少教学楼")).pairsOfStrings()
        val types = (timeCatalog.optJSONArray("types")
            ?: throw IllegalArgumentException("缺少类型")).pairsOfStrings()
        val weeksStr = node.optJSONObject("roomCatalog")?.optString("termWeeks", "30") ?: "30"
        val termWeeks = weeksStr.toIntOrNull() ?: throw IllegalArgumentException("周数错误")
        val upper = minOf(termWeeks, 30)
        if (f.week !in 1..upper) throw IllegalArgumentException("周次越界")
        if (f.day !in 1..7) throw IllegalArgumentException("星期越界")
        if (f.from !in 1..12 || f.to !in 1..12) throw IllegalArgumentException("节次越界")
        if (f.from > f.to) throw IllegalArgumentException("节次范围错误")
        if (f.building.isNotBlank()) verifyMember(buildings, f.building)
        if (f.type.isNotBlank()) verifyMember(types, f.type)

        output.put("week", f.week.toString())
        output.put("day", f.day.toString())
        output.put("from", f.from.toString())
        output.put("to", f.to.toString())
        output.put("building", f.building)
        output.put("type", f.type)
        if (checkSelection) {
            if (f.building.isNotBlank()) output.put("buildingLabel", buildings.first { it.first == f.building }.second)
            if (f.type.isNotBlank()) output.put("typeLabel", types.first { it.first == f.type }.second)
        }
        output.put("termWeeks", termWeeks.toString())
    } else {
        val roomCatalog = node.optJSONObject("roomCatalog")
            ?: throw IllegalArgumentException("该校区无房间模式")
        val weeksStr = roomCatalog.optString("termWeeks", "")
        val termWeeks = weeksStr.toIntOrNull() ?: throw IllegalArgumentException("周数错误")
        val upper = minOf(termWeeks, 30)
        if (f.week !in 1..upper) throw IllegalArgumentException("周次越界")
        if (f.building.isBlank()) throw IllegalArgumentException("教学楼必填")
        if (f.room.isBlank()) throw IllegalArgumentException("房间必填")
        val buildingsArr = roomCatalog.optJSONArray("buildings")
            ?: throw IllegalArgumentException("缺少教学楼")
        var found = false
        for (i in 0 until buildingsArr.length()) {
            val b = buildingsArr.getJSONObject(i)
            if (b.optString("id") == f.building) {
                found = true
                val rooms = b.optJSONArray("rooms")
                    ?: throw IllegalArgumentException("缺少房间")
                var ok = false
                for (j in 0 until rooms.length()) {
                    val r = rooms.optJSONArray(j)
                        ?: throw IllegalArgumentException("房间格式错误")
                    if (r.length() < 2) throw IllegalArgumentException("房间长度错误")
                    if (r.getString(0) == f.room) {
                        if (checkSelection) output.put("buildingLabel", b.getString("name")).put("roomLabel", r.getString(1))
                        ok = true
                        break
                    }
                }
                if (!ok) throw IllegalArgumentException("房间不存在")
                break
            }
        }
        if (!found) throw IllegalArgumentException("教学楼不存在")

        output.put("week", f.week.toString())
        output.put("building", f.building)
        output.put("room", f.room)
        output.put("termWeeks", termWeeks.toString())
    }
    return output
}

internal fun parseAnswer(data: JSONObject, mode: String): RoomAnswer {
    if (mode == "time") {
        if (data.has("roomCells")) return normalizeRoomTimeResult(data)
        val available = data.getJSONArray("available")
        val free = List(available.length()) { i ->
            val row = available.getJSONObject(i)
            val name = (row.get("name") as String).trim()
            require(name.isNotEmpty())
            name to (row.opt("capacity") as? String).orEmpty()
        }
        return RoomAnswer(free = free, more = data.optBoolean("more"))
    }
    require(mode == "room")
    val scheduleArr = data.optJSONArray("schedule")
        ?: throw IllegalArgumentException("缺少课表")
    if (scheduleArr.length() == 0) throw IllegalArgumentException("课表为空")
    val schedule = ArrayList<Pair<String, List<Boolean>>>(scheduleArr.length())
    for (i in 0 until scheduleArr.length()) {
        val item = scheduleArr.optJSONObject(i)
            ?: throw IllegalArgumentException("课表项格式错误")
        val period = item.optString("period", "")
        if (period.isBlank()) throw IllegalArgumentException("节次为空")
        val ua = item.optJSONArray("unavailable")
            ?: throw IllegalArgumentException("缺少占用数组")
        if (ua.length() != 7) throw IllegalArgumentException("占用数组长度错误")
        val days = ArrayList<Boolean>(7)
        for (d in 0 until 7) {
            val v = ua.get(d)
            if (v !is Boolean) throw IllegalArgumentException("占用值非布尔")
            days.add(v)
        }
        schedule.add(period to days)
    }
    return RoomAnswer(schedule = schedule)
}
