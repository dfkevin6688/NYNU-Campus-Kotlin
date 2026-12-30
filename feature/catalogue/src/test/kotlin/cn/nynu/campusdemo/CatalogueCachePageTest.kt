package cn.nynu.campusdemo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.library.validPublicCachePage

class CatalogueCachePageTest {
    @Test fun emptyCacheIsOnlyConfirmedFirstPage() {
        assertTrue(validPublicCachePage(page = 1, rows = 0, total = 0, more = false))
        assertFalse(validPublicCachePage(page = 2, rows = 0, total = 0, more = false))
        assertFalse(validPublicCachePage(page = 1, rows = 0, total = 1, more = false))
        assertFalse(validPublicCachePage(page = 1, rows = 0, total = 0, more = true))
    }

    @Test fun cacheMayRestoreRetainedTailAndNeverTreatPartialMalformedPageAsFull() {
        assertTrue(validPublicCachePage(page = 1, rows = 10, total = 10, more = true))
        assertTrue(validPublicCachePage(page = 2, rows = 10, total = 10, more = false))
        assertTrue(validPublicCachePage(page = 3, rows = 27, total = 27, more = false))
        assertFalse(validPublicCachePage(page = 3, rows = 19, total = 19, more = false))
        assertFalse(validPublicCachePage(page = 2, rows = 19, total = 19, more = true))
    }
}
