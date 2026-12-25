package cn.nynu.campusdemo.feature.map

/** 相机自动取景所依赖的选中维度快照：用来区分“切到别的目标”和“只是取消了选中”。 */
data class MapFramingSelection(
    val zone: String = "all",
    val buildingId: Int = 0,
    val pointId: Int = 0,
    val pkg: Int = 0,
    val floorLevel: Int? = null,
    val panoramaId: String = "",
) {
    /**
     * 是否只是从“有选中（楼栋/点位/室内）”回到“什么都没选”且分区未变：
     * 此时只收起选中卡片，应保持用户当前看到的地图范围，不再重新取景到分区。
     * 新选中了全景（[panoramaId] 非空）不算，交给全景自己的取景逻辑。
     */
    fun clearedSelection(next: MapFramingSelection): Boolean {
        if (zone != next.zone) return false
        val hadSelection = buildingId != 0 || pointId != 0 || pkg != 0 || floorLevel != null
        val nextHasSelection = next.buildingId != 0 || next.pointId != 0 || next.pkg != 0 ||
            next.floorLevel != null || next.panoramaId.isNotBlank()
        return hadSelection && !nextHasSelection
    }
}
