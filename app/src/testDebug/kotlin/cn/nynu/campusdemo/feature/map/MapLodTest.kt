package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapLodTest {
    private fun building(id: Int, name: String, category: String, x: Float, y: Float, h: Float = 6f): OutdoorBuilding {
        val ring = floatArrayOf(x, y, x + 20f, y, x + 20f, y + 25f, x, y + 25f)
        return OutdoorBuilding(
            id = id, pkg = 0, rawName = name, name = name, zone = "east", category = category,
            shape = MapShape(listOf(MapPolygon.of(listOf(ring))), MapBounds(x, y, x + 20f, y + 25f)),
            height = h,
        )
    }

    private fun campus(): OutdoorMap {
        val buildings = listOf(
            building(1, "春兰苑2号楼", "families_house", 400f, -180f, 24f),
            building(2, "秋菊苑1号楼", "families_house", 220f, -600f, 24f),
            building(3, "第九学生公寓（西区）", "student_bedroom", 0f, 100f, 20f),
            building(4, "生活一区5幢", "families_house", 450f, 220f, 18f),
            building(5, "5号楼", "families_house", 300f, -500f, 20f),
            building(6, "图书馆", "library", 50f, 50f, 22f),
            building(7, "专家公寓大门", "part_entrance", 440f, -140f, 5f),
        )
        return OutdoorMap(
            buildings = buildings, water = emptyList(), green = emptyList(), sport = emptyList(),
            paving = emptyList(), roads = emptyList(), labels = emptyList(),
            bounds = MapBounds(-100f, -700f, 600f, 400f),
        )
    }

    @Test fun expertApartmentRegionUsesNamesAndExcludesStudentLivingAreas() {
        val outdoor = campus()
        val region = expertApartmentRegion(outdoor)
        assertEquals(setOf(1, 2, 5), region.buildingIds)
        assertEquals(3, region.buildingCount)
        // 春兰苑/秋菊苑 + 片区内编号住宅楼的真实多边形并集；生活一区、学生公寓、校门均不计入。
        assertEquals(220f, region.bounds.minX, 0.01f)
        assertEquals(-600f, region.bounds.minY, 0.01f)
        assertEquals(420f, region.bounds.maxX, 0.01f)
        assertEquals(-155f, region.bounds.maxY, 0.01f)
    }

    @Test fun defaultFramingKeepsCoreAndReducesDeepSouthResidentialTail() {
        val outdoor = campus()
        val region = expertApartmentRegion(outdoor)
        val framing = defaultCampusFramingBounds(outdoor, region)
        // 图书馆/学生生活区在默认取景内；最南端秋菊苑被移出初始框，但仍可用完整范围缩小查看。
        assertTrue(framing.maxY >= 240f)
        assertTrue(framing.minY > -420f)
        assertTrue(framing.intersects(MapBounds(50f, 50f, 70f, 75f)))
        assertFalse(framing.intersects(MapBounds(220f, -600f, 240f, -575f)))
    }

    @Test fun residentialLodOnlyAppliesToBroadOverviewAndCanBeOverriddenByFocus() {
        val bounds = MapBounds(200f, -600f, 442f, -140f)
        val overview = MapCamera(100f, 200f, 0.5f)
        assertTrue(residentialLodActive(overview, 1080f, 2400f, bounds))
        assertFalse(residentialLodActive(overview, 1080f, 2400f, bounds, forceDetail = true))
        // 主动放大到片区局部（视口世界宽度 <= 片区宽度 * 1.15）后恢复完整精度。
        val local = MapCamera(320f, -380f, 5f)
        assertFalse(residentialLodActive(local, 1080f, 2400f, bounds))
        // 视口不覆盖片区时不启用片区 LOD。
        val away = MapCamera(-2500f, 600f, 0.5f)
        assertFalse(residentialLodActive(away, 1080f, 2400f, bounds))
    }

    @Test fun onlyTilesWhollyInsideResidentialRegionAreDowngraded() {
        val region = MapBounds(200f, -700f, 442f, -140f)
        assertTrue(isObliqueTileWhollyResidential(MapBounds(210f, -690f, 300f, -600f), region))
        assertFalse(isObliqueTileWhollyResidential(MapBounds(190f, -690f, 300f, -600f), region))
        assertFalse(isObliqueTileWhollyResidential(MapBounds(410f, -200f, 500f, -120f), region))
        assertFalse(isObliqueTileWhollyResidential(MapBounds(0f, 0f, 100f, 100f), region))
    }
}
