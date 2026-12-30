package cn.nynu.campusdemo.feature.power

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

data class DormArea(val id: String, val name: String)
data class DormBuilding(val area: DormArea, val id: String, val name: String, val company: String = "")
data class DormRoom(val id: String, val name: String)
data class DormFloor(val wing: String, val number: Int?) {
    val title: String get() = if (number == null) "其他房间"
        else if (wing.isEmpty()) "$number 楼" else "$wing 座 $number 楼"
}
data class DormGroup(val floor: DormFloor, val rooms: List<DormRoom>)
data class DormChoice(val area: String, val building: String, val room: String)

private val dormRoomNumber = Regex("""([0-9]{1,3})(?:\s*[室房])?$""")
private val dormWing = Regex("""([A-Z])\s*[-‐‑‒–—−]?\s*$""")
private val dormWord = Regex("[0-9]+|[^0-9]+")

private fun dormName(raw: String) = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim()

internal fun dormFloor(title: String): DormFloor {
    val text = dormName(title).uppercase(Locale.ROOT)
    val suffix = dormRoomNumber.find(text) ?: return DormFloor("", null)
    val digits = suffix.groupValues[1]
    val wing = dormWing.find(text.substring(0, suffix.range.first))?.groupValues?.get(1).orEmpty()
    val number = (if (digits.length == 3) digits.take(1) else digits).toInt().takeIf { it > 0 }
    return DormFloor(wing, number)
}

private fun compareDormWord(a: String, b: String, collator: Collator): Int {
    if (a.first() in '0'..'9' && b.first() in '0'..'9') {
        val x = a.trimStart('0')
        val y = b.trimStart('0')
        return compareValues(x.length, y.length).takeIf { it != 0 } ?: x.compareTo(y)
    }
    return collator.compare(a, b)
}

fun groupDormRooms(rooms: List<DormRoom>): List<DormGroup> {
    val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
    val sorted = rooms.map { it to dormWord.findAll(dormName(it.name)).map { word -> word.value }.toList() }
        .sortedWith { left, right ->
            val a = left.second
            val b = right.second
            val difference = (0 until minOf(a.size, b.size)).asSequence()
                .map { compareDormWord(a[it], b[it], collator) }.firstOrNull { it != 0 }
            difference ?: compareValues(a.size, b.size)
        }
    return sorted.map { it.first }.groupBy { dormFloor(it.name) }.entries
        .sortedWith(compareBy({ it.key.wing }, { it.key.number ?: Int.MAX_VALUE }))
        .map { DormGroup(it.key, it.value) }
}

data class DormSearch(val total: Int, val visible: List<DormRoom>)

fun findDormRooms(group: DormGroup, query: String): DormSearch {
    val q = dormName(query.take(32)).lowercase(Locale.ROOT)
    val hits = group.rooms.filter { dormName(it.name).lowercase(Locale.ROOT).contains(q) }
    return DormSearch(hits.size, hits.take(24))
}

