package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.home.campusQuickIds

class CampusQuickServicesTest {
    private val defaults = listOf("rooms", "grades", "library", "laundry")
    private val available = (defaults + listOf("power", "water", "climate")).toSet()

    @Test fun defaultsAndExactSavedOrder() {
        assertEquals(defaults, campusQuickIds(null, available, defaults))
        assertEquals(listOf("power", "water", "climate", "grades"),
            campusQuickIds("power,water,climate,grades", available, defaults))
    }

    @Test fun retainedChoicesSurviveDuplicatesAndRetiredIds() {
        assertEquals(listOf("water", "library", "rooms", "grades"),
            campusQuickIds(" water,not-a-route,water,library", available, defaults))
        assertEquals(defaults, campusQuickIds("x".repeat(257), available, defaults))
    }

    @Test fun neverInventsRoutesToFillEmptySlots() {
        assertEquals(listOf("a", "b"), campusQuickIds(null, setOf("b", "a"), defaults))
    }
}
