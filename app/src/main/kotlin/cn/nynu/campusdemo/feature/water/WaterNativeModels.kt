package cn.nynu.campusdemo.feature.water

import cn.nynu.campusdemo.services
import android.content.Context
import android.content.SharedPreferences
import cn.nynu.campusdemo.CampusServiceMessages
import cn.nynu.campusdemo.IlifeCallFlow
import cn.nynu.campusdemo.IlifeProgress
import cn.nynu.campusdemo.IlifeReadApi
import cn.nynu.campusdemo.IlifeReadResponses
import cn.nynu.campusdemo.IlifeUrlOpener
import cn.nynu.campusdemo.LearningVault
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

internal enum class WaterStage { CHECKING, TERMS, LOGIN, READY }

internal data class WaterBillRow(
    val id: String,
    val amount: String,
    val time: String,
    val msg: String,
    val millis: Long,
    val did: String = "",
    val volumeMl: Int? = null,
)

internal fun waterTemperature(name: String, remark: String = ""): String? {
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

internal data class WaterFav(val did: String, val label: String, val deviceName: String = label)

internal data class WaterPointItem(val name: String, val score: Int, val status: String, val reason: String)

internal data class WaterBillDetail(
    val id: String,
    val amount: String,
    val discount: String,
    val msg: String,
    val deviceName: String,
    val time: String,
)

internal const val WATER_START_HINT = "请在饮水机上按「启动」，接完按「结算」。"

internal data class WaterNativeState(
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
    val score: Int? = null,
    val favorites: List<WaterFav> = emptyList(),
    val pointsBusy: Boolean = false,
    val pointsItems: List<WaterPointItem> = emptyList(),
    val pointsDone: Boolean = false,
    val pointsGained: Int = 0,
    val pointsNote: String = "",
    val pointsDayLocked: Boolean = false,
    val pointsDeadline: Long = 0L,
    val billDetail: WaterBillDetail? = null,
) {
    /** 界面可见的忙碌状态：静默刷新不算。 */
    val working: Boolean get() = busy && !silent
}

/**
 * Native 慧生活798 (喝水) page state machine — the Kotlin replacement for `water.js`.
 *
 * Endpoints and behaviour follow `docs/慧生活接口-逆向结果.md`: QR → did (`/q/<n>/<did>`),
 * `/dev/start` only authorizes the account on the terminal (water output/settlement stay on the
 * machine), `/ui/app/dev/status` gives online/running/out for live readings, `/bill/lst-owner`
 * gives bills, `payment` is post-discount and may be 0.0 while points pay the rest.
 * All calls reuse the existing Kotlin flows (IlifeCallFlow / IlifeReadApi / Water* snapshots).
 * Native state (terms, favorites) lives in SharedPreferences("water-native").
 */
