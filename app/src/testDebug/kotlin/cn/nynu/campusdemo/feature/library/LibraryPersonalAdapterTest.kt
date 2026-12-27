package cn.nynu.campusdemo.feature.library

import cn.nynu.campusdemo.LibraryRenewAttempt
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真实 Gateway 适配器（[LibraryPersonalAdapter] + 假官方会话）的合成测试：
 * 官方读取/续借原始回包映射、前后到期日判定、拒绝/后读失败/缺日期、传输/登录/验证失败、
 * 刷新失败保留列表、并发/重复提交、一次性守卫与取消/迟到回包。无网络、无真实官方会话。
 */
class LibraryPersonalAdapterTest {

    private class FakeSession : LibraryPersonalOfficialSession {
        data class ReadCall(val requestId: String, val callback: (LibraryOfficialResult) -> Unit)
        data class RenewCall(
            val requestId: String,
            val ids: List<String>,
            val dueDates: Map<String, String>,
            val attempt: LibraryRenewAttempt,
            val callback: (LibraryOfficialResult) -> Unit,
        )

        val reads = mutableListOf<ReadCall>()
        val renews = mutableListOf<RenewCall>()
        val cancels = mutableListOf<String>()
        var refuseRead = false
        var throwRead = false
        var refuseRenew = false
        var throwRenew = false
        var autoRead: LibraryOfficialResult? = null
        var autoRenew: LibraryOfficialResult? = null

        override fun read(requestId: String, callback: (LibraryOfficialResult) -> Unit): Boolean {
            if (throwRead) {
                throwRead = false
                throw IllegalStateException("synthetic read failure")
            }
            if (refuseRead) return false
            reads += ReadCall(requestId, callback)
            val auto = autoRead
            if (auto != null) {
                autoRead = null
                callback(auto)
            }
            return true
        }

        override fun renew(
            requestId: String,
            ids: List<String>,
            dueDates: Map<String, String>,
            attempt: LibraryRenewAttempt,
            callback: (LibraryOfficialResult) -> Unit,
        ): Boolean {
            if (throwRenew) {
                throwRenew = false
                throw IllegalStateException("synthetic renew failure")
            }
            if (refuseRenew) return false
            renews += RenewCall(requestId, ids, dueDates, attempt, callback)
            val auto = autoRenew
            if (auto != null) {
                autoRenew = null
                callback(auto)
            }
            return true
        }

        override fun cancel(requestId: String) {
            cancels += requestId
        }

        fun completeRead(raw: LibraryOfficialResult, index: Int = reads.size - 1) {
            reads[index].callback(raw)
        }

        fun completeRenew(raw: LibraryOfficialResult, index: Int = renews.size - 1) {
            renews[index].callback(raw)
        }
    }

    private inner class Harness {
        val session = FakeSession()
        val adapter = LibraryPersonalAdapter(session)
        val machine = LibraryPersonalMachine(adapter)

        fun load(data: JSONObject = readData(listOf(loanJson()))): LibraryPersonalState {
            applied(machine.refresh())
            session.completeRead(LibraryOfficialResult(data, ""))
            return machine.state.value
        }

        fun beginRenew(ids: List<String>, data: JSONObject = readData(ids.map { loanJson(id = it, title = "图书$it") })) {
            load(data)
            for (id in ids) applied(machine.toggleSelection(id))
            applied(machine.requestRenewConfirmation())
        }
    }

    private fun loanJson(
        id: String = "a",
        title: String = "图书A",
        dueDate: String = "2026-12-01",
        renewable: Boolean = true,
        renewCount: Int? = null,
        renewLimit: Int? = null,
        blockedReason: String? = null,
    ): JSONObject {
        val row = JSONObject().put("id", id).put("title", title).put("dueDate", dueDate).put("renewable", renewable)
        if (renewCount != null) row.put("renewCount", renewCount)
        if (renewLimit != null) row.put("renewLimit", renewLimit)
        if (blockedReason != null) row.put("blockedReason", blockedReason)
        return row
    }

    private fun historyJson(title: String = "历史图书", returnedDate: String = "2026-01-02"): JSONObject =
        JSONObject().put("title", title).put("returnedDate", returnedDate)

    private fun readData(
        current: List<JSONObject>,
        history: List<JSONObject> = emptyList(),
        currentTotal: Int? = null,
        historyTotal: Int? = null,
    ): JSONObject {
        val obj = JSONObject().put("current", JSONArray(current)).put("history", JSONArray(history))
        if (currentTotal != null) obj.put("currentTotal", currentTotal)
        if (historyTotal != null) obj.put("historyTotal", historyTotal)
        return obj
    }

    private fun renewData(
        accepted: Boolean,
        message: String = "",
        before: Map<String, String> = emptyMap(),
        after: Map<String, String>? = null,
        afterIssue: String? = null,
    ): JSONObject {
        val obj = JSONObject().put("accepted", accepted).put("message", message).put("before", JSONObject(before))
        if (after != null) obj.put("after", JSONObject(after))
        if (afterIssue != null) obj.put("afterIssue", afterIssue)
        return obj
    }

    // ------------------------------------------------------------ 读取映射

    @Test fun readMapsValidatedOfficialSnapshotAndOptionalOfficialFieldsOnly() {
        val f = Harness()
        val state = f.load(
            readData(
                current = listOf(
                    loanJson(id = "a", title = "图书A", dueDate = "2026-12-01", renewCount = 2, renewLimit = 3),
                    loanJson(id = "b", title = "图书B", dueDate = "", renewable = false, blockedReason = "已超期"),
                ),
                history = listOf(historyJson()),
                currentTotal = 5,
                historyTotal = 7,
            )
        )
        assertEquals(LibraryPersonalStatus.Ready, state.status)
        assertEquals("lp-1", f.session.reads.single().requestId)
        val a = state.current[0]
        assertEquals("a", a.id)
        assertEquals("图书A", a.title)
        assertEquals("2026-12-01", a.dueDate)
        assertTrue(a.renewEligible)
        assertEquals("已续借 2 次 · 上限 3 次", a.renewCountLabel)
        val b = state.current[1]
        assertFalse(b.renewEligible)
        assertEquals("不可续借：已超期", b.renewabilityLabel)
        assertNull(b.renewCount)
        assertEquals(1, state.history.size)
        assertEquals(5, state.snapshot?.currentTotal)
        assertEquals(7, state.snapshot?.historyTotal)
        assertTrue(state.snapshot?.truncated == true)
        assertEquals(listOf("a"), state.selectableIds)
    }

    @Test fun readWithoutOfficialCountsKeepsThemNullInsteadOfGuessing() {
        val f = Harness()
        val state = f.load(readData(listOf(loanJson(id = "a", renewCount = null, renewLimit = null))))
        val loan = state.current.single()
        assertNull(loan.renewCount)
        assertNull(loan.renewLimit)
        assertNull(loan.renewCountLabel)
        assertNull(loan.blockedReason)
        assertEquals("可续借", loan.renewabilityLabel)
    }

    @Test fun malformedReadPayloadIsAResponseFailureNeverAnEmptySuccess() {
        val cases = listOf(
            "missing renewable" to readData(listOf(JSONObject().put("id", "a").put("title", "图书A").put("dueDate", "d"))),
            "renewable wrong type" to readData(listOf(JSONObject().put("id", "a").put("title", "图书A").put("renewable", "true"))),
            "missing title" to readData(listOf(JSONObject().put("id", "a").put("renewable", true))),
            "current not array" to JSONObject().put("current", "nope").put("history", JSONArray()),
            "history missing" to JSONObject().put("current", JSONArray()),
            "row not object" to JSONObject().put("current", JSONArray().put("row")).put("history", JSONArray()),
            "bad total" to readData(listOf(loanJson()), currentTotal = -1),
            "bad count type" to readData(listOf(loanJson(renewCount = null).put("renewCount", "2"))),
        )
        for ((label, data) in cases) {
            val f = Harness()
            applied(f.machine.refresh())
            f.session.completeRead(LibraryOfficialResult(data, ""))
            val state = f.machine.state.value
            assertEquals("$label status", LibraryPersonalStatus.Error, state.status)
            assertNull("$label snapshot", state.snapshot)
            assertEquals("$label issue", LibraryIssue.Response, state.readError?.issue)
            assertTrue("$label must stay empty", state.current.isEmpty())
        }

        // 官方读取数据若误带 error：不当作成功；login 引导登录、其它归数据异常。
        val login = Harness()
        applied(login.machine.refresh())
        login.session.completeRead(LibraryOfficialResult(JSONObject().put("error", "login"), ""))
        assertEquals(LibraryPersonalStatus.NeedsLogin, login.machine.state.value.status)
        assertNull(login.machine.state.value.snapshot)
        val other = Harness()
        applied(other.machine.refresh())
        other.session.completeRead(LibraryOfficialResult(JSONObject().put("error", "weird"), ""))
        assertEquals(LibraryPersonalStatus.Error, other.machine.state.value.status)
        assertEquals(LibraryIssue.Response, other.machine.state.value.readError?.issue)
    }

    @Test fun readFailureIssuesMapToLoginVerificationAndNativeMessages() {
        val cases = listOf(
            Triple("login", LibraryPersonalStatus.NeedsLogin, LibraryAccess.LoginRequired),
            Triple("captcha", LibraryPersonalStatus.NeedsVerification, LibraryAccess.VerificationRequired),
            Triple("timeout", LibraryPersonalStatus.Error, LibraryAccess.Ok),
            Triple("network", LibraryPersonalStatus.Error, LibraryAccess.Ok),
            Triple("blocked", LibraryPersonalStatus.Error, LibraryAccess.Ok),
            Triple("response", LibraryPersonalStatus.Error, LibraryAccess.Ok),
            Triple("renew-unknown", LibraryPersonalStatus.Error, LibraryAccess.Ok),
        )
        for ((code, status, access) in cases) {
            val f = Harness()
            applied(f.machine.refresh())
            f.session.completeRead(LibraryOfficialResult(null, code))
            val state = f.machine.state.value
            assertEquals("$code status", status, state.status)
            assertEquals("$code access", access, state.access)
            assertNull(state.snapshot)
            assertEquals(
                "$code message",
                LibraryPersonalText.readFailure(LibraryIssue.fromHostCode(code)),
                state.readError?.message,
            )
        }
    }

    @Test fun directOfficialReadReceiptKeepsSuccessAndDistinctTimeoutAndUnknownMessages() {
        val f = Harness()
        applied(f.machine.refresh())
        f.session.completeRead(LibraryOfficialResult(readData(listOf(loanJson(id = "a"))), ""))
        assertEquals("a", f.machine.state.value.current.single().id)
        assertNull(f.machine.state.value.readError)

        for ((issue, message) in listOf(
            "timeout" to "图书馆响应超时，请稍后重试。",
            "synthetic unknown" to "未能读取借阅数据，请稍后重试。",
        )) {
            applied(f.machine.refresh())
            f.session.completeRead(LibraryOfficialResult(null, issue))
            assertEquals(message, f.machine.state.value.readError?.message)
        }
    }

    // ------------------------------------------------------------ 续借映射与逐本判定

    @Test fun preSubmitBlockedPayloadIsMappedToBlockedInsteadOfUnknown() {
        for ((payload, access, contains) in listOf(
            Triple(
                JSONObject().put("stage", "before").put("blocked", "list"),
                LibraryAccess.Ok,
                "刷新后重新选择并确认",
            ),
            Triple(
                JSONObject().put("stage", "before").put("blocked", "login"),
                LibraryAccess.LoginRequired,
                "重新登录",
            ),
        )) {
            val f = Harness()
            f.beginRenew(listOf("a"))
            applied(f.machine.confirmRenew())
            f.session.completeRenew(LibraryOfficialResult(payload, ""))
            val state = f.machine.state.value
            assertNull(state.renewing)
            assertTrue(state.outcomes.isEmpty())
            assertTrue(state.renewBlocked)
            assertEquals(access, state.access)
            assertFalse(state.canRenewControls)
            assertTrue(state.renewNotice?.message.orEmpty().contains("未提交"))
            assertTrue(state.renewNotice?.message.orEmpty().contains(contains))
        }
    }

    @Test fun acceptedWithChangedDueDateIsTheOnlyConfirmedPath() {
        val f = Harness()
        f.beginRenew(listOf("a", "b"))
        val submitting = applied(f.machine.confirmRenew())
        assertEquals("lp-2", f.session.renews.single().requestId)
        assertEquals(listOf("a", "b"), f.session.renews.single().ids)
        assertEquals(mapOf("a" to "2026-12-01", "b" to "2026-12-01"), f.session.renews.single().dueDates)
        assertTrue("fresh one-shot attempt is handed to the session", f.session.renews.single().attempt.asBoolean)
        assertFalse("one-shot attempt cannot be reused", f.session.renews.single().attempt.asBoolean)
        assertEquals(listOf("a", "b"), submitting.renewing?.ids)

        f.session.completeRenew(
            LibraryOfficialResult(
                renewData(
                    accepted = true,
                    before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                    after = mapOf("a" to "2026-12-20", "b" to "2026-12-05"),
                ),
                "",
            )
        )
        val done = f.machine.state.value
        assertEquals(LibraryRenewStatus.Confirmed, done.outcome("a")?.status)
        assertEquals("2026-12-20", done.outcome("a")?.dueDate)
        assertEquals(LibraryRenewStatus.Failed, done.outcome("b")?.status)
        assertEquals("", done.outcome("b")?.dueDate)
        assertEquals(LibraryNoticeTone.Warning, done.renewNotice?.tone)
        assertTrue(done.renewNotice?.message.orEmpty().contains("部分续借成功"))
        assertNull(done.renewing)
    }

    @Test fun acceptedWithUnchangedDueDateIsFailedEvenThoughOfficialAcceptedTheRequest() {
        val f = Harness()
        f.beginRenew(listOf("a"))
        applied(f.machine.confirmRenew())
        f.session.completeRenew(
            LibraryOfficialResult(
                renewData(accepted = true, before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-01")),
                "",
            )
        )
        val done = f.machine.state.value
        assertEquals(LibraryRenewStatus.Failed, done.outcome("a")?.status)
        assertEquals("", done.outcome("a")?.dueDate)
        assertEquals(LibraryNoticeTone.Error, done.renewNotice?.tone)
        assertTrue(done.renewNotice?.message.orEmpty().contains("续借未成功"))
        assertFalse(done.canRenewControls)
    }

    @Test fun officialRejectionBecomesFailedWithSanitizedMessageAndNoNewDate() {
        val f = Harness()
        f.beginRenew(listOf("a", "b"))
        applied(f.machine.confirmRenew())
        f.session.completeRenew(
            LibraryOfficialResult(
                renewData(
                    accepted = false,
                    message = "  借阅已超期，\n 请归还后再续借  ",
                    before = mapOf("a" to "d1", "b" to "d2"),
                    after = null,
                ),
                "",
            )
        )
        val done = f.machine.state.value
        assertTrue(done.outcomes.values.all { it.status == LibraryRenewStatus.Failed })
        assertTrue(done.outcomes.values.all { it.dueDate.isEmpty() })
        assertEquals("借阅已超期， 请归还后再续借", done.outcome("a")?.message)
        assertEquals(LibraryNoticeTone.Error, done.renewNotice?.tone)
        assertTrue(done.renewNotice?.message.orEmpty().contains("图书馆未接受本次续借：借阅已超期， 请归还后再续借"))
        assertEquals(LibraryAccess.Ok, done.access)
        assertNull(done.renewing)
    }

    @Test fun missingOrUnverifiableAfterReadBecomesUnknownNeverConfirmed() {
        // after 缺失 + 登录失效：不确定 + 引导官方登录。
        val login = Harness()
        login.beginRenew(listOf("a", "b"))
        applied(login.machine.confirmRenew())
        login.session.completeRenew(
            LibraryOfficialResult(
                renewData(
                    accepted = true,
                    before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                    after = null,
                    afterIssue = "login",
                ),
                "",
            )
        )
        val loginState = login.machine.state.value
        assertTrue(loginState.outcomes.values.all { it.status == LibraryRenewStatus.Unknown })
        assertEquals(LibraryAccess.LoginRequired, loginState.access)
        assertEquals(LibraryPersonalStatus.NeedsLogin, loginState.status)
        assertTrue(loginState.renewNotice?.message.orEmpty().contains("重新登录"))
        assertTrue(loginState.renewNotice?.message.orEmpty().contains("不要重复提交"))
        assertEquals("no auto replay", 1, login.session.renews.size)

        // after 缺失 + 无认证问题：仍 unknown，不声称成功/失败。
        val generic = Harness()
        generic.beginRenew(listOf("a"))
        applied(generic.machine.confirmRenew())
        generic.session.completeRenew(
            LibraryOfficialResult(
                renewData(accepted = true, before = mapOf("a" to "2026-12-01"), after = null),
                "",
            )
        )
        val genericState = generic.machine.state.value
        assertEquals(LibraryRenewStatus.Unknown, genericState.outcome("a")?.status)
        assertEquals(LibraryAccess.Ok, genericState.access)
        assertTrue(genericState.renewNotice?.message.orEmpty().contains("未能重新读取到期日"))

        // after 缺少请求的图书 / 到期日为空 / before 缺失 → unknown。
        val missingAfter = Harness()
        missingAfter.beginRenew(listOf("a", "b"))
        applied(missingAfter.machine.confirmRenew())
        missingAfter.session.completeRenew(
            LibraryOfficialResult(
                renewData(
                    accepted = true,
                    before = mapOf("a" to "d1", "b" to "d2"),
                    after = mapOf("a" to "d1-new"),
                ),
                "",
            )
        )
        val missingState = missingAfter.machine.state.value
        assertEquals(LibraryRenewStatus.Confirmed, missingState.outcome("a")?.status)
        assertEquals(LibraryRenewStatus.Unknown, missingState.outcome("b")?.status)
        assertEquals(LibraryNoticeTone.Warning, missingState.renewNotice?.tone)

        val blank = Harness()
        blank.beginRenew(listOf("a"))
        applied(blank.machine.confirmRenew())
        blank.session.completeRenew(
            LibraryOfficialResult(
                renewData(accepted = true, before = mapOf("a" to "d1"), after = mapOf("a" to "  ")),
                "",
            )
        )
        assertEquals(LibraryRenewStatus.Unknown, blank.machine.state.value.outcome("a")?.status)

        val noBefore = Harness()
        noBefore.beginRenew(listOf("a"))
        applied(noBefore.machine.confirmRenew())
        noBefore.session.completeRenew(
            LibraryOfficialResult(
                renewData(accepted = true, before = emptyMap(), after = mapOf("a" to "d-new")),
                "",
            )
        )
        assertEquals(LibraryRenewStatus.Unknown, noBefore.machine.state.value.outcome("a")?.status)
    }

    @Test fun transportLoginAndVerificationFailuresDuringRenewAreUnknownAndGuided() {
        val cases = listOf(
            Triple("login", LibraryAccess.LoginRequired, LibraryPersonalStatus.NeedsLogin),
            Triple("captcha", LibraryAccess.VerificationRequired, LibraryPersonalStatus.NeedsVerification),
            Triple("timeout", LibraryAccess.Ok, LibraryPersonalStatus.Ready),
            Triple("network", LibraryAccess.Ok, LibraryPersonalStatus.Ready),
            Triple("blocked", LibraryAccess.Ok, LibraryPersonalStatus.Ready),
            Triple("response", LibraryAccess.Ok, LibraryPersonalStatus.Ready),
            Triple("renew-unknown", LibraryAccess.Ok, LibraryPersonalStatus.Ready),
        )
        for ((code, access, status) in cases) {
            val f = Harness()
            f.beginRenew(listOf("a"))
            applied(f.machine.confirmRenew())
            f.session.completeRenew(LibraryOfficialResult(null, code))
            val state = f.machine.state.value
            assertEquals("$code unknown", LibraryRenewStatus.Unknown, state.outcome("a")?.status)
            assertEquals("$code access", access, state.access)
            assertEquals("$code status", status, state.status)
            assertEquals(
                "$code notice",
                LibraryPersonalText.renewUnknown(LibraryIssue.fromHostCode(code)),
                state.renewNotice?.message,
            )
            assertFalse("$code blocks resubmission", state.canRenewControls)
            assertEquals("$code no replay", 1, f.session.renews.size)
            assertNull(state.renewing)
        }
    }

    @Test fun errorPayloadOrMalformedRenewDataIsUnknownNotFabricated() {
        val payloads = listOf(
            "error login" to JSONObject().put("error", "login").put("stage", "submit"),
            "error response" to JSONObject().put("error", "response").put("stage", "after"),
            "missing accepted" to JSONObject().put("before", JSONObject()),
            "accepted wrong type" to JSONObject().put("accepted", "true"),
            "before wrong type" to JSONObject().put("accepted", true).put("before", "x"),
            "after wrong type" to JSONObject().put("accepted", true).put("before", JSONObject()).put("after", JSONArray()),
            "message wrong type" to JSONObject().put("accepted", false).put("message", 7),
            "due date wrong type" to JSONObject().put("accepted", true)
                .put("before", JSONObject().put("a", 5))
                .put("after", JSONObject().put("a", "d2")),
        )
        for ((label, data) in payloads) {
            val f = Harness()
            f.beginRenew(listOf("a"))
            applied(f.machine.confirmRenew())
            f.session.completeRenew(LibraryOfficialResult(data, ""))
            val state = f.machine.state.value
            assertEquals("$label unknown", LibraryRenewStatus.Unknown, state.outcome("a")?.status)
            assertNull("$label clears renewing", state.renewing)
            assertFalse("$label must not confirm", state.outcomes.values.any { it.status == LibraryRenewStatus.Confirmed })
            assertTrue("$label must not claim success", state.renewNotice?.tone != LibraryNoticeTone.Success)
        }
    }

    // ------------------------------------------------------------ 刷新/失败/并发

    @Test fun anUnknownRenewalAfterTimeoutRequiresASuccessfulReadBeforeAnotherConfirmation() {
        val f = Harness()
        f.beginRenew(listOf("a"))
        applied(f.machine.confirmRenew())
        f.session.completeRenew(LibraryOfficialResult(null, "timeout"))
        assertEquals(LibraryRenewStatus.Unknown, f.machine.state.value.outcome("a")?.status)
        rejected(f.machine.requestRenewConfirmation(), LibraryPersonalRejection.NotAvailable)

        applied(f.machine.refresh())
        f.session.completeRead(LibraryOfficialResult(null, "network"))
        assertEquals(LibraryRenewStatus.Unknown, f.machine.state.value.outcome("a")?.status)
        rejected(f.machine.requestRenewConfirmation(), LibraryPersonalRejection.NotAvailable)

        applied(f.machine.refresh())
        f.session.completeRead(LibraryOfficialResult(readData(listOf(loanJson(dueDate = "2026-12-20"))), ""))
        assertEquals("2026-12-20", f.machine.state.value.current.single().dueDate)
        assertTrue(f.machine.state.value.canRenewControls)
        assertTrue(f.machine.state.value.outcomes.isEmpty())
        assertEquals(1, f.session.renews.size)
    }

    @Test fun refreshFailureKeepsOfficialSnapshotAndUnconfirmedOutcomes() {
        val f = Harness()
        f.beginRenew(listOf("a"))
        applied(f.machine.confirmRenew())
        f.session.completeRenew(
            LibraryOfficialResult(
                renewData(accepted = true, before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-20")),
                "",
            )
        )
        assertEquals(LibraryRenewStatus.Confirmed, f.machine.state.value.outcome("a")?.status)
        applied(f.machine.refresh())
        assertEquals("lp-3", f.session.reads.last().requestId)
        f.session.completeRead(LibraryOfficialResult(null, "network"))
        val state = f.machine.state.value
        assertEquals("old snapshot retained", "图书a", state.current.single().title)
        assertEquals(LibraryRenewStatus.Confirmed, state.outcome("a")?.status)
        assertEquals("2026-12-20", state.outcome("a")?.dueDate)
        assertEquals(LibraryIssue.Network, state.readError?.issue)
        assertTrue(state.showingStale)
        assertFalse(state.canRenewControls)
        rejected(f.machine.toggleSelection("a"), LibraryPersonalRejection.NotAvailable)
        assertEquals(1, f.session.renews.size)

        applied(f.machine.refresh())
        f.session.completeRead(LibraryOfficialResult(readData(listOf(loanJson(dueDate = "2026-12-20"))), ""))
        val fresh = f.machine.state.value
        assertTrue(fresh.outcomes.isEmpty())
        assertNull(fresh.readError)
        assertTrue(fresh.canRenewControls)
    }

    @Test fun hostRefusalAndThrowBecomeRetryableOrRolledBackWithoutFabricatedResults() {
        val f = Harness()
        f.session.refuseRead = true
        val refused = applied(f.machine.refresh())
        assertFalse(refused.loading)
        assertEquals(LibraryPersonalStatus.Error, refused.status)
        assertEquals(LibraryIssue.Response, refused.readError?.issue)
        assertTrue(f.session.reads.isEmpty())

        f.session.throwRead = true
        val thrown = applied(f.machine.refresh())
        assertEquals(LibraryPersonalStatus.Error, thrown.status)
        assertTrue(f.session.reads.isEmpty())

        f.session.refuseRead = false
        f.load(readData(listOf(loanJson(id = "a"))))
        applied(f.machine.toggleSelection("a"))
        applied(f.machine.requestRenewConfirmation())
        f.session.refuseRenew = true
        val refusedRenew = rejected(f.machine.confirmRenew(), LibraryPersonalRejection.HostRefused)
        assertEquals(listOf("a"), refusedRenew.state.selectedIds)
        assertTrue(refusedRenew.state.outcomes.isEmpty())
        assertTrue(f.session.renews.isEmpty())

        applied(f.machine.requestRenewConfirmation())
        f.session.refuseRenew = false
        f.session.throwRenew = true
        val thrownRenew = rejected(f.machine.confirmRenew(), LibraryPersonalRejection.HostRefused)
        assertEquals(listOf("a"), thrownRenew.state.selectedIds)
        assertTrue(thrownRenew.state.outcomes.isEmpty())
        assertTrue(f.session.renews.isEmpty())
    }

    @Test fun oneShotAttemptIsFreshForEachManualRenewAndDuplicateSubmitStartsOneOfficialWrite() {
        val f = Harness()
        f.beginRenew(listOf("a"))
        applied(f.machine.confirmRenew())
        val first = f.session.renews.single()
        rejected(f.machine.confirmRenew(), LibraryPersonalRejection.Busy)
        f.session.completeRenew(
            LibraryOfficialResult(
                renewData(accepted = true, before = mapOf("a" to "d1"), after = mapOf("a" to "d1-new")),
                "",
            )
        )
        assertEquals(1, f.session.renews.size)
        assertTrue("fresh one-shot attempt is handed to the session", first.attempt.asBoolean)
        assertFalse("attempt can only be consumed once", first.attempt.asBoolean)

        applied(f.machine.refresh())
        f.session.completeRead(LibraryOfficialResult(readData(listOf(loanJson(id = "a", dueDate = "d1-new"))), ""))
        applied(f.machine.toggleSelection("a"))
        applied(f.machine.requestRenewConfirmation())
        applied(f.machine.confirmRenew())
        val second = f.session.renews[1]
        assertNotSame("each manual renew gets a new one-shot attempt", first.attempt, second.attempt)
        assertTrue("new attempt is fresh", second.attempt.asBoolean)
        assertEquals(2, f.session.renews.size)
    }

    @Test fun adapterAllowsOnlyOneInFlightRequestAndDropsDuplicateOrUnknownCallbacks() {
        val f = Harness()
        val firstCallback = mutableListOf<LibraryReadReply>()
        val secondCallback = mutableListOf<LibraryReadReply>()
        assertTrue(f.adapter.read(LibraryReadRequest("41")) { firstCallback += it })
        assertFalse("second read while one is in flight must be refused", f.adapter.read(LibraryReadRequest("42")) { secondCallback += it })
        assertEquals(1, f.session.reads.size)
        assertEquals("lp-41", f.session.reads.single().requestId)
        val readCall = f.session.reads.single()
        readCall.callback(LibraryOfficialResult(readData(emptyList()), ""))
        assertEquals(1, firstCallback.size)
        assertEquals(LibraryReadReply.Observed::class, firstCallback.single()::class)
        readCall.callback(LibraryOfficialResult(null, "login"))
        assertEquals("duplicate callback must be dropped", 1, firstCallback.size)
        assertTrue(secondCallback.isEmpty())

        // 完成后续请求可用；取消映射带前缀的会话 id。
        assertTrue(f.adapter.read(LibraryReadRequest("43")) { secondCallback += it })
        assertEquals("lp-43", f.session.reads.last().requestId)
        f.adapter.cancel("43")
        assertEquals("lp-43", f.session.cancels.single())
        f.session.reads.last().callback(LibraryOfficialResult(readData(emptyList()), ""))
        assertTrue("cancelled request callback must be dropped", secondCallback.isEmpty())
        assertTrue(f.adapter.read(LibraryReadRequest("44")) { secondCallback += it })
        assertEquals("lp-44", f.session.reads.last().requestId)
    }

    @Test fun invalidRenewRequestsAreRefusedBeforeTouchingOfficialSession() {
        val f = Harness()
        val replies = mutableListOf<LibraryRenewReply>()
        fun renew(
            ids: List<String>,
            requestId: String = "1",
            dueDates: Map<String, String> = ids.filter { it.isNotEmpty() }.associateWith { "2026-12-01" },
        ): Boolean = f.adapter.renew(LibraryRenewRequest(requestId, ids, dueDates)) { replies += it }
        assertFalse(renew(emptyList(), dueDates = emptyMap()))
        assertFalse(renew(List(21) { "loan-$it" }))
        assertFalse(renew(listOf("a", "")))
        assertFalse(renew(listOf("a", "a")))
        assertFalse(renew(listOf("i".repeat(LIBRARY_LOAN_ID_MAX + 1))))
        assertFalse(renew(listOf("a"), requestId = "bad id"))
        assertFalse(renew(listOf("a"), requestId = "x".repeat(49)))
        assertFalse(renew(listOf("a"), dueDates = emptyMap()))
        assertFalse(renew(listOf("a"), dueDates = mapOf("b" to "2026-12-01")))
        assertFalse(renew(listOf("a"), dueDates = mapOf("a" to "   ")))
        assertFalse(renew(listOf("a"), dueDates = mapOf("a" to "2".repeat(LIBRARY_DATE_MAX + 1))))
        assertTrue(f.session.renews.isEmpty())
        assertTrue(replies.isEmpty())

        f.load(readData(listOf(loanJson(id = "a")))) // machine 用 adapter 正常读取
        applied(f.machine.toggleSelection("a"))
        applied(f.machine.requestRenewConfirmation())
        // 直接绕过状态机的重复/并发提交由 adapter 串行化。
        assertTrue(renew(listOf("a"), requestId = "900"))
        assertFalse(renew(listOf("a"), requestId = "901"))
        assertEquals(1, f.session.renews.size)
        assertEquals("lp-900", f.session.renews.single().requestId)
    }

    @Test fun concurrentAdapterRequestsStartOnlyOneOfficialCall() {
        val f = Harness()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val calls = List(20) {
                pool.submit<Boolean> {
                    start.await()
                    f.adapter.read(LibraryReadRequest("race-read")) { }
                }
            }
            start.countDown()
            assertEquals("only one official read may start", 1, calls.count { it.get(5, TimeUnit.SECONDS) })
            assertEquals(1, f.session.reads.size)
            assertEquals("lp-race-read", f.session.reads.single().requestId)
        } finally {
            pool.shutdownNow()
        }
        f.session.completeRead(LibraryOfficialResult(readData(emptyList()), ""))

        val startRenew = CountDownLatch(1)
        val pool2 = Executors.newFixedThreadPool(8)
        try {
            val calls = List(20) {
                pool2.submit<Boolean> {
                    startRenew.await()
                    f.adapter.renew(
                        LibraryRenewRequest("race-renew", listOf("a"), mapOf("a" to "2026-12-01")),
                    ) { }
                }
            }
            startRenew.countDown()
            assertEquals("only one official renew may start", 1, calls.count { it.get(5, TimeUnit.SECONDS) })
            assertEquals(1, f.session.renews.size)
            assertEquals("lp-race-renew", f.session.renews.single().requestId)
            assertTrue("renew carries a fresh one-shot attempt", f.session.renews.single().attempt.asBoolean)
        } finally {
            pool2.shutdownNow()
        }
    }

    @Test fun synchronousCallbacksAndCancellationThroughMachineAreHandled() {
        val f = Harness()
        f.session.autoRead = LibraryOfficialResult(readData(listOf(loanJson(id = "a"))), "")
        val loaded = applied(f.machine.refresh())
        assertFalse(loaded.loading)
        assertEquals(LibraryPersonalStatus.Ready, loaded.status)
        applied(f.machine.toggleSelection("a"))
        applied(f.machine.requestRenewConfirmation())
        f.session.autoRenew = LibraryOfficialResult(
            renewData(accepted = true, before = mapOf("a" to "d1"), after = mapOf("a" to "d2")),
            "",
        )
        val done = applied(f.machine.confirmRenew())
        assertNull(done.renewing)
        assertEquals(LibraryRenewStatus.Confirmed, done.outcome("a")?.status)
        assertEquals("d2", done.outcome("a")?.dueDate)

        // 重置：取消映射到带前缀的会话 id；迟到回包被适配器丢弃。
        applied(f.machine.refresh())
        val pendingRead = f.session.reads.last()
        machineReset(f.machine)
        assertEquals(LibraryPersonalState(), f.machine.state.value)
        assertTrue(f.session.cancels.contains(pendingRead.requestId))
        pendingRead.callback(LibraryOfficialResult(readData(emptyList()), ""))
        assertEquals(LibraryPersonalState(), f.machine.state.value)
    }

    private fun machineReset(machine: LibraryPersonalMachine) = machine.reset()
}
