package cn.nynu.campusdemo.feature.map

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

object CampusMapParser {
    class Malformed(override val message: String) : Exception(message)

    fun parseManifest(text: String): CampusMapManifest {
        val root = runCatching { JSONObject(text) }.getOrElse { throw Malformed("manifest 不是有效 JSON") }
        val schema = root.optInt("schema", 0)
        if (schema != 1) throw Malformed("地图数据版本不兼容（schema=$schema）")
        val zones = ArrayList<MapZoneInfo>()
        root.optJSONArray("zones")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                val b = parseBounds(o.optJSONArray("bounds")) ?: continue
                zones.add(MapZoneInfo(id, o.optString("name"), b))
            }
        }
        val buildings = ArrayList<MapBuildingInfo>()
        root.optJSONArray("buildings")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optInt("id", 0).takeIf { it > 0 } ?: continue
                val name = o.optString("name").trim().takeIf { it.isNotEmpty() } ?: continue
                val aliases = ArrayList<String>()
                o.optJSONArray("aliases")?.let { a ->
                    for (k in 0 until a.length()) {
                        val s = a.optString(k).trim()
                        if (s.isNotEmpty() && s != name) aliases.add(s)
                    }
                }
                val floors = ArrayList<MapFloorInfo>()
                o.optJSONArray("floors")?.let { a ->
                    for (k in 0 until a.length()) {
                        val f = a.optJSONObject(k) ?: continue
                        if (!f.has("level")) continue
                        val level = f.optInt("level", Int.MIN_VALUE)
                        if (level == Int.MIN_VALUE) continue
                        val label = f.optString("label").ifBlank { "${level + 1}楼" }
                        floors.add(MapFloorInfo(level, label))
                    }
                }
                val center = o.optJSONArray("center")
                fun strList(key: String): List<String> {
                    val out = ArrayList<String>()
                    o.optJSONArray(key)?.let { a ->
                        for (k in 0 until a.length()) {
                            val v = a.optString(k).trim()
                            if (v.isNotEmpty() && v !in out) out.add(v)
                        }
                    }
                    return out
                }
                val group = ArrayList<Int>()
                o.optJSONArray("indoorGroup")?.let { a ->
                    for (k in 0 until a.length()) {
                        val g = a.optInt(k, 0)
                        if (g > 0 && g !in group) group.add(g)
                    }
                }
                buildings.add(MapBuildingInfo(
                    id = id,
                    name = name,
                    aliases = aliases,
                    zone = o.optString("zone"),
                    indoorFile = o.optString("indoor"),
                    floors = floors.sortedBy { it.level },
                    centerX = center?.optDouble(0, 0.0)?.toFloat() ?: 0f,
                    centerY = center?.optDouble(1, 0.0)?.toFloat() ?: 0f,
                    wings = strList("wings"),
                    indoorGroup = group,
                    indoorScope = o.optString("indoorScope").ifBlank { "full" },
                    indoorNote = o.optString("indoorNote").trim(),
                ))
            }
        }
        val roomIndex = ArrayList<RoomIndexEntry>()
        root.optJSONArray("roomIndex")?.let { arr ->
            for (i in 0 until arr.length()) {
                val row = arr.optJSONArray(i) ?: continue
                val name = row.optString(0).trim()
                val buildingId = row.optInt(1, 0)
                if (name.isEmpty() || buildingId <= 0 || row.isNull(2)) continue
                val level = row.optInt(2, Int.MIN_VALUE)
                if (level == Int.MIN_VALUE) continue
                val key = if (row.length() > 3 && !row.isNull(3)) row.optString(3).trim() else ""
                val label = if (row.length() > 4 && !row.isNull(4)) row.optString(4).trim() else ""
                val alt = if (row.length() > 5 && !row.isNull(5)) row.optString(5).trim() else ""
                roomIndex.add(RoomIndexEntry(name, buildingId, level, key, label, alt))
            }
        }
        val checksums = HashMap<String, String>()
        root.optJSONObject("checksums")?.let { o ->
            for (key in o.keys()) {
                val v = o.optString(key)
                if (v.length == 64) checksums[key] = v
            }
        }
        val origin = root.optJSONArray("origin")
        val originLon = origin?.optDouble(0, 0.0) ?: 0.0
        val originLat = origin?.optDouble(1, 0.0) ?: 0.0
        return CampusMapManifest(
            schema = schema,
            version = root.optString("version"),
            demo = root.optBoolean("demo", false),
            source = root.optString("source"),
            builtAt = root.optString("builtAt"),
            originLon = if (originLon.isFinite()) originLon else 0.0,
            originLat = if (originLat.isFinite()) originLat else 0.0,
            zones = zones,
            buildings = buildings,
            roomIndex = roomIndex,
            checksums = checksums,
        )
    }

    fun parseOutdoor(text: String, manifest: CampusMapManifest): OutdoorMap {
        val root = runCatching { JSONObject(text) }.getOrElse { throw Malformed("outdoor 不是有效 JSON") }
        val buildings = ArrayList<OutdoorBuilding>()
        root.optJSONArray("buildings")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val shape = parseShape(o.optJSONArray("polys")) ?: continue
                val id = o.optInt("id", 0)
                val raw = o.optString("name").trim()
                val pkg = o.optInt("pkg", 0).takeIf { it > 0 && manifest.buildingById.containsKey(it) } ?: 0
                val display = o.optString("display").trim().ifEmpty { raw }
                if (display.isEmpty() && id == 0) continue
                val rawHeight = o.optDouble("h", 12.0).toFloat()
                buildings.add(OutdoorBuilding(
                    id = id,
                    pkg = pkg,
                    rawName = raw,
                    name = display,
                    zone = o.optString("zone"),
                    category = o.optString("cat"),
                    shape = shape,
                    height = if (rawHeight.isFinite()) rawHeight.coerceIn(3f, 120f) else 12f,
                    levels = o.optInt("levels", 0).takeIf { it in 1..60 },
                ))
            }
        }
        val labels = ArrayList<MapLabel>()
        root.optJSONArray("labels")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                if (name.isEmpty()) continue
                val x = o.optDouble("x", Double.NaN).toFloat()
                val y = o.optDouble("y", Double.NaN).toFloat()
                if (!x.isFinite() || !y.isFinite()) continue
                labels.add(MapLabel(
                    name = name, x = x, y = y, kind = o.optString("k"),
                    rank = o.optInt("level", 2).coerceIn(1, 3), area = o.optInt("a", 0),
                    buildingId = o.optInt("bid", 0),
                ))
            }
        }
        val roads = ArrayList<MapRoad>()
        root.optJSONArray("roads")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pts = parsePoints(o.optJSONArray("pts")) ?: continue
                if (pts.size < 4) continue
                roads.add(MapRoad(o.optInt("w", 1) >= 2, pts))
            }
        }
        val water = parseShapes(root.optJSONArray("water"))
        val green = parseShapes(root.optJSONArray("green"))
        val sport = parseShapes(root.optJSONArray("sport"))
        val paving = parseShapes(root.optJSONArray("paving"))
        val parking = parseShapes(root.optJSONArray("parking"))
        val exits = ArrayList<EmergencyExit>()
        root.optJSONArray("emergencyExits")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val x = o.optDouble("x", Double.NaN).toFloat()
                val y = o.optDouble("y", Double.NaN).toFloat()
                if (!x.isFinite() || !y.isFinite()) continue
                exits.add(EmergencyExit(
                    id = o.optInt("id", 0), x = x, y = y,
                    buildingId = o.optInt("bid", 0), distanceM = o.optDouble("dist", 0.0).toFloat(),
                ))
            }
        }
        var bounds = MapBounds.EMPTY
        for (b in buildings) bounds = bounds.union(b.shape.bounds)
        for (r in roads) {
            var i = 0
            while (i + 1 < r.points.size) {
                bounds = bounds.union(MapBounds(r.points[i], r.points[i + 1], r.points[i], r.points[i + 1])); i += 2
            }
        }
        for (shape in water + green + sport + paving + parking) bounds = bounds.union(shape.bounds)
        return OutdoorMap(buildings, water, green, sport, paving, roads, labels, bounds, parking, exits)
    }

    /** 解析室内包：返回 level -> IndoorFloor。 */
    fun parseIndoor(text: String): Map<Int, IndoorFloor> {
        val root = runCatching { JSONObject(text) }.getOrElse { throw Malformed("室内平面数据不是有效 JSON") }
        val result = HashMap<Int, IndoorFloor>()
        val levels = root.optJSONArray("levels") ?: return result
        for (i in 0 until levels.length()) {
            val lv = levels.optJSONObject(i) ?: continue
            if (!lv.has("level")) continue
            val level = lv.optInt("level", Int.MIN_VALUE)
            if (level == Int.MIN_VALUE) continue
            val rooms = ArrayList<IndoorRoom>()
            lv.optJSONArray("items")?.let { items ->
                for (k in 0 until items.length()) {
                    val it = items.optJSONObject(k) ?: continue
                    val shape = parseShape(it.optJSONArray("r")) ?: continue
                    val key = it.optString("k").trim()
                    val id = it.optInt("id", 0).takeIf { it > 0 } ?: (key.hashCode().takeIf { it > 0 } ?: (k + 1))
                    rooms.add(IndoorRoom(
                        id = id,
                        name = it.optString("n").trim(),
                        category = it.optString("c"),
                        shape = shape,
                        key = key,
                        wing = it.optString("w").trim(),
                        rawName = it.optString("nm").trim(),
                        doorSn = it.optString("ds").trim(),
                        department = it.optString("dp").trim(),
                    ))
                }
            }
            val elevators = ArrayList<Pair<Float, Float>>()
            lv.optJSONArray("elevators")?.let { arr ->
                for (k in 0 until arr.length()) {
                    val p = arr.optJSONArray(k) ?: continue
                    val x = p.optDouble(0, Double.NaN).toFloat(); val y = p.optDouble(1, Double.NaN).toFloat()
                    if (x.isFinite() && y.isFinite()) elevators.add(x to y)
                }
            }
            var bounds = MapBounds.EMPTY
            for (r in rooms) bounds = bounds.union(r.shape.bounds)
            val label = lv.optString("label").ifBlank { "${level + 1}楼" }
            result[level] = IndoorFloor(level, label, rooms, elevators, bounds)
        }
        return result
    }

    private fun parseBounds(arr: JSONArray?): MapBounds? {
        if (arr == null || arr.length() < 4) return null
        val b = MapBounds(
            arr.optDouble(0, Double.NaN).toFloat(), arr.optDouble(1, Double.NaN).toFloat(),
            arr.optDouble(2, Double.NaN).toFloat(), arr.optDouble(3, Double.NaN).toFloat(),
        )
        return b.takeIf { it.isValid }
    }

    private fun parsePoints(arr: JSONArray?): FloatArray? {
        if (arr == null) return null
        val out = FloatArray(arr.length() * 2)
        var k = 0
        for (i in 0 until arr.length()) {
            val p = arr.optJSONArray(i) ?: continue
            val x = p.optDouble(0, Double.NaN).toFloat(); val y = p.optDouble(1, Double.NaN).toFloat()
            if (x.isFinite() && y.isFinite()) { out[k++] = x; out[k++] = y }
        }
        return if (k == 0) null else if (k == out.size) out else out.copyOf(k)
    }

    private fun parseShapes(arr: JSONArray?): List<MapShape> {
        if (arr == null) return emptyList()
        val out = ArrayList<MapShape>(arr.length())
        for (i in 0 until arr.length()) {
            val shape = parseShape(arr.optJSONArray(i)) ?: continue
            out.add(shape)
        }
        return out
    }

    /** shape = [polygon, ...]；polygon = [outer, hole...]；ring = [[x,y], ...] */
    private fun parseShape(arr: JSONArray?): MapShape? {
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
                    if (x.isFinite() && y.isFinite()) { pts[k++] = x; pts[k++] = y }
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
