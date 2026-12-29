package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.Academic
import cn.nynu.campusdemo.feature.home.CampusDirectory
import cn.nynu.campusdemo.feature.home.Climate
import cn.nynu.campusdemo.feature.home.Tile
import cn.nynu.campusdemo.feature.home.campusQuickIds

class CampusDirectoryTest {
    private val pages = mutableListOf<Academic>()
    private val tiles = mutableListOf<Tile>()
    private var learning = 0
    private var maps = 0
    private val directory = CampusDirectory({ pages += it }, { tiles += it }, { learning++ }) { maps++ }

    @Test fun shortcutsReuseTheirDirectoryEntries() {
        assertEquals(listOf("空教室", "成绩查询", "图书馆", "洗衣机"), directory.shortcuts.map { it.title })
        val persisted = campusQuickIds(null, directory.byId.keys, directory.defaultIds)
        persisted.forEach { id ->
            val entry = directory.byId.getValue(id)
            assertSame(directory.all.single { it.id == id }, entry)
            entry.open()
        }
        assertEquals(listOf(Academic.Rooms, Academic.Grades), pages)
        assertEquals(listOf(Tile.Library, Tile.Laundry), tiles)
        assertEquals(0, learning)
    }

    @Test fun groupedDirectoryKeepsEveryRouteAndMimiUsesItsOwnCard() {
        assertEquals(14, directory.all.size)
        assertEquals(14, directory.byId.size)
        directory.studies.forEach { it.open() }
        assertEquals(listOf(Academic.Grades, Academic.Rooms, Academic.Plan), pages)
        assertEquals(listOf(Tile.Agenda, Tile.Library), tiles)
        assertEquals(1, learning)
        directory.campus.forEach { it.open() }
        assertEquals(Academic.Trace, pages.last())
        assertEquals(Academic.entries.toSet(), pages.toSet())
        assertEquals(4, pages.size)
        assertEquals(listOf(Tile.Agenda, Tile.Library, Tile.Power, Tile.Water, Tile.Laundry,
            Tile.Climate, Tile.Dryer), tiles)
        directory.mimi.open()
        assertEquals(Tile.Cats, tiles.last())
        assertSame(directory.map, directory.byId.getValue("campus_map"))
        directory.map.open()
        assertEquals(1, maps)
        // 校园地图只进“可添加”，不改新用户默认四项，也不占下方网格
        assertEquals(listOf("rooms", "grades", "library", "laundry"), directory.defaultIds)
        assertEquals(false, directory.campus.any { it.id == "campus_map" })
        assertEquals(false, directory.studies.any { it.id == "campus_map" })
    }

    @Test fun customizedShortcutsDispatchThroughTheSameRouteObjects() {
        val ids = campusQuickIds("trace,climate,water,mimi", directory.byId.keys, directory.defaultIds)
        assertEquals(listOf("trace", "climate", "water", "mimi"), ids)
        ids.forEach { directory.byId.getValue(it).open() }
        assertEquals(listOf(Academic.Trace), pages)
        assertEquals(listOf(Tile.Climate, Tile.Water, Tile.Cats), tiles)
        assertSame(directory.mimi, directory.byId.getValue("mimi"))
    }
}
