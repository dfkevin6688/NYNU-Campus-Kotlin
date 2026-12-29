package cn.nynu.campusdemo

import android.content.SharedPreferences
import java.util.function.Function
import java.util.function.LongSupplier
import java.util.function.Predicate
import java.util.function.Supplier
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import cn.nynu.campusdemo.feature.learning.HomeworkReadState

/** Already-read homework pages and local result assembly. The host retains all navigation and authorization. */
internal object HomeworkSyncReadback {
    data class Completion(val status: HomeworkScanFinish.Status, val issue: String)

    @JvmStatic
    fun acceptPage(state: HomeworkReadState, course: JSONObject, result: JSONObject,
                   chosen: Set<String>?, full: Boolean, courseId: Function<JSONObject, String>): Int? {
        val rows = result.getJSONArray("pending")
        val id = courseId.apply(course)
        state.append(rows, course, id, chosen?.contains(id) == true, full)
        if (result.optBoolean("more")) return state.nextPage(result.getInt("index"))
        if (full) state.completeCourse(id)
        return null
    }

    @JvmStatic
    fun completed(state: HomeworkReadState, full: Boolean, selected: Int): Completion {
        val issue = state.firstIssue
        return Completion(HomeworkScanFinish.status(full, state.completed, selected, issue), issue)
    }

    @JvmStatic
    fun snapshot(state: HomeworkReadState, courses: JSONArray, full: Boolean, skipped: JSONArray,
                 targeted: Boolean, manual: Boolean, partial: Boolean, issue: String, catalog: JSONArray?,
                 now: LongSupplier, courseId: Function<JSONObject, String>): JSONObject {
        val selected = courses.length()
        val checked = JSONArray(HomeworkScanFinish.checkedKeys(full, selected) {
            try { courseId.apply(courses.getJSONObject(it)) }
            catch (bad: JSONException) { throw IllegalArgumentException(bad) }
        })
        return state.snapshot(full, selected, state.availableCourses, checked, skipped, targeted, manual,
            partial, issue, if (manual) catalog else null, now.asLong)
    }
}

/** Wraps only existing local cache stores. A native account scope never falls back to legacy storage. */
internal class HomeworkWorkCache(
    private val ownerStore: Supplier<AccountSync.WorkUrls?>,
    private val legacy: Legacy,
    private val approvedUrl: Predicate<String?>,
    private val now: LongSupplier,
    private val ttl: Long
) {
    interface Legacy {
        fun get(key: String): String?
        fun set(key: String, value: String)
        fun remove(key: String)
    }

    constructor(ownerStore: Supplier<AccountSync.WorkUrls?>, preferences: Supplier<SharedPreferences>,
                approvedUrl: Predicate<String?>, now: LongSupplier, ttl: Long) :
        this(ownerStore, object : Legacy {
            override fun get(key: String) = preferences.get().getString(key, "")
            override fun set(key: String, value: String) {
                preferences.get().edit().putString(key, value).apply()
            }
            override fun remove(key: String) {
                preferences.get().edit().remove(key).apply()
            }
        }, approvedUrl, now, ttl)

    fun read(id: String?): String {
        if (id.isNullOrEmpty()) return ""
        return try {
            val scope = ownerStore.get()
            if (scope != null) {
                val hint = scope.get(id)
                return if (approvedUrl.test(hint)) hint.orEmpty() else ""
            }
            val raw = legacy.get("work:$id")
            if (raw.isNullOrEmpty()) return ""
            val entry = JSONObject(raw)
            if (now.asLong - entry.optLong("ts", 0) > ttl) {
                legacy.remove("work:$id")
                return ""
            }
            val hint = entry.optString("url", "")
            if (approvedUrl.test(hint)) hint else ""
        } catch (_: Exception) {
            ""
        }
    }

    fun write(id: String?, url: String?) {
        if (id.isNullOrEmpty() || !approvedUrl.test(url) || url == null) return
        try {
            val scope = ownerStore.get()
            if (scope != null) scope.put(id, url)
            else legacy.set("work:$id", JSONObject().put("url", url).put("ts", now.asLong).toString())
        } catch (_: Exception) { }
    }

    fun invalidate(id: String?) {
        if (id.isNullOrEmpty()) return
        try {
            val scope = ownerStore.get()
            if (scope != null) scope.remove(id) else legacy.remove("work:$id")
        } catch (_: Exception) { }
    }
}
