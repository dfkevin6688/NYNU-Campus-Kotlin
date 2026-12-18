package cn.nynu.campusdemo.feature.library

import java.time.LocalDate

/** 单纯按校历日给出阅读提示；续借资格仍只认馆方。无法确定日期则原样显示。 */
internal data class LibraryDue(val label: String, val days: Long?) {
    val remaining: String? get() = when {
        days == null -> null
        days < 0 -> "逾期 ${-days} 天"
        days == 0L -> "今天到期"
        else -> "剩余 $days 天"
    }
}

private val duePattern = Regex(
    """([0-9]{4})([-/年])([0-9]{1,2})([-/月])([0-9]{1,2})(日?)(?:[ T]((?:[01][0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9])?))?"""
)

internal fun libraryDue(raw: String, today: LocalDate): LibraryDue {
    val fallback = LibraryDue(raw.ifBlank { "未提供" }, null)
    val parts = duePattern.matchEntire(raw.trim())?.groupValues ?: return fallback
    if (parts[2] + parts[4] + parts[6] !in setOf("--", "//", "年月日")) return fallback
    val date = runCatching { LocalDate.of(parts[1].toInt(), parts[3].toInt(), parts[5].toInt()) }
        .getOrNull()?.takeIf { it.year > 0 } ?: return fallback
    val label = buildString {
        if (date.year != today.year) append("${date.year}年")
        append("${date.monthValue}月${date.dayOfMonth}日")
        if (parts[7].isNotEmpty()) append(" ${parts[7]}")
    }
    return LibraryDue(label, date.toEpochDay() - today.toEpochDay())
}
