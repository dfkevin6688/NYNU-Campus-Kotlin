package cn.nynu.campusdemo.feature.learning

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

/**
 * 学习通原生登录/管理页的纯展示与宿主入口规则（无 Android / Compose 依赖，可 JVM 测试）。
 *
 * Compose 只读取 [LearningAccountPresentation] 与 [LearningAccountState]；入口命令、native 缓存事实、
 * `LearningVault.status()` 位图、`AccountSync` 回填结果的映射都集中在这里，便于合成测试与宿主接线。
 */

/** 登录/管理页的可见状态摘要（新原生文案，不沿用旧 JS 页面文案）。 */
internal data class LearningAccountPresentation(
    val statusTitle: String,
    val statusDetail: String,
    val formTitle: String,
    val submitLabel: String,
    val rememberDetail: String,
    val autoRenewDetail: String,
    /** 进行中（Authorizing/Verifying）时隐藏表单，只展示进度/验证状态。 */
    val showForm: Boolean,
    /** 已连接时提供重新登录入口。 */
    val showConnectedAction: Boolean,
    val rememberSwitchEnabled: Boolean,
    val autoRenewSwitchEnabled: Boolean,
    val canForgetPassword: Boolean,
    val canClearCredentials: Boolean,
)

internal fun learningAccountPresentation(state: LearningAccountState): LearningAccountPresentation {
    val time = learningAccountTime(state.session.lastSyncedAt)
    val credentials = state.credentials
    val (statusTitle, statusDetail) = when (state.status) {
        LearningAccountStatus.SignedOut ->
            "未登录学习通" to "使用手机号和学习通密码登录，登录后同步本期待办。"
        LearningAccountStatus.SavedCredentials ->
            "已保存学习通密码" to "输入密码即可登录；如需更换账号，请修改手机号。"
        LearningAccountStatus.Connected ->
            "已连接学习通" to (time?.let { "上次同步：$it" } ?: "已连接，尚未同步待办。")
        LearningAccountStatus.ReauthRequired ->
            "学习通会话已失效" to (time?.let { "需要重新登录；上次同步（$it）的待办已保留。" } ?: "需要重新登录；已保留上次同步的待办。")
        LearningAccountStatus.Authorizing ->
            "正在登录学习通…" to "正在通过学习通官方页面登录，请稍候。"
        LearningAccountStatus.AwaitingVerification ->
            "等待完成学习通验证" to "请在官方验证页面完成验证码或安全验证。"
        LearningAccountStatus.Error ->
            "登录未完成" to (state.error?.takeIf(String::isNotBlank) ?: "请重试。")
    }
    val relogin = state.status == LearningAccountStatus.Connected || state.status == LearningAccountStatus.ReauthRequired
    return LearningAccountPresentation(
        statusTitle = statusTitle,
        statusDetail = statusDetail,
        formTitle = if (relogin) "重新登录学习通" else "登录学习通",
        submitLabel = if (relogin) "重新登录" else "登录",
        rememberDetail = when {
            credentials.saved && credentials.autoRenew -> "已在本机加密保存密码，自动续登已开启。"
            credentials.saved -> "已在本机加密保存密码，自动续登未开启。"
            credentials.remember -> "已开启，下次密码登录成功后加密保存。"
            else -> "未开启；登录成功后不会保存密码，并会清除本机旧密码。"
        },
        autoRenewDetail = when {
            !credentials.saved -> "需要先保存密码才能开启。"
            credentials.autoRenew -> "会话失效时会用已保存密码自动续登；遇到官方验证仍需手动完成。"
            else -> "已关闭；会话失效后需手动重新登录。"
        },
        showForm = !state.busy,
        showConnectedAction = state.status == LearningAccountStatus.Connected,
        rememberSwitchEnabled = !state.busy,
        autoRenewSwitchEnabled = !state.busy && (credentials.canAutoRenew || credentials.autoRenew),
        canForgetPassword = !state.busy && credentials.saved,
        canClearCredentials = !state.busy && (credentials.settingsRemember || credentials.autoRenew),
    )
}

private val learningAccountTimeFormat = DateTimeFormatter.ofPattern("M月d日 HH:mm")

/** 上次同步时间的展示文案（固定校园时区，避免跟随设备时区变化）。 */
internal fun learningAccountTime(at: Long?, zone: ZoneId = ZoneId.of("Asia/Shanghai")): String? =
    at?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).format(learningAccountTimeFormat) }

/** 任务页 `openService("tasks", command)` 的入口：`login`/`manage` 沿用旧命令，`account` 为直达别名。 */
internal fun isLearningAccountCommand(command: String?): Boolean =
    command == "login" || command == "manage" || command == "account"

/** 宿主 `LearningVault.status()` 位图 → [LearningCredentials]：1 已保存 / 2 自动续登 / 4 记住开启。 */
internal fun learningCredentialsFromStatus(bits: Int): LearningCredentials {
    val saved = (bits and 1) != 0
    return LearningCredentials(
        saved = saved,
        remember = saved || (bits and 4) != 0,
        autoRenew = saved && (bits and 2) != 0,
    )
}

/** 宿主 native 学习缓存 → 登录页初始 [LearningSession]（connected / authRequired / homework.synced）。 */
internal fun learningAccountSession(cache: JSONObject?): LearningSession {
    val connected = cache?.optBoolean("connected") == true
    val reauthRequired = cache?.optBoolean("authRequired") == true
    val synced = (cache?.optJSONObject("homework")?.opt("synced") as? Number)?.toLong()?.takeIf { it > 0 }
    return LearningSession(connected = connected, reauthRequired = reauthRequired, lastSyncedAt = synced)
}

/**
 * 登录成功后的 native 缓存变换：只把当前 scope 的 connected/authRequired 改为已连接；
 * 保留已有 homework/pick 等数据（新规则：登录成功后仍保留上次待办，直到下次同步覆盖）。
 * 与 `markManualLearningLoginRequired` 一样，不同 scope 的旧缓存不会被写回。
 */
internal fun learningAccountConnectedState(old: JSONObject?, scope: String): JSONObject =
    (old?.takeIf { it.optString("scope") == scope }?.let { JSONObject(it.toString()) } ?: JSONObject())
        .put("scope", scope)
        .put("connected", true)
        .put("authRequired", false)

/**
 * 官方 `AccountSync` 的登录 scope：`catalog=true`，只取课程目录/确认登录，不读作业。
 * 这样登录页不重复占用任务读取与合并链路；返回待办后由现有同步流程刷新待办。
 */
internal fun learningAccountLoginOptions(start: LocalDate): String =
    JSONObject().put("start", start.toString()).put("names", JSONArray()).put("catalog", true).toString()

/**
 * 官方 `AccountSync.Host.syncComplete(data, issue, auth)` → [LearningAuthOutcome]。
 *  - issue 非空：取消 / 超时单独归类（不置需要重新登录）；其余按官方 `auth` 决定是否 `reauthRequired`；
 *  - issue 为空且 data 为空 → 失败；
 *  - 成功时读取 `remembered`（存在且为布尔）与 `synced`（正数）；catalog 模式通常没有 `synced`。
 */
internal fun learningAccountOutcome(data: JSONObject?, issue: String?, auth: Boolean): LearningAuthOutcome {
    val text = issue?.trim().orEmpty()
    if (text.isNotEmpty()) {
        return when {
            text.contains("取消") -> LearningAuthOutcome.Cancelled(text)
            learningAccountTimeout(text) -> LearningAuthOutcome.TimedOut(text)
            else -> LearningAuthOutcome.Failed(text, reauthRequired = auth)
        }
    }
    if (data == null) {
        return LearningAuthOutcome.Failed("学习通未返回登录结果，请重试", reauthRequired = auth)
    }
    val remembered = if (data.has("remembered") && data.opt("remembered") is Boolean) data.optBoolean("remembered") else null
    val synced = (data.opt("synced") as? Number)?.toLong()?.takeIf { it > 0 }
    return LearningAuthOutcome.Success(remembered = remembered, syncedAt = synced)
}

private fun learningAccountTimeout(message: String): Boolean =
    message.contains("超时") || message.contains("超过响应时间") || message.contains("时限")
