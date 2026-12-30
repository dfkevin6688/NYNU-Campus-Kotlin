package cn.nynu.campusdemo.feature.map

import android.content.Context

internal class MapSearchHistoryStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("campus_map_search_v1", Context.MODE_PRIVATE)
    fun load(): MapSearchHistory = MapSearchHistory.decode(runCatching { prefs.getString(KEY, null) }.getOrNull())
    fun save(history: MapSearchHistory) {
        runCatching { prefs.edit().putString(KEY, history.encode()).apply() }
    }
    fun clear() {
        runCatching { prefs.edit().remove(KEY).apply() }
    }
    companion object { const val KEY = "recent_queries" }
}

/** 关键词高亮区间：整词命中优先，否则按空白/分隔符拆词命中；区间排序合并且不重叠。 */
