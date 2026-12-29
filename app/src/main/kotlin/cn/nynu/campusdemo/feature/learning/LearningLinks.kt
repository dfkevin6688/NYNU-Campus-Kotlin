package cn.nynu.campusdemo.feature.learning

import android.content.Context
import android.os.SystemClock
import cn.nynu.campusdemo.AccountSync
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.services

/** Native URL hints are memory-only, scoped, and invalidated during sign-out. */
internal class LearningLinks(
    private val clock: () -> Long,
    private val limit: Int = 192
) {
    private data class Key(val scope: String, val id: String)
    private data class Link(val value: String, val at: Long)
    private val values = LinkedHashMap<Key, Link>(16, .75f, true)

    @Synchronized fun get(scope: String, id: String): String {
        val key = Key(scope, id)
        val value = values[key] ?: return ""
        val elapsed = clock() - value.at
        if (elapsed in 0..MAX_AGE) return value.value
        values.remove(key)
        return ""
    }

    @Synchronized fun put(scope: String, id: String, url: String) {
        if (scope.isBlank() || !LEARNING_ID.matches(id) || url.isBlank() || url.length > 8192) return
        values[Key(scope, id)] = Link(url, clock())
        while (values.size > limit) values.remove(values.keys.first())
    }

    @Synchronized fun remove(scope: String, id: String) { values.remove(Key(scope, id)) }
    @Synchronized fun invalidateScope(scope: String) { values.keys.removeAll { it.scope == scope } }
    @Synchronized fun clear() { values.clear() }

    companion object {
        const val MAX_AGE = 8 * 60 * 60 * 1000L
    }
}

internal object NativeLearningLinks {
    private val cache = LearningLinks(SystemClock::elapsedRealtime)

    fun handle(context: Context, scope: String): AccountSync.WorkUrls {
        val epoch = NativeExit.gate.revision
        val scoped = scope.takeIf(String::isNotBlank)
        val prefs = context.services()
        val identity = prefs.getString(LEARNING_IDENTITY_LEASE, null)
        fun <T> run(default: T, work: (String) -> T): T =
            NativeExit.gate.use(epoch, { context.identityPrefs().getBoolean("pendingLogout", false) }, default) {
                if (scoped == null || prefs.getString("scope", null) != scoped || learningLoginPending(identity) ||
                    prefs.getString(LEARNING_IDENTITY_LEASE, null) != identity) default
                else work(scoped)
            }
        return object : AccountSync.WorkUrls {
            override fun get(id: String) = run("") { cache.get(it, id) }
            override fun put(id: String, url: String) = run(Unit) { cache.put(it, id, url) }
            override fun remove(id: String) = run(Unit) { cache.remove(it, id) }
            override fun clear() = run(Unit, cache::invalidateScope)
        }
    }

    fun clear() = cache.clear()
}
