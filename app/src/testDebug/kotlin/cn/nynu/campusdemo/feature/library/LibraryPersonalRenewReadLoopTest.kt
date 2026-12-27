package cn.nynu.campusdemo.feature.library

import cn.nynu.campusdemo.LibraryRenewAttempt
import cn.nynu.campusdemo.LibrarySync
import java.util.function.Consumer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 官方页内续借观察轮询器（[LibraryPersonalRenewReadLoop]）与脚本契约的合成测试：
 * 只注入现有官方请求（前读→reNew→后读）、一次注入、不自动重登/不重放、原始观察透传、
 * 后读失败/登录/响应错误映射、注入后导航不重注入、预消费一次性守卫。假 [LibrarySync.LoanReadPort]，
 * 无 WebView、无网络、无真实官方会话。
 */
class LibraryPersonalRenewReadLoopTest {

    private val home = "https://mfindnynu.libsp.cn/#/Home"
    private val other = "https://mfindnynu.libsp.cn/#/Loan"

    private inner class FakePort : LibrarySync.LoanReadPort {
        val evaluations = mutableListOf<String>()
        val wakes = mutableListOf<Long>()
        val errors = mutableListOf<String>()
        val dones = mutableListOf<JSONObject>()
        val polls = ArrayDeque<String?>()
        var active: Boolean = true
        var logins: Int = 0

        override fun active(): Boolean = active

        override fun evaluate(script: String, callback: Consumer<String?>) {
            evaluations += script
            when {
                script.contains("window.${LibraryPersonalRenewScript.GLOBAL}=null;") -> callback.accept("null")
                script == pollScript() -> callback.accept(polls.removeFirstOrNull() ?: "null")
                else -> callback.accept(null)
            }
        }

        override fun wake(ms: Long) {
            wakes += ms
        }

        override fun officialLogin() {
            logins++
        }

        override fun error(code: String) {
            errors += code
        }

        override fun done(data: JSONObject) {
            dones += data
        }
    }

    private fun pollScript() = "window.${LibraryPersonalRenewScript.GLOBAL} || null"

    private fun observation(
        accepted: Boolean,
        before: Map<String, String> = mapOf("a" to "2026-12-01"),
        after: Map<String, String>? = null,
        afterIssue: String? = null,
        message: String = "",
    ): String {
        val obj = JSONObject().put("accepted", accepted).put("message", message).put("before", JSONObject(before))
        if (after != null) obj.put("after", JSONObject(after))
        if (afterIssue != null) obj.put("afterIssue", afterIssue)
        return obj.toString()
    }

    private fun readyAndInject(
        loop: LibraryPersonalRenewReadLoop,
        port: FakePort,
        url: String = home,
    ) {
        loop.navigating()
        loop.ready(url)
        loop.step(url, port)
    }

    private fun poll(loop: LibraryPersonalRenewReadLoop, port: FakePort, raw: String?, url: String = home) {
        port.polls.add(raw)
        loop.step(url, port)
    }

    @Test fun injectsOnceAndForwardsRawOfficialObservationWithoutJudgingInScript() {
        val attempt = LibraryRenewAttempt()
        val loop = LibraryPersonalRenewReadLoop(listOf("a", "b"), attempt)
        val port = FakePort()
        assertFalse(loop.writeHandedOff)
        readyAndInject(loop, port)
        assertTrue(loop.writeHandedOff)
        assertEquals(1, port.evaluations.size)
        val injected = port.evaluations.single()
        assertTrue(injected.contains("/find/homePage/getGroupCode"))
        assertTrue(injected.contains("/find/loanInfo/loanList"))
        assertTrue(injected.contains("/find/lendbook/reNew"))
        assertTrue(injected.contains("[\"a\",\"b\"]"))
        assertEquals("one-shot attempt consumed at injection", false, attempt.asBoolean)
        assertTrue(port.wakes.isNotEmpty())

        poll(loop, port, observation(accepted = true, before = mapOf("a" to "d1", "b" to "d2"), after = mapOf("a" to "d1-new", "b" to "d2")))
        assertEquals(1, port.dones.size)
        assertTrue(port.errors.isEmpty())
        assertEquals(0, port.logins)
        val data = port.dones.single()
        assertEquals(true, data.getBoolean("accepted"))
        assertEquals("d1", data.getJSONObject("before").getString("a"))
        assertEquals("d1-new", data.getJSONObject("after").getString("a"))
        assertEquals("d2", data.getJSONObject("after").getString("b"))
        assertEquals(2, port.evaluations.size) // 1 injection + 1 poll

        // 已结束后继续 step 不产生任何注入/轮询/回调。
        loop.step(home, port)
        assertEquals(2, port.evaluations.size)
        assertEquals(1, port.dones.size)
    }

    @Test fun officialRejectionObservationIsForwardedUntouchedForKotlinToJudge() {
        val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val port = FakePort()
        readyAndInject(loop, port)
        poll(
            loop,
            port,
            observation(
                accepted = false,
                message = " 借阅已超期 ",
                before = mapOf("a" to "d1"),
                after = null,
            ),
        )
        assertEquals(1, port.dones.size)
        assertTrue(port.errors.isEmpty())
        val data = port.dones.single()
        assertFalse(data.getBoolean("accepted"))
        assertEquals(" 借阅已超期 ", data.getString("message"))
        assertTrue(data.isNull("after"))
        assertEquals(0, port.logins)
    }

    @Test fun beforeReadLoginErrorNeverAutoLoginsOrReinjects() {
        val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val port = FakePort()
        readyAndInject(loop, port)
        poll(loop, port, """{"stage":"before","error":"login"}""")
        assertEquals(listOf("login"), port.errors)
        assertEquals("renew must never auto-login", 0, port.logins)
        assertTrue(port.dones.isEmpty())
        assertEquals("no second injection", 2, port.evaluations.size) // inject + 1 poll

        loop.navigating()
        loop.ready(home)
        loop.step(home, port)
        assertEquals("finished request never re-injects", 2, port.evaluations.size)
        assertEquals(0, port.logins)
    }

    @Test fun beforeReadOtherErrorsBecomeResponseWithoutInjectionRetry() {
        for (code in listOf("response", "origin", "input", "weird")) {
            val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
            val port = FakePort()
            readyAndInject(loop, port)
            poll(loop, port, JSONObject().put("stage", "before").put("error", code).toString())
            assertEquals("$code errors", listOf("response"), port.errors)
            assertTrue("$code no done", port.dones.isEmpty())
            assertEquals("$code no re-inject", 2, port.evaluations.size)
            assertEquals("$code no auto-login", 0, port.logins)
        }
    }

    @Test fun submitOrAfterErrorMapsToLoginOrResponseAndNeverReplays() {
        val submitLogin = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val submitPort = FakePort()
        readyAndInject(submitLogin, submitPort)
        poll(submitLogin, submitPort, """{"stage":"submit","error":"login"}""")
        assertEquals(listOf("login"), submitPort.errors)
        assertTrue(submitPort.dones.isEmpty())
        assertTrue(submitPort.wakes.isNotEmpty())
        assertEquals(1, submitPort.evaluations.size - 1) // 只注入一次
        assertEquals(0, submitPort.logins)

        val afterError = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val afterPort = FakePort()
        readyAndInject(afterError, afterPort)
        poll(afterError, afterPort, """{"stage":"after","error":"response"}""")
        assertEquals(listOf("response"), afterPort.errors)
        assertTrue(afterPort.dones.isEmpty())
        assertEquals(0, afterPort.logins)
    }

    @Test fun afterReadFailureIsForwardedAsStructuredObservationForUnknownJudgement() {
        val loop = LibraryPersonalRenewReadLoop(listOf("a", "b"), LibraryRenewAttempt())
        val port = FakePort()
        readyAndInject(loop, port)
        poll(
            loop,
            port,
            observation(accepted = true, before = mapOf("a" to "d1", "b" to "d2"), after = null, afterIssue = "login"),
        )
        assertEquals(1, port.dones.size)
        assertTrue(port.errors.isEmpty())
        val data = port.dones.single()
        assertTrue(data.getBoolean("accepted"))
        assertEquals("login", data.getString("afterIssue"))
        assertTrue(data.isNull("after"))
        assertEquals(0, port.logins)
    }

    @Test fun pendingResultWaitsWithoutFabricatingAndThenDelivers() {
        val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val port = FakePort()
        readyAndInject(loop, port)
        poll(loop, port, "null")
        poll(loop, port, "null")
        assertTrue(port.dones.isEmpty())
        assertTrue(port.errors.isEmpty())
        assertEquals(listOf(300L, 300L, 300L), port.wakes)
        poll(loop, port, observation(accepted = true, before = mapOf("a" to "d1"), after = mapOf("a" to "d2")))
        assertEquals(1, port.dones.size)
        assertTrue(port.errors.isEmpty())
        assertEquals(4, port.evaluations.size) // 1 injection + 3 polls
    }

    @Test fun navigationAfterInjectionNeverReinjectsAndReportsUnknownAfterBriefPoll() {
        val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val port = FakePort()
        readyAndInject(loop, port)
        assertEquals(1, port.evaluations.size)

        loop.navigating()
        assertTrue(loop.writeHandedOff)
        loop.ready(other)
        loop.step(other, port) // Ready + injected → 只唤醒轮询，不重新注入
        assertEquals(1, port.evaluations.size)
        assertTrue(port.wakes.isNotEmpty())

        poll(loop, port, "null", other)
        assertTrue(port.errors.isEmpty())
        poll(loop, port, "null", other)
        assertEquals(listOf("response"), port.errors)
        assertTrue(port.dones.isEmpty())
        assertEquals("only one injection and two polls", 3, port.evaluations.size)
        assertEquals(0, port.logins)
    }

    @Test fun navigationBeforeInjectionStillInjectsExactlyOnceOnLibraryPage() {
        val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val port = FakePort()
        loop.navigating()
        loop.ready(other)
        loop.step(other, port)
        assertEquals(1, port.evaluations.size)
        poll(loop, port, observation(accepted = true, before = mapOf("a" to "d1"), after = mapOf("a" to "d2")), other)
        assertEquals(1, port.dones.size)
        assertTrue(port.errors.isEmpty())
    }

    @Test fun preConsumedOneShotAttemptPreventsAnyInjectionOrWrite() {
        val attempt = LibraryRenewAttempt()
        assertTrue("attempt starts fresh", attempt.asBoolean)
        assertFalse("attempt is now consumed", attempt.asBoolean)
        val loop = LibraryPersonalRenewReadLoop(listOf("a"), attempt)
        val port = FakePort()
        readyAndInject(loop, port)
        assertEquals(listOf("response"), port.errors)
        assertTrue("no script may be injected after the one-shot attempt was consumed", port.evaluations.isEmpty())
        assertFalse(loop.writeHandedOff)
        assertTrue(port.dones.isEmpty())
        assertEquals(0, port.logins)
    }

    @Test fun emptyIdsAreRefusedWithoutInjection() {
        val loop = LibraryPersonalRenewReadLoop(emptyList(), LibraryRenewAttempt())
        val port = FakePort()
        readyAndInject(loop, port)
        assertEquals(listOf("response"), port.errors)
        assertTrue(port.evaluations.isEmpty())
    }

    @Test fun inactivePortIsNotTouchedUntilActive() {
        val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val port = FakePort()
        port.active = false
        loop.navigating()
        loop.ready(home)
        loop.step(home, port)
        assertTrue(port.evaluations.isEmpty())
        port.active = true
        loop.step(home, port)
        assertEquals(1, port.evaluations.size)
        poll(loop, port, observation(accepted = true, before = mapOf("a" to "d1"), after = mapOf("a" to "d2")))
        assertEquals(1, port.dones.size)
    }

    @Test fun malformedResultPayloadsBecomeResponseErrors() {
        val malformed = listOf("{}", "[]", "\"text\"", "true", "{", "{\"accepted\":\"true\"}")
        for (raw in malformed) {
            val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
            val port = FakePort()
            readyAndInject(loop, port)
            poll(loop, port, raw)
            assertEquals("raw=$raw", listOf("response"), port.errors)
            assertTrue("raw=$raw no done", port.dones.isEmpty())
            assertEquals("raw=$raw no auto-login", 0, port.logins)
        }
    }

    @Test fun rejectsOversizedObservationWithoutAnotherInjection() {
        val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val port = FakePort()
        readyAndInject(loop, port)
        poll(loop, port, observation(accepted = true, message = "x".repeat(40_000)))
        loop.step(home, port)

        assertEquals(listOf("response"), port.errors)
        assertTrue(port.dones.isEmpty())
        assertEquals(2, port.evaluations.size)
    }

    @Test fun duplicateLatePollCallbacksCannotDeliverTwice() {
        val loop = LibraryPersonalRenewReadLoop(listOf("a"), LibraryRenewAttempt())
        val errors = mutableListOf<String>()
        val dones = mutableListOf<JSONObject>()
        val port = object : LibrarySync.LoanReadPort {
            override fun active(): Boolean = true
            override fun evaluate(script: String, callback: Consumer<String?>) {
                when {
                    script.contains("window.${LibraryPersonalRenewScript.GLOBAL}=null;") -> callback.accept("null")
                    else -> {
                        // 模拟同一轮询回调被重复触发：先给结果，再给错误，再给不同结果。
                        callback.accept(observation(accepted = true, before = mapOf("a" to "d1"), after = mapOf("a" to "d2")))
                        callback.accept("""{"stage":"before","error":"login"}""")
                        callback.accept(observation(accepted = false, before = mapOf("a" to "d1")))
                    }
                }
            }
            override fun wake(ms: Long) = Unit
            override fun officialLogin() = error("renew must not auto-login")
            override fun error(code: String) {
                errors += code
            }
            override fun done(data: JSONObject) {
                dones += data
            }
        }
        loop.navigating()
        loop.ready(home)
        loop.step(home, port)
        loop.step(home, port)
        assertEquals(1, dones.size)
        assertTrue(errors.isEmpty())
        assertEquals("d2", dones.single().getJSONObject("after").getString("a"))
    }

    @Test fun preSubmitBlockedObservationIsForwardedAsDoneWithConfirmedDueDatesInjected() {
        val loop = LibraryPersonalRenewReadLoop(
            listOf("a", "b"),
            LibraryRenewAttempt(),
            mapOf("a" to "2030-05-05", "b" to "2030-06-06"),
        )
        val port = FakePort()
        readyAndInject(loop, port)
        val injected = port.evaluations.single()
        assertTrue(injected.contains("[\"a\",\"b\"]"))
        assertTrue(injected.contains("\"a\":\"2030-05-05\""))
        assertTrue(injected.contains("\"b\":\"2030-06-06\""))
        poll(loop, port, """{"stage":"before","blocked":"list"}""")
        assertEquals(1, port.dones.size)
        assertTrue(port.errors.isEmpty())
        assertEquals("list", port.dones.single().getString("blocked"))
        assertEquals(0, port.logins)
    }

    @Test fun scriptAndInjectionUseOnlyExistingOfficialEndpointsAndXhr() {
        val body = LibraryPersonalRenewScript.BODY
        val paths = Regex("\"/find/[^\"]*\"").findAll(body).map { it.value.trim('"') }.toList()
        assertEquals(
            listOf("/find/homePage/getGroupCode", "/find/loanInfo/loanList", "/find/lendbook/reNew"),
            paths.distinct(),
        )
        assertEquals("no other /find endpoints", 4, paths.size) // loanList 出现两次（前读/后读）
        assertTrue(body.contains("XMLHttpRequest"))
        assertFalse("WebView 内不使用 fetch（旧读取器约束）", body.contains("fetch("))
        assertTrue(body.contains("https://mfindnynu.libsp.cn"))
        assertTrue(body.contains("401") && body.contains("403"))
        assertTrue(body.contains("success !== false"))
        assertTrue(body.contains("normReturnDate") && body.contains("loanId"))
        assertFalse("script body does not touch the old personal-library global", body.contains("__nynuLib"))

        val inject = LibraryPersonalRenewScript.inject(listOf("a", "b"))
        assertTrue(inject.startsWith("window.${LibraryPersonalRenewScript.GLOBAL}=null;"))
        assertTrue(inject.contains("[\"a\",\"b\"]"))
        assertTrue(inject.contains(".catch("))
        assertEquals("__nynuLibRenewObs", LibraryPersonalRenewScript.GLOBAL)
    }
}
