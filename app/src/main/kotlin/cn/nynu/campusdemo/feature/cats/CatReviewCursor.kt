package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

/** Applies only to the local cursor of a photo review page. No identity, image, vote, or service access. */
internal fun catReviewCursor(input: JSONObject): JSONObject {
    val before = input.optReviewInt("index")
    val count = input.optReviewInt("count")
    val pending = input.optReviewInt("pending")
    val direction = input.optReviewInt("direction")
    val none = JSONObject()
    if (input.opt("kind") != "photo" || input.opt("ready") != true ||
        before == null || count == null || pending == null || direction !in listOf(-1,1) ||
        before !in 0 until count || pending < 0) return none
    val target = before + checkNotNull(direction)
    if (target in 0 until count) return JSONObject().put("index",target)
    return if (direction == 1 && !input.optBoolean("end") && pending > count) JSONObject().put("readNext",true) else none
}

private fun JSONObject.optReviewInt(key: String): Int? {
    val number = (opt(key) as? Number)?.toDouble() ?: return null
    return number.toInt().takeIf { it.toDouble() == number }
}
