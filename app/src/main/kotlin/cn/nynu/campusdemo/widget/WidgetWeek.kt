package cn.nynu.campusdemo

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate
import cn.nynu.campusdemo.feature.home.lessonMinutes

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

internal object WidgetWeek {
    private val DAYS = widgetWeekDays
    private val COLORS = intArrayOf(
        R.drawable.widget_week_course_mint,
        R.drawable.widget_week_course_lilac,
        R.drawable.widget_week_course_sky
    )
    private const val SLOTS = WIDGET_WEEK_MAX_SLOTS
    // Period labels are structural (1–2 … 9–10), not prose: size them in dp so system font
    // scaling cannot clip two-digit ranges in the narrow period column.
    private const val PERIOD_TEXT_DP = WIDGET_PERIOD_TEXT_DP

    fun render(
        context: Context,
        today: LocalDate,
        window: WidgetWindow,
        now: Long, size: PanelSize
    ): RemoteViews {
        val pkg = context.packageName
        val widget = RemoteViews(pkg, R.layout.widget_week_panel)
        widget.setTextViewText(R.id.widget_week_number, window.week?.let { "第 $it 周" }.orEmpty())
        widget.removeAllViews(R.id.widget_week_grid)
        val todayIndex = today.dayOfWeek.value - 1

        val header = RemoteViews(pkg, R.layout.widget_week_head_row)
        header.setTextViewText(R.id.week_period, "节")
        header.setTextViewTextSize(R.id.week_period, TypedValue.COMPLEX_UNIT_DIP, PERIOD_TEXT_DP)
        for (day in DAYS.indices) {
            val cell = cell(pkg, day == todayIndex)
            val date = today.plusDays((day - todayIndex).toLong())
            cell.setTextViewText(R.id.widget_week_label, DAYS[day] + " " + date.dayOfMonth)
            cell.setTextViewTextSize(R.id.widget_week_label, TypedValue.COMPLEX_UNIT_SP, 13f)
            if (day == todayIndex) {
                cell.setInt(R.id.widget_week_chip, "setBackgroundResource", R.drawable.widget_week_today_chip)
                cell.setTextColor(R.id.widget_week_label, Color.WHITE)
            }
            header.addView(R.id.widget_week_cells, cell)
        }
        widget.addView(R.id.widget_week_grid, header)

        val groups = List(SLOTS * DAYS.size) { mutableListOf<WidgetLesson>() }
        var rows = 4
        var upcoming: WidgetLesson? = null
        var hasCourses = false
        if (window.availability == WidgetAvailability.HAS_LESSONS) {
            for (lesson in window.lessons) {
                if (lesson.name.trim().isEmpty()) continue
                val day = lesson.date.dayOfWeek.value - 1
                if (day >= DAYS.size) continue
                // Android launchers have limited height. Adjacent paired periods share a row;
                // retain earlier empty rows and keep period 11+ courses in the overflow row.
                val slot = widgetWeekSlot(lesson.from) ?: continue
                rows = maxOf(rows, slot + 1)
                groups[slot * DAYS.size + day].add(lesson)
                hasCourses = true
                if (lesson.date == today && lesson.start > now && lessonMinutes(lesson.time) != null) {
                    val current = upcoming
                    if (current == null || lesson.start < current.start) upcoming = lesson
                }
            }
        }

        widget.setViewVisibility(R.id.widget_week_empty, if (hasCourses) View.GONE else View.VISIBLE)
        if (!hasCourses) {
            widget.setTextViewText(
                R.id.widget_week_empty,
                window.availability.emptyMessage(weekly = true)
            )
        }

        if (hasCourses) {
            if (size.height >= 450 && size.width >= 300) {
                val live = window.lessons.firstOrNull { now >= it.start && now < it.end }
                val focus = live ?: upcoming
                if (focus != null && lessonMinutes(focus.time) != null) {
                    val label = if (live == null) "下节" else "上课中"
                    widget.setTextViewText(R.id.widget_week_number, "$label ${focus.time}    第 ${window.week} 周")
                }
            }
            for (slot in 0 until rows) {
                val row = RemoteViews(pkg, R.layout.widget_week_row)
                row.setTextViewText(R.id.week_period, widgetPeriodLabel(slot))
                row.setTextViewTextSize(R.id.week_period, TypedValue.COMPLEX_UNIT_DIP, PERIOD_TEXT_DP)
                for (day in DAYS.indices) {
                    val cell = cell(pkg, day == todayIndex)
                    val courses = groups[slot * DAYS.size + day]
                    if (courses.isNotEmpty()) {
                        val next = upcoming
                        val live = courses.firstOrNull { now >= it.start && now < it.end }
                        val first = live ?: if (next != null && courses.contains(next)) next else courses[0]
                        cell.setTextViewText(R.id.widget_week_label, WidgetCourseAliases.nativeDisplayName(first.name))
                        if (live != null) cell.setTextColor(R.id.widget_week_label, Color.WHITE)
                        if (live != null) cell.setTextColor(R.id.widget_week_overflow, Color.WHITE)
                        val height = (size.height - 82) / rows
                        if (courses.size > 1) {
                            cell.setTextViewText(R.id.widget_week_overflow, "+" + (courses.size - 1))
                            cell.setViewVisibility(R.id.widget_week_overflow, View.VISIBLE)
                        } else if (height >= 49 && lessonMinutes(first.time) != null) {
                            val time = if (size.width >= 435 && height >= 61) first.time else first.time.take(5)
                            cell.setTextViewText(R.id.widget_week_overflow,time)
                            cell.show(R.id.widget_week_overflow,true)
                        }
                        cell.setInt(
                            R.id.widget_week_chip,
                            "setBackgroundResource",
                            if (live != null) R.drawable.widget_week_live else if (first === upcoming) R.drawable.widget_week_course_next
                            else COLORS[Math.floorMod(first.name.hashCode(), COLORS.size)]
                        )
                        val accessible = StringBuilder("周").append(DAYS[day])
                        for (course in courses) {
                            accessible.append("，第").append(course.from).append("节 ").append(course.name).append(" ").append(course.time).append(course.room)
                        }
                        cell.setContentDescription(R.id.widget_week_label, accessible.toString())
                    }
                    row.addView(R.id.widget_week_cells, cell)
                }
                widget.addView(R.id.widget_week_grid, row)
            }
        }
        return widget
    }

    private fun cell(pkg: String, today: Boolean): RemoteViews {
        val cell = RemoteViews(pkg, R.layout.widget_week_cell)
        if (today) {
            cell.setInt(R.id.widget_week_cell, "setBackgroundResource", R.drawable.widget_week_cell_today)
        }
        return cell
    }
}
