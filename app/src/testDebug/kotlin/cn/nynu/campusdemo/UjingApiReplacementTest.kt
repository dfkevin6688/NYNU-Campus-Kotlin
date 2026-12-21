package cn.nynu.campusdemo

import java.io.IOException
import java.lang.reflect.Modifier
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UjingApiReplacementTest {
    @Test fun originalJavaStaticEntryPointsRetainTheirNamesAndReturnTypes() {
        val type = UjingApi::class.java
        val text = String::class.java
        val json = JSONObject::class.java
        val map = Map::class.java
        val signatures = linkedMapOf(
            "getLogin" to listOf(text, map), "postLogin" to listOf(text, json),
            "getBus" to listOf(text, map, text), "postBus" to listOf(text, json, text),
            "sendCaptcha" to listOf(text), "login" to listOf(text, text),
            "scan" to listOf(text, text), "programs" to listOf(text, text),
            "buildingStores" to listOf(text, text), "eastNearbyStores" to listOf(text),
            "storeAvailability" to listOf(text, text, Int::class.javaPrimitiveType!!, text),
            "orderDetail" to listOf(text, text), "createOrder" to listOf(text, json),
            "alipay" to listOf(text, text, text, text), "lastPayStatus" to listOf(text, text)
        )
        for ((name, parameters) in signatures) {
            val method = type.getDeclaredMethod(name, *parameters.toTypedArray())
            assertEquals(json, method.returnType)
            assertTrue(Modifier.isStatic(method.modifiers))
            assertEquals(listOf(Exception::class.java), method.exceptionTypes.toList())
        }
        assertEquals(Boolean::class.javaPrimitiveType, type.getDeclaredMethod("succeeded", json).returnType)
        assertTrue(Modifier.isStatic(type.getDeclaredField("BASE").modifiers))
    }

    @Test fun queryOrderingAndEncodingRemainJavaCompatible() {
        val boundary = UjingResponseBoundary
        assertEquals("", boundary.querySuffix("fixture", null))
        assertEquals("", boundary.querySuffix("fixture", emptyMap()))
        val fields = linkedMapOf("second key" to "plus+", "first" to "含空 格")
        assertEquals("?second+key=plus%2B&first=%E5%90%AB%E7%A9%BA+%E6%A0%BC", boundary.querySuffix("fixture", fields))
        assertEquals("&second+key=plus%2B&first=%E5%90%AB%E7%A9%BA+%E6%A0%BC", boundary.querySuffix("fixture?fixed=1", fields))
    }

    @Test fun refusalAndRedirectDoNotConsumeBodyOrReportSuccess() {
        for (status in listOf(301, 304, 399, 401)) {
            val result = UjingResponseBoundary.decode(status) { error("body must remain unread") }
            assertEquals(status, result.getInt("code"))
            assertFalse(UjingApi.succeeded(result))
        }
    }

    @Test fun malformedBodiesAndHttpDenialsRetainExistingCodes() {
        val boundary = UjingResponseBoundary
        assertEquals(-999, boundary.decode(200) { "" }.getInt("code"))
        assertEquals(-999, boundary.decode(200) { "bad" }.getInt("code"))
        assertEquals(503, boundary.decode(503) { "bad" }.getInt("code"))
        assertEquals(403, boundary.decode(403) { """{"code":0}""" }.getInt("code"))
        assertEquals(403, boundary.decode(403) { "{}" }.getInt("code"))
        assertEquals(-7, boundary.decode(403) { """{"code":-7}""" }.getInt("code"))
        assertTrue(UjingApi.succeeded(boundary.decode(200) { """{"code":"200"}""" }))
    }

    @Test fun bodyIoFailureStillPropagatesAsIoFailure() {
        val original = IOException("synthetic transport error")
        assertSame(original, assertThrows(IOException::class.java) {
            UjingResponseBoundary.decode(200) { throw original }
        })
    }
}
