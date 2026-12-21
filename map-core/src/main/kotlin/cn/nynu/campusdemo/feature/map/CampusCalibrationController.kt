package cn.nynu.campusdemo.feature.map

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID

/** 现场校准控制器：仅在地图页 Debug 构建内创建；采集记录独立保存，不触碰地图原始数据/正式白名单/路网。 */

enum class CalibSamplingStatus(val label: String) { IDLE("未开始"), SAMPLING("采样中"), PAUSED("已暂停"), FINISHED("已统计") }

enum class CalibRecordFilter(val label: String) { ALL("全部"), GPS("GPS"), ENTRANCE("入口"), ROAD("路口"), INDOOR("室内") }

@Stable
class CalibrationController(private val store: CalibrationStore) {
    var open by mutableStateOf(false)
        private set
    var tab by mutableStateOf(CalibTab.GPS)
    var collection by mutableStateOf(CalibrationCollection.EMPTY)
        private set
    var loaded by mutableStateOf(false)
        private set
    var warning by mutableStateOf<String?>(null)
    var toast by mutableStateOf<String?>(null)

    /** 地图点击的当前用途（由当前页签决定；进入某模式时只处理该模式点击，不再同时打开建筑卡/选路线）。 */
    var pickMode by mutableStateOf(CalibPickMode.NONE)
        private set
    var pickHint by mutableStateOf("")
        private set

    /** 定位到采集点的回调（由地图页注入；世界坐标局部米制）。 */
    var focusOnMap: ((Float, Float) -> Unit)? = null

    // ---------------- GPS 采样 ----------------
    var gpsPresetId by mutableStateOf("")
    var gpsCustomName by mutableStateOf("")
    /** 独立采集助手的任务标识（写入导出记录；主应用为空）。 */
    var taskId by mutableStateOf("")
    var taskName by mutableStateOf("")
    var gpsZone by mutableStateOf("west")
    var gpsEnv by mutableStateOf(CalibEnvironment.OPEN_GROUND)
    var gpsNote by mutableStateOf("")
    var gpsRefX by mutableStateOf<Float?>(null)
    var gpsRefY by mutableStateOf<Float?>(null)
    var gpsRefLayer by mutableStateOf("2.5D 矢量地面")
    var gpsRefPresetPlaced by mutableStateOf(false)
    var sampling by mutableStateOf(CalibSamplingStatus.IDLE)
        private set
    var elapsedMs by mutableStateOf(0L)
        private set
    var rawFixCount by mutableStateOf(0)
        private set
    /** 采样中的实时有效候选数（仅用于进度显示；最终结果以 [finishSampling] 的完整过滤统计为准）。 */
    var liveValidCount by mutableStateOf(0)
        private set
    var gpsResult by mutableStateOf<CalibrationGpsResult?>(null)
        private set
    var lastDurationMs by mutableStateOf(0L)
        private set
    var lastStartedAtMs by mutableStateOf(0L)
        private set
    private val rawFixes = ArrayList<WgsFix>()
    private var startedAtMs = 0L
    private var resumeAtMs = 0L
    private var accumulatedMs = 0L
    private var endedAtMs = 0L

    // ---------------- 建筑入口 ----------------
    var entranceSide by mutableStateOf(CalibEntranceSide.OTHER)
    var entranceUsage by mutableStateOf(CalibEntranceUsage.NORMAL)
    var entranceName by mutableStateOf("")
    var entranceDailyOpen by mutableStateOf<Boolean?>(null)
    var entranceSteps by mutableStateOf<Boolean?>(null)
    var entranceRamp by mutableStateOf<Boolean?>(null)
    var entranceAccess by mutableStateOf<Boolean?>(null)
    var entranceTime by mutableStateOf<Boolean?>(null)
    var entranceLevelText by mutableStateOf("")
    var entranceNodeKey by mutableStateOf("")
    var entranceRoadRef by mutableStateOf("")
    var entranceCorridor by mutableStateOf("")
    var entranceNote by mutableStateOf("")
    var entrancePendingX by mutableStateOf<Float?>(null)
    var entrancePendingY by mutableStateOf<Float?>(null)
    var entranceEditingId by mutableStateOf<String?>(null)
    var entranceCandidateId by mutableStateOf("")
    var entranceSelectedRecordId by mutableStateOf<String?>(null)

    // ---------------- 道路路口 ----------------
    var showRoadLayer by mutableStateOf(true)
    var selectedRoadNodeId by mutableStateOf<Int?>(null)
    var roadDecision by mutableStateOf(CalibRoadDecision.UNKNOWN)
    var roadTurns = mutableStateListOf<String>()
    var roadNote by mutableStateOf("")
    var roadEditingId by mutableStateOf<String?>(null)

    // ---------------- 室内通行 ----------------
    var indoorBuildingPkg by mutableStateOf<Int?>(null)
    var indoorKind by mutableStateOf(CalibIndoorKind.DOOR)
    var indoorVerdict by mutableStateOf(CalibIndoorVerdict.HOLD)
    var indoorCorridorHint by mutableStateOf("")
    var indoorTargetKey by mutableStateOf("")
    var indoorTargetLabel by mutableStateOf("")
    var indoorNote by mutableStateOf("")
    var indoorPendingX by mutableStateOf<Float?>(null)
    var indoorPendingY by mutableStateOf<Float?>(null)
    var indoorPendingLevel by mutableStateOf<Int?>(null)
    var indoorEditingId by mutableStateOf<String?>(null)

    // ---------------- 记录筛选 ----------------
    var filterType by mutableStateOf(CalibRecordFilter.ALL)
    var filterZone by mutableStateOf("")
    var filterBuildingId by mutableStateOf<Int?>(null)
    var expandedRecordId by mutableStateOf<String?>(null)

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val res = store.load()
        collection = res.collection
        warning = res.warning
    }

    fun openTool() {
        ensureLoaded()
        open = true
        syncPickMode()
    }

    fun closeTool() {
        if (sampling == CalibSamplingStatus.SAMPLING || sampling == CalibSamplingStatus.PAUSED) cancelSampling()
        open = false
        pickMode = CalibPickMode.NONE
        pickHint = ""
    }

    fun selectTab(next: CalibTab) {
        if (tab == next) return
        if (sampling == CalibSamplingStatus.SAMPLING || sampling == CalibSamplingStatus.PAUSED) {
            if (next != CalibTab.GPS) {
                toast = "采样进行中，请先完成或取消后再切换"
                return
            }
        }
        tab = next
        toast = null
        syncPickMode()
    }

    fun syncPickMode() {
        if (!open) { pickMode = CalibPickMode.NONE; pickHint = ""; return }
        when (tab) {
            CalibTab.GPS -> {
                pickMode = CalibPickMode.GPS_REF
                pickHint = "在地图上点选你实际站立的地面位置（参考点，不是测绘真值）"
            }
            CalibTab.ENTRANCE -> {
                pickMode = CalibPickMode.ENTRANCE_POINT
                pickHint = "点地图设置入口位置，再填写属性保存（不改原候选）"
            }
            CalibTab.ROAD -> { pickMode = CalibPickMode.NONE; pickHint = "点击地图紫色“核”标记查看路口" }
            CalibTab.INDOOR -> {
                pickMode = CalibPickMode.INDOOR_POINT
                pickHint = if (indoorPendingLevel == null) "先打开楼栋室内平面并选择楼层，再点地图标记"
                else "点地图标记位置（当前楼层 ${indoorPendingLevel}）"
            }
            CalibTab.PENDING -> { pickMode = CalibPickMode.NONE; pickHint = "" }
            CalibTab.RECORDS -> { pickMode = CalibPickMode.NONE; pickHint = "" }
        }
    }

    private fun newId(prefix: String): String =
        "$prefix-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(6)}"

    /** 写入失败时回滚内存集合并给出提示，保证界面状态与本机存储一致（返回是否保存成功）。 */
    private fun mutate(nowMs: Long, block: (CalibrationCollection) -> CalibrationCollection): Boolean {
        val prev = collection
        val next = block(prev).withUpdated(nowMs)
        collection = next
        if (store.save(next)) return true
        collection = prev
        toast = "写入本机存储失败，请检查可用空间后重试"
        return false
    }

    // ====================================================== GPS

    fun choosePreset(id: String) {
        val preset = CalibrationPresets.REFERENCE_POINTS.firstOrNull { it.id == id } ?: return
        gpsPresetId = preset.id
        gpsZone = preset.zone
        gpsEnv = preset.env
        gpsRefX = preset.x
        gpsRefY = preset.y
        gpsRefLayer = "2.5D 矢量地面（预设参考点）"
        gpsRefPresetPlaced = true
        focusOnMap?.invoke(preset.x, preset.y)
    }

    fun clearPreset() {
        gpsPresetId = ""
        gpsRefPresetPlaced = false
    }

    fun setGpsReference(x: Float, y: Float, layer: String) {
        gpsRefX = x
        gpsRefY = y
        gpsRefLayer = layer
        gpsRefPresetPlaced = false
        if (sampling != CalibSamplingStatus.IDLE) resetSamplingForNewRef()
    }

    fun gpsPlaceName(): String {
        if (gpsPresetId.isNotBlank()) {
            val p = CalibrationPresets.REFERENCE_POINTS.firstOrNull { it.id == gpsPresetId }
            if (p != null) return "[${p.id}] ${p.name}"
        }
        return gpsCustomName.trim().ifBlank { "自由标点" }
    }

    private fun resetSamplingForNewRef() {
        sampling = CalibSamplingStatus.IDLE
        gpsResult = null
        elapsedMs = 0L
        lastDurationMs = 0L
        lastStartedAtMs = 0L
        rawFixes.clear()
        rawFixCount = 0
        liveValidCount = 0
        accumulatedMs = 0L
    }

    /** 切换任务点/重新选点时重置采样状态（保留已保存记录）。 */
    fun resetSamplingState() = resetSamplingForNewRef()

    fun startSampling(nowMs: Long): Boolean {
        if (gpsRefX == null || gpsRefY == null) {
            toast = "请先在地图上标记实际站立位置"
            return false
        }
        rawFixes.clear()
        rawFixCount = 0
        liveValidCount = 0
        gpsResult = null
        elapsedMs = 0L
        accumulatedMs = 0L
        startedAtMs = nowMs
        resumeAtMs = nowMs
        endedAtMs = 0L
        sampling = CalibSamplingStatus.SAMPLING
        toast = null
        return true
    }

    fun onRawFix(fix: WgsFix) {
        if (sampling != CalibSamplingStatus.SAMPLING) return
        if (rawFixes.size >= 3000) return
        rawFixes.add(fix)
        rawFixCount = rawFixes.size
        // 实时候选：精度有效且在采样窗口内（完整去重/窗口过滤在结束时统一计算）
        if (fix.accuracyM.isFinite() && fix.accuracyM > 0f && fix.accuracyM <= CalibrationGps.MAX_ACCURACY_M &&
            fix.lon.isFinite() && fix.lat.isFinite() && fix.timestampMs >= startedAtMs - 1500L
        ) liveValidCount++
    }

    fun pauseSampling(nowMs: Long) {
        if (sampling != CalibSamplingStatus.SAMPLING) return
        accumulatedMs += (nowMs - resumeAtMs).coerceAtLeast(0L)
        elapsedMs = accumulatedMs
        sampling = CalibSamplingStatus.PAUSED
    }

    fun resumeSampling(nowMs: Long) {
        if (sampling != CalibSamplingStatus.PAUSED) return
        resumeAtMs = nowMs
        sampling = CalibSamplingStatus.SAMPLING
    }

    fun cancelSampling() {
        resetSamplingForNewRef()
        toast = "已取消本次采样"
    }

    /** 采样期间 UI 定时推进；到达设定时长（[CALIB_SAMPLE_DURATION_MS]）自动结束并生成统计。 */
    fun tickSampling(nowMs: Long, projector: CampusLocationProjector) {
        if (sampling != CalibSamplingStatus.SAMPLING) return
        val e = accumulatedMs + (nowMs - resumeAtMs).coerceAtLeast(0L)
        elapsedMs = e
        if (e >= CALIB_SAMPLE_DURATION_MS) finishSampling(nowMs, projector)
    }

    fun finishSampling(nowMs: Long, projector: CampusLocationProjector): Boolean {
        if (sampling != CalibSamplingStatus.SAMPLING && sampling != CalibSamplingStatus.PAUSED) return false
        if (sampling == CalibSamplingStatus.SAMPLING) accumulatedMs += (nowMs - resumeAtMs).coerceAtLeast(0L)
        elapsedMs = accumulatedMs
        endedAtMs = startedAtMs + accumulatedMs
        lastDurationMs = accumulatedMs
        lastStartedAtMs = startedAtMs
        sampling = CalibSamplingStatus.FINISHED
        val r = CalibrationGps.filterAndStat(rawFixes.toList(), startedAtMs, endedAtMs, projector, gpsRefX, gpsRefY)
        gpsResult = r
        if (!r.usable) toast = "没有有效定位样本：请确认精确位置权限、系统定位开启并到开阔处重试"
        return true
    }

    fun saveGpsRecord(nowMs: Long, projector: CampusLocationProjector, mapVersion: String, origin: CalibOrigin): Boolean {
        val r = gpsResult ?: return false
        val rx = gpsRefX
        val ry = gpsRefY
        if (rx == null || ry == null) { toast = "缺少参考点，请重新标记"; return false }
        val point = CalibrationGps.toControlPoint(
            r, newId("gps"), nowMs, gpsZone, gpsPlaceName(), gpsPresetId, gpsEnv, gpsNote.trim(),
            lastStartedAtMs, lastStartedAtMs + lastDurationMs, rx, ry, gpsRefLayer, mapVersion, origin,
            taskId = taskId, taskName = taskName,
        )
        if (point == null) { toast = "没有有效样本，无法保存"; return false }
        if (!mutate(nowMs) { it.copy(gpsPoints = it.gpsPoints + point) }) return false
        val sim = if (origin.simulated) "（标记为模拟/手动测试数据，不作为正式校准依据）" else "（待审核）"
        toast = "已保存 GPS 校准记录 $sim"
        resetSamplingForNewRef()
        gpsNote = ""
        gpsCustomName = ""
        return true
    }

    // ====================================================== 入口

    fun resetEntranceForm() {
        entranceSide = CalibEntranceSide.OTHER
        entranceUsage = CalibEntranceUsage.NORMAL
        entranceName = ""
        entranceDailyOpen = null; entranceSteps = null; entranceRamp = null
        entranceAccess = null; entranceTime = null
        entranceLevelText = ""
        entranceNodeKey = ""; entranceRoadRef = ""; entranceCorridor = ""; entranceNote = ""
        entrancePendingX = null; entrancePendingY = null
        entranceEditingId = null
        entranceCandidateId = ""
        entranceSelectedRecordId = null
        syncPickMode()
    }

    fun setEntrancePoint(x: Float, y: Float) {
        entrancePendingX = x
        entrancePendingY = y
        if (tab == CalibTab.ENTRANCE) { pickHint = "已标记入口位置，可拖动地图重新点选后再保存" }
    }

    fun editEntrance(rec: EntranceSurveyRecord) {
        entranceEditingId = rec.id
        entranceCandidateId = rec.candidateSourceId
        entranceSelectedRecordId = rec.id
        entranceName = rec.name
        entranceSide = rec.side
        entranceUsage = rec.usage
        entranceDailyOpen = rec.dailyOpen
        entranceSteps = rec.hasSteps
        entranceRamp = rec.hasRamp
        entranceAccess = rec.hasAccessControl
        entranceTime = rec.timeRestricted
        entranceLevelText = rec.level?.toString().orEmpty()
        entranceNodeKey = rec.indoorNodeKey
        entranceRoadRef = rec.outdoorRoadRef
        entranceCorridor = rec.nearestCorridorHint
        entranceNote = rec.note
        entrancePendingX = rec.x
        entrancePendingY = rec.y
        focusOnMap?.invoke(rec.x, rec.y)
    }

    fun saveEntrance(
        nowMs: Long, buildingId: Int, buildingName: String, origin: CalibOrigin,
    ): Boolean {
        val x = entrancePendingX
        val y = entrancePendingY
        if (buildingId <= 0 || buildingName.isBlank()) { toast = "请先选择要核验的建筑"; return false }
        if (x == null || y == null) { toast = "请在地图上点选入口位置"; return false }
        val lvl = entranceLevelText.trim().toIntOrNull()
        val existing = entranceEditingId?.let { id -> collection.entrances.firstOrNull { it.id == id } }
        if (entranceUsage == CalibEntranceUsage.EMERGENCY && entranceCandidateId.isBlank()) {
            // 新增入口标为紧急出口允许保存，但只作为采集记录，不改动原候选。
        }
        val rec = EntranceSurveyRecord(
            id = existing?.id ?: newId("ent"), buildingId = buildingId, buildingName = buildingName,
            name = entranceName.trim(), x = x, y = y, level = lvl, side = entranceSide, usage = entranceUsage,
            dailyOpen = entranceDailyOpen, hasSteps = entranceSteps, hasRamp = entranceRamp,
            hasAccessControl = entranceAccess, timeRestricted = entranceTime, indoorNodeKey = entranceNodeKey.trim(),
            outdoorRoadRef = entranceRoadRef.trim(), nearestCorridorHint = entranceCorridor.trim(),
            note = entranceNote.trim(), createdAtMs = existing?.createdAtMs ?: nowMs, updatedAtMs = nowMs,
            origin = origin, candidateSourceId = entranceCandidateId,
        )
        if (!mutate(nowMs) { c ->
                val list = if (existing != null) c.entrances.map { if (it.id == existing.id) rec else it }
                else c.entrances + rec
                c.copy(entrances = list)
            }) return false
        toast = if (existing != null) "已更新入口核验记录（独立待审核数据集，未修改正式入口白名单）" else "已保存入口核验记录（独立待审核数据集）"
        resetEntranceForm()
        return true
    }

    fun deleteEntrance(id: String, nowMs: Long) {
        if (!mutate(nowMs) { c -> c.copy(entrances = c.entrances.filterNot { it.id == id }) }) return
        if (entranceEditingId == id) resetEntranceForm()
        toast = "已删除该入口核验记录"
    }

    // ====================================================== 路口

    fun selectRoadNode(node: CalibRoadNode?, rec: RoadVerifyRecord?) {
        selectedRoadNodeId = node?.nodeId
        roadEditingId = rec?.id
        if (node != null) {
            roadDecision = rec?.decision ?: CalibRoadDecision.UNKNOWN
            roadTurns.clear()
            rec?.explicitTurns?.let { roadTurns.addAll(it) }
            roadNote = rec?.note.orEmpty()
        } else {
            roadDecision = CalibRoadDecision.UNKNOWN; roadTurns.clear(); roadNote = ""
        }
    }

    fun toggleRoadTurn(key: String) {
        if (roadTurns.contains(key)) roadTurns.remove(key) else roadTurns.add(key)
    }

    fun saveRoad(node: CalibRoadNode, nowMs: Long, origin: CalibOrigin): Boolean {
        val existing = roadEditingId?.let { id -> collection.roads.firstOrNull { it.id == id } }
            ?: collection.roads.firstOrNull { it.nodeId == node.nodeId }
        val rec = RoadVerifyRecord(
            id = existing?.id ?: newId("road"), nodeId = node.nodeId, x = node.x, y = node.y,
            roadIds = node.roadIds, roadNames = node.roadNames, issueKind = "unverified_crossing",
            decision = roadDecision, explicitTurns = node.turnKeys.filter { it in roadTurns }, note = roadNote.trim(),
            createdAtMs = existing?.createdAtMs ?: nowMs, updatedAtMs = nowMs, origin = origin,
        )
        if (!mutate(nowMs) { c ->
                c.copy(roads = if (existing != null) c.roads.map { if (it.id == existing.id) rec else it } else c.roads + rec)
            }) return false
        roadEditingId = rec.id
        toast = "已登记路口核验（仅保存到独立采集集，不自动解除正式路网禁转/不自动放行整个路口）"
        return true
    }

    fun deleteRoad(nodeId: Int, nowMs: Long) {
        if (!mutate(nowMs) { c -> c.copy(roads = c.roads.filterNot { it.nodeId == nodeId }) }) return
        if (selectedRoadNodeId == nodeId) selectRoadNode(null, null)
        toast = "已撤销该路口核验记录"
    }

    // ====================================================== 室内

    fun prepareIndoorMarking(level: Int?) {
        if (indoorPendingLevel != level) {
            indoorPendingX = null
            indoorPendingY = null
            indoorEditingId = null
        }
        indoorPendingLevel = level
        syncPickMode()
    }

    fun resetIndoorForm() {
        indoorBuildingPkg = null
        indoorKind = CalibIndoorKind.DOOR
        indoorVerdict = CalibIndoorVerdict.HOLD
        indoorCorridorHint = ""
        indoorTargetKey = ""
        indoorTargetLabel = ""
        indoorNote = ""
        indoorPendingX = null
        indoorPendingY = null
        indoorEditingId = null
        syncPickMode()
    }

    fun setIndoorPoint(x: Float, y: Float, level: Int, roomKey: String, roomLabel: String) {
        indoorPendingX = x; indoorPendingY = y; indoorPendingLevel = level
        if (indoorEditingId == null && roomKey.isNotBlank() && indoorTargetKey.isBlank()) {
            indoorTargetKey = roomKey
            indoorTargetLabel = roomLabel
        }
        pickHint = "已标记位置，可修改类型与核验结论后保存"
    }

    fun editIndoor(rec: IndoorConnectionRecord) {
        indoorEditingId = rec.id
        indoorKind = rec.kind
        indoorVerdict = rec.verdict
        indoorCorridorHint = rec.corridorHint
        indoorTargetKey = rec.targetKey
        indoorTargetLabel = rec.targetLabel
        indoorNote = rec.note
        indoorPendingX = rec.x; indoorPendingY = rec.y; indoorPendingLevel = rec.level
        focusOnMap?.invoke(rec.x, rec.y)
    }

    fun saveIndoor(nowMs: Long, buildingId: Int, buildingName: String, level: Int?, origin: CalibOrigin): Boolean {
        val x = indoorPendingX; val y = indoorPendingY
        val lv = level ?: indoorPendingLevel
        if (buildingId <= 0 || buildingName.isBlank()) { toast = "请先选择楼栋并打开室内平面"; return false }
        if (lv == null) { toast = "请先选择楼层"; return false }
        if (x == null || y == null) { toast = "请先在室内平面图上标记位置"; return false }
        val existing = indoorEditingId?.let { id -> collection.indoor.firstOrNull { it.id == id } }
        val rec = IndoorConnectionRecord(
            id = existing?.id ?: newId("ind"), buildingId = buildingId, buildingName = buildingName,
            level = lv, kind = indoorKind, x = x, y = y, corridorHint = indoorCorridorHint.trim(),
            targetKey = indoorTargetKey.trim(), targetLabel = indoorTargetLabel.trim(), verdict = indoorVerdict,
            note = indoorNote.trim(), createdAtMs = existing?.createdAtMs ?: nowMs, updatedAtMs = nowMs, origin = origin,
        )
        if (!mutate(nowMs) { c ->
                c.copy(indoor = if (existing != null) c.indoor.map { if (it.id == existing.id) rec else it } else c.indoor + rec)
            }) return false
        toast = "已保存室内通行核验（独立待审核数据；不依赖室内 GPS 自动判断房间/楼层）"
        indoorPendingX = null; indoorPendingY = null; indoorEditingId = null
        indoorCorridorHint = ""; indoorTargetKey = ""; indoorTargetLabel = ""; indoorNote = ""
        syncPickMode()
        return true
    }

    fun deleteIndoor(id: String, nowMs: Long) {
        if (!mutate(nowMs) { c -> c.copy(indoor = c.indoor.filterNot { it.id == id }) }) return
        if (indoorEditingId == id) resetIndoorForm()
        toast = "已删除该室内核验记录"
    }

    // ====================================================== 记录管理

    fun updateGpsNote(id: String, note: String, nowMs: Long): Boolean =
        mutate(nowMs) { c -> c.copy(gpsPoints = c.gpsPoints.map { if (it.id == id) it.copy(note = note.trim()) else it }) }

    fun updateEntranceNote(id: String, note: String, nowMs: Long): Boolean =
        mutate(nowMs) { c -> c.copy(entrances = c.entrances.map { if (it.id == id) it.copy(note = note.trim(), updatedAtMs = nowMs) else it }) }

    fun updateRoadNote(id: String, note: String, nowMs: Long): Boolean =
        mutate(nowMs) { c -> c.copy(roads = c.roads.map { if (it.id == id) it.copy(note = note.trim(), updatedAtMs = nowMs) else it }) }

    fun updateIndoorNote(id: String, note: String, nowMs: Long): Boolean =
        mutate(nowMs) { c -> c.copy(indoor = c.indoor.map { if (it.id == id) it.copy(note = note.trim(), updatedAtMs = nowMs) else it }) }

    fun deleteGps(id: String, nowMs: Long) {
        if (!mutate(nowMs) { c -> c.copy(gpsPoints = c.gpsPoints.filterNot { it.id == id }) }) return
        toast = "已删除该 GPS 校准记录"
    }

    fun filteredGps(): List<GpsControlPoint> = collection.gpsPoints.filter { p ->
        (filterZone.isBlank() || p.zone == filterZone)
    }

    fun filteredEntrances(): List<EntranceSurveyRecord> = collection.entrances.filter { r ->
        filterBuildingId == null || r.buildingId == filterBuildingId
    }

    fun filteredRoads(): List<RoadVerifyRecord> = collection.roads

    fun filteredIndoor(): List<IndoorConnectionRecord> = collection.indoor.filter { r ->
        filterBuildingId == null || r.buildingId == filterBuildingId
    }

    // ====================================================== 导入

    fun importBytes(bytes: ByteArray, nowMs: Long): String {
        if (bytes.isEmpty()) {
            toast = "文件无法识别或不包含有效采集记录"
            return toast.orEmpty()
        }
        val incoming = CalibrationExport.parseImport(bytes)
        if (incoming == null || incoming.total == 0) {
            toast = "文件无法识别或不包含有效采集记录"
            return toast.orEmpty()
        }
        val res = CalibrationMerge.merge(collection, incoming, nowMs)
        if (!store.save(res.merged)) {
            toast = "导入失败：写回本机存储失败，现有记录未改动"
            return toast.orEmpty()
        }
        collection = res.merged
        val msg = res.summary
        toast = msg
        return msg
    }
}

enum class CalibPickMode { NONE, GPS_REF, ENTRANCE_POINT, INDOOR_POINT }
