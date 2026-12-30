package cn.nynu.campusdemo

import java.util.function.Consumer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.host.HostMainCallbacks

class HostMainCallbacksTest {
    @Test fun disabledLegacyActionNeverPosts() {
        HostMainCallbacks.postPageAction(false, { error("post") }, { error("check") }, { error("action") })
    }

    @Test fun existingActionIsDispatchedOnlyUnderTheLiveGate() {
        val tasks = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        var visible = true
        repeat(2) {
            HostMainCallbacks.postPageAction(true, { tasks.add(it) }, { events += "check"; visible }, { events += "dispatch" })
        }
        assertTrue(events.isEmpty())
        visible = false
        tasks.removeFirst().run()
        visible = true
        tasks.removeFirst().run()
        assertEquals(listOf("check", "check", "dispatch"), events)
    }

    @Test fun accountCompletionReleasesBeforeAnUnavailablePage() {
        val events = mutableListOf<String>()
        HostMainCallbacks.accountFinished({ events += "release" }, { events += "check"; false },
            { error("no page") }, null, null, false)
        assertEquals(listOf("release", "check"), events)
    }

    @Test fun accountCompletionAndProgressKeepExistingReplyShape() {
        val scripts = mutableListOf<String>()
        val emit = Consumer<String> { scripts += it }
        val issue = "demo \"label\"\n"
        val obj = JSONObject().put("demo", true)
        HostMainCallbacks.accountFinished({}, { true }, { emit }, obj, issue, true)
        HostMainCallbacks.accountStage({ null }, "drop")
        HostMainCallbacks.accountStage({ emit }, issue)
        HostMainCallbacks.accountStep({ emit }, null)
        HostMainCallbacks.accountIdentity({ emit }, null)
        assertEquals(listOf(
            "window.accountResult($obj,${JSONObject.quote(issue)},true)",
            "window.accountStage(${JSONObject.quote(issue)})",
            "window.accountStep(${JSONObject.quote(null)})",
            "window.accountProgress && window.accountProgress(null)",
        ), scripts)
    }

    @Test fun retiredExporterAndUnboundSlotsAreAbsentButCurrentEntryPointsRemain() {
        val publicMethods = LegacyServicePageBridge::class.java.methods
        val bridgeMethods = publicMethods
            .filter { it.isAnnotationPresent(android.webkit.JavascriptInterface::class.java) }.map { it.name }.toSet()
        val removedAdapters = setOf("saveFixture", "acIrPreview", "acIrCarriers", "acIrSupported", "acIrSendAsync",
            "setLearningAuto", "forgetSchoolPassword", "forgetLearningPassword", "libraryCall", "copyLibraryCallNumber")
        assertTrue(removedAdapters.intersect(bridgeMethods).isEmpty())
        assertTrue(bridgeMethods.containsAll(listOf("enableCredentialRemember",
            "forgetSchoolCredentials", "forgetLearningCredentials")))
        for (retired in listOf("verifyLibraryLogin", "libraryPersonalSync", "libraryPersonalRenew")) {
            assertFalse("Retired bridge method is still present: $retired", publicMethods.any { it.name == retired })
        }

        assertTrue(setOf("catCachePath", "catCachePrefetch", "savePhoto").intersect(bridgeMethods).isEmpty())
        assertTrue("bindingToken" in bridgeMethods)
        assertTrue(setOf("syncTrajectory", "cancelTrajectorySync").intersect(bridgeMethods).isEmpty())
        val local = NativeServiceHostActivity.LocalPageBridge::class.java
        assertEquals(local, LegacyServicePageBridge::class.java.getMethod("bindingToken").declaringClass)
        assertTrue(setOf("serviceRequest", "powerQuery").intersect(bridgeMethods).isEmpty())
        val obsolete = setOf("LIBRARY_SYNC", "LIBRARY_RENEW", "libraryRequest", "libraryRenewRequest", "libraryScreen")
        assertTrue(LegacyServicePageBridge::class.java.declaredFields.none { it.name in obsolete })
        assertFalse(LegacyServicePageBridge::class.java.declaredMethods.any { it.name == "onActivityResult" })
        assertFalse(NativeServiceHostActivity::class.java.declaredMethods.any { it.name == "onActivityResult" })
        val resultHandler = HostViewActivity::class.java.getDeclaredMethod(
            "onActivityResult", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            android.content.Intent::class.java,
        )
        assertTrue(java.lang.reflect.Modifier.isProtected(resultHandler.modifiers))
    }
}
