package cn.nynu.campusdemo

import cn.nynu.campusdemo.host.CompatibilityServiceCommands

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityServiceCommandsTest {
    @Test fun onlyTheFallbackVersionCheckUsesTheGenericRequestBridge() {
        assertTrue(CompatibilityServiceCommands.allowed("update"))
        for (name in listOf(null, "", "device", "catGallery", "catCatalog", "catUpdates",
            "catLike", "reviewNext", "reviewVote", "Update", " feedback", "update?extra=1",
            "stats", "rules", "feedback", "suggestion", "suggestionCancel", "install"))
            assertFalse(name, CompatibilityServiceCommands.allowed(name))
    }
}
