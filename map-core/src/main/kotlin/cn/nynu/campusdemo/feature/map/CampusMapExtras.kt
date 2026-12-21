package cn.nynu.campusdemo.feature.map

import org.json.JSONObject

data class BuildingExtra(
    val id: Int,
    val aliases: List<String> = emptyList(),
    val brief: String = "",
    val briefShared: Boolean = false,
    val officialLevels: Int? = null,
)

object BuildingExtrasParser {
    fun parse(text: String): Map<Int, BuildingExtra> {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyMap()
        if (root.optInt("schema", 0) != 1 || root.optString("kind") != "nynu-building-extras") return emptyMap()
        val arr = root.optJSONArray("buildings") ?: return emptyMap()
        val out = LinkedHashMap<Int, BuildingExtra>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("id", 0)
            if (id <= 0) continue
            val aliases = ArrayList<String>()
            o.optJSONArray("aliases")?.let { a ->
                for (k in 0 until a.length()) {
                    val s = a.optString(k).trim()
                    if (s.isNotEmpty() && s !in aliases) aliases.add(s)
                }
            }
            val brief = o.optString("brief").trim()
            val levels = if (o.has("officialLevels") && !o.isNull("officialLevels")) o.optInt("officialLevels", 0).takeIf { it > 0 } else null
            out[id] = BuildingExtra(
                id = id, aliases = aliases, brief = brief,
                briefShared = o.optBoolean("briefShared", false), officialLevels = levels,
            )
        }
        return out
    }
}

/** P1 地图浏览状态：中心/缩放/分区/图层，绑定地图数据版本；只保存室外自主浏览。 */
