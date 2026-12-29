package cn.nynu.campusdemo

import android.app.Activity
import android.content.Context
import android.widget.FrameLayout
import java.lang.reflect.Modifier
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningVault

/** Static JVM contract only: no Android, network, vault or WebView instance is invoked. */
class AccountSyncWholeReplacementTest {
    private val api = AccountSync::class.java
    private val host = AccountSync.Host::class.java
    private val string = String::class.java
    private val bool = Boolean::class.javaPrimitiveType!!

    @Test fun javaFactoriesAndDebugFieldRemainStatic() {
        val common = arrayOf(Activity::class.java, FrameLayout::class.java, host)
        for ((name, types) in mapOf(
            "learning" to common + string,
            "timetable" to common + arrayOf(string, string, bool),
            "academic" to common + arrayOf(string, string, string),
        )) {
            val method = api.getDeclaredMethod(name, *types)
            assertTrue(Modifier.isStatic(method.modifiers))
            assertEquals(api, method.returnType)
            assertTrue(method.exceptionTypes.contains(Exception::class.java))
        }
        assertTrue(Modifier.isStatic(api.getDeclaredMethod("warmCampusProbe", Context::class.java).modifiers))
        assertTrue(Modifier.isStatic(api.getDeclaredMethod("debug", string).modifiers))
        val debug = api.getDeclaredField("debugLogging")
        assertEquals(bool, debug.type)
        assertTrue(Modifier.isStatic(debug.modifiers) && Modifier.isVolatile(debug.modifiers))
    }

    @Test fun bothApplicationConstructorsUsePlatformAndHostContractWithTheSameCheckedException() {
        val common = arrayOf(
            Activity::class.java, FrameLayout::class.java, host, string, string, string,
            Long::class.javaPrimitiveType!!, string, bool, bool,
        )
        assertFalse(api.declaredConstructors.any { it.parameterTypes.any { type -> type.simpleName == "MainActivity" } })
        val expanded = common + arrayOf(string, string, string)
        for (types in listOf(common, expanded)) {
            val constructor = api.getDeclaredConstructor(*types)
            assertTrue(constructor.exceptionTypes.contains(Exception::class.java))
        }
    }

    @Test fun javaHostStillGetsJvmDefaultsAndOriginalCallbackDescriptors() {
        for ((name, params) in mapOf(
            "legacyPowerDiagnosticMode" to emptyArray<Class<*>>(),
            "learningWorkUrls" to emptyArray<Class<*>>(),
            "learningVault" to emptyArray<Class<*>>(),
            "syncStep" to arrayOf<Class<*>>(string),
            "showLearningVerification" to arrayOf<Class<*>>(bool),
            "schoolTransportIssue" to arrayOf<Class<*>>(string, Int::class.javaPrimitiveType!!, bool),
            "powerComplete" to arrayOf<Class<*>>(string, JSONObject::class.java, string),
        )) {
            assertTrue(name, host.getDeclaredMethod(name, *params).isDefault)
        }
        assertNotNull(host.getDeclaredMethod("syncAuthenticated", JSONObject::class.java))
        assertNotNull(host.getDeclaredMethod("syncComplete", JSONObject::class.java, string, bool))
        assertNotNull(host.getDeclaredMethod("syncRendererGone", api, string, string))
        val urls = AccountSync.WorkUrls::class.java
        assertEquals(string, urls.getDeclaredMethod("get", string).returnType)
        assertNotNull(urls.getDeclaredMethod("put", string, string))
        assertNotNull(urls.getDeclaredMethod("remove", string))
        assertNotNull(urls.getDeclaredMethod("clear"))
    }

    @Test fun diagnosticModeRemainsOptInAndEvaluatesPowerThenDebugThenCurrentHost() {
        val default = object : AccountSync.Host {
            override fun schoolVault(): LearningVault = error("unused")
            override fun clearSchoolPassword(): Boolean = error("unused")
            override fun syncStage(stage: String) = error("unused")
            override fun syncAuthenticated(identity: JSONObject?) = error("unused")
            override fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean) = error("unused")
            override fun syncRendererGone(sender: AccountSync, kind: String, message: String) = error("unused")
        }
        assertFalse(default.legacyPowerDiagnosticMode())
        val calls = mutableListOf<String>()
        var debugOn = true
        var legacy = true
        fun active(power: Boolean) = AccountSync.legacyPowerDiagnosticsEnabled(power,
            { calls += "debug"; debugOn }, { calls += "owner"; legacy })
        assertFalse(active(power = false))
        assertTrue(calls.isEmpty())
        debugOn = false
        assertFalse(active(power = true))
        assertEquals(listOf("debug"), calls)
        calls.clear()
        debugOn = true
        assertTrue(active(power = true))
        assertEquals(listOf("debug","owner"), calls)
        calls.clear()
        legacy = false
        assertFalse(active(power = true))
        assertEquals(listOf("debug","owner"), calls)
    }

    @Test fun actualApplicationLifecycleEntrypointsKeepTheirDescriptors() {
        assertEquals(string, api.getDeclaredMethod("kind").returnType)
        assertEquals(bool, api.getDeclaredMethod("cancelVerification").returnType)
        for (name in listOf("start", "close", "releaseForRecovery")) {
            assertEquals(Void.TYPE, api.getDeclaredMethod(name).returnType)
        }
    }
}
