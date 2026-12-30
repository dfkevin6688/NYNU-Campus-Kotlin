package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.trajectory.TimelineDecision
import cn.nynu.campusdemo.feature.trajectory.trajectoryApiDecision
import cn.nynu.campusdemo.feature.trajectory.decodeTrajectoryDom

class TrajectorySyncTest {
    @Test fun apiAccountMismatchOverridesAllPayloads() {
        for (rows in listOf(null, "[]", "[{}]"))
            assertEquals(TimelineDecision.Mismatch, trajectoryApiDecision(rows, true))
        assertEquals(TimelineDecision.Retry, trajectoryApiDecision(null, false))
        assertEquals(TimelineDecision.Empty, trajectoryApiDecision("[]", false))
        assertEquals(TimelineDecision.Rows, trajectoryApiDecision("[{}]", false))
    }

    @Test fun emptyTimelineRequiresBothApiEmptyAndDomIdentity() {
        val mismatch = """{"accountMismatch":true,"accountVerified":true,"fields":[["2026-12-18 10:00:01","not mine"]]}"""
        val verified = """{"accountVerified":true,"fields":[]}"""
        for (empty in listOf(true, false)) {
            assertEquals(TimelineDecision.Mismatch, decodeTrajectoryDom(mismatch, empty).decision)
            assertEquals(TimelineDecision.Retry, decodeTrajectoryDom("[]", empty).decision)
            assertEquals(TimelineDecision.Retry, decodeTrajectoryDom("""{"accountVerified":"true","fields":[]}""", empty).decision)
        }
        assertEquals(TimelineDecision.Empty, decodeTrajectoryDom(verified,true).decision)
        assertEquals(TimelineDecision.Retry, decodeTrajectoryDom(verified,false).decision)
    }

    @Test fun filtersRawOfficialRowsAndKeepsTheFirstTwoHundredValidOnes() {
        val rows = org.json.JSONArray().put(org.json.JSONArray(listOf("not time","invalid")))
            .put(org.json.JSONArray(listOf("2026-12-18 10:00:01"," \uE006 图书馆\uFEFF")))
            .put(org.json.JSONArray(listOf("2026-12-18 10:00:02","\uE006")))
            .put(org.json.JSONArray(listOf("2026-12-18 10:00:02","X".repeat(121))))
        repeat(200) { rows.put(org.json.JSONArray(listOf("2026-12-18 10:00:02","候选 $it"))) }
        val packet = org.json.JSONObject().put("accountVerified", true).put("fields", rows)
        val result = decodeTrajectoryDom(packet.toString(),false)
        assertEquals(TimelineDecision.Rows, result.decision)
        val output = org.json.JSONArray(result.rows)
        assertEquals(200, output.length())
        assertEquals("图书馆", output.getJSONObject(0).getString("place"))
        assertEquals("候选 198", output.getJSONObject(199).getString("place"))
        assertEquals(TimelineDecision.Retry, decodeTrajectoryDom(null,true).decision)
        assertEquals(TimelineDecision.Retry, decodeTrajectoryDom(" ".repeat(120_001),true).decision)
    }
}
