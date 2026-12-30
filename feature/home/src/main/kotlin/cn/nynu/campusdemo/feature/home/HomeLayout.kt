package cn.nynu.campusdemo.feature.home

enum class Tile(val label: String) {
    Agenda("今日安排"),
    Power("宿舍电量"),
    Laundry("常用洗衣机"),
    Water("喝水"),
    Grades("成绩"),
    Cats("咪咪"),
    More("更多"),
    Tasks("学习待办"),
    Library("图书馆"),
    Climate("格力空调"),
    Dryer("吹风机")
}

enum class Scene(val label: String) {
    Lake("西子湖"),
    Hall("逸夫教学楼"),
    Library("西区图书馆"),
    Gate("南师校门"),
    Yangzi("阳子湖"),
    Sakura("樱花大道"),
    Motto("校训石广场"),
    Arts("艺术楼"),
    ZhangHeng("张衡教学楼"),
    Dining("西区餐厅"),
    Snow("西子湖初雪"),
    Sunset("图书馆晚霞");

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

    companion object {
        fun restore(name: String?) = entries.find { it.name == name } ?: Lake
    }
}

data class HomeItem(val tile: Tile, val width: Int, val height: Int)
data class Desktop(val scene: Scene = Scene.Lake, val items: List<HomeItem> = HomeLayout.defaults)

object HomeLayout {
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
