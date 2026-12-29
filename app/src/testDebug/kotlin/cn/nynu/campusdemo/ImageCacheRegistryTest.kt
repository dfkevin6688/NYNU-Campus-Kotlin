package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.common.CampusImageCaches
import cn.nynu.campusdemo.common.ImageCacheRegistry
import cn.nynu.campusdemo.common.ImageMemoryCache

class ImageCacheRegistryTest {
    private class FakeCache(private val fail: Boolean = false) : ImageMemoryCache {
        var trims = 0
        override fun trimMemory() {
            trims++
            if (fail) error("simulated cache failure")
        }
    }

    @Test
    fun respectsTheSharedUiHiddenThreshold() {
        val cache = FakeCache()
        ImageCacheRegistry.register(cache)
        try {
            CampusImageCaches.trim(19)
            assertEquals(0, cache.trims)
            CampusImageCaches.trim(20)
            assertEquals(1, cache.trims)
        } finally {
            ImageCacheRegistry.unregister(cache)
        }
    }

    @Test
    fun duplicateRegistrationIsIdempotentAndUnregisterStopsTrimming() {
        val cache = FakeCache()
        ImageCacheRegistry.register(cache)
        ImageCacheRegistry.register(cache)
        try {
            CampusImageCaches.trim(20)
            assertEquals(1, cache.trims)
            ImageCacheRegistry.unregister(cache)
            CampusImageCaches.trim(20)
            assertEquals(1, cache.trims)
        } finally {
            ImageCacheRegistry.unregister(cache)
        }
    }

    @Test
    fun oneFailingCacheDoesNotBlockTheOthers() {
        val broken = FakeCache(fail = true)
        val healthy = FakeCache()
        ImageCacheRegistry.register(broken)
        ImageCacheRegistry.register(healthy)
        try {
            CampusImageCaches.trim(20)
            assertEquals(1, broken.trims)
            assertEquals(1, healthy.trims)
        } finally {
            ImageCacheRegistry.unregister(broken)
            ImageCacheRegistry.unregister(healthy)
        }
    }
}
