package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.home.Desktop
import cn.nynu.campusdemo.feature.home.HomeItem
import cn.nynu.campusdemo.feature.home.HomeLayout
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.feature.home.Tile
import cn.nynu.campusdemo.feature.home.homeArtReserve
import cn.nynu.campusdemo.feature.home.maxHomeArtReserve

class HomeSceneTest {
    @Test fun persistedSceneNamesStayCompatible() {
        assertEquals(Scene.Lake, Scene.restore("Lake"))
        assertEquals(Scene.Hall, Scene.restore("Hall"))
        assertEquals(Scene.Library, Scene.restore("Library"))
    }

    @Test fun missingOrUnknownSceneUsesTheDefault() {
        assertEquals(Scene.Lake, Desktop().scene)
        assertEquals(Scene.Lake, Scene.restore(null))
        assertEquals(Scene.Lake, Scene.restore("unknown"))
    }

    @Test fun sceneChoiceKeepsCustomOrderAndSizes() {
        val items = listOf(HomeItem(Tile.Laundry, 2, 1), HomeItem(Tile.Power, 2, 1))
        val saved = Desktop(items = items).copy(scene = Scene.Library)
        val restored = Desktop(Scene.restore(saved.scene.name), HomeLayout.decode(HomeLayout.encode(saved.items)))
        assertEquals(Desktop(Scene.Library, items), restored)
    }

    @Test fun scaledTextFollowsTheActualSkylineWithoutChangingTheDefaultCover() {
        for (scene in Scene.entries) {
            assertEquals(.58f, scene.homeArtReserve(203f / 390, isTitle = true), .001f)
            val subtitleReserve = scene.homeArtReserve(139f / 390, isTitle = false)
            // The three originally accepted covers share this clear zone; newer artwork has
            // different roofs. All scenes must keep within the available art and scale smoothly.
            if (scene in setOf(Scene.Lake, Scene.Hall, Scene.Library)) assertEquals(.43f, subtitleReserve, .001f)
            else assertTrue(subtitleReserve in .43f.. .70f)
            for (title in listOf(true, false)) {
                val samples = (0..390).map { scene.homeArtReserve(it / 390f, title) }
                // A one-pixel increase must not switch the whole page to another layout.
                assertTrue(samples.zipWithNext().all { (a, b) -> b >= a && (b - a) * 390 < 5f })
                assertEquals(.78f, samples.last(), .001f)
            }
        }
        val narrowTime = 151f / 320
        assertTrue(Scene.Library.homeArtReserve(narrowTime, false) > Scene.Lake.homeArtReserve(narrowTime, false))
    }

    @Test fun layoutReserveIsSharedAcrossScenesSoBottomCardsDoNotFloat() {
        // 布局高度统一取所有背景的最大屋顶留白：同一行文字下，任何背景的卡片起始位置一致，
        // 不会因矮屋顶背景（图书馆/西子湖等）留白偏小而把底部卡片整体上移。
        for (title in listOf(true, false)) {
            for (step in 0..390) {
                val right = step / 390f
                val shared = maxHomeArtReserve(right, title)
                for (scene in Scene.entries) {
                    assertTrue(scene.homeArtReserve(right, title) <= shared + 1e-4f)
                }
                assertEquals(Scene.entries.maxOf { it.homeArtReserve(right, title) }, shared, 1e-4f)
            }
        }
        // 截图同款文案：地点行右侧占比约 0.44 时，图书馆自身只需 0.562，统一后取樱花大道/最大 0.627。
        assertEquals(.562f, Scene.Library.homeArtReserve(.44f, isTitle = false), .002f)
        assertEquals(.627f, maxHomeArtReserve(.44f, isTitle = false), .002f)
    }
}
