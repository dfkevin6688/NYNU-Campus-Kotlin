package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcademicReadScriptsTest {
    private val account = "fixture\"A"
    private val quoted = JSONObject.quote(account)
    private fun plan(kind: String, native: Boolean, session: Boolean = false,
                     grades: Boolean = false, curriculum: Boolean = false,
                     classQuery: JSONObject? = null, debug: Boolean = false,
                     scheduleReader: () -> String = { "scheduleFixture" }) =
        AcademicReadScripts.build("academicFixture", scheduleReader, account, kind,
            native, session, grades, curriculum, classQuery, debug)

    @Test fun nativeScheduleWaitsForTheAlreadyExistingVerifiedIdentityAndAvoidsLegacyDebugFlag() {
        val source = plan("account", native = true, debug = true)
        assertTrue(source.startsWith("((state,current)=>{const __nynuAcademicReader=(academicFixture);" +
            "const __nynuAcademicReadContext={};" +
            "__nynuAcademicReader(" +
            JSONObject.quote("identity-verified") + ",null," + quoted + ",__nynuAcademicReadContext)"))
        assertTrue(source.contains("if(!current())return null;if(identity.error)return identity;state.identity=identity;return scheduleFixture"))
        assertTrue(source.contains("('account-native',timetable," + quoted + ",__nynuAcademicReadContext);"))
        assertTrue(source.contains("state.result=data.error?data:{...data,...identity}"))
        assertTrue(source.contains("state.resumeTimetable=async timetable"))
        assertFalse(source.contains("Promise.all"))
        assertFalse(source.contains("__nynuDebug"))
    }

    @Test fun retiredTimetableDoesNotLoadReadersOrEmitALegacyCall() {
        val source = plan("account", native = false, scheduleReader = { error("retired timetable read") })
        assertTrue(source.contains("if(current())state.result={code:'unsupported'"))
        assertFalse(source.contains("__nynuAcademicReader"))
        assertFalse(source.contains("resumeTimetable"))
    }

    @Test fun nativeTimetableResumesOnceForTheCurrentRawTimetable() {
        val document = SchoolDocument(3, "https://vpn.nynu.edu.cn/nysfjw/frame/homes.action")
        val command = AcademicReadScripts.resumeTimetable(document, JSONObject().put("term", "2026-1"))
        assertTrue(command.contains("state?.generation!==3"))
        assertTrue(command.contains("!Array.isArray(state.result?.cells)"))
        assertTrue(command.indexOf("state.resumeTimetable=null") < command.indexOf("resume({"))
    }

    @Test fun onlyCompatibilityGradesOrPlanReadsUseTheExistingParallelTemplate() {
        val grade = plan("grades", native = false, grades = true, debug = true)
        assertTrue(grade.startsWith("((state,current)=>{window.__nynuDebug=true;"))
        assertTrue(grade.contains("Promise.all([__nynuAcademicReader(\"identity-basic\",null," + quoted +
            ",__nynuAcademicReadContext),__nynuAcademicReader(\"grades\",null," + quoted +
            ",__nynuAcademicReadContext)])"))
        assertTrue(grade.contains("if(identity&&identity.error){state.result=identity;return;}"))
        assertTrue(plan("curriculum", native = false, curriculum = true).contains("Promise.all"))
        assertFalse(plan("grades", native = true, grades = true).contains("Promise.all"))
    }

    @Test fun nativeClassroomTimeUsesTheExistingDistinctReaderVariant() {
        val query = JSONObject().put("op", "search").put("mode", "time")
        assertTrue(plan("classroom", native = true, classQuery = query).contains(
            "('classroom-native'," + query + "," + quoted + ",__nynuAcademicReadContext)"))
        assertFalse(plan("classroom", native = false, classQuery = query).contains("classroom-native"))
        assertFalse(plan("classroom", native = true, classQuery = JSONObject().put("op", "search")
            .put("mode", "room")).contains("classroom-native"))
        assertEquals(1, plan("grades", native = false, grades = true).windowed("academicFixture".length)
            .count { it == "academicFixture" })
    }

    @Test fun nonScheduleOperationsNeverLoadPortalAssetsAndScheduleLoadsItsExistingReaderOnce() {
        val unexpected: () -> String = { error("schedule assets must not be read for this operation") }
        plan("school-cookie", native = true, session = true, scheduleReader = unexpected)
        plan("grades", native = true, grades = true, scheduleReader = unexpected)
        plan("curriculum", native = true, curriculum = true, scheduleReader = unexpected)
        plan("classroom", native = true, classQuery = JSONObject().put("op", "search"),
            scheduleReader = unexpected)
        var reads = 0
        val schedule = plan("account", native = true, scheduleReader = {
            reads++
            "scheduleFixture"
        })
        assertEquals(1, reads)
        assertEquals(plan("account", native = true), schedule)
    }

    @Test fun sessionOnlyKeepsItsOutputMarkerAndNeverInvokesTheBusinessReader() {
        val source = plan("school-cookie", native = false, session = true)
        assertTrue(source.contains("__nynuAcademicReader(\"identity\",null," + quoted +
            ",__nynuAcademicReadContext)"))
        assertTrue(source.contains("return {...identity,session:true};"))
        assertFalse(source.contains("scheduleFixture"))
    }
}
