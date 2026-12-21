package cn.nynu.campusdemo.feature.map

/**
 * P4.5.5 统一返回决策：系统返回键与左上角返回按钮共用同一入口，避免两处顺序漂移或状态残留。
 *
 * 顺序：候选弹窗 → 取消地图选点 → 搜索层 → 结束导航 → 清除室内路线 → 收起路线面板
 * → 退出室内回楼栋 → 清除楼栋/点位选中 → 清除全景选中 → 清除点位分组 → 清除分类 → 回全校 → 退出地图。
 */
internal fun handleCampusMapBack(state: CampusMapUiState, vm: CampusMapViewModel, onClose: () -> Unit) {
    when {
        state.searchOpen -> vm.closeSearch()
        state.tapCandidates.isNotEmpty() -> vm.dismissTapCandidates()
        state.navPick != null -> vm.setNavPick(null)
        state.navNavigating -> vm.endLiveNavigation()
        state.indoor && state.sameFloorOpen -> vm.setSameFloorOpen(false)
        state.indoor && state.indoorRoute != null -> vm.clearIndoorRoute()
        state.navPanelOpen -> vm.setNavPanel(false)
        state.indoor -> vm.backToBuilding()
        state.selectedBuildingId != 0 || state.selectedPointId != 0 -> vm.clearSelection()
        state.selectedPanoramaId.isNotBlank() -> vm.clearPanoramaSelection()
        state.pointGroup != null -> vm.selectPointGroup(null)
        state.category != null -> vm.selectCategory(null)
        state.zone != "all" -> vm.restoreZone("all")
        else -> onClose()
    }
}
