package cn.nynu.campusdemo.feature.map

import cn.nynu.campusdemo.mappableRoomTarget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1：点位六组分类、统一搜索（楼栋/别名/教室/服务）、扩展资料与浏览状态序列化。 */
class CampusMapP1Test {
    private val manifestJson = """
        {"schema":1,"version":"p1test","demo":false,
         "zones":[
           {"id":"west","name":"西区","bounds":[-600,-100,-300,100]},
           {"id":"central","name":"中区","bounds":[-300,-100,0,300]},
           {"id":"east","name":"东区","bounds":[0,-100,300,300]}],
         "buildings":[
           {"id":5573,"name":"张衡教学楼","aliases":["张衡楼"],"zone":"west","indoor":"indoor-5573.json","floors":[{"level":0,"label":"1楼"},{"level":4,"label":"5楼"}],"center":[-450,50]},
           {"id":5571,"name":"西区图书馆","aliases":["西区图书馆"],"zone":"west","indoor":"indoor-5571.json","floors":[{"level":0,"label":"1楼"}],"center":[-400,80]},
           {"id":5569,"name":"逸夫教学楼","aliases":["逸夫楼"],"zone":"central","indoor":"indoor-5569.json","floors":[{"level":2,"label":"3楼"}],"center":[-100,100]},
           {"id":5565,"name":"东区图书馆","aliases":["东区图书馆"],"zone":"east","indoor":"indoor-5565.json","floors":[{"level":2,"label":"3楼"}],"center":[100,20]},
           {"id":5564,"name":"博睿教学楼","aliases":["博睿楼"],"zone":"east","indoor":"indoor-5564.json","floors":[{"level":2,"label":"3楼"}],"center":[150,80]}],
         "roomIndex":[["304",5573,2],["304",5564,2],["304",5565,2],["520",5573,4],["南S307",5569,2]],
         "checksums":{}}
    """.trimIndent()

    private fun manifest() = CampusMapParser.parseManifest(manifestJson)

    private fun outdoorJson() = """
        {"buildings":[
          {"id":5573,"name":"张衡教学楼","pkg":5573,"cat":"teaching","h":28,"zone":"west","polys":[[[[-460,40],[-440,40],[-440,60],[-460,60]]]]},
          {"id":5571,"name":"图书馆","display":"西区图书馆","pkg":5571,"cat":"library","h":36,"zone":"west","polys":[[[[-410,70],[-390,70],[-390,90],[-410,90]]]]},
          {"id":4801,"name":"老图书馆旧址","cat":"others","h":10,"zone":"west","polys":[[[[-350,10],[-340,10],[-340,20],[-350,20]]]]},
          {"id":4810,"name":"财务大厅","cat":"administration","h":5,"zone":"central","polys":[[[[-50,10],[-40,10],[-40,20],[-50,20]]]]},
          {"id":5509,"name":"实训科技大楼","cat":"others","h":12,"zone":"west","polys":[[[[-520,10],[-500,10],[-500,30],[-520,30]]]]},
          {"id":42556,"name":"实训科技大楼","cat":"experiment_building","h":50,"zone":"west","polys":[[[[-560,10],[-540,10],[-540,30],[-560,30]]]]}
        ],"labels":[],"roads":[]}
    """.trimIndent()

    private fun outdoor(m: CampusMapManifest) = CampusMapParser.parseOutdoor(outdoorJson(), m)

    private fun pt(id: Int, name: String, type: String, x: Float, y: Float, loc: String = "", search: Boolean = true, order: Int = 0) =
        PublicPoint(
            id = id, name = name, typeId = type, typeName = when (type) {
                "121" -> "超市"; "137" -> "停车场"; "199" -> "医院"; "302" -> "AED（体外自动除颤急救设备）"; "129" -> "其他"; else -> ""
            },
            x = x, y = y, rasterLon = 0.0, rasterLat = 0.0, location = loc, memo = "", brief = "",
            icon2d = "", icon3d = "", order = order, searchable = search,
        )

    private val points = listOf(
        pt(29, "西区学苑超市", "121", -462f, -22f, "学生公益服务部（西区）", order = 21),
        pt(59, "停车场", "137", -450f, 0f, "停车场", order = 5),
        pt(60, "停车场", "137", 120f, 40f, "停车场", order = 6),
        pt(21, "校医院", "199", -100f, -20f, "", order = 3),
        pt(301, "AED", "302", -455f, 5f, "校医院", search = false, order = 1),
        pt(129, "其它标注点", "129", -455f, 8f, "", search = true, order = 2),
    )

    @Test fun pointGroupsMapAllOriginalTypesAndKeepUncertainAndAedLimits() {
        val allTypes = listOf("121","125","129","137","142","172","173","176","178","179","185","199","205","206","210","221","223","230","231","302")
        val mapped = PointGroups.groups.flatMap { it.typeIds }.toSet()
        assertEquals(6, PointGroups.groups.size)
        assertEquals(setOf("教学办公", "餐饮购物", "生活服务", "交通出行", "体育运动", "校园景观"), PointGroups.groups.map { it.title }.toSet())
        assertEquals(allTypes.toSet(), mapped + PointGroups.unclassifiedTypeIds)
        assertTrue(PointGroups.unclassifiedTypeIds.containsAll(setOf("129", "210")))
        assertNull(PointGroups.groupOf("129"))
        assertNull(PointGroups.groupOf("210"))
        assertEquals("餐饮购物", PointGroups.groupOf("121")?.title)
        assertEquals("交通出行", PointGroups.groupOf("137")?.title)
        assertEquals("生活服务", PointGroups.groupOf("302")?.title)
        assertFalse(PointGroups.indexable(points.first { it.id == 301 }))
        assertFalse(PointGroups.indexable(points.first { it.id == 129 }))
        assertTrue(PointGroups.indexable(points.first { it.id == 29 }))
        val m = manifest()
        assertEquals("西区", PointGroups.zoneOf(points.first { it.id == 59 }, m))
        assertEquals("中区", PointGroups.zoneOf(points.first { it.id == 21 }, m))
    }

    @Test fun unifiedSearchCoversBuildingsAliasesRoomsAndServicesWithRanking() {
        val m = manifest()
        val r = PlaceResolver(m, points, outdoor(m), mapOf(5509 to BuildingExtra(5509, aliases = listOf("土建学院施工实训基地")), 5573 to BuildingExtra(5573, aliases = listOf("西区教学楼"))))

        // 图书馆：两个有室内资料的楼栋
        val libs = r.search("图书馆")
        assertEquals(setOf(5571, 5565), libs.buildings.map { it.building.id }.toSet())

        // 楼栋别名（扩展别名）与全部户外楼栋
        assertEquals(listOf(5573), r.search("西区教学楼").buildings.map { it.building.id })
        assertEquals(listOf(5509), r.search("土建学院施工实训基地").otherBuildings.map { it.building.id })
        val dup = r.search("实训科技大楼").otherBuildings
        assertEquals(2, dup.size)
        assertTrue(dup.all { it.subtitle.contains("地图编号") })

        // 教室与楼名+房号仍直达
        assertTrue(r.search("张衡教学楼 520").rooms.any { it.roomName == "520" && it.building.id == 5573 })
        assertEquals(3, r.search("304").rooms.map { it.building.id }.toSet().size)

        // 公共点位：类型/分组/区域组合/名称
        val market = r.search("超市").points
        assertEquals(listOf(29), market.map { it.point.id })
        assertEquals("餐饮购物", market[0].groupTitle)
        assertTrue(market[0].subtitle.contains("西区"))
        assertEquals(listOf(29), r.search("西区超市").points.map { it.point.id })
        assertTrue(r.search("餐饮").points.any { it.point.id == 29 })
        assertEquals(setOf(59, 60), r.search("停车场").points.map { it.point.id }.toSet())
        assertEquals(listOf(21), r.search("校医院").points.map { it.point.id })
        assertTrue(r.search("中区 医院").points.any { it.point.id == 21 })
        // AED（search=false）与未归类类型不进入搜索
        assertTrue(r.search("AED").points.isEmpty())
        assertTrue(r.search("其它标注点").points.isEmpty())
        assertTrue(r.search("").isEmpty)
        // 原有 resolve 直达保持
        assertEquals(5573, (r.resolve("张衡楼304") as PlaceResolution.Room).hit.building.id)
        assertEquals(PlaceResolution.None, r.resolve("不存在的地方"))

        // “图书馆”是西区图书馆扩展别名，但东区图书馆也含“图书馆”：西图未收录 304 时回退到东图 304
        val withLibAlias = PlaceResolver(m, points, outdoor(m), mapOf(5571 to BuildingExtra(5571, aliases = listOf("图书馆"))))
        val eastRoom = withLibAlias.resolve("图书馆 304") as PlaceResolution.Room
        assertEquals(5565, eastRoom.hit.building.id)
        assertEquals("304", eastRoom.hit.roomName)
        // 两馆都没有的房号仍回退到前缀楼栋，不误选
        val missingRoom = withLibAlias.resolve("图书馆 999") as PlaceResolution.BuildingWithoutRoom
        assertEquals(5571, missingRoom.building.id)
    }

    @Test fun browseStateRoundTripAndRejectsWrongVersionOrCorruptText() {
        val st = MapBrowseState("v1", 12.5f, -7.25f, 2.4f, "east", preferVector = true)
        val decoded = MapBrowseState.decode(st.encode())
        assertEquals(st, decoded)
        assertNotNull(decoded)
        assertTrue(decoded!!.isValidFor("v1"))
        assertFalse(decoded.isValidFor("v2"))
        assertNull(MapBrowseState.decode("v=2\nversion=v1\ncx=1\ncy=2\nscale=3\nzone=east"))
        assertNull(MapBrowseState.decode("garbage"))
        assertNull(MapBrowseState.decode(null))
        val normal = MapBrowseState("v1", 1f, 2f, 3f, "all", false)
        assertEquals(normal, MapBrowseState.decode(normal.encode()))
        assertFalse(MapBrowseState("v1", Float.NaN, 2f, 3f, "all", false).isValidFor("v1"))
        assertFalse(MapBrowseState("v1", 1f, 2f, -1f, "all", false).isValidFor("v1"))
    }

    @Test fun buildingExtrasParserReadsSanitizedAliasesAndBriefsAndRejectsWrongKind() {
        val json = """
            {"schema":1,"kind":"nynu-building-extras","buildings":[
              {"id":5573,"name":"张衡教学楼","aliases":["西区教学楼","张衡楼"],"brief":"简介文本","officialLevels":5,"manifestAliases":["张衡楼"]},
              {"id":5509,"name":"实训科技大楼","aliases":["土建学院施工实训基地"]},
              {"id":0,"name":"坏记录"},{"id":5571,"name":"西区图书馆","aliases":[],"brief":"","briefShared":true}
            ]}
        """.trimIndent()
        val map = BuildingExtrasParser.parse(json)
        assertEquals(3, map.size)
        assertEquals(listOf("西区教学楼", "张衡楼"), map[5573]!!.aliases)
        assertEquals("简介文本", map[5573]!!.brief)
        assertEquals(5, map[5573]!!.officialLevels)
        assertEquals(listOf("土建学院施工实训基地"), map[5509]!!.aliases)
        assertTrue(BuildingExtrasParser.parse("""{"schema":2,"kind":"nynu-building-extras","buildings":[]}""").isEmpty())
        assertTrue(BuildingExtrasParser.parse("""{"schema":1,"kind":"other","buildings":[]}""").isEmpty())
        assertTrue(BuildingExtrasParser.parse("broken").isEmpty())
    }

    /** M3 联动逻辑：合成冲突课表两行（同周次/同天/同节次）分别进入不同教室；线上/待定无入口；空教室/占用表结果同一入口。 */
    @Test fun syntheticConflictScheduleAndEmptyRoomRowsMapToDistinctTargetsWithSameResolver() {
        val m = manifest()
        val r = PlaceResolver(m, points, outdoor(m), emptyMap())
        // 同一冲突格里的两门课（合成数据，仅测试逻辑，不写真实账号）
        val conflictRows = listOf(
            "张衡教学楼 520" to "张衡教学楼 520",
            "东区图书馆 304" to "东区图书馆 304",
            "线上教学" to null,
            "地点待定" to null,
        )
        val targets = conflictRows.map { (room, building) -> mappableRoomTarget(room, building) }
        assertEquals("张衡教学楼 520", targets[0])
        assertEquals("东区图书馆 304", targets[1])
        assertNull(targets[2]); assertNull(targets[3])
        val first = r.resolve(targets[0]!!) as PlaceResolution.Room
        val second = r.resolve(targets[1]!!) as PlaceResolution.Room
        assertEquals(5573, first.hit.building.id); assertEquals("520", first.hit.roomName); assertEquals(4, first.hit.level)
        assertEquals(5565, second.hit.building.id); assertEquals("304", second.hit.roomName); assertEquals(2, second.hit.level)
        // 空教室结果 / 占用表：楼名+房号与纯房号两种写法都能解析到同一教室
        val freeRoomTarget = mappableRoomTarget("304", "东区图书馆")
        assertEquals("东区图书馆 304", freeRoomTarget)
        val fromFreeRoom = r.resolve(freeRoomTarget!!) as PlaceResolution.Room
        assertEquals(5565, fromFreeRoom.hit.building.id); assertEquals(2, fromFreeRoom.hit.level)
        // 待定/空地点不生成地图入口
        assertNull(mappableRoomTarget("—")); assertNull(mappableRoomTarget("", "张衡教学楼"))
    }
}
