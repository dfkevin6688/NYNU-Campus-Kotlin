package cn.nynu.campusdemo.feature.academic

data class RoomWeekBand(val start: Int, val end: Int, val occupied: Boolean?)

private val periodPattern = Regex("(?:第\\s*)?([1-9][0-9]?)(?:\\s*节)?")

fun roomPeriodNumber(label: String): Int? =
    periodPattern.matchEntire(label.trim())?.groupValues?.get(1)?.toInt()

/** Only merge adjacent, proven consecutive periods on the same day. */
fun roomWeekBands(schedule: List<Pair<String, List<Boolean>>>, day: Int): List<RoomWeekBand> {
    if (schedule.isEmpty()) return emptyList()
    val out = mutableListOf<RoomWeekBand>()
    var start = 0
    var occupied = schedule[0].second.getOrNull(day)
    var previous = roomPeriodNumber(schedule[0].first)
    for (index in 1 until schedule.size) {
        val next = schedule[index].second.getOrNull(day)
        val period = roomPeriodNumber(schedule[index].first)
        if (next != occupied || previous == null || period != previous + 1) {
            out.add(RoomWeekBand(start, index - 1, occupied))
            start = index
            occupied = next
        }
        previous = period
    }
    out.add(RoomWeekBand(start, schedule.lastIndex, occupied))
    return out
}
