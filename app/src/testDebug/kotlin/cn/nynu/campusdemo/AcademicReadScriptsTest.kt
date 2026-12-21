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
        assertTrue(source.startsWith("window.__nynuData=null;window.__nynuIdentity=null;(academicFixture)(" +
            JSONObject.quote("identity-verified") + ",null," + quoted + ")"))
        assertTrue(source.contains("if(identity.error)return identity;window.__nynuIdentity=identity;return scheduleFixture"))
        assertTrue(source.contains("('account-native',schedule," + quoted + ");"))
        assertTrue(source.contains("...schedule,...data,...identity"))
        assertFalse(source.contains("Promise.all"))
        assertFalse(source.contains("__nynuDebug"))
    }

    @Test fun onlyCompatibilityGradesOrPlanReadsUseTheExistingParallelTemplate() {
        val grade = plan("grades", native = false, grades = true, debug = true)
        assertTrue(grade.startsWith("window.__nynuDebug=true;"))
        assertTrue(grade.contains("Promise.all([(academicFixture)(\"identity-basic\",null," + quoted +
            "),(academicFixture)(\"grades\",null," + quoted + ")])"))
        assertTrue(grade.contains("if(identity&&identity.error){window.__nynuData=identity;return;}"))
        assertTrue(plan("curriculum", native = false, curriculum = true).contains("Promise.all"))
        assertFalse(plan("grades", native = true, grades = true).contains("Promise.all"))
    }

    @Test fun nativeClassroomTimeUsesTheExistingDistinctReaderVariant() {
        val query = JSONObject().put("op", "search").put("mode", "time")
        assertTrue(plan("classroom", native = true, classQuery = query).contains("('classroom-native'," + query + "," + quoted + ")"))
        assertFalse(plan("classroom", native = false, classQuery = query).contains("classroom-native"))
        assertFalse(plan("classroom", native = true, classQuery = JSONObject().put("op", "search")
            .put("mode", "room")).contains("classroom-native"))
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
        assertTrue(source.contains("(academicFixture)(\"identity\",null," + quoted + ")"))
        assertTrue(source.contains("return {...identity,session:true};"))
        assertFalse(source.contains("scheduleFixture"))
    }
}
