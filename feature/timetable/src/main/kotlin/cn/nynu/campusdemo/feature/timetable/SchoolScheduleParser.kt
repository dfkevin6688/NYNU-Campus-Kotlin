package cn.nynu.campusdemo.feature.timetable

import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.core.model.ecmaSchoolWhitespace

class SchoolScheduleParseException(message: String) : IllegalArgumentException(message)

/** Normalizes the official grid into the existing v2 course rows. */
object SchoolScheduleParser {
    internal data class LessonTime(val day: Int, val start: Int, val length: Int, val rule: String, val weeks: List<Int>)

    private data class Course(val name: String, val code: String, val room: String,
                              val teacher: String, val time: LessonTime) {
        fun json(): JSONObject = JSONObject().put("name", name).apply {
            if (code.isNotEmpty()) put("code", code)
            put("room", room).put("teacher", teacher).put("day", time.day)
                .put("start", time.start).put("length", time.length).put("rule", time.rule)
                .put("weeks", JSONArray(time.weeks)).put("ruleWeeks", JSONArray(time.weeks))
        }
    }

    private val timePattern = Regex("""\[([^\]]+)周\](?:\(([单双奇偶])\))?(?:星期|周)?([一二三四五六日天])\[(\d+)(?:[-–~至](\d+))?节\]""")
    private val weekPattern = Regex("""(\d+)(?:[-~–至](\d+))?""")
    private val cellId = Regex("""weekly0([1-7])_(\d+)""")
    private val codePrefix = Regex("""^\[([a-zA-Z\d]+)\]""")
    private const val weekdays = "一二三四五六日天"

    internal fun lessonTime(value: String, slotCount: Int): LessonTime {
        val text = Normalizer.normalize(value, Normalizer.Form.NFKC).filterNot(::ecmaSchoolWhitespace)
        val match = timePattern.matchEntire(text) ?: invalid("暂时无法识别教务平台返回的上课时间")
        val (weekText, parity, weekday, first, last) = match.destructured
        val remainder = when (parity) {
            "单", "奇" -> 1
            "双", "偶" -> 0
            else -> null
        }
        val weeks = sortedSetOf<Int>()
        for (part in weekText.split(',', '、')) {
            val (begin, end) = weekPattern.matchEntire(part)?.destructured
                ?: invalid("教务平台的周次格式无法识别")
            val lo = begin.toIntOrNull() ?: invalid("教学周超出支持范围")
            val hi = end.ifEmpty { begin }.toIntOrNull() ?: invalid("教学周超出支持范围")
            if (lo < 1 || hi > 24 || hi < lo) invalid("教学周超出支持范围")
            for (week in lo..hi) {
                if (remainder == null || week % 2 == remainder) weeks.add(week)
            }
        }
        val start = first.toIntOrNull() ?: invalid("课程的周次或节次不完整")
        val end = last.ifEmpty { first }.toIntOrNull() ?: invalid("课程的周次或节次不完整")
        if (weeks.isEmpty() || start < 1 || end > slotCount || end < start) invalid("课程的周次或节次不完整")
        val day = minOf(7, weekdays.indexOf(weekday) + 1)
        val rule = weekText + "周" + if (parity.isEmpty()) "" else "($parity)"
        return LessonTime(day, start, end - start + 1, rule, weeks.toList())
    }

    internal fun courses(raw: JSONObject, slotCount: Int): JSONArray {
        val cells = raw.getJSONArray("cells")
        if (cells.length() != raw.get("occupiedCells")) invalid("部分课表单元格缺少排课明细")
        val courses = linkedSetOf<Course>()
        for (index in 0 until cells.length()) {
            val cell = cells.getJSONArray(index)
            val (weekday, period) = cellId.matchEntire(cell.getString(0))?.destructured
                ?: invalid("课表单元格格式有变化")
            val day = weekday.toInt()
            val slot = period.toIntOrNull() ?: invalid("上课时间与官方课表位置不一致")
            val fields = cell.getJSONArray(1)
            var name: String? = null
            var code = ""
            var room = ""
            var teacher = ""
            var time = ""

            fun addCourse() {
                val courseName = name ?: return
                if (courseName.isEmpty() || time.isEmpty()) invalid("教务排课缺少课程名或时间")
                val lesson = lessonTime(time, slotCount)
                if (lesson.day != day || slot !in lesson.start until lesson.start + lesson.length)
                    invalid("上课时间与官方课表位置不一致")
                courses.add(Course(courseName, code, room, teacher, lesson))
            }

            for (line in 0 until fields.length()) {
                val field = fields.getJSONArray(line)
                val label = field.getString(0).trim(::ecmaSchoolWhitespace)
                val value = field.getString(1).trim(::ecmaSchoolWhitespace)
                if (label == "课程名称") {
                    addCourse()
                    val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC)
                    val prefix = codePrefix.find(normalized)
                    val suffix = prefix?.let { normalized.substring(it.range.last + 1) }.orEmpty()
                    val named = suffix.trimStart(::ecmaSchoolWhitespace).ifEmpty { suffix.takeLast(1) }
                        .takeIf { it.isNotEmpty() && it.none { ch -> ch in "\r\n\u2028\u2029" } }
                    name = named ?: value
                    code = if (named != null) prefix!!.groupValues[1] else ""
                    room = ""
                    teacher = ""
                    time = ""
                } else if (name != null) when (label) {
                    "课程代码", "课程编号" -> code = value
                    "上课时间" -> time = value
                    "上课地点" -> room = value
                    "任课教师" -> teacher = value
                }
            }
            if (name == null) invalid("教务课表单元格内缺少课程明细")
            addCourse()
        }
        if (courses.isEmpty()) invalid("教务平台未返回有效排课，已保留本机课表")
        return JSONArray(courses.sortedWith(compareBy({ it.time.day }, { it.time.start })).map(Course::json))
    }

    /** Only the compatibility matcher needs the timetable's course labels in the page. */
    fun assessmentInput(schedule: JSONObject, native: Boolean): JSONObject =
        JSONObject().put("term", schedule.getString("term")).apply {
            if (!native) {
                val courses = schedule.getJSONArray("courses")
                val labels = JSONArray()
                for (index in 0 until courses.length()) {
                    val course = courses.getJSONObject(index)
                    val label = JSONObject().put("name", course.getString("name"))
                    if (course.has("code")) label.put("code", course.getString("code"))
                    labels.put(label)
                }
                put("courses", labels)
            }
        }

    fun attachAssessment(schedule: JSONObject, assessment: JSONObject): JSONObject {
        for (key in listOf("schoolAccount", "schoolName", "assessmentSource", "assessment", "assessmentError")) {
            if (assessment.has(key)) schedule.put(key, assessment.get(key))
        }
        return schedule
    }

    private fun invalid(message: String): Nothing = throw SchoolScheduleParseException(message)
}
