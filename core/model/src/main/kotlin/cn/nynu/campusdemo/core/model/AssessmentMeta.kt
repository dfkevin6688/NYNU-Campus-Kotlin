package cn.nynu.campusdemo.core.model

import org.json.JSONObject

/** Assessment metadata attached to a timetable occurrence; no Android/UI dependency. */
data class AssessmentMeta(
    val category: String = "",
    val credits: String = "",
    val hours: String = "",
    val note: String = ""
) {
    companion object {
        private const val CATEGORY_LIMIT = 64
        private const val CREDITS_LIMIT = 24
        private const val HOURS_LIMIT = 24
        private const val NOTE_LIMIT = 300

        fun from(value: JSONObject?): AssessmentMeta {
            if (value == null) return AssessmentMeta()
            return AssessmentMeta(
                category = value.readText("category", CATEGORY_LIMIT),
                credits = value.readText("credits", CREDITS_LIMIT),
                hours = value.readText("hours", HOURS_LIMIT),
                note = value.readText("note", NOTE_LIMIT)
            )
        }

        private fun JSONObject.readText(name: String, limit: Int): String {
            val raw = opt(name)
            if (raw == null || raw === JSONObject.NULL) return ""
            return when (raw) {
                is String -> raw.trim().take(limit)
                is Number -> if (raw.isFiniteNumber()) raw.toString().trim().take(limit) else ""
                else -> ""
            }
        }

        private fun Number.isFiniteNumber(): Boolean = when (this) {
            is Double -> isFinite()
            is Float -> isFinite()
            else -> true
        }
    }

    fun lines(): List<String> {
        val result = ArrayList<String>(4)
        if (category.isNotEmpty()) result.add("课程类别    $category")
        if (credits.isNotEmpty()) result.add("学分    $credits")
        if (hours.isNotEmpty()) result.add("总学时    $hours")
        if (note.isNotEmpty()) result.add(note)
        return result
    }
}
