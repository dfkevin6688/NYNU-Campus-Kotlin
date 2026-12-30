package cn.nynu.campusdemo.feature.ac

import java.util.concurrent.RejectedExecutionException
import java.util.function.Consumer
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.compat.HostIrFlow

class HostIrFlowTest {
    private class Fixture {
        val worker = mutableListOf<Runnable>()
        val ui = mutableListOf<Runnable>()
        val results = mutableListOf<String>()
        val payloads = mutableListOf<String?>()
        var allowed = true
        var preview = false
        var window = true
        var created = 0
        var previewReads = 0
        var availableReads = 0
        var failure: Exception? = null
        var rejectWorker = false

        val host = HostIrFlow(
            { previewReads++; preview }, { allowed },
            { if (rejectWorker) throw RejectedExecutionException("fixture shutdown"); worker += it },
            { ui += it },
            {
                created++
                object : HostIrFlow.Driver {
                    override fun available(): Boolean { availableReads++; return false }
                    override fun send(payload: String?): String {
                        payloads += payload
                        failure?.let { throw it }
                        return "fixture reply"
                    }
                }
            },
            { if (window && allowed) Consumer<String> { results += it } else null },
        )
    }

    @Test fun previewIsCapturedBeforeDispatchAndNeverCallsTheDriverEvenIfSettingChanges() {
        val f = Fixture()
        f.preview = true
        f.host.dispatch("12", "synthetic fixture only")
        assertEquals(1, f.created)
        assertEquals(1, f.previewReads)
        f.preview = false
        f.worker.removeAt(0).run()
        assertTrue(f.payloads.isEmpty())
        assertTrue(f.results.isEmpty())
        f.ui.removeAt(0).run()
        assertEquals(listOf("window.acIrResult?.(\"12\",\"ok|preview\")"), f.results)
    }

    @Test fun supportedPreviewDoesNotCreateTheDriverButPhysicalCapabilityDoes() {
        val f = Fixture()
        f.preview = true
        assertTrue(f.host.supported())
        assertEquals(0, f.created)
        f.preview = false
        assertFalse(f.host.supported())
        assertEquals(1, f.created)
        assertEquals(1, f.availableReads)
    }

    @Test fun invalidIdsAndInactiveCallerDoNotInitializeAnyDriverOrWork() {
        val f = Fixture()
        for (id in listOf(null, "", " 1", "+1", "１", "1".repeat(17), "zero")) f.host.dispatch(id, "ignored")
        f.allowed = false
        f.host.dispatch("1", null)
        assertEquals(0, f.created)
        assertEquals(0, f.previewReads)
        assertTrue(f.worker.isEmpty())
    }

    @Test fun normalBranchPassesTheExistingPayloadAndDropsAReplyForAnOldWindowOrBridge() {
        val f = Fixture()
        f.host.dispatch("1", null)
        f.worker.removeAt(0).run()
        f.window = false
        f.ui.removeAt(0).run()
        f.window = true
        f.host.dispatch("2", "fixture-two")
        f.worker.removeAt(0).run()
        f.allowed = false
        f.ui.removeAt(0).run()
        assertEquals(listOf(null, "fixture-two"), f.payloads)
        assertTrue(f.results.isEmpty())
        assertEquals(1, f.created)
    }

    @Test fun failedDelegateOrRejectedWorkerIsNotRetriedOrPostedToThePage() {
        val f = Fixture()
        val unavailable = IllegalStateException("fixture driver error")
        f.failure = unavailable
        f.host.dispatch("1", "fixture")
        assertSame(unavailable, assertThrows(IllegalStateException::class.java) { f.worker.removeAt(0).run() })
        assertEquals(listOf("fixture"), f.payloads)
        assertTrue(f.ui.isEmpty())
        f.rejectWorker = true
        assertThrows(RejectedExecutionException::class.java) { f.host.dispatch("2", "fixture") }
        assertTrue(f.worker.isEmpty())
        assertTrue(f.ui.isEmpty())
    }
}
