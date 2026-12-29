package cn.nynu.campusdemo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.common.CampusImageCaches

class CampusImageCachesTest {
    @Test
    fun trimsOnlyWhenTheUiIsHiddenOrMemoryIsTight() {
        assertFalse(CampusImageCaches.shouldTrim(0))
        assertFalse(CampusImageCaches.shouldTrim(10))
        assertFalse(CampusImageCaches.shouldTrim(15))
        assertFalse(CampusImageCaches.shouldTrim(19))
        assertTrue(CampusImageCaches.shouldTrim(20))
        assertTrue(CampusImageCaches.shouldTrim(40))
        assertTrue(CampusImageCaches.shouldTrim(80))
    }
}
