package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.PowerReadContract

class PowerOfficialWireTest {
    private val params = PowerReadContract.normalize("read", """{"areaId":"1","buildId":"2","roomId":"123"}""")

    @Test fun normalizesAndBindsTheSelectedOfficialRoom() {
        val ok = PowerReadContract.decodeOfficial("read", params, """{"roomField":["123,87.20,extra","A-301"],"at":12345}""")
        assertFalse(ok.auth); assertFalse(ok.waiting)
        val reading = requireNotNull(ok.data)
        assertEquals("87.20", reading.getString("power"))
        assertEquals("A-301", reading.getString("roomName"))
        assertEquals(12345L, reading.getLong("at"))
        assertFalse(reading.has("roomField"))
        for (pair in listOf("456,87.20","123","123,-87.20","123,1000000000")) {
            val invalid = PowerReadContract.decodeOfficial("read",params,"""{"roomField":["$pair","A-301"],"at":12345}""")
            assertNull(invalid.data); assertFalse(invalid.auth)
        }
    }

    @Test fun areaAndBuildingAliasesAreProducedInKotlinAndKeepOfficialOrder() {
        val data = PowerReadContract.decodeOfficial("areas","{}", """{
          "areaFields":[["1","甲"],["2","乙"]],
          "buildingFields":[["1","101,3","主楼"],["2","202","北楼"]]
        }""").data!!
        assertEquals("甲",data.getJSONArray("areas").getJSONObject(0).getString("name"))
        assertEquals("3",data.getJSONArray("buildings").getJSONObject(0).getString("compCode"))
        assertEquals("",data.getJSONArray("buildings").getJSONObject(1).getString("compCode"))
        assertEquals("202",data.getJSONArray("buildings").getJSONObject(1).getString("buildId"))
        assertFalse(data.has("buildingFields"))
    }

    @Test fun listingRetainsOrderAndLoginRequiredRemainsDistinct() {
        val listed = PowerReadContract.decodeOfficial("rooms", "{}", """{"roomFields":[["1,2.3","first"],["2","second"],["3,","third"]]}""").data!!.getJSONArray("rooms")
        assertEquals("first", listed.getJSONObject(0).getString("title"))
        assertEquals("2.3", listed.getJSONObject(0).getString("power"))
        assertEquals("undefined", listed.getJSONObject(1).getString("power"))
        assertEquals("", listed.getJSONObject(2).getString("power"))
        assertTrue(PowerReadContract.decodeOfficial("rooms","{}","null").waiting)
        assertTrue(PowerReadContract.decodeOfficial("rooms","{}","""{"code":"login_required"}""").auth)
        val missing = PowerReadContract.decodeOfficial("read",params,"""{"code":"room_missing","error":"changed"}""")
        assertFalse(missing.auth);assertEquals("room_missing",missing.data!!.getString("code"))
    }
}
