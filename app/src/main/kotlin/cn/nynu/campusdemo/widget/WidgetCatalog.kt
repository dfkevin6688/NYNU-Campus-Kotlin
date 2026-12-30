package cn.nynu.campusdemo

import android.content.Context
import android.content.ComponentName
import android.appwidget.AppWidgetManager
import cn.nynu.campusdemo.feature.home.CampusDirectory
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.widget.CampusShortcut

internal enum class Panel(val key: String, val provider: Class<out CampusWidget>, val title: String,
                         val sizes: String, val detail: String, val route: CampusShortcut, val preview: Int) {
    Mini("mini", CampusWidget.Mini::class.java, "下一节课", "2×2",
        "课程、时间和教室", CampusShortcut.GRID, R.drawable.preview_mini),
    Next("today", CampusWidget.Next::class.java, "今日课程", "4×1 / 4×2",
        "当前或下一节课，拉高可看后续安排", CampusShortcut.GRID, R.drawable.preview_next),
    Week("week", CampusWidget.Week::class.java, "本周课表", "4×4 / 4×5",
        "工作日课表，突出今天与正在上的课", CampusShortcut.GRID, R.drawable.preview_week),
    Homework("homework", CampusWidget.Homework::class.java, "学习待办", "2×1 / 2×2 / 4×2",
        "未交数量、今日截止与最近两项作业", CampusShortcut.TASKS, R.drawable.preview_homework),
    Power("power", CampusWidget.Power::class.java, "宿舍电量", "2×1 / 2×2 / 4×2",
        "余电、预计天数和近七天余额趋势", CampusShortcut.POWER, R.drawable.preview_power),
    Water("water", CampusWidget.Water::class.java, "今日饮水", "2×1 / 2×2",
        "接水量与消费，轻触进入接水页", CampusShortcut.WATER, R.drawable.preview_water),
    Laundry("laundry", CampusWidget.Laundry::class.java, "常用洗衣机", "2×1 / 2×2",
        "常用收藏的最近查询与预计结束时间", CampusShortcut.WASH, R.drawable.preview_laundry),
    Quick("quick", CampusWidget.Quick::class.java, "校园快捷服务", "2×2 / 4×1",
        "选择四个常用入口", CampusShortcut.HOME, R.drawable.preview_quick),
    Scenic("scenic", CampusWidget.Scenic::class.java, "校园风景课程", "4×2",
        "跟随首页或固定一处校园风景", CampusShortcut.GRID, R.drawable.preview_scenic);

    fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, provider))
}

internal val widgetLinks = linkedMapOf(
    CampusShortcut.GRID to "agenda", CampusShortcut.TASKS to "learning",
    CampusShortcut.LIBRARY to "library", CampusShortcut.WATER to "water",
    CampusShortcut.POWER to "power", CampusShortcut.WASH to "laundry",
    CampusShortcut.GRADES to "grades", CampusShortcut.ROOMS to "rooms",
    CampusShortcut.CATS to "mimi", CampusShortcut.MAP to "campus_map",
    CampusShortcut.CLIMATE to "climate", CampusShortcut.DRYER to "dryer"
)
internal val widgetDirectory by lazy { CampusDirectory({}, {}, {}).byId }
internal val CampusShortcut.linkTitle get() = when (this) {
    CampusShortcut.GRID -> "课表"
    CampusShortcut.TASKS -> "待办"
    CampusShortcut.WATER -> "接水"
    CampusShortcut.GRADES -> "成绩"
    else -> widgetDirectory.getValue(widgetLinks.getValue(this)).title
}

internal data class WidgetSettings(val scene: Scene? = null, val privateMode: Boolean = false,
                                   val links: List<CampusShortcut> = widgetLinks.keys.take(4)) {
    fun encode() = listOf(scene?.name.orEmpty(), privateMode, links.joinToString(",") { it.page }).joinToString("|")
    companion object {
        fun decode(raw: String?): WidgetSettings {
            val parts = raw.orEmpty().split('|')
            val links = parts.getOrNull(2)?.split(',')?.mapNotNull { page ->
                widgetLinks.keys.find { it.page == page }
            }?.distinct()?.takeIf { it.size == 4 }
            return WidgetSettings(Scene.entries.find { it.name == parts.first() },
                parts.getOrNull(1) == "true", links ?: widgetLinks.keys.take(4))
        }
    }
}

internal fun Context.widgetPrefs() = getSharedPreferences("campus_widget", 0)
internal fun Context.settingsFor(id: Int) = WidgetSettings.decode(widgetPrefs().getString("panel.$id", null))
