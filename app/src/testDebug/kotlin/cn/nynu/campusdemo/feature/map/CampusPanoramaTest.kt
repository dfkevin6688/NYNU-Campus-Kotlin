package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2.5：官方在线全景/航拍场景解析、白名单链接、入口约束与地图点位命中。 */
class CampusPanoramaTest {
    private val sample = """
        {"schema":1,"kind":"nynu-campus-panorama","scenes":[
          {"id":"82329837","kind":"ground","name":"张衡教学楼","aliases":["张衡楼前"],"location":"张衡教学楼","x":-440.0,"y":278.0,"available":true,"order":0,"url":"https://evil.example/x"},
          {"id":"82256678","kind":"ground","name":"博睿教学楼前","x":659.0,"y":170.0,"available":false,"reason":"官方作品未配置","order":1},
          {"id":"82256677","kind":"ground","name":"艺术楼外","aliases":["艺术楼前"],"location":"艺术楼外","x":178.0,"y":560.0,"available":true,"order":2},
          {"id":"81177637","kind":"aerial","name":"博睿教学楼","location":"","x":648.0,"y":242.0,"available":true,"order":3},
          {"id":"81177631","kind":"aerial","name":"西区图书馆","x":-567.0,"y":240.0,"available":true,"order":4},
          {"id":"bad","kind":"ground","name":"坏 ID","x":1.0,"y":2.0,"available":true},
          {"id":"81177999","kind":"street","name":"未知类型","x":1.0,"y":2.0,"available":true},
          {"id":"81177888","kind":"ground","name":"坐标异常","x":99999.0,"y":2.0,"available":true}
        ],"buildingLinks":[
          {"buildingId":5573,"sceneId":"82329837","kind":"ground"},
          {"buildingId":5564,"sceneId":"81177637","kind":"aerial"},
          {"buildingId":5564,"sceneId":"81177631","kind":"aerial"},
          {"buildingId":5573,"sceneId":"82256678"},
          {"buildingId":5564,"sceneId":"81177637"},
          {"buildingId":0,"sceneId":"81177637"}
        ]}
    """.trimIndent()

    @Test fun parserKeepsOnlyValidAvailableScenesAndSafeBuildingLinks() {
        val cat = PanoramaParser.parse(sample)
        assertEquals(5, cat.scenes.size)
        assertEquals(2, cat.groundScenes.size)
        assertEquals(2, cat.aerialScenes.size)
        assertNull(cat.sceneById("82256678"))
        assertNull(cat.sceneById("bad"))
        assertEquals("82329837", cat.sceneForBuilding(5573)?.id)
        // 同一楼栋多个链接只取第一条；不可用场景不建立链接；重复/非法楼栋跳过
        assertEquals("81177637", cat.sceneForBuilding(5564)?.id)
        assertNull(cat.sceneForBuilding(9999))
        val zhang = cat.sceneById("82329837")!!
        assertEquals("张衡教学楼", zhang.displayName)
        assertEquals(listOf("张衡楼前"), zhang.aliases)
        assertTrue(zhang.searchableText.contains("张衡楼前"))
        // 未知/损坏数据不抛异常，返回空目录
        assertTrue(PanoramaParser.parse("not json").isEmpty)
        assertTrue(PanoramaParser.parse("""{"schema":2,"kind":"nynu-campus-panorama","scenes":[]}""").isEmpty)
        assertTrue(PanoramaParser.parse("""{"schema":1,"kind":"other","scenes":[]}""").isEmpty)
        // 合成样例包没有 panorama.json -> 空目录 -> 界面不显示入口
        assertTrue(PanoramaCatalog().isEmpty)
    }

    @Test fun visibleScenesFollowLayerTogglesAndOfficialUrlAllowlist() {
        val cat = PanoramaParser.parse(sample)
        assertEquals(2, cat.visible(showGround = true, showAerial = false).size)
        assertEquals(2, cat.visible(showGround = false, showAerial = true).size)
        assertEquals(4, cat.visible(showGround = true, showAerial = true).size)
        assertTrue(cat.visible(false, false).isEmpty())
        assertTrue(cat.visible(true, true).all { it.available })

        assertEquals("https://www.720yun.com/t/a4vkz77m5fl?scene_id=82329837", officialPanoramaUrl("82329837"))
        assertEquals("https://www.720yun.com/t/a4vkz77m5fl?scene_id=81177633", officialPanoramaUrl(" 81177633 "))
        assertNull(officialPanoramaUrl(""))
        assertNull(officialPanoramaUrl(null))
        assertNull(officialPanoramaUrl("https://evil.example"))
        assertNull(officialPanoramaUrl("81177633&next=https://evil"))
        assertNull(officialPanoramaUrl("81177633\"</script>"))
        assertNull(officialPanoramaUrl("123"))
        // 主框架白名单：只认 720yun.com 及子域（大小写/末尾点归一），拒绝相似域
        assertTrue(CampusPanoramaActivity.isOfficialPanoramaHost("720yun.com"))
        assertTrue(CampusPanoramaActivity.isOfficialPanoramaHost("www.720yun.com"))
        assertTrue(CampusPanoramaActivity.isOfficialPanoramaHost("VR.720YUN.COM."))
        assertFalse(CampusPanoramaActivity.isOfficialPanoramaHost("evil720yun.com"))
        assertFalse(CampusPanoramaActivity.isOfficialPanoramaHost("720yun.com.evil.example"))
        assertFalse(CampusPanoramaActivity.isOfficialPanoramaHost(null))
    }

    @Test fun panoramaMarkerTapOnlyHitsShownScenesAndProjectsWithoutRoofLift() {
        val georef = ObliqueGeoref(
            offsetLon = 112.480324517, offsetLat = 32.973144578,
            a = 7.4239892e-6, b = 8.5685302e-6, c = -3.952226e-6, d = 3.4845254e-6,
            rasterOriginX = 1.2521417e7, rasterOriginY = 3.8916838e6,
        )
        val ground = PanoramaScene(id = "1", kind = PanoramaKind.GROUND, name = "地面点", x = 10f, y = 20f, order = 0)
        val aerial = PanoramaScene(id = "2", kind = PanoramaKind.AERIAL, name = "航拍点", x = 120f, y = 20f, order = 1)
        val dead = PanoramaScene(id = "3", kind = PanoramaKind.GROUND, name = "未配置", x = 10f, y = 20f, available = false)
        val cam = MapCamera(cx = 60f, cy = 20f, scale = 2f)
        val w = 600f
        val h = 800f
        val pGround = panoramaScreenPosition(ground, false, georef, cam, w, h)
        // 矢量：屏幕中心 (w/2,h/2) + (x-cx)*scale；地面点 y 不做任何屋顶抬升
        assertEquals(300f + (10f - 60f) * 2f, pGround.x, 0.01f)
        assertEquals(400f - (20f - 20f) * 2f, pGround.y, 0.01f)
        val dp = 1f
        val plan = planPanoramaMarkers(listOf(ground, aerial), selectedId = "", rasterMode = false, georef = georef, cam = cam, w = w, h = h, dp = dp)
        assertEquals(2, plan.size)
        val hit = panoramaSceneAtTap(plan, pGround + Offset(3f, 2f))
        assertEquals("1", hit?.id)
        assertNull(panoramaSceneAtTap(plan, Offset(300f, 700f)))
        // 不可用场景不参与规划与命中
        assertTrue(planPanoramaMarkers(listOf(dead), selectedId = "", rasterMode = false, georef = georef, cam = cam, w = w, h = h, dp = dp).isEmpty())
        // 最近优先：两点相近时取离触点更近的一个
        val near = ground.copy(id = "4", x = 14f)
        val nearPlan = planPanoramaMarkers(listOf(ground, near), selectedId = "", rasterMode = false, georef = georef, cam = cam, w = w, h = h, dp = dp)
        assertEquals(1, nearPlan.size) // 密集重叠只画一个，不画重复图标
        val selPlan = planPanoramaMarkers(listOf(ground, near), selectedId = "4", rasterMode = false, georef = georef, cam = cam, w = w, h = h, dp = dp)
        assertEquals(1, selPlan.size) // 选中项始终绘制且优先占位，重叠的普通点不画
        assertTrue(selPlan[0].selected)
        assertEquals("4", panoramaSceneAtTap(selPlan, panoramaScreenPosition(near, false, georef, cam, w, h))?.id)
        // 实景栅格：经 georef 仿射到栅格米制（与定位同链路），不抬升屋顶
        val pRaster = panoramaScreenPosition(ground, true, georef, cam, w, h)
        val raster = georef.toRasterMeters(10f, 20f)
        assertEquals(300f + (raster[0] - 60f) * 2f, pRaster.x, 0.01f)
        assertNotNull(ground)
    }
}
