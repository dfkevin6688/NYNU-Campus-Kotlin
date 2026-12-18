package cn.nynu.campusdemo

import java.util.function.BooleanSupplier
import java.util.function.LongSupplier
import java.util.function.ToIntFunction
import org.json.JSONArray
import org.json.JSONObject

/** Read-only output for the compatibility points page; no task execution or service access. */
internal object IlifeTaskPresentation {
    data class Display(val tasks: JSONArray, val counts: JSONObject)

    @JvmStatic @Throws(Exception::class)
    fun rows(missions: JSONArray?, completed: ToIntFunction<String>): Display {
        val tasks = JSONArray()
        val counts = JSONObject()
        for (i in 0 until (missions?.length() ?: 0)) {
            val entry = missions?.optJSONObject(i) ?: continue
            val name = entry.optString("name", "任务")
            val refId = entry.optString("refId", "")
            val score = entry.optInt("score", 0)
            val limit = entry.optInt("limit", 0)
            if (refId.isEmpty() || score <= 0 || score > 100 || limit <= 0) continue
            if (entry.optString("url", "").isNotEmpty()) continue
            if (name.contains("权益") || name.contains("借贷") || name.contains("贷款")) continue
            val done = minOf(limit, completed.applyAsInt(refId))
            tasks.put(JSONObject().put("name", name).put("refId", refId).put("score", score)
                .put("limit", limit).put("done", done).put("url", entry.optString("url", "")))
            counts.put(refId, done)
        }
        return Display(tasks, counts)
    }

    @JvmStatic @Throws(Exception::class)
    fun status(
        isLocked: BooleanSupplier,
        waitForTomorrow: LongSupplier,
        lastTime: LongSupplier,
        now: LongSupplier,
    ): JSONObject {
        val locked = isLocked.asBoolean
        val wait = if (locked) waitForTomorrow.asLong
        else {
            val last = lastTime.asLong
            (10 * 60 * 1000L - (now.asLong - last)).coerceAtLeast(0L)
        }
        return JSONObject().put("dayLocked", locked).put("wait", wait)
    }
}
