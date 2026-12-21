package cn.nynu.campusdemo.feature.map

import org.json.JSONArray
import org.json.JSONObject

/**
 * P4.10 现场地图校准与采集数据模型（Debug 专用，仅保存本机应用私有目录，不上传、不改正式地图/入口白名单/路网）。
 *
 * 关键边界：
 *  - 用户手动标记的位置只是“参考点”，带来源与不确定度，不冒充测绘真值；
 *  - GPS 定位精度（Android accuracy）只作样本质量过滤，不等同于真实地图误差；
 *  - 所有记录带来源标记（现场真机/模拟器/手动测试/导入）与审核状态；模拟/手动数据不构成正式校准依据；
 *  - 采集结果全部进入独立待审核数据集，绝不覆盖原始地图资料、正式入口白名单与路网。
 */
const val CALIB_SCHEMA = 1
const val CALIB_SAMPLE_DURATION_MS = 25_000L
const val CALIB_MIN_DURATION_MS = 20_000L
const val CALIB_MAX_DURATION_MS = 30_000L
const val CALIB_MIN_SAMPLES_FOR_SAVE = 3

enum class CalibTab(val label: String) {
    GPS("GPS 校准"),
    ENTRANCE("建筑入口"),
    ROAD("道路路口"),
    INDOOR("室内通行"),
    PENDING("待核验"),
    RECORDS("采集记录"),
}

enum class CalibEnvironment(val label: String) {
    OPEN_GROUND("开阔地面"),
    BUILDING_ENTRANCE("建筑入口"),
    NEAR_TALL_BUILDING("高楼附近"),
    TREE_COVER("树木遮挡"),
    ROAD_CROSSING("道路交叉口"),
    OTHER("其他"),
}

enum class CalibOriginSource(val label: String) {
    REAL_DEVICE_FIELD("现场真机"),
    EMULATOR_OR_MOCK("模拟器/模拟位置"),
    MANUAL_TEST("手动测试"),
    IMPORTED("导入记录"),
}

/** 数据来源与核验标记：模拟数据/手动测试/未现场确认/未审核的记录不得当作正式校准依据。 */
data class CalibOrigin(
    val source: CalibOriginSource = CalibOriginSource.MANUAL_TEST,
    val simulated: Boolean = false,
    val manualTest: Boolean = false,
    val fieldConfirmed: Boolean = false,
    val reviewed: Boolean = false,
) {
    val summary: String
        get() = buildList {
            add(source.label)
            if (simulated) add("模拟位置")
            if (manualTest) add("手动测试")
            add(if (fieldConfirmed) "现场确认" else "未现场确认")
            add(if (reviewed) "已审核" else "待审核")
        }.joinToString(" · ")

    /** 只有非模拟、非手动测试且现场确认的采集才具备校准参考资格（仍需人工审核）。 */
    val eligibleForCalibration: Boolean
        get() = !simulated && !manualTest && fieldConfirmed && source == CalibOriginSource.REAL_DEVICE_FIELD

    fun encode(): JSONObject = JSONObject()
        .put("source", source.name).put("simulated", simulated).put("manualTest", manualTest)
        .put("fieldConfirmed", fieldConfirmed).put("reviewed", reviewed)

    companion object {
        fun decode(o: JSONObject?): CalibOrigin {
            if (o == null) return CalibOrigin()
            val src = runCatching { CalibOriginSource.valueOf(o.optString("source")) }.getOrDefault(CalibOriginSource.IMPORTED)
            return CalibOrigin(
                source = src, simulated = o.optBoolean("simulated", false),
                manualTest = o.optBoolean("manualTest", false),
                fieldConfirmed = o.optBoolean("fieldConfirmed", false), reviewed = o.optBoolean("reviewed", false),
            )
        }
    }
}

object CalibDevice {
    /** 模拟器环境粗判：仅用于给采集记录打来源标记，不影响定位算法。 */
    fun isProbablyEmulator(): Boolean {
        val fp = android.os.Build.FINGERPRINT.orEmpty().lowercase()
        val model = android.os.Build.MODEL.orEmpty().lowercase()
        val hw = android.os.Build.HARDWARE.orEmpty().lowercase()
        val product = android.os.Build.PRODUCT.orEmpty().lowercase()
        return fp.startsWith("generic") || fp.contains("emulator") || fp.contains("vbox") ||
            model.contains("sdk_gphone") || model.contains("emulator") || model.contains("android sdk built for") ||
            hw.contains("goldfish") || hw.contains("ranchu") || product.contains("sdk") || product.contains("emulator")
    }

    /** 依据位置回调标记与设备环境推断来源：模拟器/模拟位置→模拟数据；否则视为现场真机采集候选（仍待现场确认）。 */
    fun detectOrigin(deviceEmulator: Boolean, anyMockFix: Boolean, manualTest: Boolean = false): CalibOrigin =
        if (manualTest) {
            CalibOrigin(CalibOriginSource.MANUAL_TEST, simulated = true, manualTest = true, fieldConfirmed = false, reviewed = false)
        } else if (deviceEmulator || anyMockFix) {
            CalibOrigin(CalibOriginSource.EMULATOR_OR_MOCK, simulated = true, manualTest = false, fieldConfirmed = false, reviewed = false)
        } else {
            CalibOrigin(CalibOriginSource.REAL_DEVICE_FIELD, simulated = false, manualTest = false, fieldConfirmed = true, reviewed = false)
        }
}

// ---------------------------------------------------------------- GPS 定位定点采样

data class GpsSample(
    val tMs: Long,
    val lon: Double,
    val lat: Double,
    val accuracyM: Float,
    val provider: String,
    val mock: Boolean = false,
    val localX: Float? = null,
    val localY: Float? = null,
    val accepted: Boolean = true,
    val rejectReason: String = "",
) {
    fun encode(): JSONObject = JSONObject()
        .put("tMs", tMs).put("lon", lon).put("lat", lat).put("accuracyM", accuracyM.toDouble())
        .put("provider", provider).put("mock", mock)
        .apply {
            localX?.let { put("localX", it.toDouble()) }
            localY?.let { put("localY", it.toDouble()) }
            put("accepted", accepted)
            if (rejectReason.isNotBlank()) put("rejectReason", rejectReason)
        }

    companion object {
        fun decode(o: JSONObject): GpsSample? {
            val t = o.optLong("tMs", -1L)
            val lon = o.optDouble("lon", Double.NaN)
            val lat = o.optDouble("lat", Double.NaN)
            val acc = o.optDouble("accuracyM", Double.NaN).toFloat()
            if (t <= 0L || !lon.isFinite() || !lat.isFinite() || !acc.isFinite()) return null
            return GpsSample(
                tMs = t, lon = lon, lat = lat, accuracyM = acc, provider = o.optString("provider"),
                mock = o.optBoolean("mock", false),
                localX = if (o.has("localX")) o.optDouble("localX").toFloat().takeIf { it.isFinite() } else null,
                localY = if (o.has("localY")) o.optDouble("localY").toFloat().takeIf { it.isFinite() } else null,
                accepted = o.optBoolean("accepted", true), rejectReason = o.optString("rejectReason"),
            )
        }
    }
}

data class GpsControlPoint(
    val id: String,
    val createdAtMs: Long,
    val zone: String,
    val placeName: String,
    val presetId: String = "",
    /** 采集任务标识（独立采集助手写入；旧记录为空）。 */
    val taskId: String = "",
    val taskName: String = "",
    val env: CalibEnvironment = CalibEnvironment.OTHER,
    val note: String = "",
    val startedAtMs: Long,
    val endedAtMs: Long,
    val durationMs: Long,
    /** 用户手动标记的参考位置（地面局部米制；默认来自 2.5D 矢量地面视图）。 */
    val refX: Float,
    val refY: Float,
    val refLayer: String,
    val refCoordSys: String = "campus_local_m",
    val refIsManual: Boolean = true,
    /** 原始/有效样本数。 */
    val rawCount: Int,
    val validCount: Int,
    /** 原始定位坐标均值（WGS84）与局部米制均值/中位数。 */
    val avgLon: Double,
    val avgLat: Double,
    val avgX: Float,
    val avgY: Float,
    val medianX: Float,
    val medianY: Float,
    /** 离散程度（相对均值的 RMS 径向离散，米）。 */
    val dispersionM: Float,
    val accuracyMedianM: Float,
    /** 相对手动参考点的东西/南北/综合偏差（米）；正东/正北为正。不是测绘真值误差。 */
    val eastOffsetM: Float,
    val northOffsetM: Float,
    val totalOffsetM: Float,
    val stability: String,
    val suggestResample: Boolean,
    val mapVersion: String,
    val samples: List<GpsSample>,
    val origin: CalibOrigin,
) {
    val detailLine: String
        get() = "东向 %+.1f m · 北向 %+.1f m · 综合 %.1f m".format(java.util.Locale.US, eastOffsetM, northOffsetM, totalOffsetM)

    fun encode(): JSONObject = JSONObject()
        .put("id", id).put("createdAtMs", createdAtMs).put("zone", zone).put("placeName", placeName)
        .put("presetId", presetId).put("taskId", taskId).put("taskName", taskName).put("env", env.name).put("note", note)
        .put("startedAtMs", startedAtMs).put("endedAtMs", endedAtMs).put("durationMs", durationMs)
        .put("refX", refX.toDouble()).put("refY", refY.toDouble()).put("refLayer", refLayer)
        .put("refCoordSys", refCoordSys).put("refIsManual", refIsManual)
        .put("rawCount", rawCount).put("validCount", validCount)
        .put("avgLon", avgLon).put("avgLat", avgLat).put("avgX", avgX.toDouble()).put("avgY", avgY.toDouble())
        .put("medianX", medianX.toDouble()).put("medianY", medianY.toDouble())
        .put("dispersionM", dispersionM.toDouble()).put("accuracyMedianM", accuracyMedianM.toDouble())
        .put("eastOffsetM", eastOffsetM.toDouble()).put("northOffsetM", northOffsetM.toDouble())
        .put("totalOffsetM", totalOffsetM.toDouble())
        .put("stability", stability).put("suggestResample", suggestResample).put("mapVersion", mapVersion)
        .put("samples", JSONArray().apply { samples.forEach { put(it.encode()) } })
        .put("origin", origin.encode())

    companion object {
        fun decode(o: JSONObject): GpsControlPoint? {
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
            val valid = o.optInt("validCount", 0)
            if (valid <= 0) return null
            val req = listOf("avgX", "avgY", "refX", "refY", "medianX", "medianY", "dispersionM", "eastOffsetM", "northOffsetM", "totalOffsetM")
            val d = req.associateWith { o.optDouble(it, Double.NaN).toFloat() }
            if (d.values.any { !it.isFinite() }) return null
            val samplesArr = o.optJSONArray("samples") ?: JSONArray()
            val samples = ArrayList<GpsSample>(samplesArr.length())
            for (i in 0 until samplesArr.length()) samplesArr.optJSONObject(i)?.let { GpsSample.decode(it) }?.let { samples.add(it) }
            val env = runCatching { CalibEnvironment.valueOf(o.optString("env")) }.getOrDefault(CalibEnvironment.OTHER)
            return GpsControlPoint(
                id = id, createdAtMs = o.optLong("createdAtMs", 0L), zone = o.optString("zone"),
                placeName = o.optString("placeName"), presetId = o.optString("presetId"),
                taskId = o.optString("taskId"), taskName = o.optString("taskName"), env = env,
                note = o.optString("note"), startedAtMs = o.optLong("startedAtMs", 0L),
                endedAtMs = o.optLong("endedAtMs", 0L), durationMs = o.optLong("durationMs", 0L),
                refX = d.getValue("refX"), refY = d.getValue("refY"), refLayer = o.optString("refLayer"),
                refCoordSys = o.optString("refCoordSys", "campus_local_m"), refIsManual = o.optBoolean("refIsManual", true),
                rawCount = o.optInt("rawCount", samples.size), validCount = valid,
                avgLon = o.optDouble("avgLon", Double.NaN), avgLat = o.optDouble("avgLat", Double.NaN),
                avgX = d.getValue("avgX"), avgY = d.getValue("avgY"),
                medianX = d.getValue("medianX"), medianY = d.getValue("medianY"),
                dispersionM = d.getValue("dispersionM"), accuracyMedianM = o.optDouble("accuracyMedianM", 0.0).toFloat(),
                eastOffsetM = d.getValue("eastOffsetM"), northOffsetM = d.getValue("northOffsetM"),
                totalOffsetM = d.getValue("totalOffsetM"), stability = o.optString("stability"),
                suggestResample = o.optBoolean("suggestResample", false), mapVersion = o.optString("mapVersion"),
                samples = samples, origin = CalibOrigin.decode(o.optJSONObject("origin")),
            )
        }
    }
}

// ---------------------------------------------------------------- 建筑入口核验

enum class CalibEntranceSide(val label: String) { EAST("东门"), WEST("西门"), SOUTH("南门"), NORTH("北门"), OTHER("其他") }

enum class CalibEntranceUsage(val label: String) {
    MAIN("主入口"), NORMAL("普通入口"), ACCESSIBLE("无障碍入口"), EMERGENCY("紧急出口"),
    EXIT_ONLY("仅出口"), TEMP_CLOSED("临时关闭"), UNKNOWN("无法确认"),
}

data class EntranceSurveyRecord(
    val id: String,
    val buildingId: Int,
    val buildingName: String,
    val name: String,
    val x: Float,
    val y: Float,
    val level: Int? = null,
    val side: CalibEntranceSide = CalibEntranceSide.OTHER,
    val usage: CalibEntranceUsage = CalibEntranceUsage.UNKNOWN,
    val dailyOpen: Boolean? = null,
    val hasSteps: Boolean? = null,
    val hasRamp: Boolean? = null,
    val hasAccessControl: Boolean? = null,
    val timeRestricted: Boolean? = null,
    val indoorNodeKey: String = "",
    val outdoorRoadRef: String = "",
    val nearestCorridorHint: String = "",
    val note: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long = createdAtMs,
    val origin: CalibOrigin = CalibOrigin(),
    /** 若基于 emergency 候选修正/确认，记录候选 id；原候选数据不改动。 */
    val candidateSourceId: String = "",
) {
    val title: String get() = name.ifBlank { "${buildingName.ifBlank { "建筑" }}${side.label}" }
    val openLabel: String get() = when (dailyOpen) { true -> "日常开放"; false -> "日常关闭"; null -> "开放状态未确认" }
    fun encode(): JSONObject = JSONObject()
        .put("id", id).put("buildingId", buildingId).put("buildingName", buildingName).put("name", name)
        .put("x", x.toDouble()).put("y", y.toDouble()).put("side", side.name).put("usage", usage.name)
        .put("openDaily", dailyOpen?.let { if (it) "open" else "closed" } ?: "unknown")
        .put("hasSteps", hasSteps?.toString() ?: "unknown").put("hasRamp", hasRamp?.toString() ?: "unknown")
        .put("hasAccessControl", hasAccessControl?.toString() ?: "unknown")
        .put("timeRestricted", timeRestricted?.toString() ?: "unknown")
        .put("indoorNodeKey", indoorNodeKey).put("outdoorRoadRef", outdoorRoadRef)
        .put("nearestCorridorHint", nearestCorridorHint).put("note", note)
        .put("createdAtMs", createdAtMs).put("updatedAtMs", updatedAtMs)
        .put("origin", origin.encode()).put("candidateSourceId", candidateSourceId)
        .apply { level?.let { put("level", it) } }

    companion object {
        private fun tri(o: JSONObject, key: String): Boolean? = when (o.optString(key, "unknown")) {
            "true" -> true; "false" -> false; else -> null
        }
        fun decode(o: JSONObject): EntranceSurveyRecord? {
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
            val x = o.optDouble("x", Double.NaN).toFloat(); val y = o.optDouble("y", Double.NaN).toFloat()
            if (!x.isFinite() || !y.isFinite()) return null
            val side = runCatching { CalibEntranceSide.valueOf(o.optString("side")) }.getOrDefault(CalibEntranceSide.OTHER)
            val usage = runCatching { CalibEntranceUsage.valueOf(o.optString("usage")) }.getOrDefault(CalibEntranceUsage.UNKNOWN)
            return EntranceSurveyRecord(
                id = id, buildingId = o.optInt("buildingId", 0), buildingName = o.optString("buildingName"),
                name = o.optString("name"), x = x, y = y,
                level = if (o.has("level") && !o.isNull("level")) o.optInt("level") else null,
                side = side, usage = usage,
                dailyOpen = when (o.optString("openDaily", "unknown")) { "open" -> true; "closed" -> false; else -> null },
                hasSteps = tri(o, "hasSteps"), hasRamp = tri(o, "hasRamp"), hasAccessControl = tri(o, "hasAccessControl"),
                timeRestricted = tri(o, "timeRestricted"), indoorNodeKey = o.optString("indoorNodeKey"),
                outdoorRoadRef = o.optString("outdoorRoadRef"), nearestCorridorHint = o.optString("nearestCorridorHint"),
                note = o.optString("note"), createdAtMs = o.optLong("createdAtMs", 0L),
                updatedAtMs = o.optLong("updatedAtMs", o.optLong("createdAtMs", 0L)),
                origin = CalibOrigin.decode(o.optJSONObject("origin")), candidateSourceId = o.optString("candidateSourceId"),
            )
        }
    }
}

// ---------------------------------------------------------------- 道路与交叉口核验

enum class CalibRoadDecision(val label: String) {
    PASSABLE_NORMAL("可以正常通行"), STRAIGHT_ONLY("只能沿原道路直行"), WALL("存在围墙"), BARRIER("存在栏杆"),
    BRIDGE_OR_LEVEL("存在桥梁或高低差"), CONSTRUCTION("存在施工"), ACCESS_CONTROL("存在门禁"),
    PARTIAL_DIRECTIONS("仅部分方向可通行"), UNKNOWN("无法确认"),
}

data class RoadVerifyRecord(
    val id: String,
    val nodeId: Int,
    val x: Float,
    val y: Float,
    val roadIds: List<Int> = emptyList(),
    val roadNames: List<String> = emptyList(),
    val issueKind: String = "unverified_crossing",
    val decision: CalibRoadDecision = CalibRoadDecision.UNKNOWN,
    /** 显式登记的转向/道路组合（如 "9331|9332"），只有用户逐一登记的组合才表达可通行关系。 */
    val explicitTurns: List<String> = emptyList(),
    val note: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long = createdAtMs,
    val origin: CalibOrigin = CalibOrigin(),
) {
    fun encode(): JSONObject = JSONObject()
        .put("id", id).put("nodeId", nodeId).put("x", x.toDouble()).put("y", y.toDouble())
        .put("roadIds", JSONArray().apply { roadIds.forEach { put(it) } })
        .put("roadNames", JSONArray().apply { roadNames.forEach { put(it) } })
        .put("issueKind", issueKind).put("decision", decision.name)
        .put("explicitTurns", JSONArray().apply { explicitTurns.forEach { put(it) } })
        .put("note", note).put("createdAtMs", createdAtMs).put("updatedAtMs", updatedAtMs)
        .put("origin", origin.encode())

    companion object {
        fun decode(o: JSONObject): RoadVerifyRecord? {
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
            val node = o.optInt("nodeId", -1)
            val x = o.optDouble("x", Double.NaN).toFloat(); val y = o.optDouble("y", Double.NaN).toFloat()
            if (node < 0 || !x.isFinite() || !y.isFinite()) return null
            fun ints(key: String): List<Int> {
                val a = o.optJSONArray(key) ?: return emptyList()
                return (0 until a.length()).mapNotNull { i -> a.optInt(i, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE } }
            }
            fun strs(key: String): List<String> {
                val a = o.optJSONArray(key) ?: return emptyList()
                return (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } }
            }
            val dec = runCatching { CalibRoadDecision.valueOf(o.optString("decision")) }.getOrDefault(CalibRoadDecision.UNKNOWN)
            return RoadVerifyRecord(
                id = id, nodeId = node, x = x, y = y, roadIds = ints("roadIds"), roadNames = strs("roadNames"),
                issueKind = o.optString("issueKind", "unverified_crossing"), decision = dec,
                explicitTurns = strs("explicitTurns"), note = o.optString("note"),
                createdAtMs = o.optLong("createdAtMs", 0L), updatedAtMs = o.optLong("updatedAtMs", o.optLong("createdAtMs", 0L)),
                origin = CalibOrigin.decode(o.optJSONObject("origin")),
            )
        }
    }
}

// ---------------------------------------------------------------- 室内通行核验

enum class CalibIndoorKind(val label: String) {
    DOOR("实际房门"), STAIRS_ENTRANCE("楼梯入口"), ELEVATOR_ENTRANCE("电梯入口"), ELEVATOR_STOP("电梯停靠层"),
    CORRIDOR("连廊"), IMPASSABLE("不可通行区域"), ROOM_NUMBER_ERROR("房间编号错误"),
    FLOOR_DATA_ERROR("楼层数据错误"), INFERRED_LINK("算法推断连接"),
}

enum class CalibIndoorVerdict(val label: String) { CONFIRM("确认"), NEGATE("否定"), CORRECT("修正"), HOLD("暂时保留") }

data class IndoorConnectionRecord(
    val id: String,
    val buildingId: Int,
    val buildingName: String,
    val level: Int,
    val kind: CalibIndoorKind,
    val x: Float,
    val y: Float,
    /** 对应走廊/房间提示（房门朝向对应走廊等）。 */
    val corridorHint: String = "",
    val targetKey: String = "",
    val targetLabel: String = "",
    val verdict: CalibIndoorVerdict = CalibIndoorVerdict.HOLD,
    val note: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long = createdAtMs,
    val origin: CalibOrigin = CalibOrigin(),
) {
    fun encode(): JSONObject = JSONObject()
        .put("id", id).put("buildingId", buildingId).put("buildingName", buildingName).put("level", level)
        .put("kind", kind.name).put("x", x.toDouble()).put("y", y.toDouble())
        .put("corridorHint", corridorHint).put("targetKey", targetKey).put("targetLabel", targetLabel)
        .put("verdict", verdict.name).put("note", note)
        .put("createdAtMs", createdAtMs).put("updatedAtMs", updatedAtMs).put("origin", origin.encode())

    companion object {
        fun decode(o: JSONObject): IndoorConnectionRecord? {
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
            val x = o.optDouble("x", Double.NaN).toFloat(); val y = o.optDouble("y", Double.NaN).toFloat()
            if (!x.isFinite() || !y.isFinite()) return null
            val kind = runCatching { CalibIndoorKind.valueOf(o.optString("kind")) }.getOrDefault(CalibIndoorKind.DOOR)
            val verdict = runCatching { CalibIndoorVerdict.valueOf(o.optString("verdict")) }.getOrDefault(CalibIndoorVerdict.HOLD)
            return IndoorConnectionRecord(
                id = id, buildingId = o.optInt("buildingId", 0), buildingName = o.optString("buildingName"),
                level = o.optInt("level", 0), kind = kind, x = x, y = y, corridorHint = o.optString("corridorHint"),
                targetKey = o.optString("targetKey"), targetLabel = o.optString("targetLabel"), verdict = verdict,
                note = o.optString("note"), createdAtMs = o.optLong("createdAtMs", 0L),
                updatedAtMs = o.optLong("updatedAtMs", o.optLong("createdAtMs", 0L)),
                origin = CalibOrigin.decode(o.optJSONObject("origin")),
            )
        }
    }
}

// ---------------------------------------------------------------- 集合与编解码

data class CalibrationCollection(
    val schema: Int = CALIB_SCHEMA,
    val updatedAtMs: Long = 0L,
    val gpsPoints: List<GpsControlPoint> = emptyList(),
    val entrances: List<EntranceSurveyRecord> = emptyList(),
    val roads: List<RoadVerifyRecord> = emptyList(),
    val indoor: List<IndoorConnectionRecord> = emptyList(),
) {
    val total: Int get() = gpsPoints.size + entrances.size + roads.size + indoor.size

    fun encode(): String = JSONObject()
        .put("schema", schema).put("updatedAtMs", updatedAtMs)
        .put("gpsPoints", JSONArray().apply { gpsPoints.forEach { put(it.encode()) } })
        .put("entrances", JSONArray().apply { entrances.forEach { put(it.encode()) } })
        .put("roads", JSONArray().apply { roads.forEach { put(it.encode()) } })
        .put("indoor", JSONArray().apply { indoor.forEach { put(it.encode()) } })
        .toString()

    fun withUpdated(nowMs: Long): CalibrationCollection = copy(updatedAtMs = nowMs)

    companion object {
        val EMPTY = CalibrationCollection()
        fun decode(text: String): CalibrationCollection? = runCatching { decodeOrThrow(text) }.getOrNull()

        private fun decodeOrThrow(text: String): CalibrationCollection {
            val root = JSONObject(text)
            require(root.optInt("schema", 0) == CALIB_SCHEMA) { "unsupported calibration schema" }
            require(root.has("gpsPoints") || root.has("entrances") || root.has("roads") || root.has("indoor")) { "not a collection" }
            fun gps(arr: JSONArray?): List<GpsControlPoint> {
                if (arr == null) return emptyList()
                val out = ArrayList<GpsControlPoint>(arr.length())
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { GpsControlPoint.decode(it) }?.let { out.add(it) }
                return out
            }
            val g = gps(root.optJSONArray("gpsPoints"))
            val e = ArrayList<EntranceSurveyRecord>()
            root.optJSONArray("entrances")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { EntranceSurveyRecord.decode(it) }?.let { e.add(it) }
            }
            val r = ArrayList<RoadVerifyRecord>()
            root.optJSONArray("roads")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { RoadVerifyRecord.decode(it) }?.let { r.add(it) }
            }
            val ind = ArrayList<IndoorConnectionRecord>()
            root.optJSONArray("indoor")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { IndoorConnectionRecord.decode(it) }?.let { ind.add(it) }
            }
            return CalibrationCollection(
                schema = CALIB_SCHEMA, updatedAtMs = root.optLong("updatedAtMs", 0L),
                gpsPoints = g, entrances = e, roads = r, indoor = ind,
            )
        }

        /** 解析单类型导出文件或完整集合（用于导入合并）。 */
        fun decodeAny(text: String): CalibrationCollection? {
            decode(text)?.let { return it }
            return runCatching {
                val root = JSONObject(text)
                require(root.optInt("schema", 0) == CALIB_SCHEMA) { "bad schema" }
                val type = root.optString("type")
                val arr = root.optJSONArray("records") ?: JSONArray()
                fun objs(block: (JSONObject) -> Unit) {
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(block)
                }
                when (type) {
                    "gps" -> CalibrationCollection(gpsPoints = ArrayList<GpsControlPoint>().also { list -> objs { GpsControlPoint.decode(it)?.let(list::add) } })
                    "entrance" -> CalibrationCollection(entrances = ArrayList<EntranceSurveyRecord>().also { list -> objs { EntranceSurveyRecord.decode(it)?.let(list::add) } })
                    "road" -> CalibrationCollection(roads = ArrayList<RoadVerifyRecord>().also { list -> objs { RoadVerifyRecord.decode(it)?.let(list::add) } })
                    "indoor" -> CalibrationCollection(indoor = ArrayList<IndoorConnectionRecord>().also { list -> objs { IndoorConnectionRecord.decode(it)?.let(list::add) } })
                    else -> null
                }
            }.getOrNull()
        }
    }
}

// ---------------------------------------------------------------- 预设地点与首批核验清单

data class CalibPresetPoint(
    val id: String, val zone: String, val name: String, val hint: String, val x: Float, val y: Float,
    val env: CalibEnvironment,
)

object CalibrationPresets {
    val ZONE_LABELS: Map<String, String> = linkedMapOf("west" to "西区", "central" to "中区", "east" to "东区")

    /** 《校园地图-实地定位校准计划》15 个建议采集位置（提供现场找点坐标，不是真值）。 */
    val REFERENCE_POINTS: List<CalibPresetPoint> = listOf(
        CalibPresetPoint("W1", "west", "西区图书馆正门台阶下广场", "楼门前/石材广场", -567f, 205f, CalibEnvironment.BUILDING_ENTRANCE),
        CalibPresetPoint("W2", "west", "张衡教学楼南门（正门）前", "楼门前/树荫旁", -445f, 305f, CalibEnvironment.BUILDING_ENTRANCE),
        CalibPresetPoint("W3", "west", "西子湖东岸步道（“博学”石刻附近）", "湖边/树荫", -655f, 150f, CalibEnvironment.TREE_COVER),
        CalibPresetPoint("W4", "west", "西区学生餐厅正门", "道路/建筑旁", -605f, 5f, CalibEnvironment.BUILDING_ENTRANCE),
        CalibPresetPoint("W5", "west", "启航楼前南侧空地", "西侧边缘楼旁", -802f, 110f, CalibEnvironment.NEAR_TALL_BUILDING),
        CalibPresetPoint("C1", "central", "逸夫教学楼西广场", "开阔广场", 83f, 332f, CalibEnvironment.OPEN_GROUND),
        CalibPresetPoint("C2", "central", "阳子湖西岸日晷旁", "湖边开阔", 152f, 540f, CalibEnvironment.OPEN_GROUND),
        CalibPresetPoint("C3", "central", "中区南门内侧", "校门/道路", 229f, 10f, CalibEnvironment.ROAD_CROSSING),
        CalibPresetPoint("C4", "central", "体育馆正门", "场馆门前", 93f, 600f, CalibEnvironment.BUILDING_ENTRANCE),
        CalibPresetPoint("C5", "central", "艺术楼前广场", "广场/连廊附近", 205f, 630f, CalibEnvironment.OPEN_GROUND),
        CalibPresetPoint("E1", "east", "东区图书馆正门", "楼门前/台阶", 634f, 315f, CalibEnvironment.BUILDING_ENTRANCE),
        CalibPresetPoint("E2", "east", "博睿教学楼前", "楼门前", 648f, 220f, CalibEnvironment.BUILDING_ENTRANCE),
        CalibPresetPoint("E3", "east", "东区办公楼正门", "楼门前/树旁", 575f, 150f, CalibEnvironment.BUILDING_ENTRANCE),
        CalibPresetPoint("E4", "east", "化学楼与生物楼北侧道路", "楼间道路（遮挡较多）", 760f, 255f, CalibEnvironment.ROAD_CROSSING),
        CalibPresetPoint("E5", "east", "德艺楼前", "楼旁/停车区域", 551f, 490f, CalibEnvironment.NEAR_TALL_BUILDING),
    )

    /** 入口核验优先批次（建筑包 id，与 manifest.buildings[].id 一致）。 */
    val ENTRANCE_PRIORITY_BATCH_1 = listOf(5573, 5571, 5569, 5564, 5565)
    val ENTRANCE_PRIORITY_BATCH_2 = listOf(5546, 10087, 5544)
    val INDOOR_PILOT_BUILDINGS = listOf(5571, 5573)
}
