package cn.nynu.campusdemo.core.model

fun weekRanges(weeks: Set<Int>): String {
    val valid = weeks.filter { it in 1..24 }.sorted()
    if (valid.isEmpty()) return ""

    val ranges = mutableListOf<IntRange>()
    var rangeStart = valid.first()
    var previous = valid.first()

    for (index in 1 until valid.size) {
        val current = valid[index]
        if (current == previous + 1) {
            previous = current
        } else {
            ranges += rangeStart..previous
            rangeStart = current
            previous = current
        }
    }
    ranges += rangeStart..previous

    val text = ranges.joinToString("、") { range ->
        if (range.first == range.last) {
            range.first.toString()
        } else {
            "${range.first}–${range.last}"
        }
    }
    return text
}
