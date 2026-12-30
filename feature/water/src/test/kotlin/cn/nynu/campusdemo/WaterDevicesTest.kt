package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.water.waterDevices

class WaterDevicesTest {
    @Test fun filtersInvalidIdsAndBuildsFavoritesWithNamesPriority() {
        val input = JSONObject("""{"devices":{"123456":{"favorite":true,"label":"  Cafe  ","extra":"x"},"12345":{"favorite":true,"label":"Bad"},"654321":{"favorite":false,"label":"  Off  "}},"names":{"123456":"Building A","12345":"Bad Name"}}""")
        val out = waterDevices(input)
        val devices = out.getJSONObject("devices")
        assertEquals(2, devices.length())
        assertEquals("Cafe", devices.getJSONObject("123456").getString("label"))
        assertEquals(true, devices.getJSONObject("123456").getBoolean("favorite"))
        assertEquals(2, devices.getJSONObject("123456").length())
        assertEquals("Off", devices.getJSONObject("654321").getString("label"))
        val fav = out.getJSONArray("favorites")
        assertEquals(1, fav.length())
        assertEquals("123456", fav.getJSONObject(0).getString("id"))
        assertEquals("Building A", fav.getJSONObject(0).getString("label"))
    }

    @Test fun updatesOnlyProvidedFieldsForValidKeyAndDoesNotMutateInput() {
        val input = JSONObject("""{"devices":{"123456":{"favorite":false,"label":"Old"}},"key":"123456","changes":{"favorite":true},"names":{"123456":"Place"}}""")
        val out = waterDevices(input)
        val d = out.getJSONObject("devices").getJSONObject("123456")
        assertEquals(true, d.getBoolean("favorite"))
        assertEquals("Old", d.getString("label"))
        assertEquals("Place", out.getJSONArray("favorites").getJSONObject(0).getString("label"))
        assertEquals(false, input.getJSONObject("devices").getJSONObject("123456").getBoolean("favorite"))
        assertEquals("Old", input.getJSONObject("devices").getJSONObject("123456").getString("label"))
    }

    @Test fun trimsAndCapsUpdatedLabelAt80() {
        val input = JSONObject("""{"devices":{"123456":{"favorite":false,"label":"Old"}},"key":"123456","changes":{"label":"  ${"x".repeat(85)}  "}}""")
        val out = waterDevices(input)
        val d = out.getJSONObject("devices").getJSONObject("123456")
        assertEquals("x".repeat(80), d.getString("label"))
        assertEquals(false, d.getBoolean("favorite"))
        assertEquals(0, out.getJSONArray("favorites").length())
        assertEquals("Old", input.getJSONObject("devices").getJSONObject("123456").getString("label"))
    }

    @Test fun doesNotUpdateWithoutChangesAndFallsBackToId() {
        val input = JSONObject("""{"devices":{"123456":{"favorite":true,"label":"   "}},"key":"123456"}""")
        val out = waterDevices(input)
        val d = out.getJSONObject("devices").getJSONObject("123456")
        assertEquals("", d.getString("label"))
        assertEquals(true, d.getBoolean("favorite"))
        val fav = out.getJSONArray("favorites")
        assertEquals(1, fav.length())
        assertEquals("123456", fav.getJSONObject(0).getString("id"))
        assertEquals("123456", fav.getJSONObject(0).getString("label"))
        assertEquals("   ", input.getJSONObject("devices").getJSONObject("123456").getString("label"))
    }
}
