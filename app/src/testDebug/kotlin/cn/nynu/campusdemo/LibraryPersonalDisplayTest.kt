package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryPersonalDisplayTest {
    @Test fun guestStaleExitAndNonPersonalRouteNeverAuthorizePrivateDisplay() {
        assertFalse(ownsPrivateLoanView("personal","fixture-account","active","active",false))
        assertTrue(ownsPrivateLoanView("personal","fixture-account","active","active",false,true))
        assertFalse(ownsPrivateLoanView("personal","","active","active",false,true))
        assertFalse(ownsPrivateLoanView("personal","fixture-account","old","new",false,true))
        assertFalse(ownsPrivateLoanView("personal","fixture-account","active","active",true,true))
        assertFalse(ownsPrivateLoanView("full","fixture-account","active","active",false,true))
    }

    @Test fun initialEmptyAndInvalidShapeRemainDistinct() {
        assertEquals("initial",projectLibraryPersonal(JSONObject()).getString("state"))
        val valid = JSONObject().put("current",JSONArray()).put("history",JSONArray())
        assertEquals("ready",projectLibraryPersonal(valid).getString("state"))
        assertEquals(0,projectLibraryPersonal(valid).getJSONArray("current").length())
        val invalid = valid.put("history",JSONArray().put(false))
        assertEquals("error",projectLibraryPersonal(invalid).getString("state"))
        assertFalse(projectLibraryPersonal(invalid).has("current"))
    }

    @Test fun sameScopeFailureCanDisplayOnlyWhitelistedEarlierFields() {
        val valid = JSONObject().put("message","synthetic failure").put("at",1_735_689_600_000L)
            .put("profile", "private-identifier")
            .put("current",JSONArray().put(JSONObject().put("title","借阅").put("due","")
                .put("id","private-identifier")))
            .put("history",JSONArray().put(JSONObject().put("title","历史").put("returned","2025-01-01")))
            .put("currentTotal",2)
        val view = projectLibraryPersonal(valid)
        assertEquals("stale",view.getString("state"))
        assertEquals("到期：未提供",view.getJSONArray("current").getJSONObject(0).getString("line"))
        assertEquals("归还：2025-01-01",view.getJSONArray("history").getJSONObject(0).getString("line"))
        assertEquals("2025/1/1 08:00",view.getString("lastSync"))
        assertTrue(view.getBoolean("truncated"))
        assertFalse(view.toString().contains("private-identifier"))
    }
}
