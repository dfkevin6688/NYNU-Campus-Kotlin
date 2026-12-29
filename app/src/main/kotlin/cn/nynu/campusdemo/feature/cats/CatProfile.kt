package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

internal fun catProfile(input: JSONObject): JSONObject {
    val description = text(input, "description").let {
        if (it.isEmpty() || it == "校园猫档案整理中") "暂无介绍，欢迎补充。" else it
    }
    val totalValue = input.opt("total")
    val total = integral(totalValue)?.takeIf { it >= 0L }
    val count = when {
        total != null -> "$total 张照片"
        input.optBoolean("loading", false) -> "加载中…"
        else -> fallbackCount(input)
    }
    return JSONObject()
        .put("name", text(input, "name"))
        .put("aliases", text(input, "aliases"))
        .put("status", text(input, "status"))
        .put("description", description)
        .put("followed", input.optBoolean("followed", false))
        .put("count", count)
}

private fun text(o: JSONObject, key: String): String {
    val v = o.opt(key)
    return if (v == null || v == JSONObject.NULL) "" else v.toString().trim()
}

private fun fallbackCount(o: JSONObject): String {
    val loaded = integral(o.opt("loaded")) ?: 0L
    val cover = if (o.optBoolean("hasCover", false)) 1L else 0L
    val n = if (loaded > cover) loaded else cover
    return if (n > 0L) "$n 张照片" else "待补照片"
}

private fun integral(v: Any?): Long? = when (v) {
    is Byte -> v.toLong()
    is Short -> v.toLong()
    is Int -> v.toLong()
    is Long -> v
    is Float -> if (v.isFinite() && v % 1f == 0f) v.toLong() else null
    is Double -> if (v.isFinite() && v % 1.0 == 0.0) v.toLong() else null
    else -> null
}
