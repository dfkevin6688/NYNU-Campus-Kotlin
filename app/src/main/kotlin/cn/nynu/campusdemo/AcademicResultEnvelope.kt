package cn.nynu.campusdemo

import org.json.JSONException
import org.json.JSONObject

/** Local already-read WebView result envelope. No service, identity or permission decisions. */
internal class AcademicResultEnvelope private constructor(val document: JSONObject) {
    fun result(): JSONObject? = document.optJSONObject("result")

    companion object {
        /** A literal JS null means keep waiting. A missing callback string is a malformed result. */
        @JvmStatic
        @Throws(JSONException::class)
        fun parse(raw: String?): AcademicResultEnvelope? {
            if (raw == "null") return null
            if (raw == null) throw JSONException("Missing academic result")
            return AcademicResultEnvelope(JSONObject(raw))
        }

        @JvmStatic
        fun expectedField(classroom: Boolean, curriculum: Boolean, grades: Boolean): String = when {
            classroom -> "classroom"
            curriculum -> "curriculum"
            grades -> "grades"
            else -> "courses"
        }
    }
}
