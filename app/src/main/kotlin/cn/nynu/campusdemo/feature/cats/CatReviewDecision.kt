package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

internal fun catReviewDecision(input: JSONObject): JSONObject {
    val kind = input.optString("kind")
    val own = input.optBoolean("own")
    val mark = input.optBoolean("mark")
    val loading = input.optBoolean("loading")
    val advancing = input.optBoolean("advancing")
    val busy = input.optBoolean("busy")
    val index = input.optInt("index", -1)
    val length = input.optInt("length")
    val pending = input.optInt("pending")
    val reachedEnd = input.optBoolean("reachedEnd")

    val legal = kind == "note" || kind == "photo" || kind == "appeal"
    val operable = legal && index >= 0 && index < length && !loading && !advancing && !busy

    val heading = when (kind) {
        "appeal" -> "这条纠错成立吗？"
        "note" -> "是否采用这段介绍？"
        "photo" -> if (mark) "标记的这只猫身份正确吗？" else "照片里有这只猫吗？"
        else -> ""
    }

    return JSONObject().apply {
        put("canVote", operable && !own)
        put("heading", heading)
        put("previous", operable && index > 0)
        put("next", operable && (index + 1 < length || (!reachedEnd && pending > length)))
    }
}
