package cn.nynu.campusdemo

import android.content.Context
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal object WidgetToday {
    private val CLOCK: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
            .withZone(ZoneId.of("Asia/Shanghai"))
    private val DAYS = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    private val FOLLOWING = arrayOf(
        intArrayOf(
            R.id.widget_today_row_1,
            R.id.widget_today_time_1,
            R.id.widget_today_class_1,
            R.id.widget_today_room_1
        ),
        intArrayOf(
            R.id.widget_today_row_2,
            R.id.widget_today_time_2,
            R.id.widget_today_class_2,
            R.id.widget_today_room_2
        )
    )

    fun render(
        context: Context,
        today: LocalDate,
        window: WidgetWindow
    ): RemoteViews {
        val view = RemoteViews(context.packageName, R.layout.widget_today_card)
        view.setTextViewText(R.id.widget_today_weekday, DAYS[today.dayOfWeek.value - 1])
        val upcomingToday = window.lessons
        val hasClass = window.availability == WidgetAvailability.HAS_LESSONS
        view.setViewVisibility(R.id.widget_today_next, if (hasClass) View.VISIBLE else View.GONE)
        view.setViewVisibility(R.id.widget_today_empty, if (hasClass) View.GONE else View.VISIBLE)
        if (hasClass) {
            val lesson = upcomingToday[0]
            view.setTextViewText(
                R.id.widget_today_next_label,
                if (isApproximate(lesson)) "下节课 · 约" else "下节课"
            )
            view.setTextViewText(R.id.widget_today_next_time, startTime(lesson))
            view.setTextViewText(R.id.widget_today_next_class, lesson.name)
            view.setTextViewText(R.id.widget_today_next_room, roomOf(lesson))
        } else {
            view.setTextViewText(
                R.id.widget_today_empty,
                window.availability.emptyMessage(weekly = false)
            )
        }
        for (i in FOLLOWING.indices) {
            val ids = FOLLOWING[i]
            val visible = hasClass && i + 1 < upcomingToday.size
            view.setViewVisibility(ids[0], if (visible) View.VISIBLE else View.GONE)
            if (visible) {
                val lesson = upcomingToday[i + 1]
                view.setTextViewText(
                    ids[1],
                    (if (isApproximate(lesson)) "~" else "") + startTime(lesson)
                )
                view.setTextViewText(ids[2], WidgetCourseAliases.nativeDisplayName(lesson.name))
                view.setTextViewText(ids[3], roomOf(lesson))
            }
        }
        return view
    }

    private fun startTime(lesson: WidgetLesson): String {
        return CLOCK.format(Instant.ofEpochMilli(lesson.start))
    }

    private fun isApproximate(lesson: WidgetLesson): Boolean {
        return lesson.time.contains("所属时段")
    }

    private fun roomOf(lesson: WidgetLesson): String {
        return if (lesson.room.trim().isEmpty()) "教室待定" else lesson.room
    }
}
