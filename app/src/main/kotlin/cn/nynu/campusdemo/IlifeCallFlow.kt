package cn.nynu.campusdemo

import android.content.Context
import org.json.JSONObject

/**
 * 慧生活非只读操作的应用侧编排：会话、短信登录、退出、设备授权、打开链接与积分动作分发。
 *
 * 迁移自 MainActivity.AccountBridge.ilifeCall 的 switch 分支；只读操作仍由 [IlifeReadBridge] 处理。
 * 上游请求经 [IlifeGateway] 发出（生产为 [IlifeApi]）；会话与积分状态经 [IlifeStore] 持久化。
 */
internal class IlifeCallFlow(
    private val gateway: IlifeGateway,
    private val store: IlifeStore,
    private val points: IlifePointsFlow,
    private val opener: IlifeUrlOpener,
) {
    data class Reply(val data: JSONObject, val issue: String)

    fun handle(op: String, args: JSONObject): Reply {
        var data = JSONObject()
        var issue = ""
        try {
            var token = ""
            var phone = ""
            val pair = store.readSession()
            if (pair != null) {
                phone = pair.getOrNull(0) ?: ""
                token = pair.getOrNull(1) ?: ""
                pair.fill(null)
            }
            when (op) {
                "session" -> {
                    data.put("loggedIn", token.isNotEmpty()).put("phone", phone)
                }
                "sendCode" -> {
                    val reply = gateway.sendCode(
                        args.optString("phone"), args.optString("captcha"), args.optString("seed"))
                    issue = authIssue(reply, "发送短信")
                }
                "login" -> {
                    val target = args.optString("phone")
                    val reply = gateway.login(target, args.optString("sms"))
                    val code = reply.optInt("code", -999)
                    if (code == 0) {
                        val al = reply.optJSONObject("data")?.optJSONObject("al")
                        val newToken = al?.optString("token") ?: ""
                        val uid = al?.optString("uid") ?: ""
                        if (newToken.isEmpty()) {
                            issue = "登录没有返回凭证，请重试"
                        } else {
                            store.saveSession(target, newToken)
                            try {
                                gateway.setUseScore(newToken, 1)
                            } catch (_: Exception) { }
                            if (uid.isNotEmpty()) store.saveUid(uid)
                            data.put("loggedIn", true).put("phone", target).put("uid", uid)
                        }
                    } else {
                        issue = authIssue(reply, "登录")
                    }
                }
                "logout" -> {
                    store.forgetSession()
                    data.put("loggedIn", false)
                }
                "start" -> {
                    if (token.isEmpty()) {
                        issue = "请先登录慧生活"
                    } else {
                        try {
                            gateway.setUseScore(token, 1)
                        } catch (_: Exception) { }
                        val reply = gateway.start(args.optString("did"), token)
                        val code = reply.optInt("code", -999)
                        if (code != 0) issue = CampusServiceMessages.water(code, reply.optString("msg"))
                    }
                }
                "end" -> {
                    if (token.isEmpty()) {
                        issue = "请先登录慧生活"
                    } else {
                        val reply = gateway.end(args.optString("did"), token)
                        val code = reply.optInt("code", -999)
                        if (code != 0) issue = CampusServiceMessages.water(code, reply.optString("msg"))
                    }
                }
                "openUrl" -> {
                    val url = args.optString("url", "")
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        issue = "链接无效"
                    } else {
                        opener.open(url)
                    }
                }
                "points" -> {
                    if (token.isEmpty()) {
                        issue = "请先登录慧生活"
                    } else {
                        try {
                            val action = args.optString("action", "load")
                            data = when (action) {
                                "signin" -> points.signIn(token, args)
                                "run" -> points.run(token)
                                "status" -> points.status()
                                else -> points.load(token)
                            }
                        } catch (error: IlifePointsException) {
                            issue = error.message ?: ""
                        }
                    }
                }
                else -> issue = "未知操作"
            }
        } catch (_: Exception) {
            issue = "网络异常，请稍后重试"
        }
        return Reply(data, issue)
    }

    private fun authIssue(reply: JSONObject, action: String): String {
        val code = reply.optInt("code", -999)
        val message = reply.optString("msg")
        // A sign-in response does not establish any previous dispensing/settlement state.
        if (code != 0 && (code == -2 || "结算" in message)) return "${action}暂未成功，请稍后重试（$code）"
        return CampusServiceMessages.water(code, message)
    }

    companion object {
        /** 按宿主环境组装生产流程：真实网关、私有凭据库与 SharedPreferences("ilife")。 */
        @JvmStatic
        fun live(
            context: Context,
            vault: LearningVault?,
            progress: IlifeProgress,
            opener: IlifeUrlOpener,
        ): IlifeCallFlow {
            val store = IlifePrefsStore(context, vault)
            val points = IlifePointsFlow(
                IlifeApi,
                store,
                progress,
                IlifeClock { System.currentTimeMillis() },
                IlifeSleeper(::sleepInterruptibly),
            )
            return IlifeCallFlow(IlifeApi, store, points, opener)
        }
    }
}
