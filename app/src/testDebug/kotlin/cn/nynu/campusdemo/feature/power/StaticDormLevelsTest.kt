package cn.nynu.campusdemo.feature.power

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.DormChoice
import cn.nynu.campusdemo.feature.power.DormDirectory
import cn.nynu.campusdemo.feature.power.DormFloor
import cn.nynu.campusdemo.feature.power.DormFloorRooms
import cn.nynu.campusdemo.feature.power.DormGroup
import cn.nynu.campusdemo.feature.power.DormRoom
import cn.nynu.campusdemo.feature.power.DormStep
import cn.nynu.campusdemo.feature.power.StaticDormLevels
import cn.nynu.campusdemo.feature.power.pickRoom
import cn.nynu.campusdemo.feature.power.previousDormStep

class StaticDormLevelsTest {
    private val directory = requireNotNull(DormDirectory.parse(
        """{"areas":[{"id":"1","name":"甲校区"}],"buildings":[{"areaId":"1","buildId":"2","compCode":"8","title":"甲楼"},{"areaId":"1","buildId":"3","title":"乙楼"},{"areaId":"1","buildId":"4","title":"丙楼"}],"rooms":{"1:2":[{"roomId":"10","title":"301"}]}}"""
    ))
    private val all = directory.buildings(directory.areas.single())
    private val bundled = all[0]
    private val remote = all[1]
    private val unknown = all[2]
    private val floorData = """{"version":1,"buildings":[{"area":"甲校区","building":"乙楼","levels":[{"wing":"B","number":1},{"wing":"A","number":1},{"wing":"A","number":2}]}]}"""

    @Test fun staticLevelsKeepWingsDistinctAndLeaveUnknownBuildingsUnknown() {
        val levels = requireNotNull(StaticDormLevels.parse(floorData,directory))
        assertEquals(listOf(DormFloor("A",1),DormFloor("A",2),DormFloor("B",1)),levels.forBuilding(remote))
        assertNull(levels.forBuilding(unknown))
        assertNull(levels.forBuilding(bundled))
        assertEquals(listOf(DormFloor("",3)),directory.groups(bundled)?.map { it.floor })
    }

    @Test fun staticLevelsRejectDuplicatesPhantomBuildingsAndOverlapWithTheBundledSource() {
        assertNull(StaticDormLevels.parse(floorData.replace("乙楼","假楼"),directory))
        assertNull(StaticDormLevels.parse(floorData.replace("乙楼","甲楼"),directory))
        assertNull(StaticDormLevels.parse(floorData.replace("\"number\":2","\"number\":1"),directory))
        assertNull(StaticDormLevels.parse(floorData.replace("\"number\":2","\"number\":0"),directory))
    }

    @Test fun approvedRoomsAreProjectedOnlyForTheRequestedWingAndFloor() {
        val rows = JSONArray()
            .put(JSONObject().put("roomId","101").put("title","A110"))
            .put(JSONObject().put("roomId","102").put("title","B110"))
            .put(JSONObject().put("roomId","201").put("title","A210"))
            .put(JSONObject().put("roomId","bad").put("title","A111"))
        val reply = JSONObject().put("rooms",rows)
        val choices = requireNotNull(DormFloorRooms.from(remote,DormFloor("A",1),reply))
        assertEquals(listOf("101"),choices.group.rooms.map { it.id })
        assertNotNull(choices.binding(DormChoice("1","3","101"),1L))
        assertNull(choices.binding(DormChoice("1","3","102"),1L))
        assertNull(choices.binding(DormChoice("1","4","101"),1L))
    }

    @Test fun emptyOrNonmatchingRoomResultsAreNotInventedIntoAGroup() {
        assertNull(DormFloorRooms.from(remote,DormFloor("A",1),JSONObject()))
        assertNull(DormFloorRooms.from(remote,DormFloor("A",1),JSONObject().put("rooms",JSONArray())))
        val rows = JSONArray().put(JSONObject().put("roomId","202").put("title","B210"))
        assertNull(DormFloorRooms.from(remote,DormFloor("A",1),JSONObject().put("rooms",rows)))
    }

    @Test fun backFromNetworkRoomsReturnsToTheSameStaticChoicesWithoutAnImplicitNewRead() {
        val origin = DormStep.StaticFloors(remote,listOf(DormFloor("A",1),DormFloor("B",1)))
        val group = DormGroup(DormFloor("A",1), listOf(DormRoom("101","A110")))
        assertSame(origin,directory.previousDormStep(DormStep.LoadingFloor(origin,DormFloor("A",1))))
        assertSame(origin,directory.previousDormStep(DormStep.FloorUnavailable(origin,DormFloor("A",1))))
        val roomPage = DormStep.Rooms(remote,group,origin)
        assertSame(origin,directory.previousDormStep(roomPage))
        assertEquals(DormChoice("1","3","101"),directory.pickRoom(roomPage,"101"))
        assertNull(directory.pickRoom(roomPage,"999"))
    }
}
