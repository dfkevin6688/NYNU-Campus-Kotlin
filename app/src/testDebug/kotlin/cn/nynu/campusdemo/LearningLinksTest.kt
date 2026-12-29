package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningLinks

class LearningLinksTest {
    @Test fun keysOnlyShareHintsWithinOneScopeAndCanBeCleared() {
        val links = LearningLinks({ 42L })
        links.put("A", "1:9", "first")
        links.put("B", "1:9", "second")
        links.put("A", "2:9", "third")
        assertEquals("first", links.get("A", "1:9"))
        assertEquals("second", links.get("B", "1:9"))
        assertEquals("", links.get("C", "1:9"))
        links.remove("A", "2:9")
        assertEquals("", links.get("A", "2:9"))
        links.invalidateScope("A")
        assertEquals("", links.get("A", "1:9"))
        assertEquals("second", links.get("B", "1:9"))
        links.clear()
        assertEquals("", links.get("B", "1:9"))
    }

    @Test fun elapsedTimeExpiryAndBackwardClockFailClosed() {
        var now = 100L
        val links = LearningLinks({ now })
        links.put("A", "1:9", "hint")
        now += LearningLinks.MAX_AGE
        assertEquals("hint", links.get("A", "1:9"))
        now++
        assertEquals("", links.get("A", "1:9"))
        links.put("A", "1:9", "another")
        now--
        assertEquals("", links.get("A", "1:9"))
    }

    @Test fun boundedCacheAndInputAvoidUnboundedStoredLinks() {
        val links = LearningLinks({ 42L }, 2)
        links.put("A", "1:9", "first")
        links.put("A", "2:9", "second")
        assertEquals("first", links.get("A", "1:9"))
        links.put("A", "3:9", "third")
        assertEquals("", links.get("A", "2:9"))
        links.put("", "2:9", "bad")
        links.put("A", "unknown", "bad")
        links.put("A", "4:9", "a".repeat(8193))
        assertEquals("", links.get("", "2:9"))
        assertEquals("", links.get("A", "unknown"))
        assertEquals("", links.get("A", "4:9"))
        assertEquals("third", links.get("A", "3:9"))
    }
}
