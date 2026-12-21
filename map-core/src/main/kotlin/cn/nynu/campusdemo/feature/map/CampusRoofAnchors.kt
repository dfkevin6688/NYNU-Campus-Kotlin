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
            val shape = parseRoofShape(o.optJSONArray("polys")) ?: continue
            if (!shape.contains(ax, ay)) continue
            out.add(RoofAnchor(id, name, o.optString("zone"), ax, ay, shape))
        }
        return out
    }

    /** polys = [polygon...]；polygon = [outer, hole...]；ring = [[x,y]...]，米制坐标直接作为闭合环。 */
    private fun parseRoofShape(arr: JSONArray?): MapShape? {
        if (arr == null) return null
        val polys = ArrayList<MapPolygon>(arr.length())
        for (i in 0 until arr.length()) {
            val polyArr = arr.optJSONArray(i) ?: continue
            val rings = ArrayList<FloatArray>(polyArr.length())
            for (j in 0 until polyArr.length()) {
                val ringArr = polyArr.optJSONArray(j) ?: continue
                val pts = FloatArray(ringArr.length() * 2)
                var k = 0
                for (p in 0 until ringArr.length()) {
                    val pt = ringArr.optJSONArray(p) ?: continue
                    val x = pt.optDouble(0, Double.NaN).toFloat()
                    val y = pt.optDouble(1, Double.NaN).toFloat()
                    if (x.isFinite() && y.isFinite()) {
                        pts[k++] = x; pts[k++] = y
                    }
                }
                if (k >= 6) rings.add(if (k == pts.size) pts else pts.copyOf(k))
            }
            if (rings.isNotEmpty()) polys.add(MapPolygon.of(rings))
        }
        if (polys.isEmpty()) return null
        var bounds = MapBounds.EMPTY
        for (p in polys) bounds = bounds.union(p.bounds)
        if (!bounds.isValid) return null
        return MapShape(polys, bounds)
    }
}
