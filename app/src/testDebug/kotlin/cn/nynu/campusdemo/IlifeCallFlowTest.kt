package cn.nynu.campusdemo

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IlifeCallFlowTest {
    private fun args(vararg pairs: Pair<String, Any?>): JSONObject =
        JSONObject().apply { for ((key, value) in pairs) put(key, value) }

    private fun IlifeCallFlow.Reply.emptyData() = data.length() == 0

    @Test fun sessionReportsSavedPhoneAndWipesTheReturnedPair() {
        val rig = IlifeTestRig()
        rig.store.session = arrayOf("13800000000", "synthetic-token")
        val signedIn = rig.flow.handle("session", JSONObject())
        assertEquals("", signedIn.issue)
        assertTrue(signedIn.data.getBoolean("loggedIn"))
        assertEquals("13800000000", signedIn.data.getString("phone"))
        assertTrue(rig.store.lastReadArray!!.all { it == null } && rig.store.lastReadArray!!.size == 2)

        rig.store.session = null
        val signedOut = rig.flow.handle("session", JSONObject())
        assertEquals("", signedOut.issue)
        assertFalse(signedOut.data.getBoolean("loggedIn"))
        assertEquals("", signedOut.data.getString("phone"))
    }

    @Test fun sendCodeMapsProviderErrorsThroughExistingWaterMessages() {
        val rig = IlifeTestRig()
        rig.gateway.onSendCode = { _, _, _ -> JSONObject().put("code", -98).put("msg", "synthetic") }
        val failed = rig.flow.handle("sendCode", args("phone" to "13800000000", "captcha" to "1234", "seed" to "0.1"))
        assertEquals(CampusServiceMessages.water(-98, "synthetic"), failed.issue)
        assertEquals(0, failed.data.length())

        rig.gateway.onSendCode = { _, _, _ -> JSONObject().put("code", 0).put("msg", "ok") }
        val ok = rig.flow.handle("sendCode", args("phone" to "13800000000", "captcha" to "1234", "seed" to "0.1"))
        assertEquals("", ok.issue)
        assertEquals(0, ok.data.length())
    }

    @Test fun signInDoesNotTreatProviderMinusTwoAsUnsettledWater() {
        val rig = IlifeTestRig()
        val oldSession = arrayOf<String?>("13800000000", "old-synthetic-token")
        rig.store.session = oldSession
        rig.gateway.onSendCode = { _, _, _ -> JSONObject().put("code", -2).put("msg", "合成异常") }
        rig.gateway.onLogin = { _, _ -> JSONObject().put("code", -2).put("msg", "未结算") }
        assertEquals("发送短信暂未成功，请稍后重试（-2）", rig.flow.handle("sendCode", JSONObject()).issue)
        assertEquals("登录暂未成功，请稍后重试（-2）", rig.flow.handle("login", JSONObject()).issue)
        assertTrue(rig.store.savedSessions.isEmpty())
        rig.gateway.onLogin = { _, _ -> JSONObject().put("code", 73).put("msg", "请在饮水机结算") }
        assertEquals("登录暂未成功，请稍后重试（73）", rig.flow.handle("login", JSONObject()).issue)
        rig.gateway.onLogin = { _, _ -> JSONObject().put("code", 73).put("msg", "短信验证码不正确") }
        assertEquals("短信验证码不正确", rig.flow.handle("login", JSONObject()).issue)
        rig.gateway.onStart = { _, _ -> JSONObject().put("code", -2) }
        assertEquals(CampusServiceMessages.water(-2, null), rig.flow.handle("start", JSONObject()).issue)
    }

    @Test fun loginStoresVaultAndToleratesScoreSwitchFailure() {
        val rig = IlifeTestRig()
        rig.gateway.onLogin = { _, _ ->
            JSONObject().put("code", 0).put("data", JSONObject().put("al",
                JSONObject().put("token", "new-synthetic-token")))
        }
        rig.gateway.onSetUseScore = { _, _ -> throw IOException("synthetic score switch failure") }
        val reply = rig.flow.handle("login", args("phone" to "13800000000", "sms" to "123456"))
        assertEquals("", reply.issue)
        assertTrue(reply.data.getBoolean("loggedIn"))
        assertEquals("13800000000", reply.data.getString("phone"))
        assertEquals(listOf("13800000000" to "new-synthetic-token"), rig.store.savedSessions)
        assertEquals(listOf("setUseScore:1"), rig.gateway.log.filter { it.startsWith("setUseScore") })
    }

    @Test fun loginWithoutTokenKeepsExistingSessionAndReportsIssue() {
        val rig = IlifeTestRig()
        rig.store.session = arrayOf("13800000000", "old-synthetic-token")
        rig.gateway.onLogin = { _, _ -> JSONObject().put("code", 0).put("data", JSONObject().put("al", JSONObject())) }
        val reply = rig.flow.handle("login", args("phone" to "13800000000", "sms" to "123456"))
        assertEquals("登录没有返回凭证，请重试", reply.issue)
        assertTrue(reply.emptyData())
        assertTrue(rig.store.savedSessions.isEmpty())
        assertFalse(rig.gateway.log.any { it.startsWith("setUseScore") })
    }

    @Test fun loginFailureMapsProviderMessageAndKeepsSavedSessionUntouched() {
        val rig = IlifeTestRig()
        rig.store.session = arrayOf("13800000000", "old-synthetic-token")
        rig.gateway.onLogin = { _, _ -> JSONObject().put("code", -21).put("msg", "synthetic") }
        val reply = rig.flow.handle("login", args("phone" to "13800000000", "sms" to "123456"))
        assertEquals(CampusServiceMessages.water(-21, "synthetic"), reply.issue)
        assertTrue(rig.store.savedSessions.isEmpty())
        assertTrue(reply.emptyData())
    }

    @Test fun logoutFailureKeepsTheFailureVisible() {
        val rig = IlifeTestRig()
        rig.store.session = arrayOf("synthetic-a", "session-a")
        rig.store.allowForget = false
        val reply = rig.flow.handle("logout", JSONObject())
        assertTrue(reply.issue.isNotBlank())
        assertFalse(reply.data.has("loggedIn"))
        assertEquals("session-a", rig.store.session?.get(1))
    }

    @Test fun lateLoginOrExpiryDoesNotReplaceAnotherWaterSession() {
        val rig = IlifeTestRig()
        val captured = rig.store.sessionRevision()
        rig.gateway.onLogin = { _, _ ->
            rig.store.saveSession("synthetic-b", "session-b", captured)
            JSONObject().put("code", 0).put("data", JSONObject()
                .put("al", JSONObject().put("token", "session-a")))
        }
        assertTrue(rig.flow.handle("login", args("phone" to "synthetic-a", "sms" to "000000")).issue.isNotBlank())
        assertTrue(rig.flow.handle("logout", JSONObject(), captured).issue.isNotBlank())
        assertEquals("session-b", rig.store.session?.get(1))
    }

    @Test fun logoutForgetsSavedSessionAndReportsSignedOut() {
        val rig = IlifeTestRig()
        rig.store.session = arrayOf("13800000000", "synthetic-token")
        val reply = rig.flow.handle("logout", JSONObject())
        assertEquals("", reply.issue)
        assertFalse(reply.data.getBoolean("loggedIn"))
        assertEquals(1, rig.store.forgetCount)
        assertNull(rig.store.session)
    }

    @Test fun startRequiresSignInAndIgnoresScoreSwitchFailure() {
        val rig = IlifeTestRig()
        val withoutSession = rig.flow.handle("start", args("did" to "device-1"))
        assertEquals("请先登录慧生活", withoutSession.issue)
        assertTrue(rig.gateway.log.isEmpty())

        rig.store.session = arrayOf("13800000000", "synthetic-token")
        rig.gateway.onSetUseScore = { _, _ -> throw IOException("synthetic score switch failure") }
        rig.gateway.onStart = { _, _ -> JSONObject().put("code", 0) }
        val reply = rig.flow.handle("start", args("did" to "device-1"))
        assertEquals("", reply.issue)
        assertTrue(reply.emptyData())
        assertEquals(listOf("setUseScore:1", "start:device-1"), rig.gateway.log)
    }

    @Test fun startAndEndMapProviderErrors() {
        val rig = IlifeTestRig()
        rig.store.session = arrayOf("13800000000", "synthetic-token")
        rig.gateway.onStart = { _, _ -> JSONObject().put("code", -15).put("msg", "synthetic") }
        rig.gateway.onEnd = { _, _ -> JSONObject().put("code", -2).put("msg", "synthetic") }
        assertEquals(CampusServiceMessages.water(-15, "synthetic"),
            rig.flow.handle("start", args("did" to "device-1")).issue)
        assertEquals(CampusServiceMessages.water(-2, "synthetic"),
            rig.flow.handle("end", args("did" to "device-1")).issue)

        rig.gateway.onStart = { _, _ -> JSONObject().put("code", 0) }
        rig.gateway.onEnd = { _, _ -> JSONObject().put("code", 0) }
        assertEquals("", rig.flow.handle("start", args("did" to "device-1")).issue)
        assertEquals("", rig.flow.handle("end", args("did" to "device-1")).issue)
    }

    @Test fun openUrlOnlyAcceptsHttpSchemes() {
        val rig = IlifeTestRig()
        for (bad in listOf("javascript:alert(1)", "", "file:///sdcard/x", "data:text/html,x")) {
            val reply = rig.flow.handle("openUrl", args("url" to bad))
            assertEquals("链接无效", reply.issue)
            assertTrue(reply.emptyData())
        }
        assertTrue(rig.opened.isEmpty())

        assertEquals("", rig.flow.handle("openUrl", args("url" to "https://example.invalid/water")).issue)
        assertEquals("", rig.flow.handle("openUrl", args("url" to "http://example.invalid/water")).issue)
        assertEquals(listOf("https://example.invalid/water", "http://example.invalid/water"), rig.opened)
    }

    @Test fun retiredPointsActionsAreRejectedWithoutAnyUpstreamRequest() {
        val rig = IlifeTestRig()
        rig.store.session = arrayOf("13800000000", "synthetic-token")
        for (action in listOf("status", "load", "signin", "run")) {
            val reply = rig.flow.handle("points", args("action" to action))
            assertEquals("积分任务功能已移除，仅保留积分余额与账单抵扣展示", reply.issue)
            assertTrue(reply.emptyData())
        }
        assertTrue(rig.gateway.log.isEmpty())
    }

    @Test fun unknownOperationReturnsExistingMessage() {
        val rig = IlifeTestRig()
        val reply = rig.flow.handle("mystery", JSONObject())
        assertEquals("未知操作", reply.issue)
        assertTrue(reply.emptyData())
    }

    @Test fun transportFailureBecomesNetworkMessage() {
        val rig = IlifeTestRig()
        rig.gateway.onSendCode = { _, _, _ -> throw IOException("synthetic source failure") }
        assertEquals("网络异常，请稍后重试",
            rig.flow.handle("sendCode", args("phone" to "13800000000")).issue)

        rig.store.session = arrayOf("13800000000", "synthetic-token")
        rig.gateway.onLogin = { _, _ -> throw IOException("synthetic source failure") }
        assertEquals("网络异常，请稍后重试",
            rig.flow.handle("login", args("phone" to "13800000000", "sms" to "123456")).issue)
    }

}
