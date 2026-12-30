package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.mergeHomework

class HomeworkMergeTest {
    @Test fun fullScanReturnsFreshItem() {
        val d = data(100.0, listOf(item("1:1", "Math", "HW1")), 1, 1, listOf("1:1"))
        val out = mergeHomework(input(d, start = "2025-1"))
        assertEquals(100.0, out.getDouble("synced"), 0.0)
        assertEquals(100.0, out.getDouble("sweepAt"), 0.0)
        assertEquals(1, out.getInt("scanned")); assertEquals(1, out.getInt("total"))
        val items = out.getJSONArray("items"); assertEquals(1, items.length())
        val hw = items.getJSONObject(0)
        assertEquals("1:1", hw.getString("courseId")); assertEquals("HW1", hw.getString("title"))
        assertEquals("", hw.getString("section")); assertEquals(100.0, hw.getDouble("readAt"), 0.0)
    }

    @Test fun invalidNewSnapshotThrows() {
        val bad = JSONObject().put("course", "Math").put("title", "Bad").put("due", "2024-01-01")
        val d = JSONObject().put("synced", 1.0).put("items", arr(bad))
        assertThrows(IllegalArgumentException::class.java) { mergeHomework(input(d)) }
    }

    @Test fun incompleteTargetedReadThrows() {
        val old = JSONObject().put("synced", 1.0).put("start", "2025-1")
        val d = data(2.0, listOf(item("1:1", "Math", "A")), checked = listOf("1:1"))
        assertThrows(IllegalArgumentException::class.java) {
            mergeHomework(input(d, old, "2025-1", targeted = arr("1:1", "2:2")))
        }
    }

    @Test fun partialPreserveSkippedRetainsSkippedCourse() {
        val old = JSONObject().put("synced", 100.0).put("start", "2025-1").put("items", arr(
            item("9:9", "SkippedCourse", "Old"), item("1:1", "Math", "Old Math")))
        val d = data(200.0, listOf(item("1:1", "Math", "HW1")), 1, 2, listOf("1:1"), skippedNames = listOf("SkippedCourse"))
        val out = mergeHomework(input(d, old, "2025-1", preserveSkipped = true))
        assertEquals(200.0, out.getDouble("sweepAt"), 0.0)
        assertEquals(1, out.getInt("scanned")); assertEquals(2, out.getInt("total"))
        val items = out.getJSONArray("items")
        assertEquals(2, items.length()); assertNotNull(items.byTitle("Old")); assertNull(items.byTitle("Old Math"))
    }

    @Test fun manualSelectionKeepsOnlySelectedUncheckedOldItem() {
        val old = JSONObject().put("synced", 50.0).put("sweepAt", 250.0).put("start", "2025-1").put("items", arr(
            item("7:7", "Art", "Selected Old"), item("8:8", "Music", "Unselected Old"), item("1:1", "Math", "Checked Old")))
        val d = data(300.0, listOf(item("1:1", "Math", "Fresh")), checked = listOf("1:1"), manualSelection = true)
        val out = mergeHomework(input(d, old, "2025-1", preserveSkipped = true, selected = arr("7:7")))
        assertEquals(250.0, out.getDouble("sweepAt"), 0.0)
        val items = out.getJSONArray("items")
        assertEquals(2, items.length()); assertNotNull(items.byTitle("Selected Old"))
        assertNull(items.byTitle("Unselected Old")); assertNull(items.byTitle("Checked Old"))
    }

    @Test fun targetedReadKeepsLegacyRowsWithoutDuplicatingFreshLegacyKey() {
        val old = JSONObject().put("synced", 50.0).put("sweepAt", 400.0).put("start", "2025-1")
            .put("scanned", 10).put("total", 20).put("items", arr(
                item(course = "Math", title = "New"), item(course = "History", title = "Legacy"),
                item("9:9", "OldCourse", "Retained")))
        val d = data(500.0, listOf(item("1:1", "Math", "New")), checked = listOf("1:1"))
        val out = mergeHomework(input(d, old, "2025-1", targeted = arr("1:1")))
        assertEquals(500.0, out.getDouble("synced"), 0.0); assertEquals(400.0, out.getDouble("sweepAt"), 0.0)
        assertEquals(10, out.getInt("scanned")); assertEquals(20, out.getInt("total"))
        val items = out.getJSONArray("items")
        assertEquals(3, items.length()); assertNotNull(items.byTitle("New"))
        assertNotNull(items.byTitle("Legacy")); assertNotNull(items.byTitle("Retained"))
    }

    private fun item(courseId: String? = null, course: String, title: String,
                     due: String = "2024-01-01", status: String = "pending") = JSONObject().apply {
        if (courseId != null) put("courseId", courseId)
        put("course", course); put("title", title); put("due", due); put("status", status)
    }

    private fun data(synced: Double, items: List<JSONObject>, scanned: Int? = null, total: Int? = null,
                     checked: List<String>? = null, manualSelection: Boolean? = null,
                     skippedNames: List<String>? = null) = JSONObject().put("synced", synced)
        .put("items", JSONArray(items)).apply {
            scanned?.let { put("scanned", it) }; total?.let { put("total", it) }
            checked?.let { put("checkedCourseIds", JSONArray(it)) }
            manualSelection?.let { put("manualSelection", it) }
            skippedNames?.let { put("skippedNames", JSONArray(it)) }
        }

    private fun input(data: JSONObject, homework: JSONObject? = null, start: String? = "2025-1",
                      preserveSkipped: Boolean = false, targeted: JSONArray? = null,
                      selected: JSONArray? = null) = JSONObject().put("data", data)
        .put("preserveSkipped", preserveSkipped).put("start", start ?: JSONObject.NULL).apply {
            homework?.let { put("homework", it) }
            targeted?.let { put("targetedCourseIds", it) }
            selected?.let { put("selected", it) }
        }

    private fun arr(vararg values: Any) = JSONArray().apply { values.forEach { put(it) } }

    private fun JSONArray.byTitle(title: String): JSONObject? {
        for (i in 0 until length()) optJSONObject(i)?.let { if (it.optString("title") == title) return it }
        return null
    }

    @Test fun incompleteFullScanRetainsUnvisitedRowsAndDoesNotAdvanceSweep() {
        val old = JSONObject().put("start","T").put("synced",10).put("sweepAt",8).put("items",arr(
            item("1:1","A","Done"),item("2:2","B","Keep").put("readAt",5)))
        val incoming = data(20.0,emptyList(),1,2,listOf("1:1")).put("partialFullScan",true)
        val out = mergeHomework(input(incoming,old,"T",true))
        assertEquals(8L, out.getLong("sweepAt"))
        assertEquals(1, out.getJSONArray("items").length())
        assertEquals(5L, out.getJSONArray("items").byTitle("Keep")!!.getLong("readAt"))
        assertEquals(2, old.getJSONArray("items").length())
        assertEquals(0, mergeHomework(input(incoming,old,"next",true)).getJSONArray("items").length())
    }

    @Test fun unrelatedTargetedCourseMustNotEnterCache() {
        val old = JSONObject().put("start","T").put("synced",10).put("items",arr(item("1:1","A","Old")))
        val incoming = data(20.0,listOf(item("2:2","B","Wrong")),checked=listOf("1:1"))
        assertThrows(IllegalArgumentException::class.java) {
            mergeHomework(input(incoming,old,"T",true,arr("1:1")))
        }
        assertEquals("Old", old.getJSONArray("items").getJSONObject(0).getString("title"))
    }
}
