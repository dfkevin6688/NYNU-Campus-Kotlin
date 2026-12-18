package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject

/** The bridge reads DOM; Kotlin alone owns ID aliases, encounter order and merge semantics. */
internal object InboxDetailFields {
    private val aliases = mapOf(
        "courseid" to "courseId", "course_id" to "courseId",
        "classid" to "classId", "clazzid" to "classId", "class_id" to "classId",
        "workid" to "workId", "work_id" to "workId",
    )
    fun script(reader: String) = "("+reader.trim()+")("+JSONArray(aliases.keys.toList())+")"
    fun merge(row: JSONObject, data: JSONObject) {
        val course = data.opt("course") as? String
        if (!course.isNullOrEmpty() && row.optString("course").isEmpty()) row.put("course", course)
        val values = data.optJSONArray("values") ?: return
        for (i in 0 until minOf(values.length(), aliases.size)) {
            val pair = values.optJSONArray(i) ?: continue
            val target = aliases[pair.opt(0) as? String] ?: continue
            val value = pair.opt(1) as? String ?: continue
            if (value.isNotEmpty() && row.optString(target).isEmpty()) row.put(target,value)
        }
    }
}
