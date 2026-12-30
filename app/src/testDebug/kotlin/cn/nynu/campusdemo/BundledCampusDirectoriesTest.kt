package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.DormDirectory
import cn.nynu.campusdemo.data.local.BundledCampusDirectories
import cn.nynu.campusdemo.data.local.parseBundledDirectory

class BundledCampusDirectoriesTest {
    @Test fun powerFallbackProjectsOnlyTheDormDocumentWithoutChangingSessionBits() {
        val room = """{"areas":[{"id":"1","name":"Area"}],"buildings":[{"areaId":"1","buildId":"10","title":"B"}],"rooms":{"1:10":[{"roomId":"101","title":"101"}]}}"""
        val seed = BundledCampusDirectories.powerCompatibilityBoot("""{"module":"power","scope":"fake","auto":false}""") {
            parseBundledDirectory(room)
        }.let(::JSONObject)
        assertEquals("fake", seed.getString("scope"))
        assertFalse(seed.getBoolean("auto"))
        assertFalse(seed.has("classroomDirectory"))
        val fromNative = requireNotNull(DormDirectory.parse(room))
        val fromPage = requireNotNull(DormDirectory.parse(seed.getJSONObject("dormitoryDirectory")))
        assertEquals(fromNative.areas, fromPage.areas)
        val area = fromNative.areas.single()
        assertEquals(fromNative.buildings(area), fromPage.buildings(area))
        assertNotNull(fromPage.groups(fromPage.buildings(area).single()))
        assertFalse(seed.has("password"))
    }

    @Test fun malformedOrMissingDormDataLeavesOfficialLookupAvailable() {
        val data = JSONObject(BundledCampusDirectories.powerCompatibilityBoot("""{"scope":"fake"}""") { error("missing asset") })
        assertEquals("fake", data.getString("scope"))
        assertFalse(data.has("classroomDirectory"))
        assertFalse(data.has("dormitoryDirectory"))
        for (bad in listOf("[]", "{}{}", "window.X = {};"))
            assertTrue(runCatching { parseBundledDirectory(bad) }.isFailure)
    }
}
