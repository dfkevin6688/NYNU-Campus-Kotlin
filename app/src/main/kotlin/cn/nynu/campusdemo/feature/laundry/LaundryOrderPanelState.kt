package cn.nynu.campusdemo.feature.laundry

/** 由 LaundrySliceScreen 顶层持有的订单面板请求；不随门禁分支切换而丢失。 */
internal data class LaundryOrderPanelRequest(
    val favoriteDeviceId: String? = null,
    val initialQr: String? = null,
)

/** 订单面板普通关闭或终态完成后，按当前已回到的页面刷新首页收藏或收藏列表。 */
internal fun refreshLaundryAfterOrder(machine: LaundrySliceMachine) {
    if (machine.state.gate !is LaundryGate.Ready) return
    when (machine.state.screen) {
        LaundryScreen.HOME -> machine.refreshHomeFavorites()
        LaundryScreen.FAVORITES -> machine.refreshFavorites()
        else -> Unit
    }
}
