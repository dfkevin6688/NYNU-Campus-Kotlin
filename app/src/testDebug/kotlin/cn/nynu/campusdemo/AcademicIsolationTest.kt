package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.Academic
import cn.nynu.campusdemo.feature.academic.AcademicPage
import cn.nynu.campusdemo.feature.academic.RoomAnswer
import cn.nynu.campusdemo.feature.academic.RoomFilter
import cn.nynu.campusdemo.feature.timetable.SyncReply
import cn.nynu.campusdemo.feature.academic.checkedAcademicData
import cn.nynu.campusdemo.feature.academic.decodeAcademic
import cn.nynu.campusdemo.feature.academic.parseAnswer
import cn.nynu.campusdemo.feature.trajectory.parseTrace
import cn.nynu.campusdemo.feature.academic.bundledRoomPage

class AcademicIsolationTest {
    @Test fun bothIdentityChecksMustMatch() {
        val payload = JSONObject().put("schoolAccount", "Test-A")
        val ok = SyncReply("test-a", "", payload, false, "")
        for (topic in listOf(Academic.Grades, Academic.Plan, Academic.Rooms)) {
            assertSame(payload, checkedAcademicData("test-a", topic, ok))
            for (wrong in listOf(ok.copy(owner = ""), ok.copy(owner = "test-b"),
                ok.copy(data = JSONObject()), ok.copy(data = JSONObject().put("schoolAccount", "test-b")))) {
                assertThrows(IllegalArgumentException::class.java) { checkedAcademicData("test-a", topic, wrong) }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            checkedAcademicData("test-b", Academic.Trace, ok)
        }
    }

    @Test fun expiredSessionCannotWriteEvenWithMatchingOwnerAndParserOutput() {
        val payload = JSONObject().put("schoolAccount", "test-a").put("grades", org.json.JSONArray())
        val expired = SyncReply("test-a", "", payload, true, "expired")
        for (topic in Academic.entries) {
            assertThrows(IllegalArgumentException::class.java) { checkedAcademicData("test-a", topic, expired) }
        }
    }

    @Test fun emptyCachePayloadCannotBecomeAnUpdatedTranscript() {
        for (topic in Academic.entries) {
            assertThrows(Exception::class.java) { decodeAcademic(AcademicPage(topic), JSONObject()) }
        }
    }

    @Test fun unknownOccupancyIsNotFree() {
        val data = JSONObject("""{"schedule":[{"period":"1","unavailable":[true,false,false,false,true,false,"false"]}]}""")
        assertThrows(Exception::class.java) { parseAnswer(data, "room") }
    }

    @Test fun malformedEventsDoNotReplaceTheLastKnownTimeline() {
        val bad = org.json.JSONArray("""[{"time":"2026-02-30 12:00:00","place":"校门"},
            {"time":"2026-01-01 12:00:00","place":"校门","direction":false}]""")
        assertThrows(IllegalArgumentException::class.java) { parseTrace(bad) }
    }

    @Test fun bundledDirectoryResetsRoomAndAvailability() {
        val page = AcademicPage(Academic.Rooms, filter = RoomFilter("2026,0", week = 20, building = "A", room = "B"),
            answer = RoomAnswer(free = listOf("old" to "10")))
        val data = JSONObject("""{"2026,0":{"campusOptions":[["1","主校区"]],
            "terms":[["2026,0","秋季"],["2025,1","春季"]],
            "campuses":{"1":{"roomCatalog":{"termWeeks":"18","buildings":[]}}}}}""")
        val updated = bundledRoomPage(page, data)
        assertEquals(18, updated.filter.week)
        assertEquals("room", updated.filter.mode)
        assertEquals(2, updated.terms.size)
        assertEquals("", updated.filter.room)
        assertNull(updated.answer)
        val historical = bundledRoomPage(page.copy(filter = RoomFilter("2025,1")), data)
        assertEquals("2026,0", historical.catalogTerm)
        assertEquals("2025,1", historical.filter.term)
        assertSame(updated.catalog, historical.catalog)
        assertNull(historical.answer)
    }
}
