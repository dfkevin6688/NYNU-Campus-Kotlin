package cn.nynu.campusdemo.feature.trajectory

import java.time.LocalDate
import java.time.YearMonth

internal enum class TracePeriod(val label: String, val days: Long? = null) {
    All("全部"), Week("近7天", 7), Month("近30天", 30), Date("日期"),
}

internal data class TraceDay(val day: LocalDate, val records: List<TraceRow>)

internal class TraceHistory(rows: List<TraceRow>) {
    val days = rows.sortedByDescending { it.time }
        .mapNotNull { row ->
            runCatching { LocalDate.parse(row.time.substringBefore(' ')) }
                .getOrNull()?.let { it to row }
        }
        .groupBy({ it.first }, { it.second })
        .map { (day, records) -> TraceDay(day, records) }

    val firstDate: LocalDate? = days.lastOrNull()?.day
    val lastDate: LocalDate? = days.firstOrNull()?.day
    val total: Int = days.sumOf { it.records.size }

    fun visible(period: TracePeriod, today: LocalDate, picked: LocalDate?): Map<YearMonth, List<TraceDay>> {
        val earliest = period.days?.let { today.minusDays(it - 1) }
        return days.filter {
            when {
                period == TracePeriod.Date -> it.day == picked
                earliest != null -> it.day in earliest..today
                else -> true
            }
        }.groupBy { YearMonth.from(it.day) }
    }
}

internal enum class TracePlaceKind { Library, Residence, Class, Dining, Gate, Place }

// Icon accent only; never produce a behavioral label from a place category.
internal fun tracePlaceKind(place: String): TracePlaceKind = when {
    listOf("图书馆", "阅览室").any { it in place } -> TracePlaceKind.Library
    listOf("宿舍", "学生公寓").any { it in place } -> TracePlaceKind.Residence
    listOf("教学楼", "逸夫楼", "教室").any { it in place } -> TracePlaceKind.Class
    listOf("食堂", "餐厅").any { it in place } -> TracePlaceKind.Dining
    listOf("校门", "门岗", "门禁", "东门", "南门", "西门", "北门").any { it in place } -> TracePlaceKind.Gate
    else -> TracePlaceKind.Place
}
