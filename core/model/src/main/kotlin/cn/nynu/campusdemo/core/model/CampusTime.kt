package cn.nynu.campusdemo.core.model

import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Shared campus time value type. Pure JVM so business rules can be tested without Android. */
val campusZone: ZoneId = ZoneId.of("Asia/Shanghai")

fun campusDay(clock: Clock = Clock.system(campusZone)): LocalDate = LocalDate.now(clock)

private val ownerPattern = Regex("[a-zA-Z0-9-]{4,40}")
fun validOwner(id: String): Boolean = id.matches(ownerPattern)

object CampusClock {
    private val publishedTermStarts = listOf(LocalDate.of(2026, 9, 7), LocalDate.of(2027, 2, 22))

    // Keep the conservative fallback for an unknown half-period.
    private val morning = listOf("08:00–08:45", "08:55–09:40", "10:00–10:45", "10:55–11:40")
    private val summer = listOf("15:00–16:30", "16:50–18:20", "19:30–21:00")
    private val winter = listOf("14:20–15:50", "16:10–17:40", "19:00–20:30")

    data class SeasonalBell(val periods: String, val winter: String, val summer: String)

    /** Same grouped times used by the grid; no second copy in the school calendar dialog. */
    fun seasonalBells(): List<SeasonalBell> = morning.mapIndexed { i, time ->
        SeasonalBell((i + 1).toString(), time, time)
    } + winter.indices.map { i ->
        SeasonalBell("${5 + i * 2}–${6 + i * 2}", winter[i], summer[i])
    }

    fun week(start: LocalDate, day: LocalDate): Int? =
        ChronoUnit.DAYS.between(start, day).takeIf { it in 0L..139L }?.let { it.toInt() / 7 + 1 }

    fun publishedTermStart(day: LocalDate): LocalDate? =
        publishedTermStarts.firstOrNull { week(it, day) != null }

    fun range(day: LocalDate, start: Int, length: Int, slots: List<String>): String {
        val end = start + length - 1
        if (end > 10 && end > slots.size) return ""
        if (end > 10) return slots[start - 1].substringBefore('–') + "–" +
            slots[end - 1].substringAfter('–') + "（门户）"
        val season = if (day.monthValue in 5..9) summer else winter
        var approximate = false
        fun bell(slot: Int, opening: Boolean): String {
            val group = if (slot <= 4) morning[slot - 1] else season[(slot - 5) / 2]
            val from = group.substringBefore('–')
            val to = group.substringAfter('–')
            if (slot <= 4 || opening == (slot % 2 == 1)) return if (opening) from else to
            val offset = (slot - 5) / 2 * 2 + 4
            val first = slots.getOrNull(offset)
            val second = slots.getOrNull(offset + 1)
            if (first != null && second != null && first.substringAfter('–') == second.substringBefore('–')) {
                val a = LocalTime.parse(first.substringBefore('–'))
                val b = LocalTime.parse(first.substringAfter('–'))
                val c = LocalTime.parse(second.substringAfter('–'))
                if (b > a && c > b && a.until(c, ChronoUnit.MINUTES) == 90L)
                    return LocalTime.parse(from).plusMinutes(a.until(b, ChronoUnit.MINUTES)).toString()
            }
            approximate = true
            return if (opening) from else to
        }
        val span = bell(start, true) + "–" + bell(end, false)
        return if (approximate) "$span（所属时段）" else span
    }
}
