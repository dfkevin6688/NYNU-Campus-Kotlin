package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic tests for 2.5D static-base scheduling. Rendering is replaced by a gate-controlled
 * fake driver, so race outcomes do not depend on timing or sleeps.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StaticBaseSchedulerTest {
    private val emptyOutdoor = OutdoorMap(
        buildings = emptyList(), water = emptyList(), green = emptyList(), sport = emptyList(),
        paving = emptyList(), roads = emptyList(), labels = emptyList(),
        bounds = MapBounds(-1000f, -1000f, 1000f, 1000f),
    )

    private class GateDriver : StaticBaseRenderDriver<String, String> {
        private data class RenderKey(val cx: Float, val dark: Boolean)

        val gates = HashMap<RenderKey, CompletableDeferred<Unit>>()
        val baseCalls = ArrayList<String>()
        val coarseCalls = ArrayList<String>()
        var coarseGate: CompletableDeferred<Unit>? = null
        var activeRenders = 0
            private set
        var maxConcurrentRenders = 0
            private set
        val failBase = HashSet<String>()

        fun gate(cx: Float, dark: Boolean = false): CompletableDeferred<Unit> =
            gates.getOrPut(RenderKey(cx, dark)) { CompletableDeferred() }

        private fun enter() {
            activeRenders++
            if (activeRenders > maxConcurrentRenders) maxConcurrentRenders = activeRenders
        }

        private fun exit() {
            activeRenders--
        }

        override fun coarseMatches(entry: StaticBaseCoarseEntry<String>, work: StaticBaseWork): Boolean =
            entry.dataVersion == work.request.dataVersion && entry.palette == work.request.palette &&
                entry.bounds == work.coarseBounds &&
                (work.coarseDims == null || entry.dims.contentEquals(work.coarseDims))

        override suspend fun renderCoarse(work: StaticBaseWork, cancelled: () -> Boolean): String? {
            enter()
            val dark = work.request.palette == mapPalette(true)
            coarseCalls.add("coarse-${work.request.dataVersion}-$dark")
            try {
                coarseGate?.await()
                return "coarse-${work.request.dataVersion}-$dark"
            } finally {
                exit()
            }
        }

        override suspend fun renderBase(work: StaticBaseWork, cancelled: () -> Boolean): String? {
            enter()
            val dark = work.key.palette == mapPalette(true)
            val tag = "${work.key.cx.toInt()}-$dark"
            baseCalls.add(tag)
            try {
                gates[RenderKey(work.key.cx, dark)]?.await()
                return if (tag in failBase) null else "base-$tag"
            } finally {
                exit()
            }
        }
    }

    private fun request(
        cx: Float, dark: Boolean = false, dataVersion: String = "v1", scale: Float = 1f,
    ): StaticBaseRequest = StaticBaseRequest(
        dataVersion = dataVersion,
        palette = mapPalette(dark),
        viewW = 1080,
        viewH = 2400,
        density = 2.75f,
        cam = MapCamera(cx, 0f, scale),
        coarseBounds = MapBounds(-100f, -100f, 100f, 100f),
        outdoor = emptyOutdoor,
    )

    @Test fun returningToDisplayedCameraInvalidatesPendingBuildAndRejectsLateResult() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        val gateB = driver.gate(20f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })

        scheduler.request(request(10f))
        runCurrent()
        assertEquals(listOf("10-false"), driver.baseCalls)
        assertEquals(1, driver.activeRenders)
        gateA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)
        assertEquals(0, driver.activeRenders)

        // A displayed -> B starts building but has not returned.
        scheduler.request(request(20f))
        runCurrent()
        assertEquals(listOf("10-false", "20-false"), driver.baseCalls)
        assertEquals(1, driver.activeRenders)
        assertEquals("base-10-false", scheduler.baseEntry?.payload)

        // Camera returns to A: observe must invalidate B even though A hits the displayed base.
        scheduler.observe(request(10f))
        scheduler.request(request(10f))
        runCurrent()
        assertEquals(2, driver.baseCalls.size)

        // B returns late: rejected; A remains displayed and no duplicate A build was scheduled.
        gateB.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)
        assertEquals(10f, scheduler.baseEntry!!.key.cx, 0f)
        assertEquals(0, driver.activeRenders)
        assertEquals(listOf("10-false", "20-false"), driver.baseCalls)
        assertEquals(1, driver.maxConcurrentRenders)

        scheduler.request(request(10f))
        runCurrent()
        assertEquals(2, driver.baseCalls.size)
    }

    @Test fun newerCameraIntentKeepsOnlyLatestScheduledWorkAndSingleBuilder() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        val gateB = driver.gate(20f)
        val gateC = driver.gate(30f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })

        scheduler.request(request(10f))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)

        // A -> B starts.
        scheduler.request(request(20f))
        runCurrent()
        assertEquals(listOf("10-false", "20-false"), driver.baseCalls)
        assertEquals(1, driver.activeRenders)

        // While B is still rendering, camera moves to C and debounce passes.
        scheduler.observe(request(30f))
        scheduler.request(request(30f))
        runCurrent()
        // Only one render at a time: C waits for B to exit, no second allocation.
        assertEquals(listOf("10-false", "20-false"), driver.baseCalls)
        assertEquals(1, driver.activeRenders)

        gateB.complete(Unit)
        runCurrent()
        // B result is rejected; worker immediately starts C as the only builder.
        assertEquals(listOf("10-false", "20-false", "30-false"), driver.baseCalls)
        assertEquals(1, driver.activeRenders)
        assertEquals("base-10-false", scheduler.baseEntry?.payload)

        gateC.complete(Unit)
        runCurrent()
        assertEquals("base-30-false", scheduler.baseEntry?.payload)
        assertEquals(30f, scheduler.baseEntry!!.key.cx, 0f)
        assertEquals(0, driver.activeRenders)
        assertEquals(1, driver.maxConcurrentRenders)
        // Coarse map is reused across camera moves in the same environment.
        assertEquals(1, driver.coarseCalls.size)
    }

    @Test fun trimDuringBaseWritebackDropsResultAndNextRequestRecovers() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        val gateB = driver.gate(20f)
        val gateC = driver.gate(30f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })

        scheduler.request(request(10f))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)

        // Low memory / mode switch during B writeback.
        scheduler.request(request(20f))
        runCurrent()
        assertEquals(1, driver.activeRenders)
        scheduler.trim()
        assertNull(scheduler.baseEntry)
        assertNull(scheduler.coarseEntry)

        gateB.complete(Unit)
        runCurrent()
        assertNull(scheduler.baseEntry)
        assertEquals(0, driver.activeRenders)
        assertTrue(driver.baseCalls.none { it.startsWith("base-") })

        // Next valid request rebuilds coarse + base and recovers.
        scheduler.request(request(30f))
        runCurrent()
        assertEquals(listOf("10-false", "20-false", "30-false"), driver.baseCalls)
        assertEquals(2, driver.coarseCalls.size)
        gateC.complete(Unit)
        runCurrent()
        assertEquals("base-30-false", scheduler.baseEntry?.payload)
        assertNotNull(scheduler.coarseEntry)
        assertEquals(1, driver.maxConcurrentRenders)
    }

    @Test fun trimDuringCoarseWritebackDoesNotPublishCoarseOrBase() = runTest {
        val driver = GateDriver()
        val coarseGate = CompletableDeferred<Unit>()
        driver.coarseGate = coarseGate
        val gateA = driver.gate(10f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })

        scheduler.request(request(10f))
        runCurrent()
        assertEquals(1, driver.activeRenders)
        assertEquals(0, driver.baseCalls.size)
        scheduler.trim()

        coarseGate.complete(Unit)
        runCurrent()
        assertNull(scheduler.coarseEntry)
        assertNull(scheduler.baseEntry)
        assertEquals(0, driver.baseCalls.size)
        assertEquals(0, driver.activeRenders)

        driver.coarseGate = null
        scheduler.request(request(10f))
        runCurrent()
        assertEquals(listOf("10-false"), driver.baseCalls)
        gateA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)
        assertNotNull(scheduler.coarseEntry)
        assertEquals(1, driver.maxConcurrentRenders)
    }

    @Test fun themeSwitchInvalidatesOldPaletteBuildAndPublishesOnlyNewPalette() = runTest {
        val driver = GateDriver()
        val gateLightA = driver.gate(10f, dark = false)
        val gateLightB = driver.gate(20f, dark = false)
        val gateDarkA = driver.gate(10f, dark = true)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })

        scheduler.request(request(10f, dark = false))
        runCurrent()
        gateLightA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)

        scheduler.request(request(20f, dark = false))
        runCurrent()
        assertEquals(1, driver.activeRenders)
        assertEquals(listOf("10-false", "20-false"), driver.baseCalls)

        // Theme switches while the light B build is still in flight.
        scheduler.observe(request(10f, dark = true))
        assertNull(scheduler.baseEntry)
        assertNull(scheduler.coarseEntry)
        scheduler.request(request(10f, dark = true))
        runCurrent()
        assertEquals(listOf("10-false", "20-false"), driver.baseCalls)

        gateLightB.complete(Unit)
        runCurrent()
        // Old-palette result dropped; dark build started (gated).
        assertTrue(driver.baseCalls.contains("10-true"))
        assertEquals(2, driver.coarseCalls.size)
        assertTrue(driver.coarseCalls.contains("coarse-v1-true"))
        assertNull(scheduler.baseEntry)

        gateDarkA.complete(Unit)
        runCurrent()
        assertEquals("base-10-true", scheduler.baseEntry?.payload)
        assertEquals(mapPalette(true), scheduler.baseEntry!!.key.palette)
        assertEquals(0, driver.activeRenders)
        assertEquals(1, driver.maxConcurrentRenders)
        assertTrue(driver.baseCalls.none { it == "20-false" && scheduler.baseEntry?.payload?.contains("20") == true })
    }

    @Test fun releaseDuringWritebackPermanentlyBlocksLatePublishAndNewRequests() = runTest {
        val driver = GateDriver()
        val coarseGate = CompletableDeferred<Unit>()
        driver.coarseGate = coarseGate
        val gateA = driver.gate(10f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })

        scheduler.request(request(10f))
        runCurrent()
        assertEquals(1, driver.activeRenders)
        scheduler.release()
        assertTrue(scheduler.isReleased)
        coarseGate.complete(Unit)
        runCurrent()
        assertNull(scheduler.coarseEntry)
        assertNull(scheduler.baseEntry)
        assertEquals(0, driver.baseCalls.size)

        scheduler.observe(request(20f))
        scheduler.request(request(20f))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()
        assertNull(scheduler.baseEntry)
        assertEquals(0, driver.baseCalls.size)
        assertEquals(0, driver.activeRenders)
        assertEquals(1, driver.maxConcurrentRenders)
    }

    @Test fun releaseDuringBaseWritebackRejectsResult() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        val gateB = driver.gate(20f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })
        scheduler.request(request(10f))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)

        scheduler.request(request(20f))
        runCurrent()
        assertEquals(1, driver.activeRenders)
        scheduler.release()
        assertNull(scheduler.baseEntry)
        gateB.complete(Unit)
        runCurrent()
        assertNull(scheduler.baseEntry)
        assertEquals(0, driver.activeRenders)

        scheduler.request(request(30f))
        runCurrent()
        assertEquals(listOf("10-false", "20-false"), driver.baseCalls)
        assertEquals(1, driver.maxConcurrentRenders)
    }

    @Test fun sameTargetIsNotBuiltTwiceWhilePendingOrDisplayed() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })

        scheduler.observe(request(10f))
        scheduler.observe(request(10f))
        scheduler.request(request(10f))
        scheduler.request(request(10f))
        runCurrent()
        assertEquals(listOf("10-false"), driver.baseCalls)
        assertEquals(1, driver.activeRenders)

        gateA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)
        scheduler.observe(request(10f))
        scheduler.request(request(10f))
        runCurrent()
        assertEquals(listOf("10-false"), driver.baseCalls)
        assertEquals(0, driver.activeRenders)
    }

    @Test fun failedBuildDropsIntentWithoutSpinLoopAndLaterRequestRecovers() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        driver.failBase.add("10-false")
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })

        scheduler.request(request(10f))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()
        assertNull(scheduler.baseEntry)
        assertEquals(listOf("10-false"), driver.baseCalls)
        assertEquals(0, driver.activeRenders)
        // No automatic retry without a new request.
        runCurrent()
        assertEquals(listOf("10-false"), driver.baseCalls)

        driver.failBase.clear()
        scheduler.request(request(10f))
        runCurrent()
        assertEquals(listOf("10-false", "10-false"), driver.baseCalls)
        assertEquals(1, driver.maxConcurrentRenders)
    }

    @Test fun environmentChangeClearsMismatchedCoarseAndDataVersionRebuilds() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(), driver, clock = { 0L })
        scheduler.request(request(10f, dataVersion = "v1"))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()
        assertNotNull(scheduler.coarseEntry)
        assertEquals("v1", scheduler.coarseEntry!!.dataVersion)

        // New data version clears coarse and base immediately on observe.
        scheduler.observe(request(10f, dataVersion = "v2"))
        assertNull(scheduler.baseEntry)
        assertNull(scheduler.coarseEntry)
        scheduler.request(request(10f, dataVersion = "v2"))
        runCurrent()
        assertEquals(2, driver.coarseCalls.size)
        assertTrue(driver.coarseCalls.contains("coarse-v2-false"))
        driver.gate(10f).complete(Unit) // gating key is cx/dark; already completed, v2 base may finish immediately
        runCurrent()
        assertEquals("v2", scheduler.baseEntry!!.key.dataVersion)
        assertEquals(1, driver.maxConcurrentRenders)
    }

    @Test fun gestureRequestsDoNotCancelInFlightBuildAndReuseCoveringResult() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        val gateB = driver.gate(500f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(marginFraction = 0.30f), driver, clock = { 0L })

        scheduler.requestGesture(request(10f))
        runCurrent()
        assertEquals(listOf("10-false"), driver.baseCalls)
        assertEquals(1, driver.activeRenders)

        // 手势继续平移（仍可被 A 覆盖）：不取消在途 A，不额外开第二个任务。
        scheduler.requestGesture(request(20f))
        runCurrent()
        assertEquals(1, driver.activeRenders)
        assertEquals(1, driver.maxConcurrentRenders)
        gateA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)
        assertEquals(0, driver.activeRenders)
        assertEquals(listOf("10-false"), driver.baseCalls)

        // 停在仍被 A 覆盖的位置：不重复构建。
        scheduler.requestGesture(request(20f))
        runCurrent()
        assertEquals(listOf("10-false"), driver.baseCalls)

        // 移出覆盖边界：单 worker 接续构建新目标（不并发、不丢失最新意图）。
        scheduler.requestGesture(request(500f))
        runCurrent()
        assertEquals(listOf("10-false", "500-false"), driver.baseCalls)
        assertEquals(1, driver.activeRenders)
        gateB.complete(Unit)
        runCurrent()
        assertEquals("base-500-false", scheduler.baseEntry?.payload)
        assertEquals(1, driver.maxConcurrentRenders)
    }

    @Test fun gestureResultThatMissesLatestIntentContinuesWithLatestTarget() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        val gateB = driver.gate(400f)
        val gateC = driver.gate(1000f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(marginFraction = 0.30f), driver, clock = { 0L })

        scheduler.requestGesture(request(10f))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)

        // 新目标 B 在途时相机再次快速移动到远处 C：B 不取消，完成后因不覆盖 C 而丢弃并自动接续 C。
        scheduler.requestGesture(request(400f))
        runCurrent()
        assertEquals(listOf("10-false", "400-false"), driver.baseCalls)
        scheduler.requestGesture(request(1000f))
        runCurrent()
        assertEquals(1, driver.activeRenders)
        gateB.complete(Unit)
        runCurrent()
        // B 未覆盖 C → 丢弃，不覆盖旧底图 A；worker 自动接续最新 C。
        assertEquals("base-10-false", scheduler.baseEntry?.payload)
        assertEquals(listOf("10-false", "400-false", "1000-false"), driver.baseCalls)
        assertEquals(1, driver.activeRenders)
        gateC.complete(Unit)
        runCurrent()
        assertEquals("base-1000-false", scheduler.baseEntry?.payload)
        assertEquals(1, driver.maxConcurrentRenders)
    }

    @Test fun gestureIntermediateFramePublishedWhenCloserAndDoesNotSpin() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        val gateB = driver.gate(500f)
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(marginFraction = 0.30f), driver, clock = { 0L })

        scheduler.requestGesture(request(10f, scale = 1.0f))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()
        assertEquals("base-10-false", scheduler.baseEntry?.payload)

        // 缩放到新位置 B（在途），随后相机继续变化到 C；B 不取消，完成后比旧底图 A 更接近 C → 作为中间帧发布。
        scheduler.requestGesture(request(500f, scale = 1.30f))
        runCurrent()
        assertEquals(1, driver.activeRenders)
        scheduler.requestGesture(request(520f, scale = 1.32f))
        runCurrent()
        assertEquals(1, driver.activeRenders)
        gateB.complete(Unit)
        runCurrent()
        assertEquals("base-500-false", scheduler.baseEntry?.payload)
        assertEquals(1.30f, scheduler.baseEntry!!.key.scale, 0f)
        assertEquals(0, driver.activeRenders)
        // 已发布优于旧图的中间帧后不清空当前意图，但也不再自旋开第二个任务，等下一次手势节流或停手请求。
        assertEquals(listOf("10-false", "500-false"), driver.baseCalls)
        assertEquals(1, driver.maxConcurrentRenders)

        // 停手后的精确请求：直接发布精确目标。
        scheduler.request(request(520f, scale = 1.32f))
        runCurrent()
        assertEquals(listOf("10-false", "500-false", "520-false"), driver.baseCalls)
        assertEquals("base-520-false", scheduler.baseEntry?.payload)
        assertEquals(1.32f, scheduler.baseEntry!!.key.scale, 0f)
        assertEquals(1, driver.maxConcurrentRenders)
    }

    @Test fun failedGestureRenderDropsIntentInsteadOfLooping() = runTest {
        val driver = GateDriver()
        val gateA = driver.gate(10f)
        driver.failBase.add("10-false")
        val scheduler = StaticBaseScheduler(backgroundScope, StaticBasePolicy(marginFraction = 0.30f), driver, clock = { 0L })

        scheduler.requestGesture(request(10f))
        runCurrent()
        scheduler.requestGesture(request(20f))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()
        // 渲染失败（如 OOM/取消）时不保留意图继续自旋重试，也不发布。
        assertNull(scheduler.baseEntry)
        assertEquals(listOf("10-false"), driver.baseCalls)
        assertEquals(0, driver.activeRenders)

        driver.failBase.clear()
        scheduler.requestGesture(request(20f))
        runCurrent()
        assertEquals(listOf("10-false", "20-false"), driver.baseCalls)
        assertEquals("base-20-false", scheduler.baseEntry?.payload)
        assertEquals(1, driver.maxConcurrentRenders)
    }
}
