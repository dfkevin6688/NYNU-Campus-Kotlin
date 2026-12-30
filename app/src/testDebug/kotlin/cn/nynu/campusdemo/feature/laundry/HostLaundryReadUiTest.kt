package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.HostLaundryReadUi

class HostLaundryReadUiTest {
    @Test fun recognizesOnlyTheFourKeptCatalogueOperations() {
        assertTrue(listOf("buildingStores", "eastNearbyStores", "storeAvailability", "programs").all(HostLaundryReadUi::handles))
        assertFalse(listOf(null, "", "scan", "washerStatus", "session", "alipay", "createOrder").any(HostLaundryReadUi::handles))
        val f = Fixture()
        val rejected = f.query("notARead", JSONObject())
        assertNull(rejected.response)
        assertTrue(f.events.isEmpty())
    }

    @Test fun buildingValidatesLegacyTrimAndProjectsOnlyExistingDisplayFields() {
        val f = Fixture()
        for (bad in listOf("0", "01", "1a", "1000", "北区-3", "\u00a01\u00a0")) {
            val invalid = f.query("buildingStores", JSONObject().put("keyword", bad))
            assertEquals("请先选择具体宿舍楼", invalid.issue)
        }
        assertTrue(f.events.isEmpty())
        val result = f.query("buildingStores", JSONObject().put("keyword", " \t东区-123A\r\n"))
        assertEquals(listOf("building:东区-123A"), f.events)
        assertSame(f.catalogue, result.response)
        val row = result.payload!!.getJSONArray("storeList").getJSONObject(0)
        assertEquals("8", row.optString("id"))
        assertEquals("sample", row.optString("name"))
        assertFalse(row.has("unused"))
    }

    @Test fun nearbyUsesOnlyItsExistingCallbackAndInvalidIdsNeverCallOtherReaders() {
        val f = Fixture()
        val nearby = f.query("eastNearbyStores", JSONObject())
        assertEquals(listOf("nearby"), f.events)
        assertSame(f.catalogue, nearby.response)
        for (invalid in listOf("", " sample", "sample ", "A".repeat(129), "字")) {
            assertEquals("洗衣房编号无效", f.query("storeAvailability", JSONObject().put("storeId", invalid)).issue)
            assertEquals("洗衣机编号无效", f.query("programs", JSONObject().put("deviceId", invalid)).issue)
        }
        assertEquals(listOf("nearby"), f.events)
    }

    @Test fun availabilityKeepsOriginalArgumentDefaultsAndDeviceOnlyProjection() {
        val f = Fixture()
        val default = f.query("storeAvailability", JSONObject().put("storeId", "A".repeat(128)))
        assertEquals(listOf("available:${"A".repeat(128)}:0:"), f.events)
        assertEquals(1, default.payload!!.length())
        assertEquals("example", default.payload.getJSONArray("devices").getString(0))
        f.availabilityPayload = JSONObject()
        assertEquals(0, f.query("storeAvailability", JSONObject().put("storeId", "sample")).payload!!.length())
        f.availabilityPayload = null
        assertNull(f.query("storeAvailability", JSONObject().put("storeId", "sample")).payload)
    }

    @Test fun programsKeepsResponseForOriginalStatusGateAndRedactsDisplayOnly() {
        val f = Fixture()
        val result = f.query("programs", JSONObject().put("deviceId", "Device_1"))
        assertEquals(listOf("programs:Device_1"), f.events)
        assertSame(f.menu, result.response)
        assertTrue(result.payload!!.has("storeMobile"))
        val unrelated = JSONObject().put("storeMobile", "example")
        assertEquals("", HostLaundryReadUi.publishApprovedDisplay("notPrograms", unrelated, JSONObject()))
        assertTrue(unrelated.has("storeMobile"))
        val display = JSONObject()
        assertEquals("", HostLaundryReadUi.publishApprovedDisplay("programs", result.payload, display))
        assertSame(result.payload, display.getJSONObject("result"))
        assertFalse(result.payload.has("storeMobile"))
        assertEquals(3, result.payload.getInt("items"))
    }

    @Test fun aMissingSuccessPayloadKeepsTheExactExistingFeedbackWithoutPublishingResult() {
        val display = JSONObject().put("kept", true)
        assertEquals("U净返回的数据缺少必要信息", HostLaundryReadUi.publishApprovedDisplay("programs", null, display))
        assertEquals(1, display.length())
        assertTrue(display.getBoolean("kept"))
    }

    @Test fun approvedDisplayKeepsLegacyNullAndIdentifierShapesAndOnlyExistingRedaction() {
        val scan = JSONObject().put("mobile", "fake-display")
            .put("deviceId", 7L).put("storeId", "0005").put("orderId", JSONObject.NULL)
            .put("label", "fixture").put("storeMobile", "unchanged")
        val result = JSONObject()
        assertEquals("", HostLaundryReadUi.publishApprovedDisplay("scan", scan, result))
        assertSame(scan, result.getJSONObject("result"))
        assertFalse(scan.has("mobile"))
        assertEquals("unchanged", scan.getString("storeMobile"))
        assertEquals("7", scan.get("deviceId"))
        assertEquals("0005", scan.get("storeId"))
        assertTrue(scan.has("orderId"))
        assertTrue(scan.isNull("orderId"))
        assertFalse(scan.has("serviceSubjectId"))
        assertEquals("fixture", scan.getString("label"))
        assertEquals("existing problem", HostLaundryReadUi.publishApprovedDisplay(
            "programs", JSONObject(), JSONObject(), "existing problem",
        ))
        assertNull(HostLaundryReadUi.publishApprovedDisplay("programs", JSONObject(), JSONObject(), null))
    }

    @Test fun replyKeepsTheLegacyCallbackAndQuotesFieldsExactlyOnce() {
        val issue = "sample\"line\n"
        val data = JSONObject().put("checkoutEnabled", false)
        val id = "demo_1"
        val script = HostLaundryReadUi.replyScript(id, data, issue)
        assertEquals("window.ujingResult?.(${JSONObject.quote(id)},$data,${JSONObject.quote(issue)})", script)
        val quoted = script.substringAfterLast(",").removeSuffix(")")
        assertEquals(issue, JSONTokener(quoted).nextValue())
    }

    private class Fixture {
        val events = mutableListOf<String>()
        val catalogue = JSONObject().put("data", JSONObject().put("storeList",
            JSONArray().put(JSONObject().put("id", 8).put("name", "sample").put("unused", true))))
        var availabilityPayload: JSONObject? = JSONObject().put("devices", JSONArray().put("example")).put("unused", true)
        val menu = JSONObject().put("data", JSONObject().put("items", 3).put("storeMobile", "redact"))
        fun query(op: String, data: JSONObject) = HostLaundryReadUi.query(op, data,
            { keyword -> events += "building:$keyword"; catalogue },
            { events += "nearby"; catalogue },
            { store, type, name ->
                events += "available:$store:$type:$name"
                JSONObject().put("data", availabilityPayload)
            },
            { device -> events += "programs:$device"; menu })
    }
}
