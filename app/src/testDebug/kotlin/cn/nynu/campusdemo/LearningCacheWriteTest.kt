package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.common.ExitFence
import cn.nynu.campusdemo.feature.learning.LearningCacheLease
import cn.nynu.campusdemo.feature.learning.writeIfCurrent
import cn.nynu.campusdemo.feature.learning.acceptLearningHandoff

class LearningCacheWriteTest {
    private class Cache {
        val fence = ExitFence()
        var scope: String? = "A"
        var value: String? = "initial"
        var tasks: String? = null
        var pending = false
        fun lease() = LearningCacheLease(requireNotNull(scope), fence.revision, value)
        fun publish(lease: LearningCacheLease, next: String?, task: String?) =
            lease.writeIfCurrent(fence, { pending }, { scope }, { value }) {
                value = next
                tasks = task
                true
            }
    }

    @Test fun lateBackgroundMayNotReplaceManualSnapshotOrItsHomeCard() {
        val cache = Cache()
        val background = cache.lease()
        assertTrue(cache.publish(cache.lease(), "manual", "manual card"))
        assertFalse(cache.publish(background, "stale", "stale card"))
        assertEquals("manual", cache.value)
        assertEquals("manual card", cache.tasks)
    }

    @Test fun successiveSavesCanAdvanceOnlyTheirOwnExpectedBaseline() {
        val cache = Cache()
        val starting = cache.lease()
        assertTrue(cache.publish(starting, "new course", "card"))
        assertTrue(cache.publish(starting.copy(raw = "new course"), "new notice", "next card"))
        assertFalse(cache.publish(starting.copy(raw = "new course"), "wrong", "wrong"))
        assertEquals("new notice", cache.value)
    }

    @Test fun accountRotationAndPendingLogoutPreventBothKeysFromChanging() {
        val cache = Cache()
        val old = cache.lease()
        cache.pending = true
        assertFalse(cache.publish(old, "late", "late"))
        cache.pending = false
        val ticket = requireNotNull(cache.fence.begin())
        assertFalse(cache.publish(cache.lease(), "late", "late"))
        cache.scope = "B"
        cache.fence.finish(ticket, true)
        assertFalse(cache.publish(old, "late", "late"))
        assertTrue(cache.publish(cache.lease(), "current", "current"))
        assertEquals("current", cache.tasks)
    }


    @Test fun manualCanRebaseCompatibleNewerRowsButCannotReplaceNewerAssignmentSnapshot() {
        fun assignment(stamp: Long) = org.json.JSONObject().put("start", "2026-09-01").put("synced", stamp)
            .put("items", org.json.JSONArray().put(org.json.JSONObject()
                .put("course", "Synthetic").put("title", "Assignment").put("due", "").put("status", "todo")))
        fun incoming(stamp: Long) = org.json.JSONObject().put("connected", true).put("busy", false)
            .put("homework", assignment(stamp))
        val cache = Cache()
        val starting = cache.lease()
        val background = org.json.JSONObject().put("scope", "A").put("homework", assignment(50))
            .put("attempt", 35L).put("seen", org.json.JSONArray().put("synthetic-notice"))
        assertTrue(cache.publish(starting, background.toString(), "updated card"))
        assertFalse(cache.publish(starting, "stale projection", "old card"))
        assertNull(acceptLearningHandoff(background, incoming(49), "A"))
        val manual = requireNotNull(acceptLearningHandoff(background, incoming(51), "A"))
        assertEquals(35L, manual.getLong("attempt"))
        assertEquals("synthetic-notice", manual.getJSONArray("seen").getString(0))
        assertTrue(cache.publish(cache.lease(), manual.toString(), "latest manual card"))
        assertEquals("latest manual card", cache.tasks)
    }

    @Test fun sameScopeAndRawStillCannotReuseLeaseAcrossCleanupRevision() {
        val cache = Cache()
        val old = cache.lease()
        val ticket = requireNotNull(cache.fence.begin())
        cache.fence.finish(ticket, true)
        assertFalse(cache.publish(old, "stale", "stale"))
        assertTrue(cache.publish(cache.lease(), "current", "current"))
    }
}
