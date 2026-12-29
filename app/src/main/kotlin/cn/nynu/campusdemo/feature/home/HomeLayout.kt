package cn.nynu.campusdemo.feature.home
import cn.nynu.campusdemo.R

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.campusPrefs

internal enum class Tile(val label: String, val path: String) {
    Agenda("今日安排", Glyph.grid),
    Power("宿舍电量", Glyph.bolt),
    Laundry("常用洗衣机", Glyph.washer),
    Water("喝水", Glyph.drop),
    Grades("成绩", Glyph.chart),
    Cats("咪咪", Glyph.cats),
    More("更多", Glyph.more),
    Tasks("学习待办", Glyph.tasks),
    Library("图书馆", Glyph.book),
    Climate("格力空调", Glyph.more),
    Dryer("吹风机", Glyph.bolt)
}

internal enum class Scene(val label: String, private val dayArt: Int, private val nightArt: Int) {
    Lake("西子湖", R.drawable.xizi_lake, R.drawable.xizi_lake_night),
    Hall("逸夫教学楼", R.drawable.yifu_hall, R.drawable.yifu_hall_night),
    Library("西区图书馆", R.drawable.west_library, R.drawable.west_library_night),
    Gate("南师校门", R.drawable.south_gate, R.drawable.south_gate_night),
    Yangzi("阳子湖", R.drawable.yangzi, R.drawable.yangzi_night),
    Sakura("樱花大道", R.drawable.sakura, R.drawable.sakura_night),
    Motto("校训石广场", R.drawable.motto_stone, R.drawable.motto_stone_night),
    Arts("艺术楼", R.drawable.arts_hall, R.drawable.arts_hall_night),
    ZhangHeng("张衡教学楼", R.drawable.zhang_heng, R.drawable.zhang_heng_night),
    Dining("西区餐厅", R.drawable.west_dining, R.drawable.west_dining_night),
    Snow("西子湖初雪", R.drawable.lake_snow, R.drawable.lake_snow_night),
    Sunset("图书馆晚霞", R.drawable.library_sunset, R.drawable.library_sunset_night);

    val shortLabel get() = when (this) {
        Lake -> label
        Hall -> "逸夫楼"
        Library -> "图书馆"
        Gate -> "校门"
        Yangzi -> label
        Sakura -> "樱花道"
        Motto -> "校训石"
        Arts -> label
        ZhangHeng -> "张衡楼"
        Dining -> "餐厅"
        Snow -> "初雪"
        Sunset -> "晚霞"
    }

    fun art(dark: Boolean) = if (dark) nightArt else dayArt

    companion object {
        fun restore(name: String?) = entries.find { it.name == name } ?: Lake
    }
}

internal data class HomeItem(val tile: Tile, val width: Int, val height: Int)
internal data class Desktop(val scene: Scene = Scene.Lake, val items: List<HomeItem> = HomeLayout.defaults)

internal object HomeLayout {
    fun choices(tile: Tile): List<HomeItem> {
        val sizes = when (tile) {
            Tile.Agenda -> listOf(4 to 2, 4 to 1, 2 to 2, 4 to 3)
            Tile.Water -> listOf(1 to 1, 2 to 1, 2 to 2)
            Tile.Power, Tile.Tasks -> listOf(2 to 2, 2 to 1, 1 to 1, 4 to 2)
            Tile.Laundry -> listOf(2 to 2, 2 to 1, 1 to 1)
            else -> listOf(1 to 1, 2 to 1)
        }
        return sizes.map { (w, h) -> HomeItem(tile, w, h) }
    }
    // 新安装默认布局（4 行）：今日安排 4x1；左上 宿舍电量 2x2，右上 咪咪/图书馆 1x1；
    // 右下 今日接水 2x2，左下 洗衣机/成绩 1x1。
    val defaults = listOf(
        HomeItem(Tile.Agenda, 4, 1),
        HomeItem(Tile.Power, 2, 2),
        HomeItem(Tile.Cats, 1, 1),
        HomeItem(Tile.Library, 1, 1),
        HomeItem(Tile.Water, 2, 2),
        HomeItem(Tile.Laundry, 1, 1),
        HomeItem(Tile.Grades, 1, 1),
    )

    fun swap(items: List<HomeItem>, from: Int, to: Int): List<HomeItem> {
        if (from !in items.indices || to !in items.indices || from == to) return items
        return items.toMutableList().apply { this[from] = items[to]; this[to] = items[from] }
    }

    fun move(items: List<HomeItem>, from: Int, to: Int): List<HomeItem> {
        if (from !in items.indices || to !in items.indices || from == to) return items
        return items.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun encode(items: List<HomeItem>) = items.joinToString(",", prefix = "v1/") {
        it.tile.name + ":" + it.width + "x" + it.height
    }

    fun decode(raw: String?): List<HomeItem> {
        if (raw == "v1/") return emptyList()
        if (raw == null || !raw.startsWith("v1/") || raw.length > 512) return defaults
        val valid = Tile.entries.flatMap(::choices).associateBy { encode(listOf(it)).removePrefix("v1/") }
        val items = raw.drop(3).split(',').map { valid[it] ?: return defaults }
        return if (items.distinctBy { it.tile }.size == items.size) items else defaults
    }

    data class Slot(val column: Int, val row: Int)

    // Advance in reading order. A tall item keeps its columns occupied on the next row.
    fun slots(items: List<HomeItem>): List<Slot> {
        val freeAt = IntArray(4)
        var cursor = 0
        return items.map { item ->
            require(item.width in 1..4 && item.height in 1..3)
            while (cursor % 4 + item.width > 4 ||
                (cursor % 4 until cursor % 4 + item.width).any { freeAt[it] > cursor / 4 }) cursor++
            val slot = Slot(cursor % 4, cursor / 4)
            repeat(item.width) { freeAt[slot.column + it] = slot.row + item.height }
            cursor += item.width
            slot
        }
    }

    fun rows(items: List<HomeItem>): List<List<HomeItem>> =
        items.zip(slots(items)).groupBy({ it.second.row }, { it.first }).values.toList()

    /** 随机首页背景：从全部校园风景里挑一张，且不与当前背景重复。 */
    fun randomScene(previous: Scene, random: kotlin.random.Random = kotlin.random.Random.Default): Scene {
        val pool = Scene.entries.filter { it != previous }
        return if (pool.isEmpty()) previous else pool.random(random)
    }
}

internal class HomePreferences(private val context: Context) {
    private val sceneKey = stringPreferencesKey("home_scene")
    private val layoutKey = stringPreferencesKey("home_layout")
    private val randomKey = booleanPreferencesKey("home_random_scene")

    private fun decode(pref: Preferences): Desktop =
        Desktop(Scene.restore(pref[sceneKey]), HomeLayout.decode(pref[layoutKey]))

    val desktop = context.campusPrefs.data.map(::decode)
        .catch { if (it is IOException) emit(Desktop()) else throw it }

    /** 是否开启「每次打开随机首页背景」。 */
    val randomEnabled = context.campusPrefs.data.map { it[randomKey] ?: false }
        .catch { if (it is IOException) emit(false) else throw it }

    /** Startup read of the same DataStore that already supplies [ScheduleStore.isWeekly]. */
    suspend fun load(): Desktop = try {
        val pref = context.campusPrefs.data.first()
        val saved = decode(pref)
        if (pref[randomKey] == true) {
            // 每次启动 App 换一张新的随机校园风景，并写回当前背景，首页/编辑器/关闭后保持一致。
            val next = saved.copy(scene = HomeLayout.randomScene(saved.scene))
            runCatching { context.campusPrefs.edit { it[sceneKey] = next.scene.name } }
            next
        } else saved
    } catch (e: IOException) {
        Desktop()
    }

    suspend fun save(value: Desktop) {
        context.campusPrefs.edit {
            it[sceneKey] = value.scene.name
            it[layoutKey] = HomeLayout.encode(value.items)
        }
    }

    /** 开启时立即换一张随机背景；关闭后保留当前这张，可在首页自定义里重新选择。 */
    suspend fun setRandomScene(enabled: Boolean) {
        context.campusPrefs.edit { pref ->
            pref[randomKey] = enabled
            if (enabled) pref[sceneKey] = HomeLayout.randomScene(Scene.restore(pref[sceneKey])).name
        }
    }
}
