package cn.nynu.campusdemo.common

import java.util.Locale
import cn.nynu.campusdemo.core.model.AssessmentMeta
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.Schedule

internal class LocalCourseMatch<T, K>(
    items: List<T>,
    private val label: (T) -> String,
    private val code: (T) -> String,
    private val content: (T) -> K
) {
    private val byExactName: Map<String, List<T>> = items.groupBy { label(it) }

    fun previous(name: String, requestedCode: String): T? {
        val exactNameCandidates = byExactName[name] ?: return null
        val filtered = if (requestedCode.isNotBlank()) {
            exactNameCandidates.filter { item ->
                code(item).isNotBlank() && code(item).equals(requestedCode, ignoreCase = true)
            }
        } else exactNameCandidates

        val uniqueByKey = LinkedHashMap<Pair<String, K>, T>()
        for (item in filtered) {
            // A course code is opaque. Never strip suffixes or merge different codes.
            uniqueByKey.putIfAbsent(code(item).lowercase(Locale.ROOT) to content(item), item)
            if (uniqueByKey.size > 1) return null
        }
        return uniqueByKey.values.singleOrNull()
    }
}

internal fun keepKnownLessonDetails(fresh: Schedule, previous: Schedule?): Schedule {
    if (previous == null || previous.termStart != fresh.termStart || previous.owner != fresh.owner)
        return fresh
    val known = LocalCourseMatch(previous.rows, Occurrence::name, Occurrence::code) {
        it.method to it.meta
    }
    return fresh.copy(rows = fresh.rows.map { row ->
        val prior = known.previous(row.name, row.code) ?: return@map row
        row.copy(code = row.code.ifBlank { prior.code }, method = row.method.ifBlank { prior.method },
            meta = AssessmentMeta(
                category = row.meta.category.ifBlank { prior.meta.category },
                credits = row.meta.credits.ifBlank { prior.meta.credits },
                hours = row.meta.hours.ifBlank { prior.meta.hours },
                note = row.meta.note.ifBlank {
                    prior.meta.note.takeIf { row.method.isBlank() || row.method == prior.method }.orEmpty()
                }
            ))
    })
}
