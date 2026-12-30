package cn.nynu.campusdemo.feature.water

import java.time.LocalDate

enum class WaterStage { CHECKING, TERMS, LOGIN, READY }

data class WaterBillRow(
    val id: String,
    val amount: String,
    val time: String,
    val msg: String,
    val millis: Long,
    val did: String = "",
    val volumeMl: Int? = null,
)

fun waterTemperature(name: String, remark: String = ""): String? {
    val hot = '热' in remark
    val cold = '冷' in remark
    return when {
        hot && !cold -> "热水"
        cold && !hot -> "冷水"
        else -> when (name.trimEnd().lastOrNull()) {
            '1' -> "热水"
            '2' -> "冷水"
            else -> null
        }
    }
}

data class WaterFav(val did: String, val label: String, val deviceName: String = label)


data class WaterBillDetail(
    val id: String,
    val amount: String,
    val discount: String,
    val msg: String,
    val deviceName: String,
    val time: String,
)

const val WATER_START_HINT = "请在饮水机上按「启动」，接完按「结算」。"

data class WaterNativeState(
    val stage: WaterStage = WaterStage.CHECKING,
    val busy: Boolean = false,
    /** busy 来自进入页面/回到前台时的后台静默刷新：不显示加载动画，也不禁用界面操作。 */
    val silent: Boolean = false,
    val message: String = "",
    val error: String = "",
    val phone: String = "",
    val sentPhone: String = "",
    val captchaUrl: String = "",
    val did: String = "",
    val deviceName: String = "",
    val deviceAddress: String = "",
    val cash: Double? = null,
    val gift: Double? = null,
    val favorite: Boolean = false,
    val online: Int? = null,
    val running: Int? = null,
    val out: Double? = null,
    val authorized: Boolean = false,
    val pourEnded: Boolean = false,
    val measuredMl: Int? = null,
    val estimatedLiters: Double? = null,
    val bills: List<WaterBillRow> = emptyList(),
    val billsLoaded: Boolean = false,
    val billsIssue: String = "",
    val todayCents: Long? = null,
    val todayDay: LocalDate? = null,
    val favorites: List<WaterFav> = emptyList(),
    val billDetail: WaterBillDetail? = null,
) {
    /** 界面可见的忙碌状态：静默刷新不算。 */
    val working: Boolean get() = busy && !silent
}
