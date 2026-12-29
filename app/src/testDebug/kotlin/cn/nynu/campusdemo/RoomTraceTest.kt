package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertThrows
import cn.nynu.campusdemo.feature.academic.RoomFilter
import cn.nynu.campusdemo.feature.trajectory.TraceRow
import cn.nynu.campusdemo.feature.trajectory.parseTrace
import cn.nynu.campusdemo.feature.trajectory.mergeTrace
import cn.nynu.campusdemo.feature.academic.roomQuery
import cn.nynu.campusdemo.feature.academic.parseAnswer

class RoomTraceTest {

    private fun row(time: String, place: String, dir: String, gate: String) =
        JSONObject().put("time", time).put("place", place)
            .put("direction", dir).put("gate", gate)

    private fun arr(vararg o: JSONObject) = JSONArray().also { a -> o.forEach { a.put(it) } }

    @Test
    fun parseTrace_validRows() {
        val rows = arr(
            row("2024-03-01 08:00:00", "图书馆", "in", "A1"),
            row("2024-03-02 09:30:00", "食堂", "out", ""),
            row("2024-03-03 10:00:00", "教学楼", "", "B2")
        )
        val result = parseTrace(rows)
        assertEquals(3, result.size)
        assertEquals("图书馆", result[0].place)
        assertEquals("in", result[0].direction)
        assertEquals("B2", result[2].gate)
    }

    @Test
    fun parseTrace_filtersInvalidAndThrowsWhenAllInvalid() {
        val bad = arr(
            row("2024/03/01 08:00:00", "图书馆", "in", "A1"),
            row("2024-03-01 08:00:00", "", "in", "A1"),
            row("2024-03-01 08:00:00", "食堂", "side", "A1"),
            row("2024-03-01 08:00:00", "食堂", "in", "G".repeat(41))
        )
        assertThrows(Exception::class.java) { parseTrace(bad) }
        val mixed = arr(
            row("2024-03-01 08:00:00", "图书馆", "in", "A1"),
            row("bad", "x", "in", "A1")
        )
        assertEquals(1, parseTrace(mixed).size)
    }

    @Test
    fun mergeTrace_dedupAndOrderAndLimit() {
        val old = listOf(
            TraceRow("2024-03-01 08:00:00", "图书馆", "", ""),
            TraceRow("2024-03-01 07:00:00", "食堂", "in", "A1")
        )
        val fresh = listOf(
            TraceRow("2024-03-01 08:00:00", "图书馆", "in", "A2"),
            TraceRow("2024-03-02 09:00:00", "教学楼", "out", "B1")
        )
        val merged = mergeTrace(fresh, old)
        assertEquals(3, merged.size)
        assertEquals("教学楼", merged[0].place)
        assertEquals("in", merged[1].direction)
        assertEquals("A2", merged[1].gate)
        assertEquals("食堂", merged[2].place)
        val manyFresh = (1..600).map {
            TraceRow(String.format("2024-05-%02d 08:00:00", (it % 28) + 1), "P$it", "in", "G")
        }
        assertEquals(500, mergeTrace(manyFresh, emptyList()).size)
    }

    @Test
    fun mergeTrace_sameTimeDifferentGateKept() {
        val old = listOf(TraceRow("2024-03-01 08:00:00", "图书馆", "in", "A1"))
        val fresh = listOf(TraceRow("2024-03-01 08:00:00", "图书馆", "in", "A2"))
        val merged = mergeTrace(fresh, old)
        assertEquals(2, merged.size)
    }

    private fun catalog(): JSONObject {
        val timeCatalog = JSONObject()
            .put("buildings", JSONArray().put(JSONArray().put("B1").put("一号楼")))
            .put("types", JSONArray().put(JSONArray().put("T1").put("教室")))
        val roomCatalog = JSONObject()
            .put("termWeeks", "18")
            .put("buildings", JSONArray().put(JSONObject()
                .put("id", "B1").put("name", "一号楼")
                .put("rooms", JSONArray().put(JSONArray().put("R1").put("101")))))
        val campus1 = JSONObject().put("timeCatalog", timeCatalog).put("roomCatalog", roomCatalog)
        val campus2 = JSONObject().put("roomCatalog", roomCatalog)
        return JSONObject()
            .put("campusOptions", JSONArray()
                .put(JSONArray().put("1").put("主校区"))
                .put(JSONArray().put("2").put("分校区")))
            .put("campuses", JSONObject().put("1", campus1).put("2", campus2))
    }

    @Test
    fun historicalQueryChecksActualTermAndSelectedOptionIdentity() {
        val filter = RoomFilter("2024,0", campus = "1", mode = "room", building = "B1", room = "R1")
        val external = roomQuery(filter, catalog(), "2026,0")
        assertEquals("search", external.getString("op"))
        assertEquals("2024,0", external.getString("term"))
        assertTrue(external.getBoolean("verifySelection"))
        assertEquals("一号楼", external.getString("buildingLabel"))
        assertEquals("101", external.getString("roomLabel"))
        assertFalse(roomQuery(filter, catalog(), "2024,0").has("verifySelection"))
        val time = roomQuery(filter.copy(mode = "time", type = "T1"), catalog(), "2026,0")
        assertEquals("教室", time.getString("typeLabel"))
    }

    @Test
    fun roomQuery_timeModeValidAndInvalid() {
        val ok = roomQuery(RoomFilter(term = "2024,0", mode = "time"), catalog())
        assertTrue(ok.length() > 0)
        assertThrows(Exception::class.java) {
            roomQuery(RoomFilter(term = "2024,0", campus = "9"), catalog())
        }
        assertThrows(Exception::class.java) {
            roomQuery(RoomFilter(term = "2024,0", week = 30), catalog())
        }
        assertThrows(Exception::class.java) {
            roomQuery(RoomFilter(term = "2024,0", day = 8), catalog())
        }
        assertThrows(Exception::class.java) {
            roomQuery(RoomFilter(term = "2024,0", from = 5, to = 3), catalog())
        }
    }

    @Test
    fun roomQuery_roomModeCascade() {
        val ok = roomQuery(
            RoomFilter(term = "2024,0", mode = "room", building = "B1", room = "R1"),
            catalog()
        )
        assertTrue(ok.length() > 0)
        assertThrows(Exception::class.java) {
            roomQuery(RoomFilter(term = "2024,0", mode = "room", room = "R1"), catalog())
        }
        assertThrows(Exception::class.java) {
            roomQuery(RoomFilter(term = "2024,0", mode = "time", campus = "2"), catalog())
        }
    }

    @Test
    fun parseAnswer_timeMode() {
        val data = JSONObject()
            .put("available", JSONArray()
                .put(JSONObject().put("name", "101").put("capacity", "40")))
            .put("more", true)
        val ans = parseAnswer(data, "time")
        assertEquals(1, ans.free.size)
        assertEquals("101" to "40", ans.free[0])
        assertTrue(ans.more)
    }

    @Test
    fun parseAnswer_roomModeAndErrors() {
        val schedule = JSONArray().put(JSONObject()
            .put("period", "1-2")
            .put("unavailable", JSONArray().apply {
                listOf(true, false, true, false, false, true, false).forEach { put(it) }
            }))
        val data = JSONObject().put("schedule", schedule)
        val ans = parseAnswer(data, "room")
        assertEquals(1, ans.schedule.size)
        assertEquals("1-2", ans.schedule[0].first)
        assertEquals(7, ans.schedule[0].second.size)
        assertTrue(ans.schedule[0].second[0])
        assertFalse(ans.schedule[0].second[1])
        val bad = JSONObject().put("schedule", JSONArray().put(JSONObject()
            .put("period", "1-2")
            .put("unavailable", JSONArray().put(1).put(0).put(1).put(0).put(0).put(1).put(0))))
        assertThrows(Exception::class.java) { parseAnswer(bad, "room") }
        assertThrows(Exception::class.java) { parseAnswer(JSONObject(), "time") }
    }
}
