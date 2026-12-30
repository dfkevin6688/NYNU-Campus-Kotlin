package cn.nynu.campusdemo.feature.academic

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.FitnessBrowserRules
import cn.nynu.campusdemo.feature.academic.FitnessGradesHost
import cn.nynu.campusdemo.feature.academic.FitnessItem
import cn.nynu.campusdemo.feature.academic.FitnessRequestFence
import cn.nynu.campusdemo.feature.academic.FitnessResult
import cn.nynu.campusdemo.feature.academic.FitnessWindowResult
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.feature.academic.fitnessCampusReadBlock
import cn.nynu.campusdemo.feature.academic.parseFitnessScores
import cn.nynu.campusdemo.feature.academic.fitnessGradeYearTitle
import cn.nynu.campusdemo.feature.academic.fitnessQueryYears
import cn.nynu.campusdemo.feature.academic.fitnessSummaryMetrics
import cn.nynu.campusdemo.feature.academic.fitnessTotalScoreColor
import cn.nynu.campusdemo.feature.academic.fitnessVisibleItemDetail
import cn.nynu.campusdemo.feature.academic.fitnessAdmissionYearFromCachedPlan

class FitnessGradesTest {
    private val owner = "DEMO-123"
    private val success = FitnessResult.Scores("88", "良好", false, emptyList())

    @Test fun fitnessWindowReusesSuccessfulResultWithoutAnyTimeLimit() {
        val window = FitnessWindowResult(2026)
        fun tab(state: FitnessWindowResult) = FitnessGradesHost(owner, state, { true }, { null })
        val first = tab(window)
        first.resume()
        first.selectYear(2025)
        first.finish(requireNotNull(first.request), success)
        first.pause()

        val reopened = tab(window)
        assertEquals(2025, reopened.year)
        assertEquals(success, reopened.content)
        reopened.resume()
        assertNull(reopened.request)
        assertTrue(reopened.results.containsKey(2025))
        reopened.pause()

        // A fresh window starts empty; durable reuse across page entries comes from FitnessGradesCache.
        val newWindow = tab(FitnessWindowResult(2026))
        newWindow.resume()
        assertNull(newWindow.content)
        assertEquals(2026, newWindow.request?.year)
    }

    @Test fun seededCacheAvoidsSchoolReadsAndExplicitRefreshStillRereadsEveryYear() {
        val window = FitnessWindowResult(2026)
        window.seed(mapOf(2025 to FitnessResult.Empty, 2026 to success))
        val host = FitnessGradesHost(owner, window, { true }, { null })
        host.setYears(listOf(2025, 2026))
        host.resume()
        assertNull(host.request)
        assertEquals(success, host.results[2026])
        assertEquals(FitnessResult.Empty, host.results[2025])

        host.refresh()
        assertEquals(2025, host.request?.year)
        host.finish(requireNotNull(host.request), FitnessResult.Empty)
        assertEquals(2026, host.request?.year)
        host.finish(requireNotNull(host.request), success)
        assertNull(host.request)
        assertNull(host.failure)
    }

    @Test fun seedKeepsFresherInMemoryResultAndIgnoresFailures() {
        val window = FitnessWindowResult(2026)
        val fresh = FitnessResult.Scores("90", "优秀", false, emptyList())
        window.record(2026, fresh)
        window.seed(mapOf(2026 to success, 2025 to FitnessResult.Failure.Network, 2024 to FitnessResult.Empty))
        assertEquals(fresh, window.recent(2026))
        assertNull(window.recent(2025))
        assertEquals(FitnessResult.Empty, window.recent(2024))
    }

    @Test fun refreshCoalescesAndRetainsSameYearContentOnFailureUntilRetried() {
        val window = FitnessWindowResult(2026)
        val tab = FitnessGradesHost(owner, window, { true }, { null })
        tab.resume()
        tab.finish(requireNotNull(tab.request), success)
        tab.refresh()
        val request = requireNotNull(tab.request)
        tab.refresh()
        assertSame(request, tab.request)
        assertEquals(success, tab.content)
        tab.finish(request, FitnessResult.Failure.Network)
        assertEquals(success, tab.content)
        assertEquals(FitnessResult.Failure.Network, tab.failure)
        tab.refresh()
        val retry = requireNotNull(tab.request)
        assertNotSame(request, retry)
        tab.finish(retry, FitnessResult.Empty)
        assertEquals(FitnessResult.Empty, tab.content)
        assertEquals(FitnessResult.Empty, window.recent())
        assertNull(tab.failure)
    }

    @Test fun yearSwitchAndTabExitRejectLateResultsBeforeCaching() {
        var selected = true
        val window = FitnessWindowResult(2026)
        val tab = FitnessGradesHost(owner, window, { selected }, { null })
        tab.resume()
        tab.finish(requireNotNull(tab.request), success)
        tab.refresh()
        val priorYear = requireNotNull(tab.request)
        tab.selectYear(2025)
        val current = requireNotNull(tab.request)
        tab.finish(priorYear, success)
        assertNull(tab.content)
        assertSame(current, tab.request)
        selected = false
        tab.finish(current, success)
        tab.pause()
        assertNull(window.recent())
        selected = true
        tab.resume()
        assertNotSame(current, tab.request)
        assertEquals(2025, tab.request?.year)
    }

    @Test fun authorizationLossClearsCachedContentAndDiscardsPendingRequests() {
        val clears = listOf(FitnessResult.Failure.Login, FitnessResult.Failure.DifferentStudent,
            FitnessResult.Failure.UnverifiedStudent)
        for (issue in clears) {
            val window = FitnessWindowResult(2026)
            window.record(success)
            val tab = FitnessGradesHost(owner, window, { true }, { null })
            tab.resume()
            tab.refresh()
            tab.finish(requireNotNull(tab.request), issue)
            assertNull(window.recent())
            assertNull(tab.content)
            assertEquals(issue, tab.failure)
        }

        var block: FitnessResult.Failure? = null
        val window = FitnessWindowResult(2026)
        window.record(success)
        val tab = FitnessGradesHost(owner, window, { true }, { block })
        tab.resume()
        tab.refresh()
        val pending = requireNotNull(tab.request)
        block = FitnessResult.Failure.Unavailable
        tab.finish(pending, success)
        assertNull(window.recent())
        assertEquals(FitnessResult.Failure.Unavailable, tab.failure)
        tab.invalidate(FitnessResult.Failure.Unavailable)
        tab.finish(pending, success)
        assertNull(tab.content)
    }

    @Test fun schoolSyncBlocksReadsAndCancellationRejectsLateSuccess() {
        var block: FitnessResult.Failure? = FitnessResult.Failure.SchoolSync
        val window = FitnessWindowResult(2026)
        window.record(success)
        val tab = FitnessGradesHost(owner, window, { true }, { block })
        tab.resume()
        assertNull(tab.request)
        assertEquals(FitnessResult.Failure.SchoolSync, tab.failure)
        assertEquals(success, window.recent())
        block = null
        tab.refresh()
        val pending = requireNotNull(tab.request)
        tab.cancelRead()
        assertNull(window.recent())
        assertNull(tab.content)
        tab.finish(pending, success)
        assertNull(tab.content)
        assertEquals(FitnessResult.Failure.Cancelled, tab.failure)
    }

    @Test fun onlySignedInCampusStateCanStartTheOfficialFitnessRead() {
        assertNull(fitnessCampusReadBlock(LoginState.SignedIn, schoolSync = false))
        assertEquals(FitnessResult.Failure.SchoolSync,
            fitnessCampusReadBlock(LoginState.SignedIn, schoolSync = true))
        for (login in listOf(LoginState.SignedOut, LoginState.Expired)) {
            val failure = requireNotNull(fitnessCampusReadBlock(login, schoolSync = false))
            assertEquals(FitnessResult.Failure.CampusLogin, failure)
            assertTrue(failure.requiresSchoolAccount)
        }
        for (login in listOf(LoginState.ReadFailure, LoginState.Restoring)) {
            assertEquals(FitnessResult.Failure.Unavailable, fitnessCampusReadBlock(login, schoolSync = false))
        }
    }

    @Test fun campusExpiryClearsTheSnapshotAndRejectsAnInFlightReply() {
        var login = LoginState.SignedIn
        val window = FitnessWindowResult(2026)
        window.record(success)
        val tab = FitnessGradesHost(owner, window, { true }) {
            fitnessCampusReadBlock(login, schoolSync = false)
        }
        tab.resume()
        tab.refresh()
        val pending = requireNotNull(tab.request)

        login = LoginState.Expired
        tab.invalidate(FitnessResult.Failure.CampusLogin)
        tab.finish(pending, success)
        tab.refresh()
        assertNull(tab.request)
        assertNull(tab.content)
        assertNull(window.recent())
        assertEquals(FitnessResult.Failure.CampusLogin, tab.failure)
    }

    @Test fun officialLoginFailureWaitsForAnExplicitUserAction() {
        val window = FitnessWindowResult(2026)
        val tab = FitnessGradesHost(owner, window, { true }, { null })
        tab.resume()
        val singleSignOn = requireNotNull(tab.request)
        assertFalse(singleSignOn.allowSchoolVerification)
        tab.finish(singleSignOn, FitnessResult.Failure.Login)
        tab.pause()
        tab.resume()
        assertNull(tab.request)
        assertTrue(requireNotNull(tab.failure).requiresSchoolAccount)
        tab.verifyWithSchool()
        val verification = requireNotNull(tab.request)
        assertTrue(verification.allowSchoolVerification)
        tab.cancelRead()
        tab.finish(verification, success)
        assertNull(window.recent())
        tab.refresh()
        assertFalse(requireNotNull(tab.request).allowSchoolVerification)
    }

    @Test fun campusExpiryAlsoBlocksManualSchoolVerification() {
        var login = LoginState.SignedIn
        val tab = FitnessGradesHost(owner, FitnessWindowResult(2026), { true }) {
            fitnessCampusReadBlock(login, schoolSync = false)
        }
        tab.resume()
        tab.finish(requireNotNull(tab.request), FitnessResult.Failure.Login)
        login = LoginState.Expired
        tab.verifyWithSchool()
        assertNull(tab.request)
        assertEquals(FitnessResult.Failure.CampusLogin, tab.failure)
    }

    @Test fun scoreFieldsAcceptNumbersAndStringsAndKeepZero() {
        val result = parseFitnessScores(
            """{"status":"1","data":{"student_num":"demo-123","studentYear":1999,"total_score":0,"total_grade":"不及格",
                "bmi_score":"0","bmi_grade":2,"bmi_class":"18.9","jump_score":null,"pull_and_sit_score":"8 次",
                "run_score":""}}""", owner,
        ) as FitnessResult.Scores
        assertEquals("0", result.total)
        assertEquals("不及格", result.grade)
        assertFalse(result.incomplete)
        assertEquals(7, result.items.size)
        assertEquals(FitnessItem("身高体重（BMI）", "0", "2", "18.9"), result.items.first())
        assertFalse(result.items[2].hasResult)
        assertEquals("8 次", result.items[4].score)
        assertFalse(result.items.last().hasResult)
    }

    @Test fun incompleteTotalDoesNotOverwriteAnActualZeroInAnItem() {
        val result = parseFitnessScores(
            """{"status":1,"data":{"student_num":"DEMO-123","lack_show_score_msg":"1","total_score":0,
                "total_grade":"-","vc_score":0}}""", owner,
        ) as FitnessResult.Scores
        assertTrue(result.incomplete)
        assertNull(result.total)
        assertNull(result.grade)
        assertEquals("0", result.items[1].score)
        assertFalse(result.items[2].hasResult)
    }

    @Test fun emptySuccessIsDistinctFromAuthAndMalformedResponses() {
        for (data in listOf("null", "[]", "{}", "\"\"", """{"student_num":"DEMO-123","total_score":null}""")) {
            assertEquals(FitnessResult.Empty, parseFitnessScores("""{"status":1,"data":$data}""", owner))
        }
        assertEquals(FitnessResult.Failure.Login,
            parseFitnessScores("""{"status":0,"msg":"登录信息失效"}""", owner))
        assertEquals(FitnessResult.Failure.Format, parseFitnessScores("<html></html>", owner))
        assertEquals(FitnessResult.Failure.Format, parseFitnessScores("""{"status":1}""", owner))
        assertEquals(FitnessResult.Failure.Format, parseFitnessScores("""{"status":0,"data":null}""", owner))
    }

    @Test fun matchesExactStudentNumberBeforeDisplayingScores() {
        assertEquals(FitnessResult.Failure.DifferentStudent,
            parseFitnessScores("""{"status":1,"data":{"student_num":"DEMO-124","total_score":88}}""", owner))
        assertEquals(FitnessResult.Failure.UnverifiedStudent,
            parseFitnessScores("""{"status":1,"data":{"total_score":88}}""", owner))
        assertEquals(FitnessResult.Failure.UnverifiedStudent,
            parseFitnessScores("""{"status":1,"data":{"student_num":true,"total_score":88}}""", owner))
        assertEquals(FitnessResult.Failure.DifferentStudent,
            parseFitnessScores("""{"status":1,"data":{"student_num":1234,"total_score":88}}""", "01234"))
        assertTrue(parseFitnessScores("""{"status":1,"data":{"student_num":1234,"total_score":88}}""", "1234")
            is FitnessResult.Scores)
    }

    @Test fun oldRequestsCannotPublishAfterRetryYearChangeAccountChangeOrLeaving() {
        var currentOwner = owner
        var visible = true
        val fence = FitnessRequestFence(owner) { visible && currentOwner == owner }
        val first = fence.start(2026)
        assertTrue(fence.permits(first))
        val previousYear = fence.start(2025)
        val retry = fence.start(2026)
        assertFalse(fence.permits(first))
        assertFalse(fence.permits(previousYear))
        assertTrue(fence.permits(retry))
        currentOwner = "DEMO-124"
        assertFalse(fence.permits(retry))
        currentOwner = owner
        visible = false
        assertFalse(fence.permits(retry))
        fence.clear()
        visible = true
        assertFalse(fence.permits(retry))
    }

    @Test fun officialHttpsHostsOnlyAndReadStartsAtPortalHome() {
        assertTrue(FitnessBrowserRules.allowed(FitnessBrowserRules.ENTRY))
        assertTrue(FitnessBrowserRules.login("https://authserver.nynu.edu.cn/cas/login"))
        assertTrue(FitnessBrowserRules.login("https://authserver.nynu.edu.cn:443/authserver/login"))
        for (blocked in listOf(
            "http://nysyty.nynu.edu.cn/score",
            "https://nysyty.nynu.edu.cn:444/score",
            "https://nysyty.nynu.edu.cn:/score",
            "https://nysyty.nynu.edu.cn.evil.example/score",
            "https://evil.example@nysyty.nynu.edu.cn/score",
            "https://nysyty.nynu.edu.cn@evil.example/score",
            "https://nysyty.nynu.edu.cn./score",
            "https://nysyty.nynu.edu.cn\\@evil.example/score",
            "file:///score", "javascript:alert(1)", "//nysyty.nynu.edu.cn/score",
        )) assertFalse(blocked, FitnessBrowserRules.allowed(blocked))
        assertFalse(FitnessBrowserRules.ready(FitnessBrowserRules.ENTRY))
        assertTrue(FitnessBrowserRules.entry(FitnessBrowserRules.ENTRY))
        val unexpected = "https://nysyty.nynu.edu.cn/bdlp_h5_fitness_test/view/other.html"
        assertTrue(FitnessBrowserRules.allowed(unexpected))
        assertFalse(FitnessBrowserRules.entry(unexpected))
        assertFalse(FitnessBrowserRules.login(unexpected))
        assertFalse(FitnessBrowserRules.ready(unexpected))
        for (path in listOf("view/main/newIndex.html", "public/view/main/newIndex.html")) {
            assertTrue(FitnessBrowserRules.ready("https://nysyty.nynu.edu.cn/bdlp_h5_fitness_test/$path?role=1"))
            assertFalse(FitnessBrowserRules.ready("https://authserver.nynu.edu.cn/bdlp_h5_fitness_test/$path"))
        }
    }

    @Test fun yearHeadingUsesVerifiedAdmissionYearAndKeepsRawYearWhenUnavailable() {
        assertEquals("2026 年", fitnessGradeYearTitle(2026, null))
        assertEquals("2026 年", fitnessGradeYearTitle(2026, 1999))
        assertEquals("2026 年", fitnessGradeYearTitle(2026, 2030))
        assertEquals("大一 · 2026 年", fitnessGradeYearTitle(2026, 2026))
        assertEquals("大二 · 2026 年", fitnessGradeYearTitle(2026, 2025))
        assertEquals("大四 · 2026 年", fitnessGradeYearTitle(2026, 2023))
        assertEquals("2026 年", fitnessGradeYearTitle(2026, 2010))
    }

    @Test fun gradeQueriesCoverOnlyTheValidatedStudyYearsAndCacheEachYear() {
        assertEquals(listOf(2025, 2026), fitnessQueryYears(2026, 2025))
        assertEquals(listOf(2026), fitnessQueryYears(2026, null))
        assertEquals(listOf(2026), fitnessQueryYears(2026, 2030))
        assertTrue(fitnessQueryYears(1999, 2023).isEmpty())

        val window = FitnessWindowResult(2026)
        val host = FitnessGradesHost(owner, window, { true }, { null })
        host.setYears(listOf(2025, 2026))
        host.resume()
        val first = requireNotNull(host.request)
        assertEquals(2025, first.year)
        host.finish(first, success)
        assertEquals(2026, host.request?.year)
        host.finish(requireNotNull(host.request), FitnessResult.Empty)
        assertEquals(success, host.results[2025])
        assertEquals(FitnessResult.Empty, host.results[2026])
        host.pause()

        val reopened = FitnessGradesHost(owner, window, { true }, { null })
        reopened.setYears(listOf(2025, 2026))
        reopened.resume()
        assertNull(reopened.request)
        assertEquals(success, reopened.results[2025])
        assertEquals(FitnessResult.Empty, reopened.results[2026])
        // Without the in-memory window (new page entry), only the years missing from cache are read.
        val freshWindow = FitnessWindowResult(2026)
        freshWindow.seed(mapOf(2025 to success))
        val fresh = FitnessGradesHost(owner, freshWindow, { true }, { null })
        fresh.setYears(listOf(2025, 2026))
        fresh.resume()
        assertEquals(2026, fresh.request?.year)
        assertEquals(success, fresh.results[2025])
        assertNull(fresh.results[2026])
    }

    @Test fun summaryMetricsMatchTheHistoryGradesCardShape() {
        val partial = FitnessResult.Scores("64.8", "及格", false, listOf(
            FitnessItem("身高体重（BMI）", "171.5 / 67.7", "正常", null),
            FitnessItem("肺活量", null, null, null),
        ))
        assertEquals(listOf("64.8" to "总分", "及格" to "等级", "1" to "已评项目"), fitnessSummaryMetrics(partial))
        val incomplete = FitnessResult.Scores(null, null, true, emptyList())
        assertEquals(listOf("缺项" to "总分", "—" to "等级", "0" to "已评项目"), fitnessSummaryMetrics(incomplete))
        val empty = FitnessResult.Scores(null, "—", false, emptyList())
        assertEquals("暂无成绩" to "总分", fitnessSummaryMetrics(empty).first())
    }

    @Test fun fiftyMeterRunReadsTheSchoolFiftyMField() {
        val result = parseFitnessScores(
            """{"status":1,"data":{"student_num":"DEMO-123","total_score":64.8,"total_grade":"及格",
                "bmi_score":"171.5/67.7","bmi_grade":"正常","bmi_class":"green",
                "vc_score":4115,"vc_grade":"及格","vc_class":"green",
                "jump_score":"220.0","jump_grade":"及格","jump_class":"green",
                "sit_and_reach_score":"16.9","sit_and_reach_grade":"及格","sit_and_reach_class":"green",
                "pull_and_sit_score":"","pull_and_sit_grade":"缺项","pull_and_sit_class":"red",
                "50m_score":"8.0","50m_grade":"及格","50m_class":"green",
                "run_score":"4'40''","run_grade":"不及格","run_class":"red"}}""", owner,
        ) as FitnessResult.Scores
        val run50 = result.items.first { it.name == "50 米跑" }
        assertEquals("8.0", run50.score)
        assertEquals("及格", run50.grade)
        assertEquals("green", run50.measurement)
        assertTrue(run50.hasResult)
        assertEquals("", result.items.first { it.name == "引体向上／仰卧起坐" }.score.orEmpty())
        assertEquals("4'40''", result.items.first { it.name == "耐力跑" }.score)
    }

    @Test fun totalScoreUsesColorToShowPassOrFail() {
        assertEquals(androidx.compose.ui.graphics.Color(0xFF248565), fitnessTotalScoreColor("64.8", "及格"))
        assertEquals(androidx.compose.ui.graphics.Color(0xFFD34D55), fitnessTotalScoreColor("52", "不及格"))
        assertEquals(androidx.compose.ui.graphics.Color(0xFFD34D55), fitnessTotalScoreColor("55", null))
        assertEquals(androidx.compose.ui.graphics.Color(0xFF248565), fitnessTotalScoreColor("60", null))
        assertNull(fitnessTotalScoreColor("缺项", null))
    }

    @Test fun rawPresentationColorTokensAreNotShownAsFitnessMeasurements() {
        assertEquals("及格", fitnessVisibleItemDetail("green", "及格"))
        assertEquals("正常", fitnessVisibleItemDetail("red", "正常"))
        assertEquals("171.5 / 67.7 · 正常", fitnessVisibleItemDetail("171.5 / 67.7", "正常"))
        assertEquals("正常", fitnessVisibleItemDetail(null, "green · 正常"))
        assertEquals("", fitnessVisibleItemDetail("green", "red"))
    }

    @Test fun admissionYearCanOnlyComeFromAValidatedCachedStudyPlan() {
        val valid = """
            {"curriculum":{"year":2023,"major":"体育教育","courses":[
              {"term":"2023-1","name":"大学英语","code":"E1","credits":"2","method":"考试","category":"必修","hours":"32"}
            ]}}
        """.trimIndent()
        assertEquals(2023, fitnessAdmissionYearFromCachedPlan(valid))
        assertNull(fitnessAdmissionYearFromCachedPlan("{}"))
        assertNull(fitnessAdmissionYearFromCachedPlan("""{"curriculum":{"year":1999,"courses":[]}}"""))
    }
}
