package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.trajectory.TrajectoryReply
import cn.nynu.campusdemo.feature.trajectory.decodeTrajectoryPayload

class TrajectoryApiTest {
    private fun record(
        owner: String? = "TEST-A",
        time: String = "2026-12-14 17:00:00",
        place: String? = "教学楼",
        gate: String = "校园－ 出 南门"
    ) = JSONObject().put("xh", owner ?: JSONObject.NULL).put("cssj", time)
        .put("jzwmc", place ?: JSONObject.NULL).put("csdd", gate)

    private fun decode(rows: JSONArray) =
        decodeTrajectoryPayload(JSONObject().put("data", JSONObject().put("list", rows)).toString(), "test-a")

    @Test fun ownershipMustMatchEvenBeyondTheCap() {
        val rows = JSONArray()
        repeat(500) { rows.put(record()) }
        assertEquals(500, JSONArray(decode(rows).rows!!).length())
        rows.put(record(owner = "test-b", time = "invalid"))
        assertEquals(TrajectoryReply(null, mismatch = true), decode(rows))
        assertEquals(TrajectoryReply(null), decode(JSONArray().put(record()).put(record(owner = null))))
    }

    @Test fun fallbackTravelDuplicatesAndDateShapeMatchJava() {
        val enter = record(time = "2026-02-30 17:00:00", place = null, gate = "进 北门")
            .put("gisdlsj", " 运动场 ")
        val exit = record()
        val rows = JSONArray(decode(JSONArray().put(enter).put(exit).put(exit)).rows!!)
        assertEquals(3, rows.length())
        assertEquals("2026-02-30 17:00:00", rows.getJSONObject(0).getString("time"))
        assertEquals("运动场", rows.getJSONObject(0).getString("place"))
        assertEquals("in", rows.getJSONObject(0).getString("direction"))
        assertEquals("北门", rows.getJSONObject(0).getString("gate"))
        assertEquals("out", rows.getJSONObject(1).getString("direction"))
        assertEquals("南门", rows.getJSONObject(1).getString("gate"))
        assertEquals(rows.getJSONObject(1).toString(), rows.getJSONObject(2).toString())
    }

    @Test fun incompleteRowsAndMissingTravelDoNotInventFields() {
        val rows = JSONArray().put("not a record").put(record(time = "2026-12-14"))
            .put(record(place = null)).put(record(place = "a".repeat(121)))
        assertEquals(TrajectoryReply(null), decode(rows))
        rows.put(record(gate = "无方向")).put(record(gate = "进 " + "x".repeat(41)))
        val result = JSONArray(decode(rows).rows!!)
        assertEquals(2, result.length())
        assertFalse(result.getJSONObject(0).has("direction"))
        assertEquals("in", result.getJSONObject(1).getString("direction"))
        assertFalse(result.getJSONObject(1).has("gate"))
        assertEquals(TrajectoryReply("[]"), decode(JSONArray()))
        assertEquals(TrajectoryReply(null), decodeTrajectoryPayload("{}", "test-a"))
        assertEquals(TrajectoryReply(null), decodeTrajectoryPayload(" ".repeat(1_048_577), "test-a"))
    }
}
