package cn.nynu.campusdemo

import cn.nynu.campusdemo.feature.power.DormFloor
import cn.nynu.campusdemo.feature.power.DormGroup
import cn.nynu.campusdemo.feature.power.DormRoom
import cn.nynu.campusdemo.feature.power.dormFloor
import cn.nynu.campusdemo.feature.power.findDormRooms
import cn.nynu.campusdemo.feature.power.groupDormRooms
import org.junit.Assert.assertEquals
import org.junit.Test

class DormDirectoryTest {
    @Test fun locationRulesCoverFullwidthWingAndUnknownInsteadOfInventingFloor() {
        assertEquals(DormFloor("A", 1), dormFloor("XＡ—１０８ 室"))
        assertEquals(DormFloor("B", 1), dormFloor("X08B-01"))
        assertEquals(DormFloor("A", 1), dormFloor("A101"))
        assertEquals(DormFloor("", 1), dormFloor("101 房"))
        assertEquals(DormFloor("", null), dormFloor("001"))
        assertEquals(DormFloor("", null), dormFloor("总表"))
    }

    @Test fun naturalOrderAndSearchShowAccurateLimitAndUnicodeMatches() {
        val group = groupDormRooms(listOf(DormRoom("2", "A-101 房"), DormRoom("1", "A-１０１ 室"),
            DormRoom("3", "A-109"), DormRoom("4", "A-102"))).single()
        assertEquals(listOf("2", "1", "4", "3"), group.rooms.map { it.id })
        assertEquals(2, findDormRooms(group, "ａ-１０１").total)
        val results = findDormRooms(DormGroup(DormFloor("", 1), List(30) { DormRoom("$it", "Room $it") }), "ROOM")
        assertEquals(30, results.total)
        assertEquals(24, results.visible.size)
    }
}
