package cn.nynu.campusdemo

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate

internal object WidgetWeek {
    private val DAYS = arrayOf("一", "二", "三", "四", "五")
    private val COLORS = intArrayOf(
        R.drawable.widget_week_course_mint,
        R.drawable.widget_week_course_lilac,
        R.drawable.widget_week_course_sky
    )
    private const val SLOTS = 6

    fun render(
        context: Context,
        today: LocalDate,
        window: WidgetWindow,
        now: Long
    ): RemoteViews {
        val pkg = context.packageName
        val widget = RemoteViews(pkg, R.layout.widget_week_panel)
        widget.setTextViewText(R.id.widget_week_number, window.week?.let { "第 $it 周" }.orEmpty())
        widget.removeAllViews(R.id.widget_week_grid)
        val todayIndex = today.dayOfWeek.value - 1

        val header = RemoteViews(pkg, R.layout.widget_week_head_row)
        for (day in DAYS.indices) {
            val cell = cell(pkg, day == todayIndex)
            cell.setTextViewText(R.id.widget_week_label, DAYS[day])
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
                // Android launchers have limited height. Adjacent periods share a row;
                // retain earlier empty rows and keep all evening courses in the last rows.
                val slot = minOf(SLOTS - 1, maxOf(0, (lesson.from - 1) / 2))
                rows = maxOf(rows, slot + 1)
                groups[slot * DAYS.size + day].add(lesson)
                hasCourses = true
                if (lesson.date == today && lesson.start > now) {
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
            for (slot in 0 until rows) {
                val row = RemoteViews(pkg, R.layout.widget_week_row)
                for (day in DAYS.indices) {
                    val cell = cell(pkg, day == todayIndex)
                    val courses = groups[slot * DAYS.size + day]
                    if (courses.isNotEmpty()) {
                        val next = upcoming
                        val first = if (next != null && courses.contains(next)) next else courses[0]
                        cell.setTextViewText(R.id.widget_week_label, WidgetCourseAliases.nativeDisplayName(first.name))
                        if (courses.size > 1) {
                            cell.setTextViewText(R.id.widget_week_overflow, "+" + (courses.size - 1))
                            cell.setViewVisibility(R.id.widget_week_overflow, View.VISIBLE)
                        }
                        cell.setInt(
                            R.id.widget_week_chip,
                            "setBackgroundResource",
                            if (first === upcoming) R.drawable.widget_week_course_next
                            else COLORS[Math.floorMod(first.name.hashCode(), COLORS.size)]
                        )
                        val accessible = StringBuilder("周").append(DAYS[day])
                        for (course in courses) {
                            accessible.append("，第").append(course.from).append("节 ").append(course.name)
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
