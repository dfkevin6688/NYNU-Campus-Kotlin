package cn.nynu.campusdemo.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯判定层合成测试：官方读取校验、逐本续借判定、错误归类与原生文案。
 * 只使用合成官方数据；不联网、不接触真实馆方返回。
 */
class LibraryPersonalContractTest {

    // ------------------------------------------------------------ 宿主错误码归类

    @Test fun hostIssueCodesMapToNativeIssuesWithoutInventingSuccess() {
        assertEquals(LibraryIssue.LoginRequired, LibraryIssue.fromHostCode("login"))
        assertEquals(LibraryIssue.LoginRequired, LibraryIssue.fromHostCode(" LOGIN "))
        assertEquals(LibraryIssue.VerificationRequired, LibraryIssue.fromHostCode("captcha"))
        assertEquals(LibraryIssue.VerificationRequired, LibraryIssue.fromHostCode("verify"))
        assertEquals(LibraryIssue.Timeout, LibraryIssue.fromHostCode("timeout"))
        assertEquals(LibraryIssue.Network, LibraryIssue.fromHostCode("network"))
        assertEquals(LibraryIssue.Blocked, LibraryIssue.fromHostCode("blocked"))
        assertEquals(LibraryIssue.Rejected, LibraryIssue.fromHostCode("renew"))
        assertEquals(LibraryIssue.Response, LibraryIssue.fromHostCode("response"))
        assertEquals(LibraryIssue.Response, LibraryIssue.fromHostCode("renew-unknown"))
        assertEquals(LibraryIssue.Response, LibraryIssue.fromHostCode("unexpected"))
        assertEquals(LibraryIssue.Response, LibraryIssue.fromHostCode(null))
        assertEquals(LibraryIssue.Response, LibraryIssue.fromHostCode(""))
    }

    // ------------------------------------------------------------ 读取校验

    @Test fun explicitEmptyOfficialListsAreValidEmptyStateNotAnError() {
        val parsed = LibraryPersonalContract.parseRead(
            syntheticRead(current = emptyList(), history = emptyList()),
            generation = 3,
            readAt = TEST_NOW,
        )
        assertTrue(parsed is LibraryReadParse.Valid)
        val snapshot = (parsed as LibraryReadParse.Valid).snapshot
        assertEquals(3L, snapshot.generation)
        assertEquals(TEST_NOW, snapshot.readAt)
        assertTrue(snapshot.current.isEmpty())
        assertTrue(snapshot.history.isEmpty())
        assertEquals(0, snapshot.currentTotal)
        assertEquals(0, snapshot.historyTotal)
        assertFalse(snapshot.truncated)
    }

    @Test fun officialFieldsCountsAndTotalsArePreservedWithoutLocalInference() {
        val parsed = LibraryPersonalContract.parseRead(
            syntheticRead(
                current = listOf(
                    syntheticLoan(
                        id = "  loan-a  ",
                        title = "  合成在借 A  ",
                        dueDate = " 2026-12-31 ",
                        renewable = true,
                        renewCount = 2,
                        renewLimit = 3,
                    ),
                    syntheticLoan(
                        id = "loan-b",
                        title = "合成在借 B",
                        dueDate = "",
                        renewable = false,
                        renewCount = 0,
                        blockedReason = "  已超期，不可续借  ",
                    ),
                ),
                history = listOf(syntheticHistory(title = " 合成历史 ", returnedDate = " 2026-01-02 ")),
                currentTotal = 25,
                historyTotal = 12,
            ),
            generation = 1,
            readAt = TEST_NOW,
        )
        assertTrue(parsed is LibraryReadParse.Valid)
        val snapshot = (parsed as LibraryReadParse.Valid).snapshot
        assertEquals(2, snapshot.current.size)
        val first = snapshot.current[0]
        assertEquals("loan-a", first.id)
        assertEquals("合成在借 A", first.title)
        assertEquals("2026-12-31", first.dueDate)
        assertTrue(first.renewEligible)
        assertEquals("可续借", first.renewabilityLabel)
        assertEquals("已续借 2 次 · 上限 3 次", first.renewCountLabel)
        val second = snapshot.current[1]
        assertEquals("loan-b", second.id)
        assertEquals("", second.dueDate)
        assertFalse(second.renewEligible)
        assertEquals("不可续借：已超期，不可续借", second.renewabilityLabel)
        assertEquals("已续借 0 次", second.renewCountLabel)
        assertEquals("合成历史", snapshot.history[0].title)
        assertEquals("2026-01-02", snapshot.history[0].returnedDate)
        assertEquals(25, snapshot.currentTotal)
        assertEquals(12, snapshot.historyTotal)
        assertTrue(snapshot.currentTruncated)
        assertTrue(snapshot.historyTruncated)
        assertTrue(snapshot.truncated)
    }

    @Test fun missingTotalsDefaultToActualRowsAndTruncationComesFromOfficialTotalsOnly() {
        val defaults = LibraryPersonalContract.parseRead(
            syntheticRead(current = listOf(syntheticLoan()), history = listOf(syntheticHistory())),
            generation = 1,
            readAt = TEST_NOW,
        ) as LibraryReadParse.Valid
        assertEquals(1, defaults.snapshot.currentTotal)
        assertEquals(1, defaults.snapshot.historyTotal)
        assertFalse(defaults.snapshot.truncated)

        val truncated = LibraryPersonalContract.parseRead(
            syntheticRead(
                current = listOf(syntheticLoan()),
                history = listOf(syntheticHistory()),
                currentTotal = 2,
                historyTotal = 5,
            ),
            generation = 1,
            readAt = TEST_NOW,
        ) as LibraryReadParse.Valid
        assertEquals(2, truncated.snapshot.currentTotal)
        assertEquals(5, truncated.snapshot.historyTotal)
        assertTrue(truncated.snapshot.currentTruncated)
        assertTrue(truncated.snapshot.historyTruncated)
    }

    @Test fun missingRenewabilityIsMalformedInsteadOfGuessed() {
        // 官方未返回续借资格时，不允许本地按到期日/编号猜“可续借”或“不可续借”。
        val parsed = LibraryPersonalContract.parseRead(
            syntheticRead(current = listOf(syntheticLoan(renewable = null))),
            generation = 1,
            readAt = TEST_NOW,
        )
        assertEquals(LibraryReadParse.Malformed, parsed)
    }

    @Test fun nonRenewableRowsMayOmitIdWhileRenewableRowsRequireUniqueIds() {
        val parsed = LibraryPersonalContract.parseRead(
            syntheticRead(
                current = listOf(
                    syntheticLoan(id = "", renewable = false),
                    syntheticLoan(id = "", renewable = false),
                    syntheticLoan(id = "loan-1", renewable = true),
                ),
            ),
            generation = 1,
            readAt = TEST_NOW,
        )
        assertTrue(parsed is LibraryReadParse.Valid)
        val loans = (parsed as LibraryReadParse.Valid).snapshot.current
        assertFalse(loans[0].renewEligible)
        assertFalse(loans[1].renewEligible)
        assertTrue(loans[2].renewEligible)

        val duplicate = LibraryPersonalContract.parseRead(
            syntheticRead(
                current = listOf(
                    syntheticLoan(id = "loan-1", renewable = true),
                    syntheticLoan(id = "loan-1", renewable = false),
                ),
            ),
            generation = 1,
            readAt = TEST_NOW,
        )
        assertEquals(LibraryReadParse.Malformed, duplicate)
    }

    @Test fun corruptOrIncompleteRowsNeverBecomeAnEmptyOrPartialSuccess() {
        val malformed: List<Pair<String, LibraryReadReply.Observed>> = listOf(
            "renewable missing" to syntheticRead(current = listOf(syntheticLoan(renewable = null))),
            "renewable blank id" to syntheticRead(current = listOf(syntheticLoan(id = ""))),
            "blank title" to syntheticRead(current = listOf(syntheticLoan(title = "   "))),
            "duplicate id" to syntheticRead(
                current = listOf(syntheticLoan(id = "dup"), syntheticLoan(id = "dup")),
            ),
            "negative count" to syntheticRead(current = listOf(syntheticLoan(renewCount = -1))),
            "negative limit" to syntheticRead(current = listOf(syntheticLoan(renewLimit = -1))),
            "current total below rows" to syntheticRead(
                current = listOf(syntheticLoan(id = "a"), syntheticLoan(id = "b")),
                currentTotal = 1,
            ),
            "history total below rows" to syntheticRead(
                current = emptyList(),
                history = listOf(syntheticHistory(title = "h1"), syntheticHistory(title = "h2")),
                currentTotal = 0,
                historyTotal = 1,
            ),
            "too many current rows" to syntheticRead(
                current = List(LIBRARY_MAX_LOANS + 1) { syntheticLoan(id = "loan-$it") },
            ),
            "too many history rows" to syntheticRead(
                current = emptyList(),
                history = List(LIBRARY_MAX_HISTORY + 1) { syntheticHistory(title = "history-$it") },
                currentTotal = 0,
            ),
            "title too long" to syntheticRead(current = listOf(syntheticLoan(title = "书".repeat(LIBRARY_TITLE_MAX + 1)))),
            "id too long" to syntheticRead(current = listOf(syntheticLoan(id = "i".repeat(LIBRARY_LOAN_ID_MAX + 1)))),
            "due date too long" to syntheticRead(current = listOf(syntheticLoan(dueDate = "2".repeat(LIBRARY_DATE_MAX + 1)))),
            "blocked reason too long" to syntheticRead(
                current = listOf(syntheticLoan(renewable = false, blockedReason = "因".repeat(LIBRARY_TITLE_MAX + 1))),
            ),
            "history title blank" to syntheticRead(current = emptyList(), history = listOf(syntheticHistory(title = "  "))),
            "history date too long" to syntheticRead(
                current = emptyList(),
                history = listOf(syntheticHistory(returnedDate = "1".repeat(LIBRARY_DATE_MAX + 1))),
            ),
        )
        for ((label, reply) in malformed) {
            val parsed = LibraryPersonalContract.parseRead(reply, generation = 1, readAt = TEST_NOW)
            assertEquals("$label should be malformed", LibraryReadParse.Malformed, parsed)
        }
    }

    // ------------------------------------------------------------ 续借逐本判定

    @Test fun onlyAChangedOfficialDueDateCountsAsConfirmed() {
        val judgement = LibraryPersonalContract.judgeRenew(
            listOf("a", "b"),
            syntheticRenew(
                before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                after = mapOf("a" to "2026-12-20", "b" to "2026-12-05"),
            ),
        )
        assertEquals(LibraryRenewStatus.Confirmed, judgement.outcomes.getValue("a").status)
        assertEquals("2026-12-20", judgement.outcomes.getValue("a").dueDate)
        assertEquals(LibraryRenewStatus.Failed, judgement.outcomes.getValue("b").status)
        assertEquals("", judgement.outcomes.getValue("b").dueDate)
        assertEquals(LibraryAccess.Ok, judgement.access)
        assertEquals(LibraryNoticeTone.Warning, judgement.notice.tone)
        assertTrue(judgement.notice.message.contains("部分续借成功"))
        assertTrue(judgement.notice.message.contains("成功 1 本"))
        assertTrue(judgement.notice.message.contains("未成功 1 本"))
    }

    @Test fun allChangedDueDatesAreConfirmedWithSuccessTone() {
        val judgement = LibraryPersonalContract.judgeRenew(
            listOf("a", "b"),
            syntheticRenew(
                before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                after = mapOf("a" to "2026-12-20", "b" to "2026-12-22"),
            ),
        )
        assertTrue(judgement.outcomes.values.all { it.status == LibraryRenewStatus.Confirmed })
        assertEquals("2026-12-22", judgement.outcomes.getValue("b").dueDate)
        assertEquals(LibraryNoticeTone.Success, judgement.notice.tone)
        assertTrue(judgement.notice.message.contains("续借成功"))
        assertTrue(judgement.notice.message.contains("共 2 本"))
    }

    @Test fun officialRejectionMarksEveryBookFailedAndSurfacesSanitizedOfficialMessage() {
        val judgement = LibraryPersonalContract.judgeRenew(
            listOf("a", "b"),
            syntheticRenew(
                accepted = false,
                message = "  借阅已超期，\n 请归还后再续借  ",
                before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                after = mapOf("a" to "2026-12-20", "b" to "2026-12-22"),
            ),
        )
        assertTrue(judgement.outcomes.values.all { it.status == LibraryRenewStatus.Failed })
        assertTrue(judgement.outcomes.values.all { it.dueDate.isEmpty() })
        assertEquals("借阅已超期， 请归还后再续借", judgement.outcomes.getValue("a").message)
        assertEquals(LibraryNoticeTone.Error, judgement.notice.tone)
        assertTrue(judgement.notice.message.contains("图书馆未接受本次续借：借阅已超期， 请归还后再续借"))
        assertEquals(LibraryAccess.Ok, judgement.access)
    }

    @Test fun officialRejectionMessageIsCappedAndBlankMessageUsesNativeFallback() {
        val longMessage = "原".repeat(LIBRARY_OFFICIAL_MESSAGE_MAX + 50)
        val capped = LibraryPersonalContract.judgeRenew(
            listOf("a"),
            syntheticRenew(accepted = false, message = longMessage, before = mapOf("a" to "2026-12-01")),
        )
        val notice = capped.notice.message
        assertTrue(notice.contains("图书馆未接受本次续借："))
        assertTrue(capped.outcomes.getValue("a").message.length <= LIBRARY_OFFICIAL_MESSAGE_MAX)
        assertTrue(notice.length <= "图书馆未接受本次续借：".length + LIBRARY_OFFICIAL_MESSAGE_MAX + 1)

        val blank = LibraryPersonalContract.judgeRenew(
            listOf("a"),
            syntheticRenew(accepted = false, message = "  \n ", before = mapOf("a" to "2026-12-01")),
        )
        assertTrue(blank.notice.message.contains("图书馆未接受本次续借"))
        assertEquals("官方未接受本次续借", blank.outcomes.getValue("a").message)
        assertEquals(LibraryRenewStatus.Failed, blank.outcomes.getValue("a").status)
    }

    @Test fun missingAfterReadIsUnknownNotSuccessOrFailure() {
        val judgement = LibraryPersonalContract.judgeRenew(
            listOf("a", "b"),
            syntheticRenew(before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"), after = null),
        )
        assertTrue(judgement.outcomes.values.all { it.status == LibraryRenewStatus.Unknown })
        assertTrue(judgement.outcomes.values.all { it.dueDate.isEmpty() })
        assertEquals(LibraryAccess.Ok, judgement.access)
        assertEquals(LibraryNoticeTone.Warning, judgement.notice.tone)
        assertTrue(judgement.notice.message.contains("尚未确认"))
        assertTrue(judgement.notice.message.contains("不要重复提交"))
    }

    @Test fun missingAfterReadWithAuthIssueGuidesOfficialFlow() {
        val login = LibraryPersonalContract.judgeRenew(
            listOf("a"),
            syntheticRenew(
                before = mapOf("a" to "2026-12-01"),
                after = null,
                afterIssue = LibraryIssue.LoginRequired,
            ),
        )
        assertTrue(login.outcomes.getValue("a").status == LibraryRenewStatus.Unknown)
        assertEquals(LibraryAccess.LoginRequired, login.access)
        assertTrue(login.notice.message.contains("重新登录"))
        assertTrue(login.notice.message.contains("不要重复提交"))

        val verification = LibraryPersonalContract.judgeRenew(
            listOf("a"),
            syntheticRenew(
                before = mapOf("a" to "2026-12-01"),
                after = null,
                afterIssue = LibraryIssue.VerificationRequired,
            ),
        )
        assertEquals(LibraryAccess.VerificationRequired, verification.access)
        assertTrue(verification.notice.message.contains("验证"))

        for (issue in listOf(LibraryIssue.Timeout, LibraryIssue.Network, LibraryIssue.Blocked, LibraryIssue.Response)) {
            val other = LibraryPersonalContract.judgeRenew(
                listOf("a"),
                syntheticRenew(before = mapOf("a" to "2026-12-01"), after = null, afterIssue = issue),
            )
            assertEquals(LibraryAccess.Ok, other.access)
            assertTrue(other.outcomes.getValue("a").status == LibraryRenewStatus.Unknown)
            assertTrue(other.notice.message.contains("尚未确认"))
        }
    }

    @Test fun hostRenewFailureIsAlwaysUnknownAndNeverFabricatesSuccessOrFailure() {
        val expectedAccess = mapOf(
            LibraryIssue.LoginRequired to LibraryAccess.LoginRequired,
            LibraryIssue.VerificationRequired to LibraryAccess.VerificationRequired,
            LibraryIssue.Timeout to LibraryAccess.Ok,
            LibraryIssue.Network to LibraryAccess.Ok,
            LibraryIssue.Blocked to LibraryAccess.Ok,
            LibraryIssue.Rejected to LibraryAccess.Ok,
            LibraryIssue.Response to LibraryAccess.Ok,
        )
        for ((issue, access) in expectedAccess) {
            val judgement = LibraryPersonalContract.judgeRenew(listOf("a", "b"), LibraryRenewReply.Failed(issue))
            assertTrue("$issue must be unknown", judgement.outcomes.values.all { it.status == LibraryRenewStatus.Unknown })
            assertTrue(judgement.outcomes.values.all { it.dueDate.isEmpty() })
            assertEquals(access, judgement.access)
            assertEquals(LibraryNoticeTone.Warning, judgement.notice.tone)
            assertEquals(LibraryPersonalText.renewUnknown(issue), judgement.notice.message)
        }
    }

    @Test fun unverifiableDueDatesAreUnknownNeverConfirmedOrFailed() {
        data class Case(
            val label: String,
            val reply: LibraryRenewReply.Observed,
            val a: LibraryRenewStatus,
            val b: LibraryRenewStatus,
        )
        val cases = listOf(
            // a 可核对（到期日变化）→ confirmed；b 后读缺失 → unknown，绝不记 failed。
            Case(
                "missing after id",
                syntheticRenew(
                    before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                    after = mapOf("a" to "2026-12-20"),
                ),
                LibraryRenewStatus.Confirmed,
                LibraryRenewStatus.Unknown,
            ),
            // b 提交前缺失 → unknown（无法比较）；a 可核对。
            Case(
                "missing before id",
                syntheticRenew(
                    before = mapOf("a" to "2026-12-01"),
                    after = mapOf("a" to "2026-12-20", "b" to "2026-12-22"),
                ),
                LibraryRenewStatus.Confirmed,
                LibraryRenewStatus.Unknown,
            ),
            Case(
                "empty before date",
                syntheticRenew(
                    before = mapOf("a" to "  ", "b" to "2026-12-05"),
                    after = mapOf("a" to "2026-12-20", "b" to "2026-12-05"),
                ),
                LibraryRenewStatus.Unknown,
                LibraryRenewStatus.Failed,
            ),
            Case(
                "empty after date",
                syntheticRenew(
                    before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                    after = mapOf("a" to "", "b" to "2026-12-05"),
                ),
                LibraryRenewStatus.Unknown,
                LibraryRenewStatus.Failed,
            ),
            Case(
                "oversized before date",
                syntheticRenew(
                    before = mapOf("a" to "2".repeat(LIBRARY_DATE_MAX + 1), "b" to "2026-12-05"),
                    after = mapOf("a" to "2026-12-20", "b" to "2026-12-05"),
                ),
                LibraryRenewStatus.Unknown,
                LibraryRenewStatus.Failed,
            ),
            Case(
                "oversized after date",
                syntheticRenew(
                    before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                    after = mapOf("a" to "2".repeat(LIBRARY_DATE_MAX + 1), "b" to "2026-12-05"),
                ),
                LibraryRenewStatus.Unknown,
                LibraryRenewStatus.Failed,
            ),
        )
        for (case in cases) {
            val judgement = LibraryPersonalContract.judgeRenew(listOf("a", "b"), case.reply)
            assertEquals("${case.label} a", case.a, judgement.outcomes.getValue("a").status)
            assertEquals("${case.label} b", case.b, judgement.outcomes.getValue("b").status)
            for (id in listOf("a", "b")) {
                val outcome = judgement.outcomes.getValue(id)
                if (outcome.status == LibraryRenewStatus.Confirmed) {
                    assertTrue("${case.label} $id confirmed needs a new date", outcome.dueDate.isNotEmpty())
                } else {
                    assertTrue("${case.label} $id must not fabricate a new date", outcome.dueDate.isEmpty())
                }
            }
        }
    }

    @Test fun dueDatesAreTrimmedAndMissingExtraIdsAreIgnored() {
        val judgement = LibraryPersonalContract.judgeRenew(
            listOf("a", "b"),
            syntheticRenew(
                before = mapOf("a" to " 2026-12-01 ", "b" to "2026-12-05", "extra" to "2026-11-11"),
                after = mapOf("a" to "2026-12-20", "b" to " 2026-12-05 ", "extra" to "2026-11-11"),
            ),
        )
        assertEquals("2026-12-20", judgement.outcomes.getValue("a").dueDate)
        assertEquals(LibraryRenewStatus.Failed, judgement.outcomes.getValue("b").status)
        assertEquals(setOf("a", "b"), judgement.outcomes.keys)
    }

    @Test fun summaryTonesCoverAllPartialAndEmptyOutcomeCombinations() {
        fun judge(before: Map<String, String>, after: Map<String, String?>) = LibraryPersonalContract.judgeRenew(
            listOf("a", "b"),
            syntheticRenew(
                before = before,
                after = after.mapValues { it.value ?: "" },
            ),
        )

        val allFailed = judge(mapOf("a" to "d1", "b" to "d2"), mapOf("a" to "d1", "b" to "d2"))
        assertEquals(LibraryNoticeTone.Error, allFailed.notice.tone)
        assertTrue(allFailed.notice.message.contains("续借未成功"))
        assertTrue(allFailed.outcomes.values.all { it.status == LibraryRenewStatus.Failed })

        val allUnknown = LibraryPersonalContract.judgeRenew(
            listOf("a", "b"),
            syntheticRenew(before = mapOf("a" to "d1", "b" to "d2"), after = emptyMap()),
        )
        assertEquals(LibraryNoticeTone.Warning, allUnknown.notice.tone)
        assertTrue(allUnknown.notice.message.contains("尚未确认"))
        assertTrue(allUnknown.notice.message.contains("2 本"))
        assertTrue(allUnknown.outcomes.values.all { it.status == LibraryRenewStatus.Unknown })

        val failedAndUnknown = judge(mapOf("a" to "d1", "b" to "d2"), mapOf("a" to "d1", "b" to null))
        assertEquals(LibraryNoticeTone.Warning, failedAndUnknown.notice.tone)
        assertTrue(failedAndUnknown.notice.message.contains("续借未成功或尚未确认"))
        assertTrue(failedAndUnknown.notice.message.contains("未成功 1 本"))
        assertTrue(failedAndUnknown.notice.message.contains("未确认 1 本"))

        val confirmedAndUnknown = LibraryPersonalContract.judgeRenew(
            listOf("a", "b", "c"),
            syntheticRenew(
                before = mapOf("a" to "d1", "b" to "d2", "c" to "d3"),
                after = mapOf("a" to "d1-new", "b" to "", "c" to "d3-new"),
            ),
        )
        // b 的 after 为空 → unknown；a/c 确认；无 failed（b 不是 failed）。
        assertTrue(confirmedAndUnknown.notice.message.contains("部分续借成功"))
        assertTrue(confirmedAndUnknown.notice.message.contains("成功 2 本"))
        assertTrue(confirmedAndUnknown.notice.message.contains("未确认 1 本"))
        assertFalse(confirmedAndUnknown.notice.message.contains("未成功"))
        assertEquals(LibraryRenewStatus.Unknown, confirmedAndUnknown.outcomes.getValue("b").status)
        assertEquals(LibraryNoticeTone.Warning, confirmedAndUnknown.notice.tone)
    }

    @Test fun duplicateRequestedIdsAndEmptyRequestAreHandledDeterministically() {
        val empty = LibraryPersonalContract.judgeRenew(emptyList(), LibraryRenewReply.Failed(LibraryIssue.Timeout))
        assertTrue(empty.outcomes.isEmpty())
        assertEquals(LibraryNoticeTone.Info, empty.notice.tone)
        assertEquals(LibraryAccess.Ok, empty.access)

        val duplicate = LibraryPersonalContract.judgeRenew(
            listOf("a", "a"),
            syntheticRenew(before = mapOf("a" to "d1"), after = mapOf("a" to "d2")),
        )
        assertEquals(setOf("a"), duplicate.outcomes.keys)
        assertTrue(duplicate.outcomes.getValue("a").status == LibraryRenewStatus.Confirmed)
        assertTrue(duplicate.notice.message.contains("共 1 本"))
    }

    // ------------------------------------------------------------ 原生文案

    @Test fun nativeMessagesAreDistinctNonBlankAndGuideOfficialLoginOrVerification() {
        val issues = LibraryIssue.entries
        val read = issues.map { LibraryPersonalText.readFailure(it) }
        val renewUnknown = issues.map { LibraryPersonalText.renewUnknown(it) }
        assertTrue(read.all { it.isNotBlank() })
        assertTrue(renewUnknown.all { it.isNotBlank() })
        assertEquals("read failure copy must explain each issue distinctly", read.size, read.toSet().size)
        assertEquals("renew unknown copy must explain each issue distinctly", renewUnknown.size, renewUnknown.toSet().size)
        assertTrue(LibraryPersonalText.readFailure(LibraryIssue.LoginRequired).contains("登录"))
        assertTrue(LibraryPersonalText.readFailure(LibraryIssue.VerificationRequired).contains("验证"))
        assertTrue(LibraryPersonalText.renewUnknown(LibraryIssue.LoginRequired).contains("重新登录"))
        assertTrue(LibraryPersonalText.renewUnknown(LibraryIssue.VerificationRequired).contains("验证"))
        assertTrue(renewUnknown.all { it.contains("不要重复提交") })
        assertNotNull(LibraryPersonalText.renewAfterUnavailable(null))
        assertTrue(LibraryPersonalText.renewAfterUnavailable(null).contains("尚未确认"))
        assertTrue(LibraryPersonalText.renewAfterUnavailable(LibraryIssue.LoginRequired).contains("重新登录"))
        assertNotEquals(
            LibraryPersonalText.renewAfterUnavailable(null),
            LibraryPersonalText.renewAfterUnavailable(LibraryIssue.Network),
        )
        assertTrue(LibraryPersonalText.HOST_REFUSED.contains("未提交"))
        assertTrue(LibraryPersonalText.SERVICE_UNAVAILABLE.contains("稍后重试"))
    }
}
