package cn.nynu.campusdemo

import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import cn.nynu.campusdemo.core.model.AssessmentMeta
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.feature.academic.PlanRow
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.feature.timetable.ScheduleDecoder
import cn.nynu.campusdemo.feature.timetable.ScheduleRepository
import cn.nynu.campusdemo.feature.timetable.SchoolScheduleCalendar
import cn.nynu.campusdemo.feature.timetable.SchoolScheduleParseException
import cn.nynu.campusdemo.feature.academic.StudyPlan
import cn.nynu.campusdemo.feature.timetable.SyncReply
import cn.nynu.campusdemo.feature.timetable.withStudyPlan
import cn.nynu.campusdemo.feature.timetable.agenda
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.timetable.withRules

class ScheduleRepositoryTest {
    private val id = UUID.randomUUID().toString()
    private val other = UUID.randomUUID().toString()
    private val at = Instant.parse("2026-09-10T02:00:00Z")
    private val start = LocalDate.parse("2026-09-07")
    private fun payload(): JSONObject {
        val raw = JSONObject().put("source", "nynu-kingosoft").put("version", 2)
            .put("schoolAccount", id).put("week", 1).put("startOfTerm", start.toString())
            .put("term", "2026-1").put("importDate", at.toString())
            .put("slots", JSONArray(listOf("08:00–08:45", "08:55–09:40")))
            .put("covered", JSONArray(listOf(1, 2, 3, 4, 5)))
        fun course(name: String, weeks: List<Int>) = JSONObject().put("day", 7)
            .put("start", 1).put("length", 2).put("room", "").put("name", name)
            .put("weeks", JSONArray(weeks))
        return raw.put("courses", JSONArray().put(course("甲", listOf(1, 3)))
            .put(course("乙", listOf(2, 4))).put(course("丙", listOf(3))))
    }

    private val snapshot = ScheduleDecoder.decode(payload(), id, at)
    private val old = CampusState(LoginState.SignedIn, Session(owner = id, name = "甲"), snapshot)

    private class MemoryStore : ScheduleStore {
        var active = Session()
        var cache: Schedule? = null
        var broken = false
        var plan: AcademicCache? = null
        override suspend fun planCache(owner: String) = plan
        override suspend fun restore() = active
        override suspend fun cached(owner: String): Schedule? {
            check(!broken)
            return cache?.takeIf { it.owner == owner }
        }
        override suspend fun commit(session: Session, schedule: Schedule?) {
            check(!broken)
            active = session
            if (schedule != null) cache = schedule
        }
        override suspend fun logout() { active = Session(); cache = null }
        override suspend fun isWeekly() = false
        override suspend fun setWeekly(value: Boolean) = Unit
    }
    private val store = MemoryStore().apply { active = old.session; cache = snapshot }
    private val repo = ScheduleRepository(store) { at }

    @Test fun offlineDetailReadsOnlyCurrentOwnersPersonalPlanAndCurrentTerm() = runTest {
        fun course(name: String, term: String) = JSONObject().put("name", name).put("term", term)
            .put("code", "PLAN").put("category", "专业必修").put("credits", "3").put("hours", "48").put("method", "考试")
        val plan = JSONObject().put("year", 2026)
            .put("courses", JSONArray().put(course("甲", "2026-1")).put(course("乙", "2026-2")))
            .put("reference", JSONArray().put(course("丙", "2026-1")))
        val record = AcademicCache(id, "curriculum", at.toEpochMilli() + 1,
            JSONObject().put("curriculum", plan).toString())
        store.plan = record
        val restored = ScheduleRepository(store).restore().schedule!!
        assertEquals(AssessmentMeta("专业必修", "3", "48"), restored.rows.first().meta)
        assertTrue(restored.rows.filter { it.name != "甲" }.all { it.meta == AssessmentMeta() })
        assertEquals("考试", restored.rows.first().method)
        assertEquals("PLAN", restored.rows.first().code)
        val fast = ScheduleRepository(store).restoreFast().schedule!!
        assertEquals(AssessmentMeta(), fast.rows.first().meta)
        val attached = ScheduleRepository(store).withCachedPlan(fast)
        assertEquals(AssessmentMeta("专业必修", "3", "48"), attached.rows.first().meta)
        for (invalid in listOf(record.copy(owner = other), record.copy(payload = "{"), record.copy(topic = "grades"))) {
            store.plan = invalid
            assertEquals(snapshot, repo.restore().schedule)
        }
    }

    @Test fun planPrefersCodesAndDoesNotGuessWhenNamesCollide() {
        val course = PlanRow("2026-1", "C1", "大学英语（三）", "3", "考察", "选修", "32")
        val plan = StudyPlan(2026, "", listOf(course), 2025, emptyList(), false, false)
        val lesson = snapshot.rows.first().copy(name = "大学英语（３）")
        val source = snapshot.copy(rows = listOf(lesson, lesson.copy(code = "other"),
            lesson.copy(name = "不同名称", code = "c1", method = "考试", meta = AssessmentMeta(credits = "4"))))
        val earlier = source.withStudyPlan(plan, at.toEpochMilli() - 1).rows
        assertEquals("考查", earlier[0].method)
        assertEquals("", earlier[1].method)
        assertEquals("4", earlier[2].meta.credits)
        val newer = source.withStudyPlan(plan.copy(courses = listOf(course, course.copy(code = "C2"))),
            at.toEpochMilli() + 1).rows
        assertEquals("", newer[0].code)
        assertEquals("", newer[1].method)
        assertEquals("3", newer[2].meta.credits)
        assertEquals("考查", newer[2].method)
    }

    @Test fun oddEvenConflictAndCoveredEmptyWeek() {
        assertEquals(listOf("甲"), agenda(snapshot.rows, 1).map { it.name })
        assertEquals(listOf("乙"), agenda(snapshot.rows, 2).map { it.name })
        assertEquals(listOf("甲", "丙"), agenda(snapshot.rows, 3).map { it.name })
        assertTrue(5 in snapshot.covered && agenda(snapshot.rows, 5).isEmpty())
        assertFalse(6 in snapshot.covered)
    }

    @Test fun termBoundaryAndStaleCache() {
        assertFalse(snapshot.outdated(at))
        assertTrue(snapshot.outdated(at.plusSeconds(7 * 86400)))
        assertNull(snapshot.weekAt(LocalDate.parse("2027-02-22")))
        assertEquals(2, snapshot.weekAt(Instant.parse("2026-09-13T16:00:00Z").atZone(campusZone).toLocalDate()))
    }

    @Test fun invalidPayloadRejectedAsAWhole() {
        val inputs = listOf(payload().put("schoolAccount", other), payload().put("courses", JSONArray()),
            payload().put("term", "2026-2"), payload().put("week", 2),
            payload().put("covered", JSONArray(listOf(1, 2))),
            payload().apply { getJSONArray("courses").getJSONObject(1).put("start", 3) },
            payload().apply { getJSONArray("courses").getJSONObject(2).put("name", "") },
            payload().apply { getJSONArray("slots").put(0, "25:00–25:50") })
        inputs.forEach { raw -> assertThrows(IllegalArgumentException::class.java) {
            ScheduleDecoder.decode(raw, id, at)
        } }
    }

    @Test fun confirmedWithoutNameAndBadDataPreservesBoth() = runTest {
        val next = repo.finish(old, id, SyncReply(id, "", JSONObject(), false, ""))
        assertEquals(old.session, next.session)
        assertSame(snapshot, next.schedule)
        assertEquals(old, repo.restore())
    }

    @Test fun expiredSurvivesProcessRestartAndOfflineRead() = runTest {
        repo.finish(old, id, SyncReply("", "", null, true, ""))
        val next = ScheduleRepository(store).restore()
        assertEquals(LoginState.Expired, next.login)
        assertSame(snapshot, next.schedule)
    }

    @Test fun transientFailureDoesNotExpireSession() = runTest {
        repo.finish(old, id, SyncReply("", "", null, false, ""))
        assertEquals(old, repo.restore())
    }

    @Test fun unavailableCalendarKeepsTheConfirmedOwnersStoredTimetable() = runTest {
        val next = repo.finish(old, id, SyncReply(id, "", null, false, "当前学期缺少对应校历。"))
        assertEquals(LoginState.SignedIn, next.login)
        assertSame(snapshot, next.schedule)
        assertSame(snapshot, repo.restore().schedule)
    }

    @Test fun rejectedPortalGridKeepsTheConfirmedOwnersStoredTimetable() = runTest {
        val calendar = checkNotNull(SchoolScheduleCalendar.at(at))
        val fields = JSONArray(listOf(listOf("课程名称", "示例"), listOf("上课时间", "[1周]星期一[1节]")))
        val cells = JSONArray(listOf(listOf("weekly01_1", fields), listOf("weekly02_1", fields)))
        val raw = JSONObject().put("term", "2026-1").put("occupiedCells", 2).put("cells", cells)
        val error = assertThrows(SchoolScheduleParseException::class.java) { calendar.parseTimetable(raw) }
        val next = repo.finish(old, id, SyncReply(id, "", null, false, error.message.orEmpty()))
        assertEquals(LoginState.SignedIn, next.login)
        assertEquals(error.message, next.message)
        assertSame(snapshot, next.schedule)
        assertSame(snapshot, repo.restore().schedule)
    }

    @Test fun wrongIdentityNeverMerges() = runTest {
        repo.finish(old, id, SyncReply(other, "乙", payload(), false, ""))
        assertEquals(old, repo.restore())
        repo.finish(old, other, SyncReply(other, "乙", null, true, ""))
        assertEquals(old, repo.restore())
    }

    @Test fun logoutThenSecondUserCannotReadPreviousSnapshot() = runTest {
        repo.logout()
        assertEquals(LoginState.SignedOut, repo.restore().login)
        repo.finish(repo.restore(), other, SyncReply(other, "", null, false, ""))
        assertNull(repo.restore().schedule)
        assertEquals(other, repo.restore().session.owner)
    }

    @Test fun diskFailureKeepsConfirmedProfileAndPriorCache() = runTest {
        store.broken = true
        assertEquals(LoginState.ReadFailure, repo.restore().login)
        assertEquals(id, repo.restore().session.owner)
        val state = repo.finish(old, id, SyncReply(id, "乙", null, false, ""))
        assertEquals(old.session, state.session)
        assertSame(snapshot, state.schedule)
    }

    @Test fun uniquePlanCodeSurvivesFailureAndPublicRuleDoesNotAlterSource() = runTest {
        val record = JSONObject().put("timetableName", "甲").put("method", "考试")
            .put("code", "Test-A").put("credits", 2.5).put("hours", 32).put("category", "选修")
        val plan = JSONObject().put("term", "2026-1").put("matches", JSONArray().put(record))
        val next = repo.finish(old, id, SyncReply(id, "", payload().put("assessment", plan), false, ""))
        repo.finish(next, id, SyncReply(id, "", payload().put("assessmentError", "未读取"), false, ""))
        val source = repo.restore().schedule!!
        val original = source.rows.first()
        assertEquals("Test-A", original.code)
        assertEquals(AssessmentMeta("选修", "2.5", "32"), original.meta)
        val corrected = source.withRules(mapOf("test-a" to "考查"))
        assertEquals("考试", source.rows.first().method)
        assertTrue(corrected.rows.filter { it.name == "甲" }.all { it.method == "考查" })
        assertTrue(corrected.rows.filter { it.name != "甲" }.all { it.method.isBlank() })
    }


    @Test fun nativePlanIsClassifiedPerOccurrenceAndMalformedPlanKeepsPriorCourseDetails() = runTest {
        val timetable = payload().apply {
            getJSONArray("courses").getJSONObject(0).put("code","A1")
            getJSONArray("courses").getJSONObject(1).put("name","大学日语（ 二 ）")
        }
        val plan = JSONArray()
            .put(JSONObject().put("code","a1").put("name","标题不同").put("method","考试").put("credits","3"))
            .put(JSONObject().put("code","b1").put("name","大学日语2").put("method","考察"))
        val prepared = timetable.put("assessmentSource",JSONObject().put("term","2026-1").put("plan",plan))
        val fresh = repo.finish(old,id,SyncReply(id,"",prepared,false,""))
        assertEquals("",fresh.message)
        val schedule = requireNotNull(fresh.schedule)
        assertTrue(schedule.rows.filter { it.name == "甲" }.all { it.method == "考试" && it.meta.credits == "3" })
        assertTrue(schedule.rows.filter { it.name.startsWith("大学日语") }.all { it.method == "考查" && it.code == "b1" })
        assertTrue(schedule.rows.filter { it.name == "丙" }.all { it.method.isBlank() })

        val bad = JSONObject(timetable.toString()).put("assessmentSource",JSONObject().put("term","2026-2").put("plan",plan))
        val kept = repo.finish(fresh,id,SyncReply(id,"",bad,false,""))
        assertEquals("课表已更新，考核方式暂未刷新。",kept.message)
        assertEquals(schedule, kept.schedule)
    }

    @Test fun noRecoveryAcrossAmbiguousNamesOrDifferentCodes() = runTest {
        val previous = snapshot.copy(rows = snapshot.rows.mapIndexed { i, row ->
            row.copy(code = "old-$i", method = "考查", meta = AssessmentMeta(credits = "1"))
        })
        val raw = payload().put("assessmentError", "未读取")
        raw.getJSONArray("courses").getJSONObject(2).put("code", "new")
        repo.finish(old.copy(schedule = previous), id, SyncReply(id, "", raw, false, ""))
        assertTrue(repo.restore().schedule!!.rows.all { it.method.isEmpty() && it.meta == AssessmentMeta() })
    }

    @Test fun matchingAssessmentPersistsAcrossReadFailure() = runTest {
        val record = JSONObject().put("timetableName", "甲").put("method", "考试")
        val plan = JSONObject().put("term", "2026-1").put("matches", JSONArray().put(record))
        val data = payload().put("assessment", plan)
        val state = repo.finish(old, id, SyncReply(id, "", data, false, ""))
        assertEquals("考试", state.schedule!!.rows.first().method)
        assertEquals("单周", state.schedule.rows.first().badge)
        assertTrue(state.schedule.rows.filter { it.name != "甲" }.all { it.method.isBlank() })
        val next = payload().put("assessmentError", "未读取")
        repo.finish(state, id, SyncReply(id, "", next, false, ""))
        assertEquals("考试", repo.restore().schedule!!.rows.first().method)
    }

    @Test fun wrongTermOrAmbiguousMethodDoesNotClassify() {
        val row = JSONObject().put("timetableName", "甲").put("method", "考试")
        val methods = JSONArray().put(row)
        val plan = JSONObject().put("term", "2026-2").put("matches", methods)
        val data = payload().put("assessment", plan)
        assertTrue(ScheduleDecoder.decode(data, id, at).rows.all { it.method.isBlank() })
        methods.put(JSONObject().put("timetableName", "甲").put("method", "考查"))
        plan.put("term", "2026-1")
        assertTrue(ScheduleDecoder.decode(data, id, at).rows.all { it.method.isBlank() })
    }

    @Test fun secondSemesterNeverInheritsOldClassifications() = runTest {
        val second = Instant.parse("2027-02-22T00:00:00Z")
        val raw = payload().put("startOfTerm", "2027-02-22").put("term", "2026-2")
            .put("importDate", second.toString()).put("assessmentError", "未读取")
        val repo = ScheduleRepository(store) { second }
        val state = old.copy(schedule = snapshot.copy(rows = snapshot.rows.map { it.copy(method = "考试") }))
        repo.finish(state, id, SyncReply(id, "", raw, false, ""))
        val next = repo.restore().schedule!!
        assertEquals(LocalDate.parse("2027-02-22"), next.termStart)
        assertTrue(next.rows.all { it.method.isBlank() })
    }
}
