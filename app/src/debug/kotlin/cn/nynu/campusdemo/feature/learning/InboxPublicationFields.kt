package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Read-only interpretation of visible notification fields; navigation and active ticket fencing remain in LearningInbox. */
internal object InboxPublicationFields {
    private val noticeId = Regex("[a-fA-F0-9]{32}")
    private val numericId = Regex("[0-9]{1,20}")
    private val quotedCourse = Regex("《([^》]{1,170})》")
    private val assignment = Regex("作业|截止|即将|到期|提醒|提交")
    private val deadline = Regex("截止|即将|到期")

    // Same end-of-string whitespace as the official page previously applied through JS trim().
    private fun String.pageTrim() = trim { it in '\u0009'..'\u000D' || it in '\u2000'..'\u200A' ||
        it in " \u00A0\u1680\u2028\u2029\u202F\u205F\u3000\uFEFF" }
    fun normalize(raw: String?): String? {
        if (raw == null || raw.length > 150_000) return null
        return try {
            val fields = JSONObject(raw).getJSONArray("noticeFields")
            if (fields.length() > 20) return null
            val rows = JSONArray()
            for (i in 0 until fields.length()) {
                val row = fields.optJSONObject(i) ?: continue
                val id = row.optString("id")
                val title = (row.opt("title") as? String)?.pageTrim().orEmpty()
                if (!noticeId.matches(id) || title.isEmpty()) continue
                val course = quotedCourse.find(title)?.groupValues?.get(1)?.pageTrim().orEmpty()
                fun identifier(key: String) = (row.opt(key) as? String)?.takeIf(numericId::matches).orEmpty()
                val courseId = identifier("courseId")
                val workId = identifier("workId")
                if (!assignment.containsMatchIn(title) && course.isEmpty() && courseId.isEmpty() && workId.isEmpty()) continue
                rows.put(JSONObject().put("id", id).put("title", title.take(300)).put("course", course)
                    .put("courseId", courseId).put("classId", identifier("classId")).put("workId", workId)
                    .put("href", row.optString("href")).put("time", row.optString("time"))
                    .put("kind", if (deadline.containsMatchIn(title)) "deadline" else "assignment"))
            }
            JSONObject().put("publications",rows).toString()
        } catch (_: JSONException) { null }
    }
}
