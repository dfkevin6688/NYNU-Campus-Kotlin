package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

internal fun catGalleryMerge(input: JSONObject): JSONObject {
    val previous = input.optJSONArray("previous") ?: JSONArray()
    val incoming = input.optJSONArray("incoming") ?: JSONArray()
    val append = input.optBoolean("append", false)
    val sameFirst = input.optBoolean("sameFirst", false)
    val hasNext = input.optBoolean("hasNext", false)
    val hadNext = input.optBoolean("hadNext", false)

    val keep = append || (sameFirst && hasNext)
    val indexes = JSONArray()

    val seen = hashSetOf<String>()
    if (append) {
        for (i in 0 until previous.length()) {
            (previous.opt(i) as? String)?.let { seen.add(it) }
        }
    }
    if (append || !keep) {
        for (i in 0 until incoming.length()) {
            val value = incoming.opt(i) as? String ?: continue
            if (value.isNotBlank() && seen.add(value)) indexes.put(i)
        }
    }

    val updateCursor = append || !sameFirst || !hasNext || !hadNext
    val result = JSONObject()
        .put("keep", keep)
        .put("indexes", indexes)
        .put("updateCursor", updateCursor)
    input.optJSONObject("archivePlan")?.let { request ->
        MimiArchiveReadPlan.fromArguments(request,input)?.let { plan ->
            result.put("rowRefs",JSONArray(plan.rows)).put("advance",plan.updateCursor)
        }
    }
    return result
}
