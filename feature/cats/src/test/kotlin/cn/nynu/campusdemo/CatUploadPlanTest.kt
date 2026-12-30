package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catUploadPlan

class CatUploadPlanTest {
    private fun arr(vararg values: String): JSONArray =
        JSONArray().apply { values.forEach { put(it) } }

    @Test
    fun imagePlanScalesRoundsAndRejectsBadInput() {
        val noSize = catUploadPlan(JSONObject().put("kind", "image").put("bytes", 20 * 1024 * 1024))
        assertTrue(noSize.getBoolean("valid"))
        assertEquals(0, noSize.getInt("width"))
        assertEquals(0, noSize.getInt("height"))

        val scaled = catUploadPlan(
            JSONObject().put("kind", "image").put("bytes", 1).put("width", 3000)
                .put("height", 2000).put("maxSide", 1000)
        )
        assertTrue(scaled.getBoolean("valid"))
        assertEquals(1000, scaled.getInt("width"))
        assertEquals(667, scaled.getInt("height"))

        val minOne = catUploadPlan(JSONObject().put("kind", "image").put("width", 8000).put("height", 1))
        assertTrue(minOne.getBoolean("valid"))
        assertEquals(1707, minOne.getInt("width"))
        assertEquals(1, minOne.getInt("height"))

        val tooBigBytes = catUploadPlan(
            JSONObject().put("kind", "image").put("bytes", 20 * 1024 * 1024 + 1)
                .put("width", 1).put("height", 1)
        )
        assertFalse(tooBigBytes.getBoolean("valid"))
        assertEquals(0, tooBigBytes.getInt("width"))
        assertEquals(0, tooBigBytes.getInt("height"))

        val badSize = catUploadPlan(JSONObject().put("kind", "image").put("width", 8001).put("height", 1))
        assertFalse(badSize.getBoolean("valid"))
        assertEquals(0, badSize.getInt("width"))
        assertEquals(0, badSize.getInt("height"))
    }

    @Test
    fun selectionSingleUsesCurrentAndForcesUnknownFalse() {
        val ok = catUploadPlan(
            JSONObject().put("kind", "selection").put("mode", "single").put("current", "a")
                .put("selected", arr("b")).put("unknown", true).put("allowed", arr("a", "b"))
        )
        assertTrue(ok.getBoolean("valid"))
        val ids = ok.getJSONArray("ids")
        assertEquals(1, ids.length())
        assertEquals("a", ids.getString(0))
        assertFalse(ok.getBoolean("unknown"))

        val bad = catUploadPlan(
            JSONObject().put("kind", "selection").put("mode", "single").put("current", "x")
                .put("selected", arr("a")).put("unknown", true).put("allowed", arr("a", "b"))
        )
        assertFalse(bad.getBoolean("valid"))
        assertEquals(0, bad.getJSONArray("ids").length())
    }

    @Test
    fun selectionMultipleDedupesPreservesOrderAndChecksUnknownRule() {
        val dedup = catUploadPlan(
            JSONObject().put("kind", "selection").put("mode", "multiple").put("current", "")
                .put("selected", arr("b", "a", "b")).put("unknown", false).put("allowed", arr("a", "b"))
        )
        assertTrue(dedup.getBoolean("valid"))
        val ids = dedup.getJSONArray("ids")
        assertEquals(2, ids.length())
        assertEquals("b", ids.getString(0))
        assertEquals("a", ids.getString(1))
        assertFalse(dedup.getBoolean("unknown"))

        val oneUnknown = catUploadPlan(
            JSONObject().put("kind", "selection").put("mode", "multiple").put("current", "")
                .put("selected", arr("a")).put("unknown", true).put("allowed", arr("a"))
        )
        assertTrue(oneUnknown.getBoolean("valid"))
        assertEquals(1, oneUnknown.getJSONArray("ids").length())
        assertEquals("a", oneUnknown.getJSONArray("ids").getString(0))
        assertTrue(oneUnknown.getBoolean("unknown"))

        val oneNotUnknown = catUploadPlan(
            JSONObject().put("kind", "selection").put("mode", "multiple").put("current", "")
                .put("selected", arr("a")).put("unknown", false).put("allowed", arr("a"))
        )
        assertFalse(oneNotUnknown.getBoolean("valid"))
        assertEquals(0, oneNotUnknown.getJSONArray("ids").length())

        val notAllowed = catUploadPlan(
            JSONObject().put("kind", "selection").put("mode", "multiple").put("current", "")
                .put("selected", arr("a", "x")).put("unknown", false).put("allowed", arr("a"))
        )
        assertFalse(notAllowed.getBoolean("valid"))
        assertEquals(0, notAllowed.getJSONArray("ids").length())
    }

    @Test
    fun selectionRejectsEmptyIdsAndOtherKindsAreInvalid() {
        val empty = catUploadPlan(
            JSONObject().put("kind", "selection").put("mode", "multiple").put("current", "")
                .put("selected", arr("a", "", "b")).put("unknown", false).put("allowed", arr("a", "b"))
        )
        assertFalse(empty.getBoolean("valid"))
        assertEquals(0, empty.getJSONArray("ids").length())

        val other = catUploadPlan(JSONObject().put("kind", "video"))
        assertFalse(other.getBoolean("valid"))
    }
}
