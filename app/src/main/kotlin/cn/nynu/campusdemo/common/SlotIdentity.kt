package cn.nynu.campusdemo.common
import cn.nynu.campusdemo.feature.timetable.Occurrence

internal data class SlotIdentity(
    val week: Int,
    val day: Int,
    val start: Int,
    val length: Int,
    val name: String,
    val room: String,
    val teacher: String,
    val code: String
) {
    internal data class Key(
        val week: Int, val day: Int, val start: Int, val length: Int,
        val name: String, val room: String, val teacher: String
    )

    internal fun matchKey(): Key = Key(week, day, start, length, name, room, teacher)
}

private data class Candidate<T>(val value: T, val slot: SlotIdentity, val index: Int)

internal fun <T> rebindSelectedSlots(
    selected: List<SlotIdentity>,
    latest: List<T>,
    identity: (T) -> SlotIdentity
): List<T>? {
    if (selected.isEmpty() || latest.isEmpty()) return null

    val buckets = HashMap<SlotIdentity.Key, MutableList<Candidate<T>>>()
    for (index in latest.indices) {
        val value = latest[index]
        val slot = identity(value)
        buckets.getOrPut(slot.matchKey()) { ArrayList() }.add(Candidate(value, slot, index))
    }

    val chosenLatestIndices = HashSet<Int>()
    val result = ArrayList<T>(selected.size)
    for (selectedSlot in selected) {
        val candidates = buckets[selectedSlot.matchKey()] ?: return null
        var uniqueMatch: Candidate<T>? = null
        for (candidate in candidates) {
            val candidateCode = candidate.slot.code
            val compatible = selectedSlot.code.isBlank() || candidateCode.isBlank() ||
                selectedSlot.code.equals(candidateCode, ignoreCase = true)
            if (compatible) {
                if (uniqueMatch != null) return null
                uniqueMatch = candidate
            }
        }
        val chosen = uniqueMatch ?: return null
        if (!chosenLatestIndices.add(chosen.index)) return null
        result.add(chosen.value)
    }
    return result
}

internal fun Occurrence.detailIdentity(): SlotIdentity =
    SlotIdentity(week, day, start, length, name, room, teacher, code)
