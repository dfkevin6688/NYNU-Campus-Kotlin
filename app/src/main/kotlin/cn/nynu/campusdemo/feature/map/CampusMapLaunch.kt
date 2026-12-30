package cn.nynu.campusdemo.feature.map

import android.app.Activity
import android.content.Context
import android.content.Intent
import cn.nynu.campusdemo.feature.map.CampusMapActivity
import cn.nynu.campusdemo.core.model.CampusMapRegion
import cn.nynu.campusdemo.host.openCampusModule

/** 打开校园地图：target 为 null 表示浏览；否则是地点原文 / 楼名+房号（课程详情、空教室共用）。 */
internal fun Context.openCampusMap(target: String? = null) {
    val intent = Intent(this, CampusMapActivity::class.java)
    val text = target?.trim()?.take(CampusMapActivity.MAX_TARGET_LENGTH)
    if (!text.isNullOrEmpty()) intent.putExtra(CampusMapActivity.EXTRA_TARGET, text)
    launchCampusMap(intent)
}

internal fun Context.openCampusMapRegion(region: CampusMapRegion) {
    launchCampusMap(Intent(this, CampusMapActivity::class.java)
        .putExtra(CampusMapActivity.EXTRA_ZONE, region.zoneId))
}

private fun Context.launchCampusMap(intent: Intent) {
    val activity = this as? Activity
    if (activity != null) activity.openCampusModule(intent)
    else startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private val nonPhysicalRoomWords = listOf(
    "线上", "在线", "网课", "网络", "待定", "未定", "虚拟", "腾讯会议", "钉钉", "雨课堂", "直播",
)

/**
 * 课程/占用表里的地点能否在地图上查找：线上、待定、空值返回 null。
 * 已知楼名且 room 不带楼名/馆名（如纯房号 304、南S307）时拼成「楼名 房号」；已带楼名则原样使用。
 */
internal fun mappableRoomTarget(room: String?, building: String? = null): String? {
    val text = room?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
    if (text.isEmpty() || text in setOf("-", "—", "–", "/", "无", "暂无")) return null
    if (nonPhysicalRoomWords.any { text.contains(it) }) return null
    val b = building?.trim().orEmpty()
    val named = text.contains("楼") || text.contains("馆")
    val target = if (b.isNotEmpty() && !named) "$b $text" else text
    return target.take(CampusMapActivity.MAX_TARGET_LENGTH)
}
