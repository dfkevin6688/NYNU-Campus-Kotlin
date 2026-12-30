package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catVotePlan

class CatVotePlanTest {

    @Test
    fun filtersInvalidIdsAndKeepsFirstOccurrenceInOriginalOrder() {
        val cats = JSONArray()
            .put(JSONObject().put("id", "a").put("votes", 1))
            .put(JSONObject().put("id", "bad id").put("votes", 99))
            .put(JSONObject().put("id", "a").put("votes", 2))
            .put(JSONObject().put("id", "B-2_").put("votes", 3))
            .put(JSONObject().put("id", "").put("votes", 5))
            .put(JSONObject().put("id", "ok_1").put("votes", -1))

        val input = JSONObject()
            .put("cats", cats)
            .put("voted", JSONArray())
            .put("busy", false)

        val result = catVotePlan(input)
        val rows = result.getJSONArray("rows")

        assertEquals(0, result.getInt("remaining"))
        assertEquals(3, rows.length())

        val first = rows.getJSONObject(0)
        assertEquals(0, first.getInt("index"))
        assertEquals("a", first.getString("id"))
        assertEquals(1, first.getInt("votes"))
        assertFalse(first.getBoolean("voted"))
        assertFalse(first.getBoolean("enabled"))

        val second = rows.getJSONObject(1)
        assertEquals(3, second.getInt("index"))
        assertEquals("B-2_", second.getString("id"))
        assertEquals(3, second.getInt("votes"))
        assertFalse(second.getBoolean("voted"))
        assertFalse(second.getBoolean("enabled"))

        val third = rows.getJSONObject(2)
        assertEquals(5, third.getInt("index"))
        assertEquals("ok_1", third.getString("id"))
        assertEquals(0, third.getInt("votes"))
        assertFalse(third.getBoolean("voted"))
        assertFalse(third.getBoolean("enabled"))
    }

    @Test
    fun sanitizesVotesAndRemainingToZeroAndAllowsUndoWhenVoted() {
        val cats = JSONArray()
            .put(JSONObject().put("id", "x"))
            .put(JSONObject().put("id", "y").put("votes", 2.5))
            .put(JSONObject().put("id", "z").put("votes", "10"))
            .put(JSONObject().put("id", "ok").put("votes", 4))

        val input = JSONObject()
            .put("cats", cats)
            .put("voted", JSONArray().put("x"))
            .put("remaining", -3)
            .put("busy", false)

        val result = catVotePlan(input)
        val rows = result.getJSONArray("rows")

        assertEquals(0, result.getInt("remaining"))
        assertEquals(4, rows.length())

        val x = rows.getJSONObject(0)
        assertEquals(0, x.getInt("votes"))
        assertTrue(x.getBoolean("voted"))
        assertTrue(x.getBoolean("enabled"))

        val y = rows.getJSONObject(1)
        assertEquals(0, y.getInt("votes"))
        assertFalse(y.getBoolean("voted"))
        assertFalse(y.getBoolean("enabled"))

        val z = rows.getJSONObject(2)
        assertEquals(0, z.getInt("votes"))
        assertFalse(z.getBoolean("voted"))
        assertFalse(z.getBoolean("enabled"))

        val ok = rows.getJSONObject(3)
        assertEquals(4, ok.getInt("votes"))
        assertFalse(ok.getBoolean("voted"))
        assertFalse(ok.getBoolean("enabled"))
    }

    @Test
    fun enablesNotVotedRowsWhenRemainingPositiveAndNonBusy() {
        val cats = JSONArray()
            .put(JSONObject().put("id", "a").put("votes", 0))
            .put(JSONObject().put("id", "b").put("votes", 1))
            .put(JSONObject().put("id", "c").put("votes", 0))

        val input = JSONObject()
            .put("cats", cats)
            .put("voted", JSONArray().put("b").put("missing"))
            .put("remaining", 2)
            .put("busy", false)

        val result = catVotePlan(input)
        val rows = result.getJSONArray("rows")

        assertEquals(2, result.getInt("remaining"))
        assertEquals(3, rows.length())

        assertEquals("a", rows.getJSONObject(0).getString("id"))
        assertFalse(rows.getJSONObject(0).getBoolean("voted"))
        assertTrue(rows.getJSONObject(0).getBoolean("enabled"))

        assertEquals("b", rows.getJSONObject(1).getString("id"))
        assertTrue(rows.getJSONObject(1).getBoolean("voted"))
        assertTrue(rows.getJSONObject(1).getBoolean("enabled"))

        assertEquals("c", rows.getJSONObject(2).getString("id"))
        assertFalse(rows.getJSONObject(2).getBoolean("voted"))
        assertTrue(rows.getJSONObject(2).getBoolean("enabled"))
    }

    @Test
    fun busyDisablesAllRowsEvenWhenVotedOrRemaining() {
        val cats = JSONArray()
            .put(JSONObject().put("id", "a").put("votes", 1))
            .put(JSONObject().put("id", "b").put("votes", 2))

        val input = JSONObject()
            .put("cats", cats)
            .put("voted", JSONArray().put("a"))
            .put("remaining", 5)
            .put("busy", true)

        val result = catVotePlan(input)
        val rows = result.getJSONArray("rows")

        assertEquals(5, result.getInt("remaining"))
        assertEquals(2, rows.length())

        val a = rows.getJSONObject(0)
        assertEquals("a", a.getString("id"))
        assertTrue(a.getBoolean("voted"))
        assertFalse(a.getBoolean("enabled"))

        val b = rows.getJSONObject(1)
        assertEquals("b", b.getString("id"))
        assertFalse(b.getBoolean("voted"))
        assertFalse(b.getBoolean("enabled"))
    }
}
