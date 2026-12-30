package cn.nynu.campusdemo.feature.map

import org.json.JSONArray
import org.json.JSONObject

/**
 * 五栋重点楼的屋顶锚点（只负责显示：屋面轮廓 + 指针尖端落在屋面的楼名标记）。
 * 坐标与 45° 斜视底图的栅格局部米制坐标一致（x 向东、y 向北，原点为内容中心）。
 * 锚点不参与点选热区：点名称/指针与点屋面走同一套通用楼栋判定。
 */
class RoofAnchor(
    val buildingId: Int,
    val name: String,
    val zone: String,
    val anchorX: Float,
    val anchorY: Float,
    val roofShape: MapShape,
)

object RoofAnchorsParser {
    fun parse(text: String): List<RoofAnchor> {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        if (root.optInt("schema", 0) != 1) return emptyList()
        val arr = root.optJSONArray("buildings") ?: return emptyList()
        val out = ArrayList<RoofAnchor>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("id", 0)
            val name = o.optString("name").trim()
            if (id <= 0 || name.isEmpty()) continue
            val anchor = o.optJSONArray("anchor") ?: continue
            val ax = anchor.optDouble(0, Double.NaN).toFloat()
            val ay = anchor.optDouble(1, Double.NaN).toFloat()
            if (!ax.isFinite() || !ay.isFinite()) continue
            val shape = parseMapShape(o.optJSONArray("polys")) ?: continue
            if (!shape.contains(ax, ay)) continue
            out.add(RoofAnchor(id, name, o.optString("zone"), ax, ay, shape))
        }
        return out
    }

}
