package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3：统一室内数据模型（共享包/楼翼/联合键/别名索引/分组归属）、导航预留与室外补充要素。 */
class CampusMapP3Test {
    private val manifestJson = """
        {"schema":1,"version":"p3","demo":false,"origin":[112.48251,32.9751],
         "zones":[{"id":"west","name":"西区","bounds":[-600,-100,-300,100]},{"id":"east","name":"东区","bounds":[0,-100,300,300]}],
         "buildings":[
           {"id":5611,"name":"实训大楼1号楼","aliases":["实训楼1号楼"],"zone":"west","indoor":"indoor-10025.json",
            "floors":[{"level":-1,"label":"地下1层"},{"level":0,"label":"1楼"}],"center":[10,10],
            "indoorGroup":[5611,10025],"indoorNote":"共享平面"},
           {"id":10025,"name":"实训大楼2号楼","aliases":[],"zone":"west","indoor":"indoor-10025.json",
            "floors":[{"level":0,"label":"1楼"}],"center":[12,10],"indoorGroup":[5611,10025]},
           {"id":5598,"name":"实验大楼","aliases":["综合楼/实验大楼"],"zone":"east","indoor":"indoor-5598.json",
            "floors":[{"level":0,"label":"1楼"},{"level":1,"label":"2楼"}],"center":[100,10],"wings":["实验大楼","综合楼"]},
           {"id":5657,"name":"生物楼","aliases":[],"zone":"east","indoor":"indoor-5598.json",
            "floors":[{"level":0,"label":"1楼"}],"center":[110,10],"wings":["生物楼"],"indoorScope":"full"},
           {"id":5532,"name":"第五学生公寓(东区)","aliases":[],"zone":"east","indoor":"indoor-5532.json",
            "floors":[{"level":0,"label":"1楼"}],"center":[60,10],"indoorScope":"dorm_public","indoorNote":"仅展示公共区域"}
         ],
         "roomIndex":[
           ["4102",5611,0,"10025:0:7","4102","4102有机化学实验室"],
           ["有机化学实验室",5611,0,"10025:0:7","4102","4102有机化学实验室"],
           ["4102",5611,0,"10025:0:7","4102","4102有机化学实验室"],
           ["304",5573,2]
         ],"checksums":{}}
    """.trimIndent()

    private val indoorJson = """
        {"pkg":5598,"levels":[
          {"level":0,"label":"1楼","elevators":[[1,2]],"items":[
            {"id":1,"k":"5598:0:1","n":"105","c":"laboratory","w":"实验大楼","nm":"105扫描电镜室","ds":"105","dp":"分析测试中心","r":[[[[0,0],[10,0],[10,10],[0,10]]]]},
            {"id":2,"k":"5598:0:2","n":"201","c":"office","w":"综合楼","nm":"201综合办公室","r":[[[[20,0],[30,0],[30,10],[20,10]]]]},
            {"id":3,"k":"5598:0:3","n":"楼梯","c":"stairs","w":"","r":[[[[0,20],[5,20],[5,25],[0,25]]]]}
          ]},
          {"level":1,"label":"2楼","elevators":[],"items":[
            {"id":4,"k":"5598:1:4","n":"205","c":"classroom","w":"实验大楼","nm":"205教室","r":[[[[0,0],[10,0],[10,10],[0,10]]]]},
            {"id":5,"k":"5598:1:5","n":"305","c":"classroom","w":"生物楼","nm":"305生物实验室","r":[[[[20,0],[30,0],[30,10],[20,10]]]]}
          ]}
        ]}
    """.trimIndent()

    @Test fun manifestParserReadsWingsGroupScopeNoteAndExtendedRoomRows() {
        val m = CampusMapParser.parseManifest(manifestJson)
        assertEquals(5, m.buildings.size)
        val lab = m.buildingById[5611]!!
        assertEquals(listOf(5611, 10025), lab.indoorGroup)
        assertTrue(lab.isSharedIndoor)
        assertEquals("共享平面", lab.indoorNote)
        assertEquals(listOf(-1, 0), lab.floors.map { it.level })
        assertEquals("地下1层", lab.floors.first().label)
        val exp = m.buildingById[5598]!!
        assertEquals(listOf("实验大楼", "综合楼"), exp.wings)
        assertEquals("dorm_public", m.buildingById[5532]!!.indoorScope)
        val row = m.roomIndex.first()
        assertEquals("10025:0:7", row.key)
        assertEquals("4102", row.label)
        assertEquals("4102有机化学实验室", row.alt)
        // 旧版 3 元素行兼容
        val old = m.roomIndex.last()
        assertEquals("304", old.name); assertEquals(5573, old.buildingId); assertEquals(2, old.level)
        assertEquals("", old.key); assertEquals("", old.label)
    }

    @Test fun indoorParserKeepsStableKeysWingsRawNamesAndArea() {
        val floors = CampusMapParser.parseIndoor(indoorJson)
        assertEquals(setOf(0, 1), floors.keys)
        val lab = floors[0]!!.rooms.first()
        assertEquals("5598:0:1", lab.key)
        assertEquals("105", lab.name)
        assertEquals("实验大楼", lab.wing)
        assertEquals("105扫描电镜室", lab.rawName)
        assertEquals("105", lab.doorSn)
        assertEquals("分析测试中心", lab.department)
        assertEquals(100f, lab.areaM2, 0.01f)
        assertEquals(1, floors[0]!!.elevators.size)
        // 旧版字段缺省仍可解析（id/name/category/r）
        val legacy = CampusMapParser.parseIndoor(
            """{"levels":[{"level":0,"items":[{"id":9,"n":"101","c":"classroom","r":[[[[0,0],[5,0],[5,5],[0,5]]]]}]}]}""",
        )
        val r = legacy[0]!!.rooms.first()
        assertEquals("", r.key); assertEquals("", r.wing); assertEquals(9, r.id)
    }

    @Test fun wingFilterSharesBlankWingPublicFacilitiesAndSeparatesWings() {
        val m = CampusMapParser.parseManifest(manifestJson)
        val raw = CampusMapParser.parseIndoor(indoorJson)
        val exp = m.buildingById[5598]!!
        // 默认全部声明楼翼：实验大楼+综合楼+空白公共设施，排除生物楼
        val all = filterIndoorFloors(raw, exp, null)
        assertEquals(setOf(0, 1), all.keys)
        assertEquals(setOf("5598:0:1", "5598:0:2", "5598:0:3"), all[0]!!.rooms.map { it.key }.toSet())
        assertEquals(setOf("5598:1:4"), all[1]!!.rooms.map { it.key }.toSet())
        // 只选综合楼：空白楼翼的楼梯仍保留（各翼共用），不含实验大楼
        val zh = filterIndoorFloors(raw, exp, "综合楼")
        assertEquals(setOf("5598:0:2", "5598:0:3"), zh[0]!!.rooms.map { it.key }.toSet())
        assertEquals(setOf(0), zh.keys)
        // 生物楼：只含 2 楼生物实验室 + 空白公共设施；1 楼没有生物楼房间，不产生空楼层
        val bio = m.buildingById[5657]!!
        val b = filterIndoorFloors(raw, bio, null)
        assertEquals(setOf("5598:1:5"), b.values.flatMap { it.rooms }.filter { it.wing.isNotBlank() }.map { it.key }.toSet())
        assertFalse(b.containsKey(0))
        // 共享整包（无 wings）：直接复用原始包对象，不复制/重复解析
        val shared = m.buildingById[10025]!!
        assertTrue(filterIndoorFloors(raw, shared, null) === raw)
    }

    @Test fun resolverMatchesSharedGroupByBuildingAliasRawNameAndRoomKeyWithoutDuplicates() {
        val m = CampusMapParser.parseManifest(manifestJson)
        val r = PlaceResolver(m)
        // 2号楼（group 成员）房号前缀 → 落在组内索引归属楼栋 5611，并带联合键
        val byMember = r.resolve("实训大楼2号楼 4102") as PlaceResolution.Room
        assertEquals(5611, byMember.hit.building.id)
        assertEquals("4102", byMember.hit.roomName)
        assertEquals("10025:0:7", byMember.hit.roomKey)
        // 用原始房间名（别名）搜索：同房间两条索引别名去重为一条
        val byRaw = r.resolve("有机化学实验室") as PlaceResolution.Room
        assertEquals("10025:0:7", byRaw.hit.roomKey)
        assertEquals("4102", byRaw.hit.roomName)
        assertTrue(byRaw.hit.subtitle.contains("有机化学实验室"))
        // 搜索（非直达）也只出一间，不因房号+名称双索引重复
        val res = r.search("4102").rooms
        assertEquals(1, res.size)
        assertEquals("10025:0:7", res[0].roomKey)
        // 搜索别名“实训楼1号楼”仍命中有室内楼栋
        assertTrue(m.buildingById[5611]!!.aliases.contains("实训楼1号楼"))
    }

    @Test fun navigationReservationsKeepEmergencyExitsUnverifiedAndNeverDailyEntrances() {
        val outdoorJson = """
            {"buildings":[{"id":10,"name":"测试楼","pkg":5611,"polys":[[[[0,0],[20,0],[20,20],[0,20]]]],"cat":"teaching","h":10,"zone":"west","levels":5}],
             "water":[],"green":[],"sport":[],"paving":[],"parking":[[[[[30,0],[35,0],[35,5],[30,5]]]]],"roads":[],"labels":[],"emergencyExits":[
               {"id":1,"x":5,"y":5,"type":"emergency","bid":10,"dist":0},
               {"id":2,"x":50,"y":50,"type":"emergency","bid":0,"dist":0}
             ]}
        """.trimIndent()
        val m = CampusMapParser.parseManifest(manifestJson)
        val o = CampusMapParser.parseOutdoor(outdoorJson, m)
        assertEquals(1, o.parking.size)
        assertEquals(2, o.emergencyExits.size)
        assertEquals(5, o.buildings.first().levels)
        val idx = NavigationReservationIndex.from(o)
        assertEquals(2, idx.emergencyEntrances.size)
        assertTrue(idx.emergencyEntrances.all { it.kind == EntranceKind.EMERGENCY_CANDIDATE })
        assertTrue(idx.emergencyEntrances.none { it.usableAsDailyEndpoint })
        assertNull(IndoorOutdoorBridge.nearestEntrance(10, 0f, 0f, idx.emergencyEntrances))
        assertNotNull(IndoorOutdoorBridge.nearestEntrance(10, 0f, 0f, idx.emergencyEntrances, dailyOnly = false))
        assertFalse(idx.overlay.hasDrawableRoute)
        // 室内外切换接口：房间端点使用联合键且不改变地面坐标
        val room = IndoorRoom(1, "105", "laboratory", MapPolygon.of(
            listOf(floatArrayOf(0f, 0f, 4f, 0f, 4f, 4f, 0f, 4f)),
        ).let { listOf(it) }.let { MapShape(it, it[0].bounds) }, key = "5598:0:1", wing = "实验大楼")
        val ep = IndoorOutdoorBridge.indoorEndpoint(m.buildingById[5598]!!, room, 0)
        assertEquals(RouteEndpoint.EndpointKind.INDOOR_ROOM, ep.kind)
        assertEquals("5598:0:1", ep.roomKey)
        assertEquals(2f, ep.x, 0.01f)
        // 跨楼层节点：空白楼梯/电梯已标记，不虚构路线
        val floors = CampusMapParser.parseIndoor(indoorJson)
        val connectors = IndoorOutdoorBridge.connectorsForFloor(5598, floors[0]!!)
        assertTrue(connectors.any { it.kind == "stairs" })
    }
}
