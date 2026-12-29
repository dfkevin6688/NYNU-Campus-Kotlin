package cn.nynu.campusdemo.feature.learning

import org.json.JSONArray
import org.json.JSONObject

/** Owns records for one sync. The official WebView host owns navigation and its generation. */
internal class HomeworkReadState {
    private val committed = linkedMapOf<String, JSONObject>()
    private val staging = linkedMapOf<String, JSONObject>()
    private val confirmed = linkedSetOf<String>()
    var position = 0
        private set
    var previousPage = 0
        private set
    var availableCourses = 0
        private set

    fun catalogSize(available: Int) {
        require(available >= 0)
        availableCourses = available
    }

    fun nextCourseIndex(selected: Int): Int {
        require(!coursesComplete(selected))
        previousPage = 0
        return position++
    }

    fun coursesComplete(selected: Int) = position >= selected

    /** The official DOM reader supplies the page, but app code owns the progress cursor. */
    fun nextPage(index: Int): Int {
        require(index in 1..1000 && index > previousPage)
        previousPage = index
        return index + 1
    }

    fun step(selected: Int, detail: String): String =
        "第 $position/$selected 门课" + (if (selected < availableCourses) "（筛自 $availableCourses 门）" else "") + "：" + detail

    var completed = 0
        private set
    var skipped = 0
        private set
    var firstIssue = ""
        private set
    var lastIssue = ""
        private set

    fun append(rows: JSONArray, course: JSONObject, id: String, manual: Boolean, full: Boolean) {
        // Decode a whole page before touching the run. A malformed second row does not commit the first.
        val page = linkedMapOf<String, JSONObject>()
        if (rows.length() == 0) return
        val url = course.getString("url")
        val name = course.getString("name")
        for (i in 0 until rows.length()) {
            val row = JSONObject(rows.getJSONObject(i).toString())
            // 正式编号与回退标识属于不同命名空间：纯数字标题不会和相同数字的 workId 合并；
            // 无编号回退键包含标题与稳定截止信息，同名异期作业各自保留；同一真实编号仍去重。
            val official = row.optString("workId", "")
            val fallback = row.optString("fallbackKey", "")
            val identity = if (official.isNotEmpty()) "work:" + official else "fallback:" + fallback
            val key = url + "\n" + identity
            row.remove("key")
            row.remove("workId")
            row.remove("fallbackKey")
            row.put("course", name).put("starts", course.optString("starts")).put("courseId", id)
            if (manual) row.put("manuallySelected", true)
            page[key] = row
        }
        (if (full) staging else committed).putAll(page)
    }

    fun completeCourse(id: String) {
        committed.putAll(staging)
        staging.clear()
        if (LEARNING_ID.matches(id)) confirmed.add(id)
        completed++
    }

    fun skipCourse(issue: String) {
        if (firstIssue.isEmpty()) firstIssue = issue
        lastIssue = issue
        skipped++
        staging.clear()
    }

    fun reset() {
        committed.clear()
        staging.clear()
        confirmed.clear()
        position = 0
        previousPage = 0
        availableCourses = 0
        completed = 0
        skipped = 0
        firstIssue = ""
        lastIssue = ""
    }

    fun snapshot(
        full: Boolean, selectedCount: Int, availableCount: Int, selectedIds: JSONArray,
        skippedNames: JSONArray, targeted: Boolean, manual: Boolean, incomplete: Boolean,
        issue: String, catalog: JSONArray?, now: Long
    ): JSONObject {
        val checked = if (full) JSONArray(confirmed) else JSONArray(selectedIds.toString())
        val rows = JSONArray()
        for (row in committed.values) rows.put(JSONObject(row.toString()))
        return JSONObject().put("items", rows)
            .put("synced", now).put("scanned", if (full) completed else selectedCount)
            .put("total", availableCount).put("skippedNames", JSONArray(skippedNames.toString()))
            .put("checkedCourseIds", checked).put("inboxTargeted", targeted)
            .put("manualSelection", manual && !full).put("fullSkipped", skipped)
            .put("partialFullScan", incomplete).put("partialIssue", if (incomplete) issue else "")
            .put("courseCatalog", catalog?.let { JSONArray(it.toString()) })
    }
}
