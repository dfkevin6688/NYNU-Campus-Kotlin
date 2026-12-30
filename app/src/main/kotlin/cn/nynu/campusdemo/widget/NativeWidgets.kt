package cn.nynu.campusdemo.widget

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import cn.nynu.campusdemo.core.model.Schedule
import cn.nynu.campusdemo.feature.home.lessonMinutes

private val SH_OFFSET = ZoneId.of("Asia/Shanghai")
private val TIME_SEP = Regex("\\s*[–\\-~～至]\\s*")

private fun occurrenceDate(termStart: LocalDate, week: Int, day: Int): LocalDate =
    termStart.plusWeeks((week - 1).toLong()).plusDays((day - 1).toLong())

private fun startMillis(date: LocalDate, time: String): Long {
    // 与首页/组件窗口共用同一起止解析：门户精确区间可取到准确开始分钟，其余格式沿用旧解析。
    val precise = lessonMinutes(time)?.first
    if (precise != null) {
        return date.atTime(LocalTime.of(precise / 60, precise % 60))
            .atZone(SH_OFFSET).toInstant().toEpochMilli()
    }
    val parts = time.trim().split(TIME_SEP)
    if (parts.isEmpty()) return 0L
    return try {
        val t = LocalTime.parse(parts[0].trim().padStart(5, '0'))
        date.atTime(t).atZone(SH_OFFSET).toInstant().toEpochMilli()
    } catch (e: Exception) {
        0L
    }
}

internal fun widgetPayload(schedule: Schedule?): String = widgetProjection(schedule).toString()

internal fun widgetProjection(schedule: Schedule?): JSONObject {
    val root = JSONObject()
    val coverage = schedule?.covered.orEmpty().filter { it in 1..24 }.toSet()
    root.put("school", coverage.isNotEmpty())
    root.put("term", schedule?.termStart?.toString() ?: "")
    val coveredArr = JSONArray()
    coverage.sorted().forEach { coveredArr.put(it) }
    root.put("covered", coveredArr)
    val lessons = JSONArray()
    if (schedule != null) {
        val termStart = schedule.termStart
        schedule.rows.sortedWith(compareBy({ it.week }, { it.day }, { it.start })).forEach { o ->
            if (o.week !in coverage) return@forEach
            val date = occurrenceDate(termStart, o.week, o.day)
            val lesson = JSONObject()
            lesson.put("date", date.toString())
            lesson.put("start", startMillis(date, o.time))
            lesson.put("time", o.time)
            lesson.put("from", o.start)
            lesson.put("to", o.start + o.length - 1)
            lesson.put("name", o.name.trim())
            lesson.put("room", o.room.trim().take(100))
            lessons.put(lesson)
        }
    }
    root.put("lessons", lessons)
    return root
}
