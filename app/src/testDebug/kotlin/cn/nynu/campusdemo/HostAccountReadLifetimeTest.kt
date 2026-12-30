package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.host.HostAccountReadLifetime

class HostAccountReadLifetimeTest {
    @Test fun publishBeforeStartAndKeepFailedReaderAvailableForExistingCleanup() {
        val read = Any()
        lateinit var slot: HostAccountReadLifetime<Any>
        val closed = mutableListOf<Any>()
        slot = HostAccountReadLifetime({ assertSame(read, slot.current); error("fixture") }, { closed.add(it) })
        assertThrows(IllegalStateException::class.java) { slot.start(read) }
        slot.close()
        assertEquals(listOf(read), closed)
        assertSame(read, slot.current)
        slot.clear()
        assertNull(slot.current)
    }

    @Test fun logoutClosesBeforeClearingAndDestroyDoesNotPublishAnotherReader() {
        val read = Any()
        lateinit var slot: HostAccountReadLifetime<Any>
        var closes = 0
        slot = HostAccountReadLifetime({}, { assertSame(read, slot.current); closes++ })
        slot.start(read)
        slot.closeAndClear()
        slot.close()
        assertEquals(1, closes)
        assertNull(slot.current)
    }

    @Test fun recoveryClearsSiblingThenDetachesTheReadBeforeReentrantRelease() {
        val read = Any()
        val events = mutableListOf<String>()
        val slot = HostAccountReadLifetime<Any>({}, { error("normal close during recovery") })
        slot.start(read)
        val recovery = HostPageRecovery()
        slot.releaseForRecovery(recovery, { assertSame(read, slot.current); events.add("sibling") }) {
            assertNull(slot.current)
            assertSame(read, it)
            events.add("release")
            slot.releaseForRecovery(recovery, { events.add("reentered sibling") }) { error("double release") }
        }
        assertEquals(listOf("sibling", "release", "reentered sibling"), events)
    }
}
