package cn.nynu.campusdemo.feature.map

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/** P4.10 现场校准纯逻辑：样本过滤/统计、分区汇总、进度、道路节点清单、去重合并与导出（可单测，不依赖 Android）。 */

enum class CalibStability(val label: String) { GOOD("稳定"), FAIR("一般"), POOR("波动较大/样本不足") }

data class CalibrationGpsResult(
    val samples: List<GpsSample>,
    val rawCount: Int,
    val validCount: Int,
    val avgX: Float,
    val avgY: Float,
    val medianX: Float,
    val medianY: Float,
    val avgLon: Double,
    val avgLat: Double,
    val dispersionM: Float,
    val p90RadiusM: Float,
    val accuracyMedianM: Float,
    val eastOffsetM: Float?,
    val northOffsetM: Float?,
    val totalOffsetM: Float?,
    val stability: CalibStability,
    val suggestResample: Boolean,
    val rejectCounts: Map<String, Int>,
) {
    val usable: Boolean get() = validCount > 0
}

object CalibrationGps {
    const val MAX_ACCURACY_M = 150f
    const val MAX_AGE_MS = 30_000L
    private const val REJECT_ACCURACY = "精度异常（无效或超过150米）"
    private const val REJECT_STALE = "定位过期（时间戳过旧或超出采样窗口）"
    private const val REJECT_DUP_TIME = "重复时间戳"
    private const val REJECT_DUP_FIX = "重复定位记录"

    /**
     * 逐条过滤原始定位并统计。所有原始样本均保留（含过滤原因）；统计只用有效样本。
     * 注意：accuracy 仅表示系统估计的定位精度，不是地图真实误差；偏差只相对用户手动标记参考点。
     */
    fun filterAndStat(
        rawFixes: List<WgsFix>,
        startedAtMs: Long,
        endedAtMs: Long,
        projector: CampusLocationProjector,
        refX: Float?,
        refY: Float?,
    ): CalibrationGpsResult {
        val out = ArrayList<GpsSample>(rawFixes.size)
        val accepts = ArrayList<GpsSample>()
        var prevT = Long.MIN_VALUE
        var prevLon = Double.NaN
        var prevLat = Double.NaN
        var prevT2 = Long.MIN_VALUE
        val recentT = ArrayDeque<Long>()
        val reasons = LinkedHashMap<String, Int>()
        for (fix in rawFixes) {
            var reason = ""
            if (!fix.accuracyM.isFinite() || fix.accuracyM <= 0f || fix.accuracyM > MAX_ACCURACY_M) {
                reason = REJECT_ACCURACY
            } else if (!fix.lon.isFinite() || !fix.lat.isFinite() || !projector.valid) {
                reason = REJECT_ACCURACY
            } else if (fix.timestampMs < startedAtMs - 1500L || fix.timestampMs > endedAtMs + 2000L ||
                endedAtMs - fix.timestampMs > MAX_AGE_MS
            ) {
                reason = REJECT_STALE
            } else if (fix.timestampMs == prevT || recentT.any { kotlin.math.abs(it - fix.timestampMs) <= 120L }) {
                reason = REJECT_DUP_TIME
            } else if (fix.lon == prevLon && fix.lat == prevLat && fix.timestampMs - prevT2 <= 1500L) {
                reason = REJECT_DUP_FIX
            }
            val local = if (reason.isEmpty()) projector.wgsToLocal(fix.lon, fix.lat) else null
            if (reason.isEmpty() && local == null) reason = REJECT_ACCURACY
            val sample = GpsSample(
                tMs = fix.timestampMs, lon = fix.lon, lat = fix.lat, accuracyM = fix.accuracyM,
                provider = fix.source, mock = fix.mock,
                localX = local?.get(0)?.toFloat(), localY = local?.get(1)?.toFloat(),
                accepted = reason.isEmpty(), rejectReason = reason,
            )
            out.add(sample)
            if (reason.isEmpty()) {
                accepts.add(sample)
                prevLon = fix.lon; prevLat = fix.lat; prevT2 = prevT
                prevT = fix.timestampMs
                recentT.addLast(fix.timestampMs)
                while (recentT.size > 4) recentT.removeFirst()
            } else {
                reasons[reason] = (reasons[reason] ?: 0) + 1
            }
        }
        val n = accepts.size
        if (n == 0) {
            return CalibrationGpsResult(
                out, rawFixes.size, 0, 0f, 0f, 0f, 0f, Double.NaN, Double.NaN, 0f, 0f, 0f,
                null, null, null, CalibStability.POOR, true, reasons,
            )
        }
        val xs = FloatArray(n) { accepts[it].localX ?: 0f }
        val ys = FloatArray(n) { accepts[it].localY ?: 0f }
        val avgX = xs.average().toFloat()
        val avgY = ys.average().toFloat()
        fun median(a: FloatArray): Float {
            val s = a.sortedArray()
            return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2f
        }
        var sq = 0.0
        val radii = FloatArray(n)
        for (i in 0 until n) {
            val d = hypot((xs[i] - avgX).toDouble(), (ys[i] - avgY).toDouble())
            sq += d * d
            radii[i] = d.toFloat()
        }
        val dispersion = sqrt(sq / n).toFloat()
        val sortedR = radii.sortedArray()
        val p90 = sortedR[(ceil(sortedR.size * 0.9).toInt() - 1).coerceIn(0, sortedR.size - 1)]
        val accMedian = median(FloatArray(n) { accepts[it].accuracyM })
        val wgs = projector.localToWgs(avgX, avgY)
        val avgLon = wgs?.get(0) ?: accepts.map { it.lon }.average()
        val avgLat = wgs?.get(1) ?: accepts.map { it.lat }.average()
        val east = if (refX != null && refX.isFinite()) avgX - refX else null
        val north = if (refY != null && refY.isFinite()) avgY - refY else null
        val total = if (east != null && north != null) hypot(east, north) else null
        val stability = when {
            n < 5 -> CalibStability.POOR
            dispersion <= 4f && accMedian <= 15f -> CalibStability.GOOD
            dispersion <= 10f && accMedian <= 40f -> CalibStability.FAIR
            else -> CalibStability.POOR
        }
        val suggest = n < 5 || dispersion > 10f || accMedian > 40f || (total != null && total > 25f)
        return CalibrationGpsResult(
            samples = out, rawCount = rawFixes.size, validCount = n,
            avgX = avgX, avgY = avgY, medianX = median(xs), medianY = median(ys),
            avgLon = avgLon, avgLat = avgLat, dispersionM = dispersion, p90RadiusM = p90,
            accuracyMedianM = accMedian, eastOffsetM = east, northOffsetM = north, totalOffsetM = total,
            stability = stability, suggestResample = suggest, rejectCounts = reasons,
        )
    }

    fun toControlPoint(
        result: CalibrationGpsResult, id: String, createdAtMs: Long, zone: String, placeName: String,
        presetId: String, env: CalibEnvironment, note: String, startedAtMs: Long, endedAtMs: Long,
        refX: Float, refY: Float, refLayer: String, mapVersion: String, origin: CalibOrigin,
        taskId: String = "", taskName: String = "",
    ): GpsControlPoint? {
        if (!result.usable) return null
        return GpsControlPoint(
            id = id, createdAtMs = createdAtMs, zone = zone, placeName = placeName, presetId = presetId,
            taskId = taskId, taskName = taskName,
            env = env, note = note, startedAtMs = startedAtMs, endedAtMs = endedAtMs,
            durationMs = (endedAtMs - startedAtMs).coerceAtLeast(0L), refX = refX, refY = refY,
            refLayer = refLayer, rawCount = result.rawCount, validCount = result.validCount,
            avgLon = result.avgLon, avgLat = result.avgLat, avgX = result.avgX, avgY = result.avgY,
            medianX = result.medianX, medianY = result.medianY, dispersionM = result.dispersionM,
            accuracyMedianM = result.accuracyMedianM, eastOffsetM = result.eastOffsetM ?: 0f,
            northOffsetM = result.northOffsetM ?: 0f, totalOffsetM = result.totalOffsetM ?: 0f,
            stability = result.stability.label, suggestResample = result.suggestResample,
            mapVersion = mapVersion, samples = result.samples, origin = origin,
        )
    }
}

// ---------------------------------------------------------------- 分区统计 / 进度 / 道路节点

data class CalibZoneSummary(
    val zone: String, val zoneLabel: String, val count: Int,
    val avgEastM: Float, val avgNorthM: Float, val avgTotalM: Float,
    val medianTotalM: Float, val p90TotalM: Float, val suggestResampleCount: Int,
    val eligibleCount: Int,
)

data class CalibProgress(
    val gpsCount: Int, val gpsPresetCovered: Int, val gpsPresetTotal: Int,
    val entranceBatch1Covered: Int, val entranceBatch1Total: Int, val entranceRecords: Int,
    val roadCrossingsCovered: Int, val roadCrossingsTotal: Int,
    val indoorBuildingsCovered: Int, val indoorBuildingsTotal: Int, val indoorRecords: Int,
    val simulatedCount: Int,
)

data class CalibRoadNode(
    val nodeId: Int, val x: Float, val y: Float, val roadIds: List<Int>, val roadNames: List<String>,
) {
    /** 该路口所有道路两两组合（转向组合键）。 */
    val turnKeys: List<String> get() = buildList {
        for (i in roadIds.indices) for (j in i + 1 until roadIds.size) add(turnKey(roadIds[i], roadIds[j]))
    }
    fun turnLabel(key: String): String {
        val parts = key.split('|')
        val a = roadIds.indexOf(parts.getOrNull(0)?.toIntOrNull() ?: -1)
        val b = roadIds.indexOf(parts.getOrNull(1)?.toIntOrNull() ?: -1)
        val na = if (a >= 0) roadNames.getOrNull(a)?.ifBlank { "道路${roadIds[a]}" } ?: "道路${roadIds[a]}" else "道路?"
        val nb = if (b >= 0) roadNames.getOrNull(b)?.ifBlank { "道路${roadIds[b]}" } ?: "道路${roadIds[b]}" else "道路?"
        return "$na ↔ $nb"
    }
    companion object { fun turnKey(a: Int, b: Int): String = if (a <= b) "$a|$b" else "$b|$a" }
}

object CalibrationRoadNodes {
    /** 路网 v2 中 allowTransfer=false 的未核实内部交叉（当前 94 处，保守图禁止在此换路转向）。 */
    fun unverifiedCrossings(net: NavNetwork): List<CalibRoadNode> {
        val nameByRoad = HashMap<Int, String>()
        for (e in net.edges) {
            val prev = nameByRoad[e.roadId]
            val candidate = e.name.ifBlank { e.highway.ifBlank { "道路${e.roadId}" } }
            if (prev == null || prev.startsWith("道路")) nameByRoad[e.roadId] = candidate
        }
        val out = ArrayList<CalibRoadNode>()
        for (i in net.nodes.indices) {
            val node = net.nodes[i]
            if (node.allowTransfer) continue
            val roads = LinkedHashSet<Int>()
            for (code in net.incident[i]) roads.add(net.edges[code ushr 1].roadId)
            val ids = roads.sorted()
            out.add(CalibRoadNode(i, node.x, node.y, ids, ids.map { nameByRoad[it] ?: "道路$it" }))
        }
        return out
    }
}

object CalibrationAnalytics {
    fun zoneSummaries(points: List<GpsControlPoint>): List<CalibZoneSummary> {
        val order = listOf("west", "central", "east")
        val groups = points.groupBy { it.zone.ifBlank { "other" } }
        val keys = order.filter { groups.containsKey(it) } + groups.keys.filter { it !in order }.sorted()
        return keys.map { z ->
            val list = groups.getValue(z)
            val easts = list.map { it.eastOffsetM }
            val norths = list.map { it.northOffsetM }
            val totals = list.map { it.totalOffsetM }.sorted()
            val avgTotal = totals.average().toFloat()
            val median = if (totals.size % 2 == 1) totals[totals.size / 2] else (totals[totals.size / 2 - 1] + totals[totals.size / 2]) / 2f
            val p90 = totals[(ceil(totals.size * 0.9).toInt() - 1).coerceIn(0, totals.size - 1)]
            CalibZoneSummary(
                zone = z, zoneLabel = CalibrationPresets.ZONE_LABELS[z] ?: "其他",
                count = list.size, avgEastM = easts.average().toFloat(), avgNorthM = norths.average().toFloat(),
                avgTotalM = avgTotal, medianTotalM = median, p90TotalM = p90,
                suggestResampleCount = list.count { it.suggestResample },
                eligibleCount = list.count { it.origin.eligibleForCalibration && !it.suggestResample },
            )
        }
    }

    fun progress(
        c: CalibrationCollection,
        crossings: List<CalibRoadNode> = emptyList(),
        indoorBuildingIds: Set<Int> = emptySet(),
    ): CalibProgress {
        val presetCovered = c.gpsPoints.mapNotNull { it.presetId.takeIf { id -> id.isNotBlank() } }.toSet()
            .count { id -> CalibrationPresets.REFERENCE_POINTS.any { it.id == id } }
        val entB = c.entrances.map { it.buildingId }.toSet()
        val batch1 = CalibrationPresets.ENTRANCE_PRIORITY_BATCH_1
        val roadCovered = c.roads.map { it.nodeId }.toSet().count { id -> crossings.isEmpty() || crossings.any { it.nodeId == id } }
        val indoorB = c.indoor.map { it.buildingId }.toSet()
        val simulated = c.gpsPoints.count { it.origin.simulated } + c.entrances.count { it.origin.simulated } +
            c.roads.count { it.origin.simulated } + c.indoor.count { it.origin.simulated }
        return CalibProgress(
            gpsCount = c.gpsPoints.size, gpsPresetCovered = presetCovered, gpsPresetTotal = CalibrationPresets.REFERENCE_POINTS.size,
            entranceBatch1Covered = batch1.count { it in entB }, entranceBatch1Total = batch1.size, entranceRecords = c.entrances.size,
            roadCrossingsCovered = roadCovered, roadCrossingsTotal = crossings.size,
            indoorBuildingsCovered = indoorB.count { it in indoorBuildingIds }, indoorBuildingsTotal = indoorBuildingIds.size,
            indoorRecords = c.indoor.size, simulatedCount = simulated,
        )
    }

    fun indoorPilotCovered(c: CalibrationCollection): Int =
        c.indoor.map { it.buildingId }.toSet().count { it in CalibrationPresets.INDOOR_PILOT_BUILDINGS }
}

// ---------------------------------------------------------------- 导入合并（去重识别）

data class CalibMergeResult(
    val merged: CalibrationCollection,
    val imported: Int,
    val duplicates: Int,
    val updated: Int,
    val rejected: Int,
) {
    val summary: String
        get() = "导入 $imported 条：新增/更新 $updated 条，重复跳过 $duplicates 条，无效 $rejected 条"
}

object CalibrationMerge {
    private fun gpsKey(p: GpsControlPoint): String =
        if (p.presetId.isNotBlank()) "preset:${p.presetId}|${p.origin.simulated}"
        else "${p.placeName.trim()}|${(p.refX * 2).toInt()}|${(p.refY * 2).toInt()}|${(p.avgX * 2).toInt()}|${(p.avgY * 2).toInt()}"

    private fun entranceKey(r: EntranceSurveyRecord): String =
        "${r.buildingId}|${kotlin.math.round(r.x)}|${kotlin.math.round(r.y)}|${r.side.name}"

    private fun roadKey(r: RoadVerifyRecord): String = "node:${r.nodeId}"
    private fun indoorKey(r: IndoorConnectionRecord): String =
        "${r.buildingId}|${r.level}|${r.kind.name}|${kotlin.math.round(r.x)}|${kotlin.math.round(r.y)}|${r.targetKey}"

    fun merge(local: CalibrationCollection, incoming: CalibrationCollection, nowMs: Long): CalibMergeResult {
        var imported = 0
        var dup = 0
        var updated = 0
        var rejected = 0

        fun <T> mergeList(
            base: List<T>, add: List<T>, key: (T) -> String, stamp: (T) -> Long,
            idOf: (T) -> String,
        ): List<T> {
            val out = ArrayList<T>(base)
            val idx = HashMap<String, Int>()
            out.forEachIndexed { i, t -> idx.putIfAbsent(key(t), i) }
            for (item in add) {
                if (idOf(item).isBlank()) { rejected++; continue }
                imported++
                val k = key(item)
                val at = idx[k]
                if (at == null) {
                    idx[k] = out.size
                    out.add(item)
                    updated++
                } else {
                    val old = out[at]
                    if (stamp(item) > stamp(old)) {
                        out[at] = item
                        updated++
                    } else {
                        dup++
                    }
                }
            }
            return out
        }

        val gps = mergeList(local.gpsPoints, incoming.gpsPoints, ::gpsKey, { it.createdAtMs }, { it.id })
        val ent = mergeList(local.entrances, incoming.entrances, ::entranceKey, { it.updatedAtMs }, { it.id })
        val roads = mergeList(local.roads, incoming.roads, ::roadKey, { it.updatedAtMs }, { it.id })
        val indoor = mergeList(local.indoor, incoming.indoor, ::indoorKey, { it.updatedAtMs }, { it.id })
        // 同一次导入中重复项按重复计数（上面已处理）；构造合并集合。
        return CalibMergeResult(
            merged = CalibrationCollection(CALIB_SCHEMA, nowMs, gps, ent, roads, indoor),
            imported = imported, duplicates = dup, updated = updated, rejected = rejected,
        )
    }
}

// ---------------------------------------------------------------- 导出（JSON / GeoJSON / CSV / ZIP）

data class CalibGeoOrigin(val lon: Double, val lat: Double) {
    val valid: Boolean get() = lon.isFinite() && lat.isFinite() && lon != 0.0 && lat != 0.0
    fun toLonLat(x: Float, y: Float): DoubleArray {
        val kx = 111320.0 * cos(Math.toRadians(lat))
        return doubleArrayOf(lon + x / kx, lat + y / 110540.0)
    }
}

object CalibrationExport {
    const val FILE_GPS = "gps-control-points.json"
    const val FILE_ENTRANCES = "building-entrances.json"
    const val FILE_ROADS = "road-verification.json"
    const val FILE_INDOOR = "indoor-connections.json"
    const val FILE_SUMMARY = "collection-summary.json"
    const val FILE_GEOJSON = "gps-control-points.geojson"
    const val FILE_CSV = "gps-control-points.csv"

    fun fullJson(c: CalibrationCollection): String = c.encode()

    fun typedJson(type: String, records: JSONArray, exportedAtMs: Long): String =
        JSONObject().put("schema", CALIB_SCHEMA).put("type", type).put("exportedAtMs", exportedAtMs)
            .put("caveat", "现场人工采集，含未审核/可能为模拟器的记录，请按 origin 字段区分；不自动作为正式校准依据")
            .put("records", records).toString(2)

    fun gpsJson(c: CalibrationCollection, at: Long) = typedJson("gps", JSONArray().apply { c.gpsPoints.forEach { put(it.encode()) } }, at)
    fun entranceJson(c: CalibrationCollection, at: Long) = typedJson("entrance", JSONArray().apply { c.entrances.forEach { put(it.encode()) } }, at)
    fun roadJson(c: CalibrationCollection, at: Long) = typedJson("road", JSONArray().apply { c.roads.forEach { put(it.encode()) } }, at)
    fun indoorJson(c: CalibrationCollection, at: Long) = typedJson("indoor", JSONArray().apply { c.indoor.forEach { put(it.encode()) } }, at)

    private fun geoJson(features: List<JSONObject>): String =
        JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features)).toString(2)

    private fun pointFeature(origin: CalibGeoOrigin?, x: Float, y: Float, props: JSONObject): JSONObject? {
        if (origin == null || !origin.valid) return null
        val ll = origin.toLonLat(x, y)
        return JSONObject().put("type", "Feature")
            .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(ll[0]).put(ll[1])))
            .put("properties", props)
    }

    fun gpsGeoJson(c: CalibrationCollection, origin: CalibGeoOrigin?): String {
        val fs = ArrayList<JSONObject>()
        for (p in c.gpsPoints) {
            val props = JSONObject().put("recordId", p.id).put("type", "gps_control_point")
                .put("zone", p.zone).put("placeName", p.placeName).put("presetId", p.presetId)
                .put("taskId", p.taskId).put("taskName", p.taskName)
                .put("env", p.env.name).put("sampleTime", p.createdAtMs).put("durationMs", p.durationMs)
                .put("validCount", p.validCount).put("rawCount", p.rawCount)
                .put("dispersionM", p.dispersionM.toDouble()).put("accuracyMedianM", p.accuracyMedianM.toDouble())
                .put("eastOffsetM", p.eastOffsetM.toDouble()).put("northOffsetM", p.northOffsetM.toDouble())
                .put("totalOffsetM", p.totalOffsetM.toDouble()).put("stability", p.stability)
                .put("refLayer", p.refLayer).put("refX", p.refX.toDouble()).put("refY", p.refY.toDouble())
                .put("avgX", p.avgX.toDouble()).put("avgY", p.avgY.toDouble())
                .put("offsetNote", "偏差相对手动标记参考点，非测绘真值")
                .put("origin", p.origin.encode())
            pointFeature(origin, p.avgX, p.avgY, props)?.let { fs.add(it) }
        }
        return geoJson(fs)
    }

    fun entranceGeoJson(c: CalibrationCollection, origin: CalibGeoOrigin?): String {
        val fs = c.entrances.mapNotNull { r ->
            pointFeature(origin, r.x, r.y, JSONObject().put("recordId", r.id).put("type", "building_entrance")
                .put("buildingId", r.buildingId).put("buildingName", r.buildingName).put("name", r.title)
                .put("side", r.side.name).put("usage", r.usage.name).put("openDaily", r.openLabel)
                .put("fieldConfirmed", r.origin.fieldConfirmed).put("reviewed", r.origin.reviewed)
                .put("origin", r.origin.encode()))
        }
        return geoJson(fs)
    }

    fun roadGeoJson(c: CalibrationCollection, origin: CalibGeoOrigin?): String {
        val fs = c.roads.mapNotNull { r ->
            pointFeature(origin, r.x, r.y, JSONObject().put("recordId", r.id).put("type", "road_verification")
                .put("nodeId", r.nodeId).put("decision", r.decision.name).put("roadIds", JSONArray(r.roadIds))
                .put("roadNames", JSONArray(r.roadNames)).put("explicitTurns", JSONArray(r.explicitTurns))
                .put("note", r.note).put("origin", r.origin.encode()))
        }
        return geoJson(fs)
    }

    fun indoorGeoJson(c: CalibrationCollection, origin: CalibGeoOrigin?): String {
        val fs = c.indoor.mapNotNull { r ->
            pointFeature(origin, r.x, r.y, JSONObject().put("recordId", r.id).put("type", "indoor_connection")
                .put("buildingId", r.buildingId).put("buildingName", r.buildingName).put("level", r.level)
                .put("kind", r.kind.name).put("verdict", r.verdict.name).put("corridorHint", r.corridorHint)
                .put("targetKey", r.targetKey).put("origin", r.origin.encode()))
        }
        return geoJson(fs)
    }

    private fun csvCell(s: String): String {
        val needs = s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needs) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    fun gpsCsv(c: CalibrationCollection): String {
        val sb = StringBuilder()
        sb.append("id,createdAtMs,zone,placeName,presetId,taskId,taskName,env,durationMs,rawCount,validCount,avgLon,avgLat,avgX,avgY,medianX,medianY,dispersionM,accuracyMedianM,eastOffsetM,northOffsetM,totalOffsetM,stability,suggestResample,refX,refY,refLayer,source,simulated,manualTest,fieldConfirmed,reviewed,note\n")
        for (p in c.gpsPoints) {
            val cells = listOf(
                p.id, p.createdAtMs.toString(), p.zone, p.placeName, p.presetId, p.taskId, p.taskName, p.env.name, p.durationMs.toString(),
                p.rawCount.toString(), p.validCount.toString(),
                String.format(Locale.US, "%.7f", p.avgLon), String.format(Locale.US, "%.7f", p.avgLat),
                "%.2f".format(Locale.US, p.avgX), "%.2f".format(Locale.US, p.avgY),
                "%.2f".format(Locale.US, p.medianX), "%.2f".format(Locale.US, p.medianY),
                "%.2f".format(Locale.US, p.dispersionM), "%.2f".format(Locale.US, p.accuracyMedianM),
                "%.2f".format(Locale.US, p.eastOffsetM), "%.2f".format(Locale.US, p.northOffsetM),
                "%.2f".format(Locale.US, p.totalOffsetM), p.stability, p.suggestResample.toString(),
                "%.2f".format(Locale.US, p.refX), "%.2f".format(Locale.US, p.refY), p.refLayer,
                p.origin.source.name, p.origin.simulated.toString(), p.origin.manualTest.toString(),
                p.origin.fieldConfirmed.toString(), p.origin.reviewed.toString(), p.note,
            )
            sb.append(cells.joinToString(",") { csvCell(it) }).append('\n')
        }
        return sb.toString()
    }

    fun summaryJson(c: CalibrationCollection, crossings: List<CalibRoadNode>, indoorBuildings: Set<Int>, at: Long): String {
        val zones = JSONArray()
        for (z in CalibrationAnalytics.zoneSummaries(c.gpsPoints)) {
            zones.put(JSONObject().put("zone", z.zone).put("zoneLabel", z.zoneLabel).put("count", z.count)
                .put("avgEastM", z.avgEastM.toDouble()).put("avgNorthM", z.avgNorthM.toDouble())
                .put("avgTotalM", z.avgTotalM.toDouble()).put("medianTotalM", z.medianTotalM.toDouble())
                .put("p90TotalM", z.p90TotalM.toDouble()).put("suggestResample", z.suggestResampleCount)
                .put("eligibleForCalibration", z.eligibleCount))
        }
        val prog = CalibrationAnalytics.progress(c, crossings, indoorBuildings)
        return JSONObject().put("schema", CALIB_SCHEMA).put("exportedAtMs", at)
            .put("notice", "现场采集汇总（含模拟/手动测试标记），仅用于离线分析；不得未经评审自动修改正式坐标/路网参数")
            .put("counts", JSONObject().put("total", c.total).put("gps", c.gpsPoints.size)
                .put("entrances", c.entrances.size).put("roads", c.roads.size).put("indoor", c.indoor.size)
                .put("simulated", prog.simulatedCount))
            .put("gpsZones", zones)
            .put("progress", JSONObject().put("gpsPresetCovered", prog.gpsPresetCovered).put("gpsPresetTotal", prog.gpsPresetTotal)
                .put("entranceBatch1Covered", prog.entranceBatch1Covered).put("entranceBatch1Total", prog.entranceBatch1Total)
                .put("unverifiedCrossingsCovered", prog.roadCrossingsCovered).put("unverifiedCrossingsTotal", prog.roadCrossingsTotal)
                .put("indoorPilotCovered", CalibrationAnalytics.indoorPilotCovered(c))
                .put("indoorPilotTotal", CalibrationPresets.INDOOR_PILOT_BUILDINGS.size))
            .toString(2)
    }

    /** 统一导出 ZIP：5 个 JSON + GPS GeoJSON 与 CSV，便于交给 GPT 等离线分析。 */
    fun zipBundle(
        c: CalibrationCollection, origin: CalibGeoOrigin?, crossings: List<CalibRoadNode>, indoorBuildings: Set<Int>, at: Long,
    ): ByteArray {
        val files = linkedMapOf(
            FILE_GPS to gpsJson(c, at), FILE_ENTRANCES to entranceJson(c, at), FILE_ROADS to roadJson(c, at),
            FILE_INDOOR to indoorJson(c, at), FILE_SUMMARY to summaryJson(c, crossings, indoorBuildings, at),
            FILE_GEOJSON to gpsGeoJson(c, origin), FILE_CSV to gpsCsv(c),
        )
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, text) in files) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(text.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    /** 解析导入文件：ZIP（本工具导出包）或 JSON（完整集合/单类型）。 */
    fun parseImport(bytes: ByteArray): CalibrationCollection? {
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            var gps: List<GpsControlPoint> = emptyList()
            val ent = ArrayList<EntranceSurveyRecord>()
            val roads = ArrayList<RoadVerifyRecord>()
            val indoor = ArrayList<IndoorConnectionRecord>()
            var any = false
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name.substringAfterLast('/')
                    if (name == FILE_GPS || name == FILE_ENTRANCES || name == FILE_ROADS || name == FILE_INDOOR) {
                        val text = zis.readBytes().toString(Charsets.UTF_8)
                        val part = CalibrationCollection.decodeAny(text) ?: continue
                        any = true
                        if (name == FILE_GPS) gps = part.gpsPoints
                        ent.addAll(part.entrances); roads.addAll(part.roads); indoor.addAll(part.indoor)
                    }
                }
            }
            return if (any) CalibrationCollection(CALIB_SCHEMA, 0L, gps, ent, roads, indoor) else null
        }
        val text = bytes.toString(Charsets.UTF_8).trim()
        if (text.isEmpty()) return null
        return CalibrationCollection.decodeAny(text)
    }
}
