package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
