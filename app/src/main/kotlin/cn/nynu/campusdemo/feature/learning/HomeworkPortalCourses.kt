package cn.nynu.campusdemo.feature.learning

import org.json.JSONArray
import org.json.JSONObject

/** Projects a course-list observation into the existing homework reader contract. */
internal object HomeworkPortalCourses {
    fun normalize(observed: JSONObject): JSONObject {
        if (!observed.has("courseFields")) return observed
        // The DOM reader found a visible active card with an unavailable name or official URL.
        if (observed.isNull("courseFields")) {
            return JSONObject().put("error", "有课程的作业入口无法识别")
        }

        val fields = observed.getJSONArray("courseFields")
        val courses = JSONArray()
        for (i in 0 until fields.length()) {
            val row = fields.getJSONArray(i)
            // Omitted date evidence retains the existing empty start-date value.
            courses.put(JSONObject().put("name", row.getString(0)).put("url", row.getString(1))
                .put("starts", if (row.length() == 2) "" else row.getString(2)))
        }
        return JSONObject().put("courses", courses)
    }
}
