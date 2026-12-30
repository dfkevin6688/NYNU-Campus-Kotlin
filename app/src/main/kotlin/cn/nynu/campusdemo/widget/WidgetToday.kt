package cn.nynu.campusdemo.widget

import cn.nynu.campusdemo.widget.WidgetWindow

import java.time.Instant
import java.time.format.DateTimeFormatter
import cn.nynu.campusdemo.feature.home.DailyPlan
import cn.nynu.campusdemo.feature.home.remaining
import cn.nynu.campusdemo.feature.home.lessonMinutes
import cn.nynu.campusdemo.core.model.conflicts
import cn.nynu.campusdemo.feature.home.periodLabel
import cn.nynu.campusdemo.Panel

internal fun courseContent(panel: Panel, plan: DailyPlan, window: WidgetWindow, now: Long): WidgetContent {
    val today = plan.date
    val date = today.format(DateTimeFormatter.ofPattern("M月d日")) + " 周" +
        "一二三四五六日"[today.dayOfWeek.value - 1]
    val banner = date + (window.week?.let { "  第 $it 周" } ?: "")
    val remaining = plan.remaining(Instant.ofEpochMilli(now))
    val head = plan.featured?.takeIf { panel != Panel.Next || it in remaining } ?: remaining.firstOrNull()
    if (head == null) {
        // Preserve explicitly covered historical weeks (21–24) handled by WidgetWindow.
        if (!plan.available && window.week != null && window.week > 20) {
            val legacy = window.lessons.firstOrNull()
            if (legacy != null) return WidgetContent(banner,legacy.name,legacy.room,
                time = if (lessonMinutes(legacy.time) == null) "时间待确认" else legacy.time)
        }
        val message = when {
            !plan.available -> window.availability.emptyMessage(false)
            plan.today.isEmpty() -> "今天没有课程"
            else -> "今日课程已结束"
        }
        return WidgetContent(banner, message, "查看课表 ›")
    }
    val status = when {
        head !in remaining -> plan.status
        lessonMinutes(head.time) == null -> "时间待确认"
        plan.status == "正在上课" -> "正在上课"
        else -> "下一节课"
    }
    val follow = if (panel != Panel.Next) emptyList() else remaining.filterNot { it === head }.take(2).map {
        val label = if (conflicts(listOf(head), it)) "冲突 " else ""
        "$label${it.periodLabel()}   ${it.name}   ${it.room}"
    }
    val title = when (panel) {
        Panel.Scenic -> banner
        Panel.Next -> "$status    $date"
        else -> status
    }
    return WidgetContent(title, head.name, head.room.ifBlank { "地点待定" },
        if (panel == Panel.Scenic) status else follow.getOrNull(0).orEmpty(),
        follow.getOrNull(1).orEmpty(), time = head.periodLabel())
}
