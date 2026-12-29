package cn.nynu.campusdemo.feature.academic

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.core.model.validOwner

internal data class FitnessItem(
    val name: String,
    val score: String?,
    val grade: String?,
    val measurement: String?,
) {
    val hasResult get() = score != null || grade != null || measurement != null
}

internal sealed interface FitnessResult {
    data class Scores(
        val total: String?,
        val grade: String?,
        val incomplete: Boolean,
        val items: List<FitnessItem>,
    ) : FitnessResult
    data object Empty : FitnessResult
    enum class Failure : FitnessResult {
        Network, Login, DifferentStudent, UnverifiedStudent, Format, BlockedPage, Cancelled,
        PageTimeout, UnexpectedPage, SchoolSync, CampusLogin, Unavailable, WebViewUnavailable;

        val requiresSchoolAccount get() = this == Login || this == CampusLogin
        val invalidatesFitnessResult get() = requiresSchoolAccount || this == Unavailable ||
            this == DifferentStudent || this == UnverifiedStudent
    }
}

internal fun fitnessCampusReadBlock(login: LoginState, schoolSync: Boolean): FitnessResult.Failure? =
    when (login) {
        LoginState.SignedIn -> if (schoolSync) FitnessResult.Failure.SchoolSync else null
        LoginState.Expired, LoginState.SignedOut -> FitnessResult.Failure.CampusLogin
        LoginState.ReadFailure, LoginState.Restoring -> FitnessResult.Failure.Unavailable
    }

private val fitnessItems = listOf(
    "bmi" to "身高体重（BMI）",
    "vc" to "肺活量",
    "jump" to "立定跳远",
    "sit_and_reach" to "坐位体前屈",
    "pull_and_sit" to "引体向上／仰卧起坐",
    "50m" to "50 米跑",
    "run" to "耐力跑",
)

private fun JSONObject.fitnessText(key: String): String? {
    val value = opt(key)
    return when (value) {
        is String, is Number -> value.toString().trim().takeIf {
            it.isNotEmpty() && it.length <= 80 && it !in setOf("-", "--", "—", "null")
        }
        else -> null
    }
}

private fun JSONObject.fitnessOne(key: String) =
    fitnessText(key)?.toBigDecimalOrNull()?.compareTo(java.math.BigDecimal.ONE) == 0

internal fun parseFitnessScores(body: String, owner: String): FitnessResult {
    val reply = try {
        JSONObject(body)
    } catch (_: JSONException) {
        return FitnessResult.Failure.Format
    }
    if (!reply.fitnessOne("status")) {
        val message = reply.fitnessText("msg") ?: reply.fitnessText("message")
        return if (message?.contains("登录信息失效") == true) FitnessResult.Failure.Login
        else FitnessResult.Failure.Format
    }

    val payload = reply.opt("data")
    val empty = when (payload) {
        is JSONArray -> payload.length() == 0
        is JSONObject -> payload.length() == 0
        is String -> payload.isBlank()
        else -> payload === JSONObject.NULL
    }
    if (empty) return FitnessResult.Empty
    val data = payload as? JSONObject ?: return FitnessResult.Failure.Format
    val student = data.fitnessText("student_num")
    if (student == null || !validOwner(student) || !validOwner(owner)) {
        return FitnessResult.Failure.UnverifiedStudent
    }
    if (!student.equals(owner, ignoreCase = true)) return FitnessResult.Failure.DifferentStudent

    val incomplete = data.fitnessOne("lack_show_score_msg")
    val total = data.fitnessText("total_score").takeUnless { incomplete }
    val grade = data.fitnessText("total_grade").takeUnless { incomplete }
    val items = fitnessItems.map { (prefix, name) ->
        FitnessItem(name, data.fitnessText("${prefix}_score"), data.fitnessText("${prefix}_grade"),
            data.fitnessText("${prefix}_class"))
    }
    if (!incomplete && total == null && grade == null && items.none { it.hasResult }) {
        return FitnessResult.Empty
    }
    return FitnessResult.Scores(total, grade, incomplete, items)
}

/** Compare the exact request instance, even if the user switches back to the same year. */
internal class FitnessRequestFence(private val owner: String, private val canRead: () -> Boolean) {
    class Request(val owner: String, val year: Int, val allowSchoolVerification: Boolean)

    private var active: Request? = null

    fun start(year: Int, allowSchoolVerification: Boolean = false): Request =
        Request(owner, year, allowSchoolVerification).also { active = it }

    fun permits(request: Request): Boolean = active === request && canRead()

    fun clear() {
        active = null
    }
}
