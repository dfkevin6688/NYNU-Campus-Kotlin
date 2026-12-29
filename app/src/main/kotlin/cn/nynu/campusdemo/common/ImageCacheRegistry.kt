package cn.nynu.campusdemo.common

import java.util.concurrent.CopyOnWriteArrayList

/** An in-memory image cache that can release its bitmaps when the app is hidden / memory is tight. */
internal interface ImageMemoryCache {
    fun trimMemory()
}

/**
 * One registry for every in-memory image cache (global and per-screen instances). Activities only
 * forward onTrimMemory to [CampusImageCaches], which asks the registry to trim all live caches;
 * new caches register themselves instead of every Activity remembering to call them by name.
 */
internal object ImageCacheRegistry {
    private val caches = CopyOnWriteArrayList<ImageMemoryCache>()

    fun register(cache: ImageMemoryCache) {
        if (!caches.contains(cache)) caches.add(cache)
    }

    fun unregister(cache: ImageMemoryCache) {
        caches.remove(cache)
    }

    fun trimAll() {
        for (cache in caches) {
            runCatching { cache.trimMemory() }
        }
    }

    internal fun liveCount(): Int = caches.size
}
