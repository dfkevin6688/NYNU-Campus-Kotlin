package cn.nynu.campusdemo.feature.learning

import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale

/**
 * Official course-list shortlist, not the task display filter: the latter follows courses.js
 * whitespace and accounts for the user's explicit selections. Unmatched ≠ no assignments.
 */
internal class HomeworkCourseScope(private val start: LocalDate, courses: Iterable<String>) {
    private val term = if (start.monthValue >= 8) "${start.year}-1" else "${start.year - 1}-2"
    private val names = courses.mapNotNullTo(mutableSetOf()) { nameKey(it).takeIf(String::isNotEmpty) }

    fun hasNames() = names.isNotEmpty()

    fun matches(name: String, starts: String): Boolean {
        val label = semester(name)
        if (label.isNotEmpty()) return label == term
        if (nameKey(name) in names) return true
        return try {
            val date = LocalDate.parse(starts)
            date >= start && date < start.plusDays(140)
        } catch (_: DateTimeException) {
            false
        }
    }

    companion object {
        private val season = Regex("""(20\d{2})年?([春秋])""")
        private val yearTerm = Regex(
            """(?<!\d)(20\d{2}|\d{2})[-/](20\d{2}|\d{2})(?:[-/(]|学年第?)([12一二])(?:学期)?(?!\d)"""
        )
        private val suffix = Regex(
            """[-_:]?(?:\(?(?:20\d{2}年?[春秋](?:季|期|学期)?|(?:20\d{2}|\d{2})[-/](?:20\d{2}|\d{2})(?:[-/(]|学年第?)[12一二](?:学期)?)\)?)$"""
        )

        @JvmStatic fun normalize(value: String): String {
            val text = Normalizer.normalize(value, Normalizer.Form.NFKC)
            return buildString(text.length) {
                for (ch in text) {
                    // All Java whitespace and space characters are in the BMP; retain surrogate pairs.
                    if (ch.isWhitespace() || ch == '\u0085') continue
                    append(if (ch == '—' || ch == '–') '-' else ch)
                }
            }.lowercase(Locale.ROOT)
        }

        @JvmStatic fun nameKey(name: String) = normalize(name).replaceFirst(suffix, "")
            .replace("中国近现代史纲要", "中国近代史纲要")

        @JvmStatic fun semester(name: String): String {
            val value = normalize(name)
            yearTerm.find(value)?.destructured?.let { (start, end, half) ->
                val first = start.toInt() % 100 + 2000
                if (end.toInt() % 100 == (first + 1) % 100)
                    return first.toString() + if (half in "1一") "-1" else "-2"
            }
            val (year, half) = season.find(value)?.destructured ?: return ""
            return if (half == "秋") year + "-1" else (year.toInt() - 1).toString() + "-2"
        }
    }
}
