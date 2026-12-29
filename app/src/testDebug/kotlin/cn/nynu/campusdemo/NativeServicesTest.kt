package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.washerAddress
import cn.nynu.campusdemo.feature.laundry.sortWashers

class NativeServicesTest {

    @Test
    fun westUnit() {
        val r = washerAddress("西区-7B5楼1号机")
        assertEquals("西区", r.area)
        assertEquals("7B", r.building)
        assertEquals(5, r.floor)
        assertTrue(r.point.contains("1"))
        assertEquals("西区 7B 5楼 1号机", r.label())
    }

    @Test
    fun westNoFloor() {
        val r = washerAddress("西区8-4B1")
        assertEquals("西区", r.area)
        assertEquals("8B", r.building)
        assertEquals(4, r.floor)
        assertTrue(r.point.contains("1"))
    }

    @Test
    fun westLaundry() {
        val r = washerAddress("西区10号楼-3A洗衣房1号机")
        assertEquals("西区", r.area)
        assertEquals("10A", r.building)
        assertEquals(3, r.floor)
        assertEquals("1号机", r.point)
    }

    @Test
    fun eastKeepSide() {
        val r = washerAddress("东区-7东1楼2")
        assertEquals("东区", r.area)
        assertEquals(1, r.floor)
        assertTrue(r.point.contains("2"))
        assertTrue(r.point.contains("东侧"))
    }

    @Test
    fun eastApartment() {
        val r = washerAddress("东区-6公寓4楼东2")
        assertEquals("东区", r.area)
        assertEquals(4, r.floor)
        assertTrue(r.original == "东区-6公寓4楼东2")
    }

    @Test
    fun unparsableKeepsOriginal() {
        val raw = "未知地点XYZ"
        val r = washerAddress(raw)
        assertEquals(raw, r.original)
        assertEquals(raw, r.label())
        assertNull(r.floor)
    }

    @Test
    fun aBNotMerged() {
        val a = washerAddress("西区-7A5楼1号机")
        val b = washerAddress("西区-7B5楼1号机")
        assertTrue(a.building != b.building)
    }

    @Test
    fun sortOrder() {
        val list = listOf(
            "东区-7东1楼2",
            "西区-10B3楼1号机",
            "西区-7A5楼1号机"
        )
        val sorted = sortWashers(list)
        assertEquals("西区", sorted[0].area)
        assertEquals("7A", sorted[0].building)
        assertEquals("西区", sorted[1].area)
        assertEquals("10B", sorted[1].building)
        assertEquals("东区", sorted[2].area)
        assertEquals(list.toSet(), sorted.map { it.original }.toSet())
    }

    @Test
    fun nullFloorSortsLastWithinBuilding() {
        val list = listOf("西区-7A1楼", "西区-7A")
        val sorted = sortWashers(list)
        assertEquals("7A", sorted[0].building)
        assertNull(sorted[1].floor)
    }
}
