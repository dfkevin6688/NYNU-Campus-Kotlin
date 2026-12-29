package cn.nynu.campusdemo.common

import android.content.ComponentCallbacks2

/**
 * Single threshold policy for releasing image caches. Activities forward their
 * ComponentCallbacks2.onTrimMemory(level) here; once the UI is hidden (level >=
 * TRIM_MEMORY_UI_HIDDEN) the [ImageCacheRegistry] trims every registered cache (scene art,
 * catalogue covers, cat browse images, Mimi thumbnails). The old explicit list of three caches
 * is replaced by registry membership so new caches cannot be forgotten.
 */
internal object CampusImageCaches {
    fun trim(level: Int) {
        if (!shouldTrim(level)) return
        ImageCacheRegistry.trimAll()
    }

    internal fun shouldTrim(level: Int): Boolean =
        level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
}
