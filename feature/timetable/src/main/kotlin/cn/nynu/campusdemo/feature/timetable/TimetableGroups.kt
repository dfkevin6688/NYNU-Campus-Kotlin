package cn.nynu.campusdemo.feature.timetable

import cn.nynu.campusdemo.core.model.Occurrence

// Merge intersecting intervals for display only. Detail always lists every original record.
fun gridGroups(dayRows: List<Occurrence>): List<List<Occurrence>> {
    val result = mutableListOf<MutableList<Occurrence>>()
    var end = 0
    for (row in dayRows.sortedBy { it.start }) {
        if (row.start >= end) result.add(mutableListOf())
        result.last().add(row)
        end = maxOf(end, row.start + row.length)
    }
    return result
}
