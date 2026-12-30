package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.laundryNearbyNavigation
import cn.nynu.campusdemo.feature.laundry.nearbyControlAllowed

class LaundryNearbyNavigationTest {
    private fun options(stamp: String, vararg keys: String): JSONObject = JSONObject().put("stamp", stamp)
        .put("controls", JSONArray(keys.mapIndexed { index, key ->
            JSONObject().put("key", key).put("title", if (key.endsWith("refresh")) "重试" else "选项 ${index + 1}")
                .put("selected", index == 0)
        }))

    @Test fun existingOptionsRetainOrderCurrentChoiceAndRetry() {
        val nav = checkNotNull(laundryNearbyNavigation(options("area-2", "ujing-area-2", "ujing-building-0",
            "ujing-select-floor", "ujing-building-refresh")))
        assertEquals(listOf("ujing-area-2", "ujing-building-0", "ujing-select-floor", "ujing-building-refresh"),
            nav.controls.map { it.key })
        assertTrue(nav.controls.first().selected)
        assertEquals("重试", nav.controls.last().title)
        assertTrue(nearbyControlAllowed(nav, "area-2", "ujing-building-refresh", true, false))
        assertFalse(nearbyControlAllowed(nav, "area-2", "ujing-select-floor", true, false))
    }

    @Test fun rejectsOldPageStampBusyAndControlsAbsentFromLiveOptions() {
        val nav = laundryNearbyNavigation(options("area-2", "ujing-area-2", "ujing-building-0"))
        assertFalse(nearbyControlAllowed(nav, "area-1", "ujing-building-0", true, false))
        assertFalse(nearbyControlAllowed(nav, "area-2", "ujing-building-0", true, true))
        assertFalse(nearbyControlAllowed(nav, "area-2", "ujing-building-0", false, false))
        assertFalse(nearbyControlAllowed(nav, "area-2", "ujing-building-refresh", true, false))
        assertFalse(nearbyControlAllowed(laundryNearbyNavigation(options("busy")), "busy", "ujing-area-2", true, true))
    }

    @Test fun rejectsDuplicateAndUnrelatedActionTokens() {
        assertNull(laundryNearbyNavigation(options("now", "ujing-area-1", "ujing-area-1")))
        assertNull(laundryNearbyNavigation(options("now", "ujing-create-order")))
        assertNull(laundryNearbyNavigation(options("now", "ujing-scan")))
    }
}
