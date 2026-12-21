package cn.nynu.campusdemo.feature.map

import cn.nynu.campusdemo.mappableRoomTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CampusMapTest {
    private val manifestText = """
        {"schema":1,"version":"test","demo":false,
         "zones":[
           {"id":"west","name":"西区","bounds":[-100,0,0,100]},
           {"id":"central","name":"中区","bounds":[0,0,100,100]},
           {"id":"east","name":"东区","bounds":[100,0,200,100]}],
         "buildings":[
           {"id":5573,"name":"张衡教学楼","aliases":["张衡楼"],"zone":"west","indoor":"indoor-5573.json","floors":[{"level":0,"label":"1楼"},{"level":2,"label":"3楼"}],"center":[1,2]},
           {"id":5569,"name":"逸夫教学楼","aliases":["逸夫楼"],"zone":"central","indoor":"indoor-5569.json","floors":[{"level":0,"label":"1楼"},{"level":2,"label":"3楼"}],"center":[50,60]},
           {"id":5571,"name":"西区图书馆","aliases":[],"zone":"west","indoor":"indoor-5571.json","floors":[{"level":0,"label":"1楼"}],"center":[-40,20]},
           {"id":5565,"name":"东区图书馆","aliases":[],"zone":"east","indoor":"indoor-5565.json","floors":[{"level":0,"label":"1楼"}],"center":[120,20]},
           {"id":5564,"name":"博睿教学楼","aliases":["博睿楼"],"zone":"east","indoor":"indoor-5564.json","floors":[{"level":2,"label":"3楼"}],"center":[150,80]},
           {"id":9999,"name":"","aliases":[],"floors":[{"level":0}]}
         ],
         "roomIndex":[
           ["304",5573,2],["304",5564,2],["304",5565,2],["520",5573,4],
           ["南S307",5569,2],["北N304",5569,2],
           ["",5573,2],["A101",0,2],["B202",5573,null]
         ],
         "checksums":{}
        }
    """.trimIndent()

    private fun manifest() = CampusMapParser.parseManifest(manifestText)

    @Test fun manifestParsingSkipsMalformedRowsAndRejectsWrongSchema() {
        val m = manifest()
        assertEquals(5, m.buildings.size)
        assertEquals(6, m.roomIndex.size)
        assertEquals("张衡教学楼", m.buildingById.getValue(5573).name)
        assertEquals(listOf("张衡楼"), m.buildingById.getValue(5573).aliases)
        assertEquals(listOf(MapFloorInfo(0, "1楼"), MapFloorInfo(2, "3楼")), m.buildingById.getValue(5573).floors)
        assertEquals(1f, m.buildingById.getValue(5573).centerX)
        assertEquals("东区", m.zoneName("east"))
        assertNull(m.zone("nope"))

        val badJson = assertThrows(CampusMapParser.Malformed::class.java) { CampusMapParser.parseManifest("{") }
        assertTrue(badJson.message!!.contains("JSON"))
        assertThrows(CampusMapParser.Malformed::class.java) { CampusMapParser.parseManifest("{}") }
        assertThrows(CampusMapParser.Malformed::class.java) { CampusMapParser.parseManifest("""{"schema":2}""") }
    }

    @Test fun resolverPrefersBuildingThenRoomAndNeverAutoJumpsOnCandidates() {
        val r = PlaceResolver(manifest())

        val room = r.resolve("张衡楼304") as PlaceResolution.Room
        assertEquals(5573, room.hit.building.id)
        assertEquals("304", room.hit.roomName)
        assertEquals(2, room.hit.level)

        val spaced = r.resolve("张衡教学楼 ５２０") as PlaceResolution.Room
        assertEquals(5573, spaced.hit.building.id)
        assertEquals("520", spaced.hit.roomName)
        assertEquals(4, spaced.hit.level)

        val ambiguous = r.resolve("304") as PlaceResolution.Candidates
        assertEquals(3, ambiguous.hits.size)
        assertTrue(ambiguous.hits.all { it is PlaceHit.RoomHit })
        assertEquals(setOf(5573, 5564, 5565), ambiguous.hits.map { (it as PlaceHit.RoomHit).building.id }.toSet())

        assertEquals(5573, (r.resolve("张衡楼") as PlaceResolution.Building).building.id)
        assertEquals(5573, (r.resolve("张衡教学楼") as PlaceResolution.Building).building.id)

        val libraries = r.resolve("图书馆") as PlaceResolution.Candidates
        assertEquals(setOf(5571, 5565), libraries.hits.map { (it as PlaceHit.BuildingHit).building.id }.toSet())

        assertEquals(5564, (r.resolve("博睿") as PlaceResolution.Building).building.id)

        val missing = r.resolve("张衡楼999") as PlaceResolution.BuildingWithoutRoom
        assertEquals(5573, missing.building.id)
        assertEquals("999", missing.room)

        val south = r.resolve("逸夫楼 南S307") as PlaceResolution.Room
        assertEquals(5569, south.hit.building.id)
        assertEquals("南S307", south.hit.roomName)
        assertEquals(2, south.hit.level)

        val north = r.resolve("北N304") as PlaceResolution.Room
        assertEquals(5569, north.hit.building.id)
        assertEquals(2, north.hit.level)

        assertEquals(PlaceResolution.None, r.resolve(""))
        assertEquals(PlaceResolution.None, r.resolve("不存在的楼"))
    }

    @Test fun searchSeparatesBuildingsAndRoomsAndNarrowsByBuildingPrefix() {
        val r = PlaceResolver(manifest())

        val byPrefix = r.search("张衡楼3")
        assertEquals(listOf(5573), byPrefix.buildings.map { it.building.id })
        assertEquals(listOf("304"), byPrefix.rooms.map { it.roomName })

        val byRoom = r.search("304")
        assertTrue(byRoom.buildings.isEmpty())
        // 304 三间 + 包含 304 的 北N304（前缀/包含规则只在搜索里放宽，直达不会自动跳转）
        assertEquals(4, byRoom.rooms.size)
        assertTrue(byRoom.rooms.any { it.roomName == "北N304" })
        assertFalse(byRoom.isEmpty)

        assertTrue(r.search("").isEmpty)
    }

    @Test fun normalizesWidthCaseSpacesAndBrackets() {
        assertEquals("张衡楼304a", PlaceText.normalize(" 张衡楼　３０４（A） "))
        assertEquals("a101", PlaceText.normalize("A-101"))
        assertEquals("逸夫楼南s307", PlaceText.normalize("逸夫楼 南S307"))
        assertEquals("张衡楼 304", PlaceText.clean("  张衡楼   304 "))
    }

    @Test fun outdoorParsingSkipsBadGeometryAndKeepsOnlyValidFeatures() {
        val outdoor = CampusMapParser.parseOutdoor("""
            {"buildings":[
               {"id":5571,"pkg":5573,"name":"图书馆","display":"西区图书馆","cat":"library","zone":"west","h":24,
                "polys":[[[[0,0],[10,0],[10,10],[0,10]]]]},
               {"id":6000,"pkg":99999,"name":"坏楼","polys":[[[[0,0],[1,0]]]]},
               {"id":6001,"name":"无面片"}
             ],
             "labels":[
               {"name":"西区图书馆","x":5,"y":5,"k":"building","level":1,"a":100,"bid":5571},
               {"name":"坏标签","x":null,"y":5},
               {"name":"","x":1,"y":1}
             ],
             "roads":[
               {"w":2,"pts":[[0,0],[10,0],[10,5]]},
               {"w":1,"pts":[[0,0]]}
             ],
             "water":[[[[[20,20],[30,20],[30,30],[20,30]]]]]
            }
        """.trimIndent(), manifest())

        assertEquals(1, outdoor.buildings.size)
        val b = outdoor.buildings[0]
        assertEquals("西区图书馆", b.name)
        assertEquals("图书馆", b.rawName)
        assertEquals(5573, b.pkg)
        assertTrue(b.hasIndoor)
        assertTrue(b.shape.contains(5f, 5f))
        assertFalse(b.shape.contains(15f, 5f))
        assertEquals(24f, b.height, 0.01f)
        // 2.5D 挤出：屋顶抬升后仍可命中，再往北超出屋顶不算
        val lift = OutdoorExtrusion.lift(24f)
        assertTrue(b.containsExtruded(5f, 5f + lift))
        assertTrue(b.containsExtruded(5f, 5f + lift * 0.5f))
        assertFalse(b.containsExtruded(5f, 10f + lift + 0.5f))
        assertFalse(b.containsExtruded(5f, -0.5f))
        assertFalse(b.containsExtruded(15f, 5f))
        assertEquals(OutdoorExtrusion.lift(12f), OutdoorExtrusion.lift(Float.NaN), 0.01f)
        assertEquals(5571, outdoor.buildingById.getValue(5571).id)
        assertEquals(5571, (outdoor.buildingByPkg.getValue(5573)).id)

        assertEquals(1, outdoor.labels.size)
        assertEquals("西区图书馆", outdoor.labels[0].name)
        assertEquals(1, outdoor.roads.size)
        assertTrue(outdoor.roads[0].wide)
        assertEquals(1, outdoor.water.size)
        assertEquals(30f, outdoor.bounds.maxX)
        assertEquals(listOf(5571), outdoor.category("library").map { it.id })
    }

    @Test fun indoorParsingBuildsFloorsRoomsAndDefaultLabels() {
        val floors = CampusMapParser.parseIndoor("""
            {"levels":[
              {"level":0,"items":[
                 {"id":1,"n":" 101 ","c":"classroom","r":[[[[0,0],[4,0],[4,3],[0,3]]]]},
                 {"id":2,"n":"坏房间","c":"classroom","r":[[[[0,0]]]]},
                 {"id":3,"n":"走廊","c":"corridor","r":[[[[0,3],[4,3],[4,4],[0,4]]]]}
               ],"elevators":[[1,1],[null,2]]},
              {"level":2,"label":"3楼","items":[
                 {"id":4,"n":"304","c":"classroom","r":[[[[0,0],[5,0],[5,4],[0,4]]]]}
               ]},
              {"items":[]}
            ]}
        """.trimIndent())

        assertEquals(setOf(0, 2), floors.keys)
        val first = floors.getValue(0)
        assertEquals("1楼", first.label)
        assertEquals(2, first.rooms.size)
        assertEquals("101", first.rooms[0].name)
        assertTrue(first.rooms[0].isClassroom)
        assertTrue(first.rooms[1].isCorridor)
        assertEquals(listOf(1f to 1f), first.elevators)
        assertEquals(listOf("101"), first.classrooms.map { it.name })

        val third = floors.getValue(2)
        assertEquals("3楼", third.label)
        val room = third.rooms.single()
        assertEquals("304", room.name)
        assertEquals(4, room.id)
        assertTrue(room.shape.contains(2f, 2f))
        assertEquals(listOf("304"), third.classrooms.map { it.name })
    }

    @Test fun polygonHonorsHoles() {
        val square = floatArrayOf(0f, 0f, 10f, 0f, 10f, 10f, 0f, 10f)
        val hole = floatArrayOf(4f, 4f, 6f, 4f, 6f, 6f, 4f, 6f)
        val poly = MapPolygon.of(listOf(square, hole))
        assertTrue(poly.contains(2f, 2f))
        assertFalse(poly.contains(5f, 5f))
        assertFalse(poly.contains(12f, 2f))
    }

    @Test fun cameraFitRespectsInsetsAndZoomKeepsFocusPointStable() {
        val bounds = MapBounds(-10f, -5f, 10f, 5f)
        val cam = MapCameraMath.fit(bounds, 400f, 600f, 20f, topInset = 100f, bottomInset = 200f)
        assertNotNull(cam)
        // 可用宽 360、可用高 260：取较小比例 18
        assertEquals(18f, cam!!.scale, 0.001f)
        assertEquals(0f, cam.cx, 0.001f)
        // 视口中心 y=300，可见区域中心 y=250；画面中心比可见中心低 50px，对应世界坐标 -50/18
        assertEquals(250f, MapCameraMath.screenY(0f, cam, 600f), 0.01f)

        assertNull(MapCameraMath.fit(MapBounds.EMPTY, 400f, 600f, 20f))
        assertNull(MapCameraMath.fit(bounds, 0f, 600f, 20f))

        val before = MapCameraMath.worldX(120f, cam, 400f)
        val zoomed = MapCameraMath.zoomAbout(cam, 120f, 450f, 2f, 400f, 600f, 5f, 40f)
        assertEquals(36f, zoomed.scale, 0.001f)
        assertEquals(before, MapCameraMath.worldX(120f, zoomed, 400f), 0.001f)
        assertEquals(18f, MapCameraMath.zoomAbout(cam, 120f, 450f, 0.001f, 400f, 600f, 18f, 40f).scale, 0.001f)

        val panned = MapCameraMath.panBy(cam, 36f, -18f)
        assertEquals(-2f, panned.cx, 0.001f)
        assertEquals(cam.cy - 1f, panned.cy, 0.001f)
        val clamped = MapCameraMath.clamp(MapCamera(999f, -999f, 1f), bounds, 5f, 30f)
        assertEquals(MapCamera(10f, -5f, 5f), clamped)
    }

    @Test fun publicPointsParserMapsTypesIconsAndDedupesNoticeText() {
        val json = """
            {"schema":1,"types":{"121":{"name":"超市","icon2d":"121.png","icon3d":"121_3d.png"}},
             "points":[
               {"id":29,"name":"西区学苑超市","type":"121","x":-462.6,"y":-22.9,"rlon":112.4768,"rlat":32.9749,
                "loc":"学生公益服务部（西区）","brief":"","memo":"","order":21},
               {"id":0,"name":"坏点","type":"121","rlon":112.4,"rlat":32.9},
               {"id":30,"name":"","type":"121","rlon":112.4,"rlat":32.9},
               {"id":31,"name":"坏坐标","type":"121","rlon":null,"rlat":32.9}
             ]}
        """.trimIndent()
        val points = CampusPointsParser.parse(json)
        assertEquals(1, points.size)
        val p = points[0]
        assertEquals("西区学苑超市", p.name)
        assertEquals("超市", p.typeName)
        assertEquals("121.png", p.icon2d)
        assertEquals("121_3d.png", p.icon3d)
        assertEquals("西区学苑超市 · 超市 · 学生公益服务部（西区）", p.noticeText())
        assertEquals("超市", p.copy(name = "超市", location = "超市").noticeText())
        assertTrue(CampusPointsParser.parse("{}").isEmpty())
        assertTrue(CampusPointsParser.parse("not json").isEmpty())
    }

    @Test fun obliqueGeorefRoundTripsBetweenVectorAndRasterMeters() {
        val georef = ObliqueGeoref(
            offsetLon = 112.480324517, offsetLat = 32.973144578,
            a = 7.4239892e-6, b = 8.5685302e-6, c = -3.952226e-6, d = 3.4845254e-6,
            rasterOriginX = 1.2521417e7, rasterOriginY = 3.8916838e6,
        )
        val raster = georef.toRasterMeters(120f, -50f)
        // 局部栅格米制坐标应在内容范围内（约 ±2000m），不是百万级的 WebMercator 大数
        assertTrue(kotlin.math.abs(raster[0]) < 2500f && kotlin.math.abs(raster[1]) < 2500f)
        val back = georef.rasterMetersToVector(raster[0], raster[1])
        assertEquals(120f, back[0], 0.05f)
        assertEquals(-50f, back[1], 0.05f)
        val bounds = georef.boundsToRaster(MapBounds(0f, 0f, 100f, 100f))
        assertTrue(bounds.isValid && bounds.width > 0f && bounds.height > 0f)
    }

    @Test fun mappableRoomTargetFiltersNonPhysicalPlacesAndBuildsBuildingPrefix() {
        assertEquals("张衡楼304", mappableRoomTarget(" 张衡楼304 "))
        assertEquals("张衡楼 304", mappableRoomTarget("304", "张衡楼"))
        assertEquals("张衡楼304", mappableRoomTarget("张衡楼304", "张衡楼"))
        assertEquals("逸夫楼 南S307", mappableRoomTarget("南S307", "逸夫楼"))
        assertNull(mappableRoomTarget("线上教学"))
        assertNull(mappableRoomTarget("地点待定"))
        assertNull(mappableRoomTarget("网络授课"))
        assertNull(mappableRoomTarget("—"))
        assertNull(mappableRoomTarget(""))
        assertNull(mappableRoomTarget(null))
        val long = mappableRoomTarget("张衡楼" + "3".repeat(100))
        assertEquals(64, long!!.length)
    }

    @Test fun hdPackZipValidationAcceptsIntactPackAndRejectsBrokenOnes() {
        val dir = java.nio.file.Files.createTempDirectory("hdpack").toFile()
        fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        fun sha256(vararg parts: ByteArray) = MessageDigest.getInstance("SHA-256").apply { parts.forEach { update(it) } }.digest().let(::hex)
        fun zipOf(file: File, entries: Map<String, ByteArray>) {
            ZipOutputStream(file.outputStream()).use { zos ->
                for ((path, data) in entries) {
                    zos.putNextEntry(ZipEntry(path)); zos.write(data); zos.closeEntry()
                }
            }
        }
        val a = "AAA".toByteArray()
        val b = "BBBB".toByteArray()
        fun manifest(schema: Int = 1, withSha: Boolean = true) = org.json.JSONObject()
            .put("schema", schema).put("tileCount", 2).put("bytes", 7)
            .put("zooms", org.json.JSONObject().put("20", org.json.JSONObject()
                .put("tiles", 2).put("xmin", 1).put("xmax", 1).put("ymin", 1).put("ymax", 2)
                .put("webpBytes", 7).put("sha256", if (withSha) sha256(a, b) else "")))
            .toString().toByteArray()
        fun entries(manifestBytes: ByteArray, first: ByteArray = a, second: ByteArray? = b): Map<String, ByteArray> = buildMap {
            put("oblique-hd/manifest.json", manifestBytes)
            put("oblique-hd/20/1/1.webp", first)
            if (second != null) put("oblique-hd/20/1/2.webp", second)
        }
        try {
            val good = File(dir, "good.zip").also { zipOf(it, entries(manifest())) }
            assertNull(validateHdPackZip(good))

            val badSchema = File(dir, "schema.zip").also { zipOf(it, entries(manifest(schema = 2))) }
            assertNotNull(validateHdPackZip(badSchema))

            val missingTile = File(dir, "missing.zip").also { zipOf(it, entries(manifest(), second = null)) }
            assertNotNull(validateHdPackZip(missingTile))

            val corrupted = File(dir, "corrupt.zip").also { zipOf(it, entries(manifest(), first = "ZZZ".toByteArray())) }
            assertNotNull(validateHdPackZip(corrupted))

            val notZip = File(dir, "plain.zip").also { it.writeText("not a zip") }
            assertNotNull(validateHdPackZip(notZip))

            val empty = File(dir, "empty.zip").also { it.writeBytes(ByteArray(0)) }
            assertNotNull(validateHdPackZip(empty))
            assertNotNull(validateHdPackZip(File(dir, "absent.zip")))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun testGeoref() = ObliqueGeoref(
        offsetLon = 112.480324517, offsetLat = 32.973144578,
        a = 7.4239892e-6, b = 8.5685302e-6, c = -3.952226e-6, d = 3.4845254e-6,
        rasterOriginX = 1.2521417e7, rasterOriginY = 3.8916838e6,
    )

    private fun boxBuilding(id: Int, x0: Float, y0: Float, x1: Float, y1: Float, h: Float) = OutdoorBuilding(
        id = id, pkg = 0, rawName = "楼$id", name = "楼$id", zone = "west", category = "teaching",
        shape = MapShape(
            listOf(MapPolygon.of(listOf(floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)))),
            MapBounds(x0, y0, x1, y1),
        ),
        height = h,
    )

    /** 实景点选：唯一屋面直达、空地清除、密集缝候选、仅单栋在 28m 内不按距离强选。 */
    @Test fun rasterTapPrefersUniqueRoofAndUsesCandidatesForAmbiguousOrNearbyObjects() {
        val g = testGeoref()
        val a = boxBuilding(101, 0f, 0f, 40f, 40f, 20f)
        val b = boxBuilding(102, 50f, 0f, 70f, 20f, 20f)
        val c = boxBuilding(103, 400f, 0f, 440f, 40f, 20f)
        val list = listOf(c, a, b)
        fun tapAtVector(vx: Float, vy: Float, lift: Float): Pair<Float, Float> {
            val r = g.toRasterMeters(vx, vy)
            return r[0] to (r[1] + lift)
        }
        val lift = 20f * ROOF_LIFT_FACTOR
        val inside = tapAtVector(20f, 20f, lift)
        assertEquals(OutdoorTapResolution.Selected(a), resolveOutdoorRasterTap(inside.first, inside.second, list, g))
        // 空地：附近无楼，清除选中
        val empty = tapAtVector(200f, 200f, lift)
        assertEquals(OutdoorTapResolution.None, resolveOutdoorRasterTap(empty.first, empty.second, list, g))
        // 两栋之间 10m 缝隙：两栋都在 28m 召回内且无唯一清晰屋面 → 候选，不自动选中
        val seam = tapAtVector(45f, 10f, lift)
        val seamResult = resolveOutdoorRasterTap(seam.first, seam.second, list, g) as OutdoorTapResolution.Candidates
        assertEquals(setOf(101, 102), seamResult.buildings.map { it.id }.toSet())
        assertTrue(seamResult.buildings.size in 2..3)
        // 屋面内部靠边但与其它楼较远：唯一清晰屋面仍直达
        val edge = tapAtVector(2f, 20f, lift)
        assertEquals(OutdoorTapResolution.Selected(a), resolveOutdoorRasterTap(edge.first, edge.second, list, g))
        // 屋面边缘且 15m 内有另一栋：难以区分 → 候选（含命中楼）
        val ambiguous = tapAtVector(39f, 20f, lift)
        val ambResult = resolveOutdoorRasterTap(ambiguous.first, ambiguous.second, list, g)
        assertTrue(ambResult is OutdoorTapResolution.Candidates)
        assertEquals(101, (ambResult as OutdoorTapResolution.Candidates).buildings.first().id)
        // 轮廓外 10m 且附近只有一栋：禁止单凭距离强选 → 清除
        val nearOne = tapAtVector(80f, 10f, lift)
        assertEquals(OutdoorTapResolution.None, resolveOutdoorRasterTap(nearOne.first, nearOne.second, list, g))
    }

    /** 屋顶锚点解析：只收 schema=1 且锚点在屋面轮廓内部的楼栋。 */
    @Test fun roofAnchorParserKeepsOnlyValidAnchorsInsideRoof() {
        val json = """
            {"schema":1,"buildings":[
              {"id":5573,"name":"张衡教学楼","zone":"west","anchor":[-170.9,478.8],
               "polys":[[[[-200,400],[-100,400],[-100,500],[-200,500]]]]},
              {"id":5574,"name":"锚点在屋面外","zone":"west","anchor":[0,0],
               "polys":[[[[-200,400],[-100,400],[-100,500],[-200,500]]]]},
              {"id":0,"name":"坏楼","anchor":[1,1],"polys":[[[[0,0],[9,0],[9,9]]]]}
            ]}
        """.trimIndent()
        val anchors = RoofAnchorsParser.parse(json)
        assertEquals(1, anchors.size)
        assertEquals(5573, anchors[0].buildingId)
        assertTrue(anchors[0].roofShape.contains(-170.9f, 478.8f))
        assertTrue(RoofAnchorsParser.parse("{}").isEmpty())
        assertTrue(RoofAnchorsParser.parse("""{"schema":2,"buildings":[]}""").isEmpty())
    }

    private fun room(id: Int, name: String, cat: String, x0: Float, y0: Float, x1: Float, y1: Float) = IndoorRoom(
        id, name, cat,
        MapShape(listOf(MapPolygon.of(listOf(floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)))), MapBounds(x0, y0, x1, y1)),
    )

    /** 室内点选：不按绘制顺序；重叠房间列候选；小房间触点相邻列候选；辅助走廊不抢普通房间。 */
    @Test fun indoorTapUsesCandidatesForOverlapAndTinyRoomsInsteadOfDrawOrder() {
        val corridor = room(1, "走廊", "corridor", 0f, 0f, 100f, 4f)
        val r101 = room(101, "101", "classroom", 10f, 10f, 20f, 20f)
        val r102 = room(102, "102", "classroom", 17f, 10f, 25f, 20f) // 与 101 重叠 3m
        val tinyA = room(103, "值班室A", "duty", 5f, 5f, 7f, 7f)
        val tinyB = room(104, "值班室B", "duty", 7.2f, 5f, 9.2f, 7f)
        val floor = IndoorFloor(0, "1楼", listOf(corridor, r101, r102, tinyA, tinyB), emptyList(), MapBounds(0f, 0f, 100f, 20f))

        // 只落在 101（与 102 不重叠）：直达
        assertEquals(IndoorTapResolution.Selected(r101), resolveIndoorRoomTap(11f, 11f, floor, 1.5f))
        // 101/102 重叠区：候选而不是按列表最后一个 102 直选
        val overlap = resolveIndoorRoomTap(18f, 15f, floor, 1.5f) as IndoorTapResolution.Candidates
        assertEquals(setOf(101, 102), overlap.rooms.map { it.id }.toSet())
        assertTrue(overlap.rooms.size <= MAX_TAP_CANDIDATES)
        // 常规大小房间即使靠走廊也直达（走廊不抢教室）
        assertEquals(IndoorTapResolution.Selected(r101), resolveIndoorRoomTap(15f, 15f, floor, 1.5f))
        // 小房间内部：半径内有相邻小房间 → 候选
        val tiny = resolveIndoorRoomTap(6f, 6f, floor, 1.5f) as IndoorTapResolution.Candidates
        assertEquals(setOf(103, 104), tiny.rooms.map { it.id }.toSet())
        // 点在两间小房间之间（落在走廊内）：半径内多间小房间 → 候选
        val between = resolveIndoorRoomTap(7.1f, 4.2f, floor, 1.5f) as IndoorTapResolution.Candidates
        assertEquals(setOf(103, 104), between.rooms.map { it.id }.toSet())
        // 只落在走廊：保持可选走廊（无重叠房间）
        assertEquals(IndoorTapResolution.Selected(corridor), resolveIndoorRoomTap(50f, 2f, floor, 1.5f))
        // 完全空白：清除
        assertEquals(IndoorTapResolution.None, resolveIndoorRoomTap(60f, 15f, floor, 1.5f))
    }

    /** 方案 D：白名单楼栋的修正屋面轮廓直接按栅格坐标命中，不再走通用去抬升。 */
    @Test fun correctedRoofOverridesGenericDeliftForWhitelistedBuilding() {
        val g = testGeoref()
        val a = boxBuilding(201, 0f, 0f, 40f, 40f, 20f)
        val b = boxBuilding(202, 120f, 0f, 160f, 40f, 20f)
        val list = listOf(a, b)
        val genericCenter = g.toRasterMeters(20f, 20f)
        val genericTap = genericCenter[0] to (genericCenter[1] + 20f * ROOF_LIFT_FACTOR)
        // 修正屋面：平移到栅格局部 +180m 处（与通用投影不重合）
        val rx = genericCenter[0] + 180f; val ry = genericCenter[1]
        val correctedShape = MapShape(
            listOf(MapPolygon.of(listOf(floatArrayOf(rx - 15f, ry - 15f, rx + 15f, ry - 15f, rx + 15f, ry + 15f, rx - 15f, ry + 15f)))),
            MapBounds(rx - 15f, ry - 15f, rx + 15f, ry + 15f),
        )
        val corrected = mapOf(201 to correctedShape)
        val scale = g.groundMetersPerRasterMeter
        // 通用投影点：启用修正后 201 不应再命中，且附近无楼 → 空地
        assertEquals(
            OutdoorTapResolution.None,
            resolveOutdoorRasterTap(genericTap.first, genericTap.second, list, g, correctedRoofs = corrected, rasterToGround = scale),
        )
        // 修正屋面内部：直达 201
        assertEquals(
            OutdoorTapResolution.Selected(a),
            resolveOutdoorRasterTap(rx, ry, list, g, correctedRoofs = corrected, rasterToGround = scale),
        )
        // 未启用修正时同一栅格点（偏到 201 通用屋面之外）不会命中 201
        assertEquals(
            OutdoorTapResolution.None,
            resolveOutdoorRasterTap(rx, ry, list, g, rasterToGround = scale),
        )
        assertTrue(g.groundMetersPerRasterMeter in 0.8f..0.9f)
    }
}
