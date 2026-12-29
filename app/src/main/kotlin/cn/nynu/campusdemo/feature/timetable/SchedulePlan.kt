package cn.nynu.campusdemo.feature.timetable
import cn.nynu.campusdemo.core.model.AssessmentMeta
import cn.nynu.campusdemo.feature.academic.StudyPlan
import cn.nynu.campusdemo.core.model.termKey

internal fun Schedule.withStudyPlan(plan: StudyPlan, planSynced: Long): Schedule {
    val current = termKey(termStart)
    // Reference / senior classes belong to a different cohort.
    val courses = plan.courses.filter { it.term == current }.distinct()
    if (courses.isEmpty()) return this
    val byCode = courses.filter { it.code.isNotBlank() }.groupBy { it.code.lowercase() }
    val byName = courses.groupBy { assessmentNameKey(it.name) }
    val newer = planSynced >= synced.toEpochMilli()
    fun combine(previous: String, incoming: String) =
        if (newer) incoming.ifBlank { previous } else previous.ifBlank { incoming }
    return copy(rows = rows.map { row ->
        val matches = if (row.code.isNotBlank()) byCode[row.code.lowercase()] else byName[assessmentNameKey(row.name)]
        val item = matches?.singleOrNull() ?: return@map row
        val method = when (item.method) {
            "考试" -> "考试"
            "考查", "考察" -> "考查"
            else -> ""
        }
        row.copy(code = row.code.ifBlank { item.code },
            method = combine(row.method, method),
            meta = AssessmentMeta(
                combine(row.meta.category, item.category.take(64)),
                combine(row.meta.credits, item.credits.take(24)),
                combine(row.meta.hours, item.hours.take(24)),
                if (method.isNotEmpty() && newer) "" else row.meta.note
            ))
    })
}
