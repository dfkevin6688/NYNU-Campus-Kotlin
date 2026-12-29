package cn.nynu.campusdemo

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shared in-memory SharedPreferences double for app JVM tests.
 * Each instance owns its values map and commit-blocking switch, so sibling instances never share state.
 */
internal class FakePrefs(initial: Map<String, Any?> = emptyMap()) {
    private val removed = Any()
    val values: MutableMap<String, Any?> = Collections.synchronizedMap(
        initial.mapValuesTo(HashMap()) { (_, value) -> if (value is Set<*>) HashSet(value) else value },
    )
    val prefs: SharedPreferences = prefsProxy()
    @Volatile var blockCommit = false
    var commitEntered: CountDownLatch? = null
    var commitRelease: CountDownLatch? = null

    private fun prefsProxy(): SharedPreferences {
        lateinit var proxy: SharedPreferences
        proxy = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> (values[args[0] as String] as String?) ?: args[1]
                "getInt" -> (values[args[0] as String] as Int?) ?: args[1]
                "getBoolean" -> (values[args[0] as String] as Boolean?) ?: args[1]
                "getLong" -> (values[args[0] as String] as Long?) ?: args[1]
                "getFloat" -> (values[args[0] as String] as Float?) ?: args[1]
                "getStringSet" -> (values[args[0] as String] as Set<*>?) ?: args[1]
                "contains" -> values.containsKey(args[0] as String)
                "getAll" -> synchronized(values) { HashMap(values) }
                "edit" -> editor()
                "registerOnSharedPreferenceChangeListener",
                "unregisterOnSharedPreferenceChangeListener" -> Unit
                "toString" -> "FakeSharedPreferences"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> args?.getOrNull(0) === proxy
                else -> throw UnsupportedOperationException("SharedPreferences.${method.name}")
            }
        } as SharedPreferences
        return proxy
    }

    private fun editor(): SharedPreferences.Editor {
        val pending = HashMap<String, Any?>()
        var clear = false
        lateinit var editor: SharedPreferences.Editor
        fun applyPending() = synchronized(pending) {
            synchronized(values) {
                if (clear) values.clear()
                pending.forEach { (key, value) ->
                    if (value === removed) values.remove(key) else values[key] = value
                }
            }
            pending.clear()
            clear = false
        }
        editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java),
        ) { _, method, args ->
            when (method.name) {
                "putString", "putInt", "putBoolean", "putLong", "putFloat", "putStringSet" -> {
                    val value = args[1]
                    synchronized(pending) {
                        pending[args[0] as String] = when {
                            value == null -> removed
                            method.name == "putStringSet" -> HashSet(value as Set<*>)
                            else -> value
                        }
                    }
                    editor
                }
                "remove" -> {
                    synchronized(pending) { pending[args[0] as String] = removed }
                    editor
                }
                "clear" -> {
                    synchronized(pending) { clear = true }
                    editor
                }
                "commit" -> {
                    if (blockCommit) {
                        commitEntered?.countDown()
                        commitRelease?.await(5, TimeUnit.SECONDS)
                    }
                    applyPending()
                    true
                }
                "apply" -> {
                    applyPending()
                    Unit
                }
                "toString" -> "FakeSharedPreferences.Editor"
                "hashCode" -> System.identityHashCode(editor)
                "equals" -> args?.getOrNull(0) === editor
                else -> throw UnsupportedOperationException("SharedPreferences.Editor.${method.name}")
            }
        } as SharedPreferences.Editor
        return editor
    }
}
