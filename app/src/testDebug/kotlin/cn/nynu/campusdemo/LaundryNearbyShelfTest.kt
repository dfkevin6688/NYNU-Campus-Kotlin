package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.FavoriteKind
import cn.nynu.campusdemo.feature.laundry.laundryNearbyShelf
import cn.nynu.campusdemo.feature.laundry.nearbyAvailability
import cn.nynu.campusdemo.feature.cats.label
import cn.nynu.campusdemo.feature.laundry.nearbyFloorAllowed

class LaundryNearbyShelfTest {
    private fun row(id: String, floor: String, point: String, kind: String = "store") = JSONObject()
        .put("id", id).put("floor", floor).put("point", point).put("kind", kind).put("name", "Synthetic $id")
    private fun snapshot(rows: List<JSONObject>, selected: String = "", queried: String = "Synthetic 7A",
        loaded: Boolean = true, other: Boolean = false) = JSONObject()
        .put("stamp", "sample").put("building", "Synthetic 7A").put("queriedBuilding", queried)
        .put("floor", selected).put("loaded", loaded).put("other", other).put("records", JSONArray(rows))

    @Test fun naturalPointOrderAndUnknownFloorSortWithoutOverflow() {
        val rows = listOf(row("a", "2", "10号机"), row("x", "unknown", "未编号"), row("b", "2", "2号机"),
            row("c", "1", "999999999999999999999999号机"), row("d", "1", "4号机"))
        val model = checkNotNull(laundryNearbyShelf(snapshot(rows), busy = false))
        assertEquals(listOf("1", "2", "unknown"), model.floors)
        assertEquals(listOf("d", "c", "b", "a", "x"), model.rows.map { it.key.id })
    }

    @Test fun filterIsExplicitAndRetainsMissingSelectedFloorAsAnOption() {
        val rows = listOf(row("a", "2", "A"), row("b", "1", "B"), row("unknown", "unknown", "C"))
        val model = checkNotNull(laundryNearbyShelf(snapshot(rows, selected = "2"), false))
        assertEquals(listOf("a"), model.rows.map { it.key.id })
        val missing = checkNotNull(laundryNearbyShelf(snapshot(rows, selected = "3"), false))
        assertTrue(missing.loaded)
        assertTrue(missing.rows.isEmpty())
        assertEquals(listOf("1", "2", "3", "unknown"), missing.floors)
        assertEquals(listOf("unknown"), laundryNearbyShelf(snapshot(rows, selected = "unknown"), false)?.rows?.map { it.key.id })
    }

    @Test fun differentUnitAndNotYetLoadedDoNotProduceOldDataOrKnownEmpty() {
        val rows = listOf(row("old", "1", "Old"))
        val different = checkNotNull(laundryNearbyShelf(snapshot(rows, queried = "Synthetic 7B"), false))
        assertFalse(different.loaded)
        assertTrue(different.rows.isEmpty())
        assertTrue(different.floors.isEmpty())
        val pending = checkNotNull(laundryNearbyShelf(snapshot(rows, loaded = false), true))
        assertFalse(pending.loaded)
        assertTrue(pending.rows.isEmpty())
        assertTrue(checkNotNull(laundryNearbyShelf(snapshot(emptyList()), false)).loaded)
    }

    @Test fun statusDoesNotInventAvailabilityAndBusyHidesUnresolvedWasherOnly() {
        val example = row("washer", "1", "Device", "washer")
        val store = row("store", "1", "Room").put("free", 1).put("total", 3)
        val busy = checkNotNull(laundryNearbyShelf(snapshot(listOf(example, store)), true))
        assertEquals(listOf("store"), busy.rows.map { it.key.id })
        assertEquals("空闲 1 占用 2", busy.rows.single().status)
        val idle = checkNotNull(laundryNearbyShelf(snapshot(listOf(example, store)), false))
        assertEquals("状态待确认", idle.rows.first { it.key.kind == FavoriteKind.WASHER }.status)
        assertEquals("暂无可查设备", nearbyAvailability(0, 0))
        assertEquals("空闲数待确认", nearbyAvailability(4, 3))
        assertEquals("状态待确认", nearbyAvailability(null, 1))
        assertEquals("占用", nearbyAvailability(0, 1))
    }

    @Test fun otherNearbyListPreservesSourceOrderDistanceAndDoesNotEnableFloors() {
        val rows = listOf(row("one", "2", "", "store").put("distance", 0), row("two", "1", "", "store"),
            row("not-store", "1", "Device", "washer"))
        val state = checkNotNull(laundryNearbyShelf(snapshot(rows, other = true), false))
        assertEquals(listOf("one", "two"), state.rows.map { it.key.id })
        assertEquals("约 0 米", state.rows.first().label)
        assertTrue(state.floors.isEmpty())
        assertFalse(nearbyFloorAllowed(state, "sample", "", browsing = true, busy = false))
    }

    @Test fun floorChoiceNeedsMatchingSnapshotStageAndExistingOption() {
        val shelf = checkNotNull(laundryNearbyShelf(snapshot(listOf(row("one", "2", "A"))), false))
        assertTrue(nearbyFloorAllowed(shelf, "sample", "", browsing = true, busy = false))
        assertTrue(nearbyFloorAllowed(shelf, "sample", "2", browsing = true, busy = false))
        assertFalse(nearbyFloorAllowed(shelf, "other", "2", browsing = true, busy = false))
        assertFalse(nearbyFloorAllowed(shelf, "sample", "3", browsing = true, busy = false))
        assertFalse(nearbyFloorAllowed(shelf, "sample", "2", browsing = false, busy = false))
        assertFalse(nearbyFloorAllowed(shelf, "sample", "2", browsing = true, busy = true))
        assertNull(laundryNearbyShelf(snapshot(emptyList(), selected = "2+1"), false))
    }
}
