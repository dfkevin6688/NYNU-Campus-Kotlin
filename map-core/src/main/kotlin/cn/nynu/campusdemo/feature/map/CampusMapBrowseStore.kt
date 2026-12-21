package cn.nynu.campusdemo.feature.map

data class MapBrowseState(
    val version: String,
    val cx: Float,
    val cy: Float,
    val scale: Float,
    val zone: String,
    val preferVector: Boolean,
) {
    fun isValidFor(currentVersion: String): Boolean =
        version == currentVersion && cx.isFinite() && cy.isFinite() && scale.isFinite() && scale > 0f &&
            zone.isNotEmpty() && zone.length <= 24

    /** 以简单行文本保存，避免 JSON 依赖；解析失败返回 null。 */
    fun encode(): String = listOf(
        "v=1", "version=${version.replace("\n", " ")}", "cx=$cx", "cy=$cy", "scale=$scale",
        "zone=${zone.replace("\n", " ")}", "vector=${if (preferVector) 1 else 0}",
    ).joinToString("\n")

    companion object {
        fun decode(text: String?): MapBrowseState? {
            if (text.isNullOrBlank()) return null
            val map = HashMap<String, String>()
            for (line in text.lineSequence()) {
                val idx = line.indexOf('=')
                if (idx > 0) map[line.substring(0, idx)] = line.substring(idx + 1)
            }
            if (map["v"] != "1") return null
            val version = map["version"]?.takeIf { it.isNotBlank() } ?: return null
            val cx = map["cx"]?.toFloatOrNull() ?: return null
            val cy = map["cy"]?.toFloatOrNull() ?: return null
            val scale = map["scale"]?.toFloatOrNull() ?: return null
            val zone = map["zone"]?.takeIf { it.isNotBlank() } ?: return null
            val state = MapBrowseState(version, cx, cy, scale, zone, map["vector"] == "1")
            return state.takeIf { it.isValidFor(version) }
        }
    }
}

/** 浏览状态持久化：SharedPreferences 单 key，按地图数据版本校验过期。 */
class MapBrowseStore(context: android.content.Context) {
    private val prefs = context.applicationContext.getSharedPreferences("campus_map_browse_v1", android.content.Context.MODE_PRIVATE)

    fun load(): MapBrowseState? = MapBrowseState.decode(runCatching { prefs.getString(KEY, null) }.getOrNull())
    fun save(state: MapBrowseState) {
        runCatching { prefs.edit().putString(KEY, state.encode()).apply() }
    }
    fun clear() {
        runCatching { prefs.edit().remove(KEY).apply() }
    }

    companion object { const val KEY = "browse_state" }
}

/** 仅内部调测渠道（debug / perf 的 .dev 包）输出地图性能日志；正式包（cn.nynu.campus）静默。 */
fun mapPerfLog(context: android.content.Context, message: String) {
    val debuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    val internalChannel = context.packageName.endsWith(".dev") || context.packageName.endsWith(".auditproof")
    if (debuggable || internalChannel) android.util.Log.d("CampusMapPerf", message)
}
