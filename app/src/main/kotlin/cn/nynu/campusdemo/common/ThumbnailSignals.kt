package cn.nynu.campusdemo.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Tracks only visible caches. Subscribe before the initial read so a concurrent publish is not lost. */
internal class ThumbnailSignals {
    private class Entry {
        var listeners = 1
        val version = MutableStateFlow(0L)
    }

    private val visible = HashMap<String, Entry>()

    @Synchronized private fun acquire(key: String): Entry =
        visible[key]?.also { it.listeners++ } ?: Entry().also { visible[key] = it }

    @Synchronized private fun release(key: String, entry: Entry) {
        if (--entry.listeners == 0 && visible[key] === entry) visible.remove(key)
    }

    @Synchronized fun published(key: String) {
        visible[key]?.version?.let { version -> version.value++ }
    }

    @Synchronized internal fun observing(key: String) = visible[key]?.listeners ?: 0

    suspend fun <T : Any> await(key: String, disk: suspend () -> T?): T {
        val entry = acquire(key)
        try {
            var latest: T? = null
            entry.version.first {
                latest = disk()
                latest != null
            }
            return checkNotNull(latest)
        } finally {
            release(key, entry)
        }
    }
}

internal val thumbnailSignals = ThumbnailSignals()
