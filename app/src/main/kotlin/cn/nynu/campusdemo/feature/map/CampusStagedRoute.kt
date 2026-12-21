package cn.nynu.campusdemo.feature.map

/**
 * P4.12 室内外逐段导航（自动规划、用户手动确认切换）。
 *
 * 流程：室外导航至已核实入口附近 → 提示“是否已进入教学楼？”→ 用户确认 → 展示入口楼层并引导至楼梯/电梯
 * → 用户确认已到达目标楼层 → 展示目标楼层室内路线 → 用户确认到达目标房间。
 * 任何阶段都不自动推断“已进入建筑 / 已到某层 / 已到房间”；没有已确认入口时保持室外局部路线与手动室内预览。
 */
internal enum class StagedNavStage(val label: String) {
    IDLE("未开始"),
    OUTDOOR("室外步行至建筑入口"),
    INDOOR_VERTICAL("室内前往楼梯/电梯"),
    INDOOR_ROOM("室内步行至目标房间"),
    DONE("已确认到达"),
}

internal data class StagedNavPlan(
    val buildingId: Int,
    val buildingName: String,
    val targetRoomLabel: String,
    val targetRoomKey: String,
    val entrance: MapBuildingEntrance?,
    val entranceFloor: Int?,
    val indoorStartLabel: String,
    val indoorRoute: IndoorRoute?,
    val targetFloor: Int?,
    /** 仅在“入口已现场确认 + 入口楼层与室内路线起点一致 + 室内路线可达”时为 true。 */
    val ready: Boolean,
    val notices: List<String>,
) {
    val verticalHint: String
        get() = indoorRoute?.steps?.firstOrNull { "楼梯" in it || "电梯" in it } ?: "楼梯或电梯"
    val targetFloorLabel: String get() = targetFloor?.let(::stagedFloorLabel) ?: "目标楼层"
    val entranceFloorLabel: String get() = entranceFloor?.let(::stagedFloorLabel) ?: "入口楼层"
    val roomLabel: String
        get() = targetRoomLabel.ifBlank { indoorRoute?.endLabel?.takeIf { it.isNotBlank() } ?: "目标房间" }
}

internal data class StagedTransition(
    val stage: StagedNavStage,
    val accepted: Boolean,
    val notice: String,
    val focusFloor: Int? = null,
)

internal fun stagedFloorLabel(level: Int): String = if (level < 0) "地下${-level}层" else "${level + 1}楼"

internal object StagedNavigationPlanner {
    const val ENTRANCE_PROMPT_BASE_M = 25f

    fun buildPlan(
        info: MapBuildingInfo?,
        entrance: MapBuildingEntrance?,
        indoorRoute: IndoorRoute?,
        targetRoomLabel: String,
        targetRoomKey: String,
        indoorStartKey: String? = null,
    ): StagedNavPlan? {
        if (info == null) return null
        val usable = entrance != null && entrance.buildingId == info.id && entrance.usableAsDailyEndpoint
        if (!usable) {
            return StagedNavPlan(
                info.id, info.name, targetRoomLabel, targetRoomKey, null, null, "", null, null, ready = false,
                notices = listOf("建筑入口尚未现场核实：保持室外路线到附近公共道路，未自动进入建筑或判断楼层。"),
            )
        }
        val e = entrance!!
        val floor = e.level
        val notices = ArrayList<String>()
        val ir = indoorRoute
        val sameStartFloor = ir != null && ir.ok && ir.startLevel != null && ir.startLevel == floor
        val nodeMatches = e.indoorNodeKey.isBlank() || indoorStartKey == null || indoorStartKey == e.indoorNodeKey
        if (ir == null || !ir.ok || ir.endLevel == null || !sameStartFloor || !nodeMatches) {
            notices.add(
                when {
                    ir == null || !ir.ok -> "入口已现场确认，但室内通行路线不可用（缺少走廊/楼梯/电梯对齐证据）；保持室外段，可手动选择室内起点预览。"
                    !sameStartFloor -> "入口所在楼层（${stagedFloorLabel(floor)}）与室内路线起点楼层（${ir.startLevel?.let(::stagedFloorLabel) ?: "未知"}）不一致；需现场确认入口连接后再自动衔接。"
                    else -> "入口登记连接点与室内路线起点不一致；保持室外段，暂不自动衔接。"
                },
            )
            return StagedNavPlan(
                info.id, info.name, targetRoomLabel, targetRoomKey, e, floor, "", null, null, ready = false, notices = notices,
            )
        }
        notices.add(
            "入口已现场确认（${e.name.ifBlank { "建筑入口" }}，位于${stagedFloorLabel(floor)}）：" +
                "走近入口后请手动确认“是否已进入${info.name}”，之后每层/每段由你确认推进，应用不会自动猜测。",
        )
        return StagedNavPlan(
            buildingId = info.id, buildingName = info.name, targetRoomLabel = targetRoomLabel, targetRoomKey = targetRoomKey,
            entrance = e, entranceFloor = floor, indoorStartLabel = ir.startLabel, indoorRoute = ir,
            targetFloor = ir.endLevel, ready = true, notices = notices,
        )
    }

    /** 是否提示“是否已进入<建筑>？”（仅提示，不自动切换；需要入口已确认且在入口附近/室外段接近终点）。 */
    fun shouldPromptEntrance(
        stage: StagedNavStage, plan: StagedNavPlan?, distanceToEntranceM: Float?, accuracyM: Float?, remainingOutdoorM: Float?,
    ): Boolean {
        if (stage != StagedNavStage.OUTDOOR || plan?.ready != true) return false
        val d = distanceToEntranceM ?: return false
        if (!d.isFinite() || d < 0f) return false
        val threshold = ENTRANCE_PROMPT_BASE_M + (accuracyM ?: 10f).coerceIn(0f, 30f) * 0.5f
        if (d > threshold) return false
        return remainingOutdoorM == null || remainingOutdoorM <= 45f
    }

    fun confirmEntered(stage: StagedNavStage, plan: StagedNavPlan?): StagedTransition {
        if (stage != StagedNavStage.OUTDOOR) {
            return StagedTransition(stage, false, "当前阶段无需确认进入建筑")
        }
        if (plan?.ready != true || plan.entranceFloor == null) {
            return StagedTransition(stage, false, plan?.notices?.firstOrNull() ?: "缺少已确认入口或室内路线，无法进入逐段引导")
        }
        return StagedTransition(
            stage = StagedNavStage.INDOOR_VERTICAL, accepted = true, focusFloor = plan.entranceFloor,
            notice = "已确认进入${plan.buildingName}：入口在${plan.entranceFloorLabel}，请按室内路线前往${plan.verticalHint}",
        )
    }

    fun confirmReachedFloor(stage: StagedNavStage, plan: StagedNavPlan?): StagedTransition {
        if (stage != StagedNavStage.INDOOR_VERTICAL) return StagedTransition(stage, false, "当前阶段无需确认楼层")
        if (plan?.ready != true || plan.targetFloor == null) {
            return StagedTransition(stage, false, "室内路线不可用，无法进入目标楼层引导")
        }
        return StagedTransition(
            stage = StagedNavStage.INDOOR_ROOM, accepted = true, focusFloor = plan.targetFloor,
            notice = "已确认到达${plan.targetFloorLabel}：显示本层室内路线，请前往${plan.roomLabel}",
        )
    }

    fun confirmArrivedRoom(stage: StagedNavStage, plan: StagedNavPlan?): StagedTransition {
        if (stage != StagedNavStage.INDOOR_ROOM) return StagedTransition(stage, false, "当前阶段无需确认到达房间")
        val room = plan?.roomLabel ?: "目标房间"
        return StagedTransition(StagedNavStage.DONE, true, "已确认到达$room，可结束导航")
    }

    /** 入口/室内路线失效或目标变更后的降级：已进入室内引导阶段时退回室外模式，不假装仍在室内。 */
    fun degrade(stage: StagedNavStage, plan: StagedNavPlan?, reason: String): Pair<StagedNavStage, String?> {
        if (plan?.ready == true) return stage to null
        if (stage == StagedNavStage.INDOOR_VERTICAL || stage == StagedNavStage.INDOOR_ROOM || stage == StagedNavStage.DONE) {
            return StagedNavStage.OUTDOOR to "建筑入口或室内路线已不可用（$reason），已退回室外步行模式；可手动选择室内起点预览。"
        }
        return stage to null
    }

    fun initialStage(navigating: Boolean, plan: StagedNavPlan?): StagedNavStage =
        if (navigating && plan?.ready == true) StagedNavStage.OUTDOOR else StagedNavStage.IDLE
}
