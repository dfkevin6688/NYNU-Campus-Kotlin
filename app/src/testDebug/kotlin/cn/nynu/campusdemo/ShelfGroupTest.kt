package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import cn.nynu.campusdemo.feature.library.ShelfCopy
import cn.nynu.campusdemo.feature.library.ShelfGroup
import cn.nynu.campusdemo.feature.library.groupShelves

class ShelfGroupTest {
    private fun row(location: String? = null, curLocation: String? = null, callNo: Any? = null, processType: String? = null): JSONObject {
        val o = JSONObject()
        if (location != null) o.put("locationName", location)
        if (curLocation != null) o.put("curLocationName", curLocation)
        if (callNo != null) o.put("callNo", callNo)
        if (processType != null) o.put("processType", processType)
        return o
    }

    private fun rows(vararg r: Any?): JSONArray {
        val arr = JSONArray()
        r.forEach { arr.put(it) }
        return arr
    }

    @Test
    fun `groups by location and callNo and counts available and loaned`() {
        val json = rows(
            row(location = "A", callNo = "X", processType = "在架可借"),
            row(location = "A", callNo = "X", processType = "已借出"),
            row(location = "A", callNo = "X", processType = "已借出 应还日期 2025-01-01"),
            row(location = "A", callNo = "Y", processType = "预约"),
            row(location = "B", callNo = "X", processType = "在架")
        )
        val result = groupShelves(json)
        assertEquals(3, result.size)
        val g1 = result[0]
        assertEquals("A", g1.location)
        assertEquals("X", g1.callNo)
        assertEquals(1, g1.available)
        assertEquals(2, g1.loaned)
        assertEquals(3, g1.copies.size)
        assertEquals(ShelfCopy("available", "在架可借", ""), g1.copies[0])
        assertEquals(ShelfCopy("loaned", "已借出", ""), g1.copies[1])
        assertEquals(ShelfCopy("loaned", "已借出", "应还日期 2025-01-01"), g1.copies[2])
        val g2 = result[1]
        assertEquals("B", g2.location)
        assertEquals("X", g2.callNo)
        assertEquals(1, g2.available)
        assertEquals(0, g2.loaned)
        val g3 = result[2]
        assertEquals("A", g3.location)
        assertEquals("Y", g3.callNo)
        assertEquals(0, g3.available)
        assertEquals(0, g3.loaned)
        assertEquals(1, g3.copies.size)
        assertEquals(ShelfCopy("other", "预约", ""), g3.copies[0])
    }

    @Test
    fun `falls back to curLocationName and handles callNo array and missing text`() {
        val json = rows(
            row(curLocation = "C", callNo = JSONArray().put("Z").put("Z2"), processType = "借出"),
            row(location = "", curLocation = "D", callNo = "W", processType = "已外借 - 应还日期：2024-12-31"),
            row(processType = "在架可借")
        )
        val result = groupShelves(json)
        assertEquals(3, result.size)
        val g1 = result[1]
        assertEquals("C", g1.location)
        assertEquals("Z", g1.callNo)
        assertEquals(1, g1.loaned)
        assertEquals(ShelfCopy("loaned", "已借出", ""), g1.copies[0])
        val g2 = result[2]
        assertEquals("D", g2.location)
        assertEquals("W", g2.callNo)
        assertEquals(1, g2.loaned)
        assertEquals(ShelfCopy("loaned", "已借出", "应还日期 2024-12-31"), g2.copies[0])
        val g3 = result[0]
        assertEquals("", g3.location)
        assertEquals("", g3.callNo)
        assertEquals(1, g3.available)
        assertEquals(ShelfCopy("available", "在架可借", ""), g3.copies[0])
    }

    @Test
    fun `parses various statuses correctly`() {
        val json = rows(
            row(location = "L", callNo = "C1", processType = " 在架可借 "),
            row(location = "L", callNo = "C1", processType = "已借出"),
            row(location = "L", callNo = "C1", processType = "已外借（应还日期: 2025-05-20）"),
            row(location = "L", callNo = "C1", processType = "已借出 - 备注"),
            row(location = "L", callNo = "C1", processType = ""),
            row(location = "L", callNo = "C1")
        )
        val result = groupShelves(json)
        assertEquals(1, result.size)
        val g = result[0]
        assertEquals(1, g.available)
        assertEquals(3, g.loaned)
        assertEquals(6, g.copies.size)
        assertEquals(ShelfCopy("available", "在架可借", ""), g.copies[0])
        assertEquals(ShelfCopy("loaned", "已借出", ""), g.copies[1])
        assertEquals(ShelfCopy("loaned", "已借出", "应还日期 2025-05-20"), g.copies[2])
        assertEquals(ShelfCopy("loaned", "已借出", "已借出 - 备注"), g.copies[3])
        assertEquals(ShelfCopy("other", "状态待确认", ""), g.copies[4])
        assertEquals(ShelfCopy("other", "状态待确认", ""), g.copies[5])
    }

    @Test
    fun `skips illegal rows and handles empty array`() {
        val json = rows(
            row(location = "A", callNo = "X", processType = "在架可借"),
            "not a json object",
            null,
            JSONArray().put("nested"),
            row(location = "A", callNo = "X", processType = "已借出")
        )
        val result = groupShelves(json)
        assertEquals(1, result.size)
        val g = result[0]
        assertEquals(1, g.available)
        assertEquals(1, g.loaned)
        assertEquals(2, g.copies.size)
        assertTrue(groupShelves(JSONArray()).isEmpty())
    }

    @Test
    fun `sorts groups with available first stably`() {
        val json = rows(
            row(location = "A", callNo = "1", processType = "已借出"),
            row(location = "B", callNo = "2", processType = "在架可借"),
            row(location = "C", callNo = "3", processType = "已借出"),
            row(location = "D", callNo = "4", processType = "在架可借"),
            row(location = "E", callNo = "5", processType = "在架可借")
        )
        val result = groupShelves(json)
        assertEquals(5, result.size)
        assertEquals("B", result[0].location)
        assertEquals("2", result[0].callNo)
        assertEquals("D", result[1].location)
        assertEquals("4", result[1].callNo)
        assertEquals("E", result[2].location)
        assertEquals("5", result[2].callNo)
        assertEquals("A", result[3].location)
        assertEquals("1", result[3].callNo)
        assertEquals("C", result[4].location)
        assertEquals("3", result[4].callNo)
    }
    @Test fun copyExposesOnlyReportedLoanDueDatesForLayout() {
        assertEquals("2027-01-01", ShelfCopy("loaned", "已借出", "应还日期 2027-01-01").dueDate)
        assertEquals("2041-07-09", ShelfCopy("loaned", "已借出", "应还日期 2041-07-09").dueDate)
        assertEquals(null, ShelfCopy("loaned", "已借出", "借阅记录未提供日期").dueDate)
        assertEquals(null, ShelfCopy("other", "状态待确认", "应还日期 2027-01-01").dueDate)
    }

    @Test fun availableCopiesSortFirstWithoutChangingCountsOrOtherOrder() {
        val loaned = ShelfCopy("loaned", "已借出", "应还日期 2027-01-01")
        val available = ShelfCopy("available", "在架可借", "")
        val unknown = ShelfCopy("other", "整理中", "")
        val secondLoan = ShelfCopy("loaned", "已借出", "应还日期 2026-12-31")
        val group = ShelfGroup("A", "X", listOf(loaned, available, unknown, secondLoan, available))
        assertEquals(listOf(available, available, loaned, unknown, secondLoan), group.copiesAvailableFirst())
        assertEquals(2, group.available)
        assertEquals(2, group.loaned)
        assertEquals(loaned, group.copies.first())
    }

}
