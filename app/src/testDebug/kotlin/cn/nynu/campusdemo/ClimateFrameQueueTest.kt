package cn.nynu.campusdemo

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.home.Climate
import cn.nynu.campusdemo.feature.home.ClimateEditOutcome
import cn.nynu.campusdemo.feature.home.ClimateFrameQueue
import cn.nynu.campusdemo.feature.home.ClimateSendOutcome
import cn.nynu.campusdemo.feature.home.offerClimateEdit
import cn.nynu.campusdemo.feature.home.sendClimateFrame

class ClimateFrameQueueTest {
    @Test fun openingOrTappingWithoutAnEmitterLeavesNativeSettingsAndQueueUnchanged() {
        val saved = Climate(power = false, mode = "dry", temp = 29, variant = 0, options = 6)
        val queue = ClimateFrameQueue(saved)
        assertNull(queue.begin())
        for (support in listOf(null, false)) {
            assertEquals(ClimateEditOutcome.NO_EMITTER, offerClimateEdit(support, queue) { error("must not mutate") })
            assertEquals(saved, queue.desired)
            assertNull(queue.begin())
        }
        assertEquals(ClimateEditOutcome.UNCHANGED, offerClimateEdit(true, queue) { it })
        assertEquals(ClimateEditOutcome.QUEUED, offerClimateEdit(true, queue) { it.copy(power = true) })
        val outbound = checkNotNull(queue.begin())
        val calls = mutableListOf<String>()
        val result = sendClimateFrame(outbound.state, { calls += "fake send"; assertEquals(saved.copy(power = true), it) },
            { calls += "fake persist"; assertEquals(outbound.state, it) })
        assertEquals(ClimateSendOutcome.SENT, result)
        assertEquals(listOf("fake send","fake persist"), calls)
    }

    @Test fun rapidEditsUseNewestFrameAndOnlyLatestWaits() {
        val frames = ClimateFrameQueue(Climate())
        fun warmer() = frames.edit { it.copy(temp = (it.temp + 1).coerceAtMost(30)) }
        assertTrue(warmer())
        val first = checkNotNull(frames.begin())
        assertEquals(27, first.state.temp)
        assertTrue(warmer())
        assertTrue(warmer())
        assertEquals(29, frames.desired.temp)
        assertNull(frames.begin())
        assertEquals(false, frames.complete(first.ticket, true))
        assertEquals(27, frames.confirmed.temp)
        assertEquals(29, frames.desired.temp)
        val latest = checkNotNull(frames.begin())
        assertTrue(latest.ticket > first.ticket)
        assertEquals(29, latest.state.temp)
        assertEquals(true, frames.complete(latest.ticket, true))
        assertEquals(latest.state, frames.confirmed)
        assertNull(frames.begin())
    }

    @Test fun staleFailureDoesNotRollBackTheSameNewerFrame() {
        val frames = ClimateFrameQueue(Climate(power = false))
        fun toggle() = frames.edit { it.copy(power = !it.power) }
        toggle()
        val old = checkNotNull(frames.begin())
        toggle()
        toggle()
        assertEquals(old.state, frames.desired)
        assertEquals(false, frames.complete(old.ticket, false))
        assertTrue(frames.desired.power)
        val newest = checkNotNull(frames.begin())
        assertEquals(old.state, newest.state)
        assertTrue(newest.ticket > old.ticket)
        assertEquals(true, frames.complete(newest.ticket, true))
        assertTrue(frames.confirmed.power)
    }

    @Test fun currentFailureRevertsAndLateCompletionCannotAffectAnotherSend() {
        val frames = ClimateFrameQueue(Climate())
        frames.edit { it.copy(mode = "dry") }
        val first = checkNotNull(frames.begin())
        assertEquals(true, frames.complete(first.ticket, true))
        frames.edit { it.copy(mode = "heat") }
        val second = checkNotNull(frames.begin())
        assertNull(frames.complete(first.ticket, true))
        assertEquals("heat", frames.desired.mode)
        assertEquals(true, frames.complete(second.ticket, false))
        assertEquals("dry", frames.desired.mode)
        assertNull(frames.begin())
    }

    @Test fun unchangedOrClampedEditDoesNotQueueDuplicate() {
        val frames = ClimateFrameQueue(Climate(temp = 30))
        assertFalse(frames.edit { it.copy(temp = (it.temp + 1).coerceAtMost(30)) })
        assertNull(frames.begin())
        frames.edit { it.copy(fan = "low") }
        assertFalse(frames.edit { it.copy(fan = "low") })
        val first = checkNotNull(frames.begin())
        assertEquals(true, frames.complete(first.ticket, true))
        assertNull(frames.begin())
    }

    @Test fun powerOnFramePreservesAllChosenSettings() {
        val restored = Climate(power = false, mode = "dry", temp = 27, fan = "auto",
            swingV = 4, swingH = 0, variant = 0, modelA = false, options = 6, displayTemp = 2)
        val frames = ClimateFrameQueue(restored)
        frames.edit { it.copy(power = !it.power) }
        assertEquals(restored.copy(power = true), checkNotNull(frames.begin()).state)
    }

    @Test fun sendFailureDoesNotPersistAndSaveFailureIsNotSendFailure() {
        val calls = mutableListOf<String>()
        val frame = Climate()
        assertEquals(ClimateSendOutcome.FAILED, sendClimateFrame(frame,
            { calls += "send"; error("synthetic radio failure") }, { calls += "save" }))
        assertEquals(listOf("send"), calls)
        calls.clear()
        val outcome = sendClimateFrame(frame, { assertEquals(frame, it); calls += "send" },
            { assertEquals(frame, it); calls += "save"; error("synthetic storage failure") })
        assertEquals(ClimateSendOutcome.SENT_NOT_SAVED, outcome)
        assertTrue(outcome.sent)
        assertEquals(listOf("send", "save"), calls)
    }

    @Test fun cancellationDoesNotBecomeAFalseDeliveryResultOrPersist() {
        var save = false
        assertThrows(CancellationException::class.java) {
            sendClimateFrame(Climate(), { throw CancellationException("synthetic teardown") }, { save = true })
        }
        assertFalse(save)
    }
}
