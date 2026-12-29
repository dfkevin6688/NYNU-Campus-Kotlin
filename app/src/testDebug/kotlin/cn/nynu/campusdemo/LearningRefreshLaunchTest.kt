package cn.nynu.campusdemo

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.launchLearningRefresh

/** AND-008：学习通核验任务先登记句柄再启动，即使首次挂起前结束也能正确收尾与重试。 */
class LearningRefreshLaunchTest {
    private class SlotHarness {
        val errors = ArrayList<Throwable>()
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob() +
            CoroutineExceptionHandler { _, error -> errors.add(error) })
        var current: Job? = null
        var checking = false
        var progress = ""
        var starts = 0

        fun launch(block: suspend () -> Unit) {
            launchLearningRefresh(scope, { current = it }) {
                try {
                    block()
                } finally {
                    if (current === currentCoroutineContext()[Job]) {
                        current = null
                        checking = false
                        progress = ""
                    }
                }
            }
        }
    }

    @Test fun immediateCompletionBeforeFirstSuspensionClearsBusyStateAndAllowsSecondStart() {
        val h = SlotHarness()
        h.checking = true
        h.progress = "正在核对学习通登录状态…"
        h.launch {
            h.starts++
            // 同步回调或即时抛错被核验层捕获后，协程在首次挂起前就结束。
            runCatching { error("synthetic webview start") }
        }
        assertFalse("checking must be released after immediate completion", h.checking)
        assertEquals("", h.progress)
        assertEquals(null, h.current)
        assertEquals(1, h.starts)

        // 立即失败后再次点击必须真正启动第二次。
        h.checking = true
        h.progress = "正在核对学习通登录状态…"
        h.launch {
            h.starts++
        }
        assertFalse(h.checking)
        assertEquals("", h.progress)
        assertEquals(2, h.starts)
        assertTrue(h.errors.isEmpty())
    }

    @Test fun deferredFailureAndRapidClicksKeepSingleInFlightAndRetryWorks() = runBlocking {
        val h = SlotHarness()
        val gate = CompletableDeferred<Unit>()
        fun click() {
            if (h.checking) return
            h.checking = true
            h.progress = "正在核对学习通登录状态…"
            h.launch {
                h.starts++
                gate.await()
                runCatching { error("synthetic delayed failure") }
            }
        }
        click()
        click()
        click()
        assertEquals("rapid clicks must not start duplicate checks", 1, h.starts)
        assertTrue(h.checking)
        assertTrue(h.current?.isActive == true)
        gate.complete(Unit)
        assertFalse(h.checking)
        assertEquals("", h.progress)
        assertEquals(null, h.current)
        assertEquals(1, h.starts)

        click()
        assertEquals("retry starts a second real check", 2, h.starts)
        assertFalse(h.checking)
        assertTrue(h.errors.isEmpty())
    }

    @Test fun delayedOldTaskCannotClearNewTaskState() = runBlocking {
        val h = SlotHarness()
        val oldGate = CompletableDeferred<Unit>()
        val newGate = CompletableDeferred<Unit>()
        // 旧任务开始并挂起。
        h.checking = true
        h.progress = "old"
        h.launch {
            h.starts++
            oldGate.await()
        }
        val oldJob = h.current!!
        assertTrue(oldJob.isActive)

        // 模拟离页/关闭后重新进入：旧句柄被清空，新任务登记并启动。
        h.current = null
        h.checking = true
        h.progress = "new"
        h.launch {
            h.starts++
            newGate.await()
        }
        val newJob = h.current!!
        assertTrue(newJob !== oldJob)

        // 旧任务延迟收尾：引用不相等，不能释放新任务的 checking/progress/句柄。
        oldGate.complete(Unit)
        assertTrue("old task must not reset new task busy state", h.checking)
        assertEquals("new", h.progress)
        assertTrue(h.current === newJob)

        newGate.complete(Unit)
        assertFalse(h.checking)
        assertEquals("", h.progress)
        assertEquals(null, h.current)
        assertEquals(2, h.starts)
    }

    @Test fun refreshAccountStatusRegistersBeforeStartAndUsesCurrentTaskGuard() {
        val roots = listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
        val source = roots.map { File(it, "cn/nynu/campusdemo/feature/learning/LearningTaskActivity.kt") }
            .firstOrNull { it.isFile } ?: error("LearningTaskActivity.kt not found")
        val text = source.readText(Charsets.UTF_8)
        assertTrue(text.contains("launchLearningRefresh(jobs, { accountRefresh = it })"))
        assertFalse("must not assign completed launch handle after start", text.contains("accountRefresh = job"))
        assertTrue(text.contains("if (accountRefresh === currentCoroutineContext()[Job])"))
    }
}
