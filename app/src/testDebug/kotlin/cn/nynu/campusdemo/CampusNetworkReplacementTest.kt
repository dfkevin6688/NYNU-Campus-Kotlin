package cn.nynu.campusdemo

import android.app.Activity
import android.content.pm.PackageInfo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CampusNetworkReplacementTest {
    private val contract = CampusNetworkContract

    @Test fun platformHostAndOriginalResultContractLinkWithoutAConcreteActivityDependency() {
        val type = CampusNetwork::class.java
        val ctor = type.declaredConstructors.single()
        assertEquals(listOf(Activity::class.java, CampusNetwork.Reply::class.java), ctor.parameterTypes.toList())
        assertFalse(type.declaredFields.any { it.type.simpleName == "MainActivity" })
        val reply = CampusNetwork.Reply::class.java.declaredMethods.single()
        assertEquals("deliver", reply.name)
        assertEquals(listOf(String::class.java, JSONObject::class.java, String::class.java), reply.parameterTypes.toList())
        val original = NativeServiceHostActivity::class.java.getDeclaredMethod("deliverHostedServiceResult", *reply.parameterTypes)
        assertTrue(java.lang.reflect.Modifier.isProtected(original.modifiers))
        assertFalse(LegacyServicePageBridge::class.java.declaredMethods.any { it.name == "networkResult" })
        assertEquals(original.returnType, reply.returnType)
        assertEquals(Boolean::class.javaPrimitiveType, type.getDeclaredMethod("configured").returnType)
        assertEquals(String::class.java, type.getDeclaredMethod("version").returnType)
        assertEquals(Int::class.javaPrimitiveType, type.getDeclaredMethod("versionCode", PackageInfo::class.java).returnType)
        for (name in listOf("cancelStats", "close"))
            assertEquals(Void.TYPE, type.getDeclaredMethod(name).returnType)
        assertEquals(Void.TYPE, type.getDeclaredMethod("install", String::class.java).returnType)
        assertEquals(Void.TYPE, type.getDeclaredMethod("request", String::class.java,
            String::class.java, String::class.java).returnType)
    }

    @Test fun configuredOriginRetainsTheExistingHttpsAndShapeRequirements() {
        assertEquals("example.invalid", contract.origin(" https://example.invalid/root/ ")?.host)
        for (origin in listOf("", "http://example.invalid", "https://example.invalid/?x=1",
            "https://example.invalid/#section", "https://example.invalid/a/b", "https://example.invalid/%20"))
            assertNull(origin, contract.origin(origin))
    }

    @Test fun preexistingRouteAndMethodRemainFixed() {
        val body = """{"fixture":true}"""
        val route = contract.route("catCatalog", body)
        assertEquals(body, route.post)
        assertEquals("/v1/cats/catalog", route.path)
        assertNull(contract.route("update", body).post)
        assertEquals("/v1/rules?term=2026-2", contract.route("rules", "2026-2").path)
        assertThrows(IllegalArgumentException::class.java) { contract.route("rules", "2026-3") }
        assertThrows(IllegalArgumentException::class.java) { contract.route("unknown", body) }
        assertTrue(contract.requestId("123"))
        assertFalse(contract.requestId("id123"))
        assertFalse(contract.requestId("1234567890123"))
    }

    private fun example() = JSONObject().put("versionCode", 5).put("versionName", "fixture.5")
        .put("notes", "offline sample").put("apk", "/releases/fixture.apk")
        .put("sha256", "a".repeat(64)).put("decoy", "unused")

    @Test fun updateMetadataKeepsItsOriginalWhitelistAndDefaultMinimum() {
        val safe = contract.update(example())
        assertEquals(5, safe.getInt("versionCode"))
        assertEquals(0, safe.getInt("minVersionCode"))
        assertEquals("fixture.5", safe.getString("versionName"))
        assertEquals("/releases/fixture.apk", safe.getString("apk"))
        assertFalse(safe.has("decoy"))
    }

    @Test fun malformedUpdateMetadataFailsBeforeANetworkOrInstallerIsNeeded() {
        for ((key, value) in listOf(
            "versionCode" to 0, "minVersionCode" to -1, "minVersionCode" to 6,
            "apk" to "/unapproved/sample.apk", "sha256" to "a".repeat(63),
            "versionName" to "with space", "notes" to "a".repeat(4001)
        )) assertThrows(IllegalArgumentException::class.java) { contract.update(example().put(key, value)) }
    }
}
