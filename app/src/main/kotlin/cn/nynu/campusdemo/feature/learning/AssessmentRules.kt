package cn.nynu.campusdemo.feature.learning

import org.json.JSONObject

internal fun assessmentRules(term: String, reply: JSONObject): Map<String, String>? {
    if (!isValidTerm(term)) return null
    val replyTerm = reply.opt("term") as? String ?: return null
    if (replyTerm != term) return null

    val rules = reply.optJSONArray("rules") ?: return null
    if (rules.length() > 4096) return null

    val result = mutableMapOf<String, String>()
    for (i in 0 until rules.length()) {
        val item = rules.optJSONObject(i) ?: return null
        val course = item.opt("course") as? String ?: return null
        if (!isValidCourse(course)) return null
        val method = item.opt("method") as? String ?: return null
        if (!isValidMethod(method)) return null

        val key = course.lowercase()
        val previous = result[key]
        if (previous != null && previous != method) return null
        result[key] = method
    }
    return result
}

internal fun assessmentProposal(term: String, code: String, method: String, name: String = ""): JSONObject? {
    if (!isValidTerm(term)) return null
    if (!isValidCourse(code)) return null
    if (!isValidMethod(method)) return null

    return JSONObject().apply {
        put("term", term)
        put("course", code)
        put("method", method)
        // 课程名仅用于后台「课程反馈与规则」展示；超长或含控制字符时不上报，不阻塞纠错提交。
        val cleanName = name.trim()
        if (cleanName.isNotEmpty() && cleanName.length <= 80 && cleanName.none { it.code < 32 }) {
            put("name", cleanName)
        }
    }
}

private fun isValidTerm(term: String): Boolean {
    if (term.length != 6) return false
    for (i in 0..3) {
        val c = term[i]
        if (c !in '0'..'9') return false
    }
    return term[4] == '-' && (term[5] == '1' || term[5] == '2')
}

private fun isValidCourse(course: String): Boolean {
    if (course.length !in 1..64) return false
    for (c in course) {
        val valid = c in 'A'..'Z' ||
            c in 'a'..'z' ||
            c in '0'..'9' ||
            c == '_' ||
            c == '-'
        if (!valid) return false
    }
    return true
}

private fun isValidMethod(method: String): Boolean {
    return method == "考试" || method == "考查"
}
