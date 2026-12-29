package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningLocalResume
import cn.nynu.campusdemo.feature.learning.LearningSnapshotVersion
import cn.nynu.campusdemo.feature.learning.learningAuthRestored

class LearningLocalResumeTest {
    @Test fun quickReturnBeforeStoppedReaderFinishesDefersRatherThanLosesReload() {
        val queue = LearningLocalResume()
        queue.resume()
        assertTrue(queue.drain(current = true, busy = false))
        queue.stop()
        queue.changed() // The other screen persisted a cache while this reader is being cancelled.
        queue.resume()
        assertFalse(queue.drain(current = true, busy = true))
        assertTrue(queue.drain(current = true, busy = false))
        assertFalse(queue.drain(current = true, busy = false))
    }

    @Test fun backgroundAndOutdatedScopesCannotDrainForegroundCache() {
        val queue = LearningLocalResume()
        queue.changed()
        assertFalse(queue.drain(current = true, busy = false))
        queue.resume()
        assertFalse(queue.drain(current = false, busy = false))
        queue.stop()
        assertFalse(queue.drain(current = false, busy = false))
    }

    @Test fun updatesCoalesceWithoutRenderingHalfFinishedWork() {
        val queue = LearningLocalResume()
        queue.resume()
        queue.changed()
        queue.changed()
        assertFalse(queue.drain(current = true, busy = true))
        assertTrue(queue.drain(current = true, busy = false))
        assertFalse(queue.drain(current = true, busy = false))
        queue.changed()
        assertTrue(queue.drain(current = true, busy = false))
    }

    @Test fun noByteChangeKeepsTheOpenDetailAndAbsenceIsOnlyNoticedOnce() {
        val version = LearningSnapshotVersion()
        assertTrue(version.observe(null))
        assertFalse(version.observe(null))
        assertTrue(version.observe("same"))
        assertFalse(version.observe("same"))
        assertTrue(version.observe("newer"))
        assertTrue(version.observe(null))
        assertFalse(version.observe(null))
    }

    @Test fun onlyCurrentExplicitSuccessfulStateClearsOldAuthenticationHint() {
        fun state(scope: String, connected: Any, auth: Any?) =
            JSONObject().put("scope", scope).put("connected", connected).put("authRequired", auth)
        assertTrue(learningAuthRestored(state("current", true, false), "current"))
        assertFalse(learningAuthRestored(state("other", true, false), "current"))
        assertFalse(learningAuthRestored(state("", true, false), ""))
        assertFalse(learningAuthRestored(state("current", false, false), "current"))
        assertFalse(learningAuthRestored(state("current", true, true), "current"))
        assertFalse(learningAuthRestored(state("current", true, null), "current"))
        assertFalse(learningAuthRestored(state("current", true, "false"), "current"))
        assertFalse(learningAuthRestored(null, "current"))
    }
}
