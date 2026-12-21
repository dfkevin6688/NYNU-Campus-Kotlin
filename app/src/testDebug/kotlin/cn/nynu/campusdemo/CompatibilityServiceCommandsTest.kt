package cn.nynu.campusdemo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityServiceCommandsTest {
    @Test fun onlySevenExistingLocalPageCommandsArePermitted() {
        for (name in listOf("stats", "rules", "feedback", "suggestion", "suggestionCancel", "update", "install"))
            assertTrue(name, CompatibilityServiceCommands.allowed(name))
        for (name in listOf(null, "", "device", "catGallery", "catCatalog", "catUpdates",
            "catLike", "reviewNext", "reviewVote", "Update", " feedback", "update?extra=1"))
            assertFalse(name, CompatibilityServiceCommands.allowed(name))
    }
}
