package cn.nynu.campusdemo

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Counterexample for the shared FakePrefs: coexisting instances keep independent storage and commit blocking. */
class FakePrefsIsolationTest {
    @Test
    fun siblingInstancesKeepIndependentStorageAcrossRemoveClearAndApply() {
        val shared = mapOf<String, Any?>("items" to "[1]", "keep" to "seed")
        val first = FakePrefs(shared)
        val second = FakePrefs(shared)

        // first 经 apply 写入、remove 与覆盖后，second 与传入的原始 map 均不受影响。
        first.prefs.edit().putString("items", "[2]").putInt("probe", 3).remove("keep").apply()
        assertEquals("[2]", first.prefs.getString("items", null))
        assertEquals(3, first.prefs.getInt("probe", 0))
        assertFalse(first.prefs.contains("keep"))
        assertEquals("[1]", second.prefs.getString("items", null))
        assertEquals("seed", second.prefs.getString("keep", null))
        assertEquals(0, second.prefs.getInt("probe", 0))
        assertEquals(mapOf<String, Any?>("items" to "[1]", "keep" to "seed"), shared)

        // second 的 clear 不触及 first；clear 之后同一批次的 put 仍生效，commit 返回 true。
        assertTrue(second.prefs.edit().clear().putString("fresh", "only-second").commit())
        assertTrue(second.prefs.contains("fresh"))
        assertFalse(second.prefs.contains("items"))
        assertFalse(first.prefs.contains("fresh"))
        assertEquals("[2]", first.prefs.getString("items", null))

        // first 上尚未提交的编辑器改动不会提前出现在任何实例。
        val editor = first.prefs.edit().putString("pending", "later").remove("probe")
        assertFalse(first.prefs.contains("pending"))
        assertEquals(3, first.prefs.getInt("probe", 0))
        editor.commit()
        assertEquals("later", first.prefs.getString("pending", null))
        assertFalse(first.prefs.contains("probe"))
        assertFalse(second.prefs.contains("pending"))
    }


    @Test
    fun nullStringRemovesExistingKeyOnApply() {
        val prefs = FakePrefs(mapOf("key" to "value")).prefs
        val editor = prefs.edit().putString("key", null)
        assertEquals("value", prefs.getString("key", null))
        editor.apply()
        assertFalse(prefs.contains("key"))
        assertTrue(prefs.all.isEmpty())
        assertEquals("fallback", prefs.getString("key", "fallback"))
    }

    @Test
    fun nullStringSetRemovesExistingKeyAndDoesNotCreateMissingKey() {
        val prefs = FakePrefs(mapOf("key" to setOf("value"))).prefs
        assertTrue(prefs.edit().putStringSet("key", null).putStringSet("missing", null).commit())
        assertFalse(prefs.contains("key"))
        assertFalse(prefs.contains("missing"))
        assertTrue(prefs.all.isEmpty())
        assertEquals(setOf("fallback"), prefs.getStringSet("key", setOf("fallback")))
    }

    @Test
    fun reusableEditorConsumesClearAndPendingOperationsAfterEachWrite() {
        val prefs = FakePrefs(mapOf("old" to 1)).prefs
        val editor = prefs.edit().putInt("keep", 2).clear().remove("removed")
        editor.apply()
        assertEquals(mapOf("keep" to 2), prefs.all)

        prefs.edit().putInt("keep", 3).putInt("removed", 4).apply()
        assertTrue(editor.putInt("new", 5).commit())
        assertEquals(mapOf("keep" to 3, "removed" to 4, "new" to 5), prefs.all)

        prefs.edit().remove("new").apply()
        editor.apply()
        assertFalse(prefs.contains("new"))
    }

    @Test
    fun stringSetWritesCopyTheInputAtPutTime() {
        val prefs = FakePrefs().prefs
        val source = mutableSetOf("original")
        val editor = prefs.edit().putStringSet("key", source)
        source.add("external")
        editor.apply()
        assertEquals(setOf("original"), prefs.getStringSet("key", null))
        assertEquals(mapOf("key" to setOf("original")), prefs.all)
        (prefs.all as MutableMap).clear()
        assertTrue(prefs.contains("key"))
    }

    @Test
    fun storedValuesOfTheWrongTypeThrowInsteadOfUsingDefaults() {
        val prefs = FakePrefs(mapOf("key" to 42, "text" to "42")).prefs
        val wrongReads = listOf<() -> Any?>(
            { prefs.getString("key", "default") }, { prefs.getStringSet("key", emptySet()) },
            { prefs.getLong("key", 0) }, { prefs.getFloat("key", 0f) },
            { prefs.getBoolean("key", false) }, { prefs.getInt("text", 0) },
        )
        wrongReads.forEach { read -> org.junit.Assert.assertThrows(ClassCastException::class.java) { read() } }
        assertEquals(7, prefs.getInt("missing", 7))
        assertNull(prefs.getStringSet("missing", null))
    }

    @Test
    fun blockedCommitOnOneInstanceDoesNotBlockSibling() {
        val blocked = FakePrefs()
        val free = FakePrefs()
        blocked.blockCommit = true
        blocked.commitEntered = CountDownLatch(1)
        blocked.commitRelease = CountDownLatch(1)
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val writer = Thread {
            try {
                blocked.prefs.edit().putString("items", "blocked").commit()
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                done.countDown()
            }
        }
        writer.start()
        assertTrue(blocked.commitEntered!!.await(4, TimeUnit.SECONDS))

        // blocked 悬在 commit 中时，free 仍可独立提交，且看不到 blocked 的未落盘写入。
        assertTrue(free.prefs.edit().putString("items", "free").commit())
        assertEquals("free", free.prefs.getString("items", null))
        assertFalse(blocked.prefs.contains("items"))
        assertFalse(done.await(100, TimeUnit.MILLISECONDS))

        blocked.commitRelease!!.countDown()
        assertTrue(done.await(4, TimeUnit.SECONDS))
        assertNull(failure.get())
        assertEquals("blocked", blocked.prefs.getString("items", null))
        assertEquals("free", free.prefs.getString("items", null))
    }
}
