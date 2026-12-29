package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.home.Climate
import cn.nynu.campusdemo.feature.home.HomeItem
import cn.nynu.campusdemo.feature.home.HomeLayout
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.feature.home.Tile

class HomeLayoutTest {
    @Test
    fun dropSwapsOnlyTheTwoCardsAndPersistsSizes() {
        val before = HomeLayout.defaults
        val after = HomeLayout.swap(before, 1, 4)
        assertEquals(before[4], after[1])
        assertEquals(before[1], after[4])
        assertEquals(before[2], after[2])
        assertEquals(after, HomeLayout.decode(HomeLayout.encode(after)))
        assertEquals(before, HomeLayout.swap(after, 4, 1))
        assertEquals(before, HomeLayout.swap(before, 1, -1))
    }


    @Test
    fun newTilesPersistWithoutChangingSavedV1Layouts() {
        val original = "v1/Water:1x1,Agenda:4x2"
        val layout = HomeLayout.decode(original)
        assertEquals(original, HomeLayout.encode(layout))
        val expanded = layout + listOf(Tile.Tasks, Tile.Library, Tile.Climate, Tile.Dryer)
            .map { HomeLayout.choices(it).first() }
        assertEquals(expanded, HomeLayout.decode(HomeLayout.encode(expanded)))
        assertTrue(HomeLayout.rows(expanded).all { row -> row.sumOf { it.width } <= 4 })
        assertTrue(HomeLayout.choices(Tile.Water).contains(HomeItem(Tile.Water, 2, 2)))
    }

    @Test
    fun defaults_haveExpectedOrderAndSizes() {
        val d = HomeLayout.defaults
        assertEquals(7, d.size)
        assertEquals(Tile.Agenda, d[0].tile)
        assertEquals(4, d[0].width)
        assertEquals(1, d[0].height)

        assertEquals(Tile.Power, d[1].tile)
        assertEquals(2, d[1].width)
        assertEquals(2, d[1].height)

        assertEquals(Tile.Cats, d[2].tile)
        assertEquals(1, d[2].width)
        assertEquals(1, d[2].height)

        assertEquals(Tile.Library, d[3].tile)
        assertEquals(1, d[3].width)
        assertEquals(1, d[3].height)

        assertEquals(Tile.Water, d[4].tile)
        assertEquals(2, d[4].width)
        assertEquals(2, d[4].height)

        assertEquals(Tile.Laundry, d[5].tile)
        assertEquals(1, d[5].width)
        assertEquals(1, d[5].height)

        assertEquals(Tile.Grades, d[6].tile)
        assertEquals(1, d[6].width)
        assertEquals(1, d[6].height)
    }

    @Test
    fun randomScene_neverRepeatsCurrentAndCoversAllScenes() {
        val seen = HashSet<Scene>()
        for (previous in Scene.entries) for (seed in 0..40) {
            val next = HomeLayout.randomScene(previous, kotlin.random.Random(seed))
            assertTrue(next != previous)
            seen += next
        }
        assertEquals(Scene.entries.toSet(), seen)
    }

    @Test
    fun decodeNull_returnsDefaults() {
        assertEquals(HomeLayout.defaults, HomeLayout.decode(null))
    }

    @Test
    fun decodeGarbage_returnsDefaults() {
        assertEquals(HomeLayout.defaults, HomeLayout.decode(""))
        assertEquals(HomeLayout.defaults, HomeLayout.decode("not a valid layout"))
        assertEquals(HomeLayout.defaults, HomeLayout.decode("Agenda:4x2|Bogus:1x1"))
        assertEquals(HomeLayout.defaults, HomeLayout.decode("{{{{"))
    }

    @Test
    fun encodeDecode_roundTrip_defaults() {
        val raw = HomeLayout.encode(HomeLayout.defaults)
        assertEquals(HomeLayout.defaults, HomeLayout.decode(raw))
    }

    @Test
    fun encodeDecode_roundTrip_emptyList() {
        val empty = emptyList<HomeItem>()
        val raw = HomeLayout.encode(empty)
        assertEquals(empty, HomeLayout.decode(raw))
    }

    @Test
    fun encodeDecode_roundTrip_reordered() {
        val reordered = HomeLayout.defaults.reversed()
        val raw = HomeLayout.encode(reordered)
        assertEquals(reordered, HomeLayout.decode(raw))
    }

    @Test
    fun encodeDecode_roundTrip_afterMove() {
        val moved = HomeLayout.move(HomeLayout.defaults, 0, 3)
        val raw = HomeLayout.encode(moved)
        assertEquals(moved, HomeLayout.decode(raw))
    }

    @Test
    fun encodeDecode_roundTrip_customItems() {
        val custom = listOf(
            HomeItem(Tile.More, 2, 1),
            HomeItem(Tile.Agenda, 4, 1)
        )
        val raw = HomeLayout.encode(custom)
        assertEquals(custom, HomeLayout.decode(raw))
    }

    @Test
    fun encodeDecode_roundTrip_singleItem() {
        val single = listOf(HomeItem(Tile.Cats, 1, 1))
        assertEquals(single, HomeLayout.decode(HomeLayout.encode(single)))
    }

    @Test
    fun move_movesForward() {
        val items = HomeLayout.defaults
        val moved = HomeLayout.move(items, 0, 2)
        assertEquals(items.size, moved.size)
        assertEquals(items[1], moved[0])
        assertEquals(items[2], moved[1])
        assertEquals(items[0], moved[2])
        // unchanged tail
        for (i in 3 until items.size) {
            assertEquals(items[i], moved[i])
        }
    }

    @Test
    fun move_movesBackward() {
        val items = HomeLayout.defaults
        val moved = HomeLayout.move(items, 3, 1)
        assertEquals(items.size, moved.size)
        assertEquals(items[0], moved[0])
        assertEquals(items[3], moved[1])
        assertEquals(items[1], moved[2])
        assertEquals(items[2], moved[3])
        for (i in 4 until items.size) {
            assertEquals(items[i], moved[i])
        }
    }

    @Test
    fun move_sameIndex_returnsSameOrder() {
        val items = HomeLayout.defaults
        assertEquals(items, HomeLayout.move(items, 2, 2))
    }

    @Test
    fun move_fromOutOfBounds_returnsOriginal() {
        val items = HomeLayout.defaults
        assertEquals(items, HomeLayout.move(items, -1, 0))
        assertEquals(items, HomeLayout.move(items, items.size, 0))
        assertEquals(items, HomeLayout.move(items, items.size + 5, 2))
    }

    @Test
    fun move_toOutOfBounds_returnsOriginal() {
        val items = HomeLayout.defaults
        assertEquals(items, HomeLayout.move(items, 0, -1))
        assertEquals(items, HomeLayout.move(items, 0, items.size))
        assertEquals(items, HomeLayout.move(items, 0, items.size + 5))
    }

    @Test
    fun move_emptyList_returnsEmpty() {
        val empty = emptyList<HomeItem>()
        assertEquals(empty, HomeLayout.move(empty, 0, 0))
        assertEquals(empty, HomeLayout.move(empty, -1, 10))
    }

    @Test
    fun move_singleElement_noop() {
        val single = listOf(HomeItem(Tile.Water, 1, 1))
        assertEquals(single, HomeLayout.move(single, 0, 0))
        assertEquals(single, HomeLayout.move(single, 1, 0))
        assertEquals(single, HomeLayout.move(single, 0, 1))
    }

    @Test
    fun move_doesNotMutateOriginalList() {
        val items = HomeLayout.defaults
        val snapshot = items.toList()
        HomeLayout.move(items, 0, 5)
        assertEquals(snapshot, items)
    }

    @Test
    fun encode_isNotEmptyForNonEmptyList() {
        val raw = HomeLayout.encode(HomeLayout.defaults)
        assertTrue(raw.isNotEmpty())
        assertEquals(HomeLayout.defaults, HomeLayout.decode(raw))
    }
}
