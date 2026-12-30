package cn.nynu.campusdemo.widget

internal val widgetWeekDays = arrayOf("一", "二", "三", "四", "五")
internal const val WIDGET_WEEK_SLOTS = 5
internal const val WIDGET_WEEK_OVERFLOW_SLOT = WIDGET_WEEK_SLOTS
internal const val WIDGET_WEEK_MAX_SLOTS = WIDGET_WEEK_SLOTS + 1
internal const val WIDGET_PERIOD_WIDTH_DP = 32
internal const val WIDGET_PERIOD_TEXT_DP = 10f
// Five paired rows cover periods 1–2 … 9–10. The school portal also publishes an 11th
// evening period (and imported rows may carry later numbers): keep them in one overflow
// row instead of silently dropping a legal course.
internal fun widgetPeriodLabel(slot: Int): String = when (slot) {
    in 0 until WIDGET_WEEK_SLOTS -> "${2 * slot + 1}–${2 * slot + 2}"
    WIDGET_WEEK_OVERFLOW_SLOT -> "11+"
    else -> ""
}

internal fun widgetWeekSlot(from: Int): Int? = when {
    from < 1 -> null
    from <= 10 -> (from - 1) / 2
    else -> WIDGET_WEEK_OVERFLOW_SLOT
}
