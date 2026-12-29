package cn.nynu.campusdemo

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.common.DormChoice
import cn.nynu.campusdemo.common.DormDirectory
import cn.nynu.campusdemo.common.DormFloor
import cn.nynu.campusdemo.common.DormGroup
import cn.nynu.campusdemo.feature.power.DormMeter
import cn.nynu.campusdemo.common.DormRoom
import cn.nynu.campusdemo.common.DormStep
import cn.nynu.campusdemo.common.dormFloor
import cn.nynu.campusdemo.common.findDormRooms
import cn.nynu.campusdemo.common.groupDormRooms
import cn.nynu.campusdemo.common.pickArea
import cn.nynu.campusdemo.common.pickBuilding
import cn.nynu.campusdemo.common.pickDormFloor
import cn.nynu.campusdemo.common.pickRoom
import cn.nynu.campusdemo.common.previousDormStep

class DormDirectoryTest {
    private val asset = """
        |{"areas":[{"id":"1","name":"A"},{"id":"2","name":"B"}],"buildings":[{"areaId":"1","buildId":"11","title":"Same"},{"areaId":"2","buildId":"11","title":"Same"},{"areaId":"2","buildId":"22","title":"Missing"}],"rooms":{"1:11":[{"roomId":"108","title":"XＡ—１０８ 室"},{"roomId":"204","title":"X-204"},{"roomId":"555","title":"总表"}],"2:11":[{"roomId":"9","title":"X11-101"}]}}
        """.trimMargin()
    private val catalog = checkNotNull(DormDirectory.parse(asset))

    @Test fun locationRulesCoverFullwidthWingAndUnknownInsteadOfInventingFloor() {
        assertEquals(DormFloor("A", 1), dormFloor("XＡ—１０８ 室"))
        assertEquals(DormFloor("B", 1), dormFloor("X08B-01"))
        assertEquals(DormFloor("A", 1), dormFloor("A101"))
        assertEquals(DormFloor("", 1), dormFloor("101 房"))
        assertEquals(DormFloor("", null), dormFloor("001"))
        assertEquals(DormFloor("", null), dormFloor("总表"))
    }

    @Test fun hierarchyRejectsCrossAreaCrossFloorAndPrematureChoice() {
        val areas = DormStep.Areas
        val next = catalog.pickArea(areas, "2")
        assertEquals(next, catalog.pickBuilding(next, "99"))
        assertNull(catalog.pickRoom(next, "9"))
        val floors = catalog.pickBuilding(next, "11")
        assertEquals(floors, floors.pickDormFloor(DormFloor("A", 1)))
        val rooms = floors.pickDormFloor(DormFloor("", 1))
        assertNull(catalog.pickRoom(rooms, "108"))
        assertEquals(DormChoice("2", "11", "9"), catalog.pickRoom(rooms, "9"))
        assertEquals(floors, catalog.previousDormStep(rooms))
        assertEquals(next, catalog.previousDormStep(floors))
    }

    @Test fun missingRoomDirectoryIsExplicitAndBackCancelsDraft() {
        val area = catalog.pickArea(DormStep.Areas, "2")
        val missing = catalog.pickBuilding(area, "22")
        assertTrue(missing is DormStep.Missing)
        assertNull(catalog.pickRoom(missing, "9"))
        assertEquals(area, catalog.previousDormStep(missing))
        assertEquals(DormStep.Areas, catalog.previousDormStep(area))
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

    @Test fun sharedAssetMatchesLegacyCatalogueWithoutCopyingRoomTable() {
        val name = "src/main/assets/power-dorms.json"
        val file = listOf(File(name), File("app", name)).first(File::isFile)
        val value = checkNotNull(DormDirectory.parse(file.readText()))
        assertEquals(3, value.areas.size)
        assertEquals(23, value.areas.sumOf { value.buildings(it).size })
        val building = value.areas.flatMap(value::buildings).single { value.groups(it) != null }
        val groups = checkNotNull(value.groups(building))
        assertEquals(listOf(1, 2, 3, 4, 5, 6, null), groups.map { it.floor.number })
        assertEquals(listOf(34, 37, 37, 37, 37, 37, 3), groups.map { it.rooms.size })
        val chosen = checkNotNull(value.choice(building, groups[0].floor, groups[0].rooms[0].id))
        val request = JSONObject().put("areaId", chosen.area).put("buildId", chosen.building).put("roomId", chosen.room)
        assertEquals("${chosen.area}:${chosen.building}:${chosen.room}", DormMeter.from(request).key)
    }

    @Test fun malformedAssetFallsBackRatherThanMixingDirectory() {
        assertNull(DormDirectory.parse(asset.replace("\"areaId\":\"2\"", "\"areaId\":\"4\"")))
        assertNull(DormDirectory.parse(asset + "\n" + asset))
        assertNull(DormDirectory.parse("empty"))
    }

}
