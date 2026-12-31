package cn.nynu.campusdemo.feature.quiz

import android.app.Application
import android.os.Looper
import cn.nynu.campusdemo.feature.quiz.core.QuizMemoryStorage
import cn.nynu.campusdemo.feature.quiz.core.QuizMode
import cn.nynu.campusdemo.feature.quiz.core.QuizStorage
import cn.nynu.campusdemo.feature.quiz.core.QuizStudyCore
import cn.nynu.campusdemo.feature.quiz.core.choose
import cn.nynu.campusdemo.feature.quiz.core.sessionSnapshot
import cn.nynu.campusdemo.feature.quiz.core.startSession
import cn.nynu.campusdemo.feature.quiz.core.submitExam
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * 常驻回归：目录已是 v2、v2 单本下载返回 503、本地只剩 v1 完整缓存时，
 * 旧试卷（固定 v2）绝不能被 v1 题包判分或写入学习数据；恢复 v2 下载后同进程重试按 v2 判分且幂等。
 * 同时验证页面端交卷被拒绝时保持可恢复状态。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuizPinFallbackRegressionTest {
    private lateinit var server: MockQuizServer
    private lateinit var cacheDir: File

    private val app: Application get() = RuntimeEnvironment.getApplication() as Application

    @Before
    fun setUp() {
        server = MockQuizServer()
        cacheDir = Files.createTempDirectory("quiz-pin-fallback").toFile()
    }

    @After
    fun tearDown() {
        runCatching { server.close() }
        cacheDir.deleteRecursively()
    }

    private class Fixture(
        val root: File,
        val storage: QuizMemoryStorage,
        val examId: String,
        val v1Sha: String,
        val v2Sha: String,
    )

    /** v1 已正常缓存；在 v2 可下载时创建一场单题考试并选 B（v2 答案 B，v1 答案 A），不交卷；随后移除本地 v2 缓存。 */
    private fun preparePinnedExam(cacheRoot: File, storage: QuizMemoryStorage): Fixture = runBlocking {
        val v1 = MockQuizData.pack(
            "1001", "思想道德与法治", "思修", 1,
            listOf(MockQuizData.single("Q1", "第一版题", "A")),
        )
        val v2 = MockQuizData.pack(
            "1001", "思想道德与法治", "思修", 1,
            listOf(MockQuizData.single("Q1", "第二版题", "B")),
        )
        server.publish("release-v1", listOf(v1))
        val seed = QuizHttpSource(server.origin, cacheRoot)
        seed.manifest()
        assertEquals(v1.sha, seed.loadCourseVersion("1001", v1.sha)!!.info.packSha256)

        server.publish("release-v2", listOf(v2))
        val online = QuizStudyCore(QuizHttpSource(server.origin, cacheRoot), storage)
        online.initialize()
        assertEquals("release-v2", online.manifest(force = true).version)
        val examId = online.startSession("1001", QuizMode.Exam, 1)!!
        assertEquals(v2.sha, online.current().session(examId)!!.packSha256)
        assertTrue(online.choose(examId, "B"))
        assertEquals(setOf("B"), online.current().session(examId)!!.answers["1001/Q1"]!!.choices)

        // 模拟设备重启后 v2 缓存丢失，仅保留完整 v1 缓存
        val v2File = File(cacheRoot, "packs/1001/${v2.sha}.json")
        val v2Meta = File(cacheRoot, "packs/1001/${v2.sha}.meta.json")
        assertTrue(v2File.isFile && v2Meta.isFile)
        assertTrue(v2File.delete() && v2Meta.delete())
        assertTrue(File(cacheRoot, "packs/1001/${v1.sha}.json").isFile)
        server.onBook = { _, _ -> server.failure(503, "quiz_book_unavailable") }
        Fixture(cacheRoot, storage, examId, v1.sha, v2.sha)
    }

    @Test
    fun pinnedExamIsNotGradedWithFallbackV1On503AndRecoversAfterDownloadReturns() = runBlocking {
        val root = File(cacheDir, "core-cache")
        val fixture = preparePinnedExam(root, QuizMemoryStorage())

        val restarted = QuizStudyCore(QuizHttpSource(server.origin, root), fixture.storage)
        restarted.initialize()
        assertEquals("release-v2", restarted.manifest(force = true).version)

        // 离线展示回退到实际 v1，但精确 v2 读取必须为 null，且不会把 v1 放进 v2 缓存槽位
        val shown = restarted.course("1001")
        assertEquals(fixture.v1Sha, shown.info.packSha256)
        assertEquals("第一版题", shown.questions.single().stem)
        assertNull(restarted.courseVersion("1001", fixture.v2Sha))

        // 恢复旧卷/作答/直接交卷都拒绝，不改 pin、不写成绩/错题/进度
        assertNull(restarted.sessionSnapshot(fixture.examId))
        assertFalse(restarted.choose(fixture.examId, "A"))
        assertNull(restarted.submitExam(fixture.examId))
        val blocked = restarted.current()
        assertTrue(blocked.results.isEmpty())
        assertTrue(blocked.wrong.isEmpty())
        assertTrue(blocked.completed.isEmpty())
        val session = blocked.session(fixture.examId)!!
        assertFalse(session.submitted)
        assertEquals(fixture.v2Sha, session.packSha256)
        assertEquals(listOf("1001/Q1"), session.questionIds)
        assertEquals(setOf("B"), session.answers["1001/Q1"]!!.choices)

        // 恢复 v2 下载，同进程重试：按 v2 答案判 100 分，重复交卷不重复记账
        server.onBook = null
        val outcome = restarted.submitExam(fixture.examId)!!
        assertEquals(1, outcome.summary.total)
        assertEquals(1, outcome.summary.correct)
        assertEquals(0, outcome.summary.wrong)
        assertEquals(100, outcome.summary.score)
        val done = restarted.current()
        assertEquals(fixture.v2Sha, done.session(fixture.examId)!!.packSha256)
        assertEquals(1, done.results.size)
        assertTrue(done.wrong.isEmpty())
        assertEquals(setOf("1001/Q1"), done.completed)
        assertEquals(fixture.v2Sha, restarted.course("1001").info.packSha256)

        val again = restarted.submitExam(fixture.examId)!!
        assertTrue(again.alreadySubmitted)
        assertEquals(100, again.summary.score)
        assertEquals(1, restarted.current().results.size)
        assertTrue(restarted.current().wrong.isEmpty())
        assertEquals(setOf("1001/Q1"), restarted.current().completed)
    }

    @Test
    fun pageSubmitRefusalKeepsRecoverableStateAndRetriesTo100() {
        val root = File(cacheDir, "page-cache")
        val storage: QuizMemoryStorage = QuizMemoryStorage()
        val fixture = preparePinnedExam(root, storage)
        val controller = QuizController(app, "owner-pin", { true }, {}, QuizHttpSource(server.origin, root), storage)
        controller.start()
        await { controller.ui.value.ready && controller.ui.value.courses.any { it.id == "1001" } }

        // 进入课程允许回退到 v1 展示，不弹错、不把 v2 标成已缓存
        controller.openCourse("1001")
        await {
            controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading &&
                controller.ui.value.course?.id == "1001" && !controller.ui.value.courseError
        }
        assertNull(runBlocking { controller.core.courseVersion("1001", fixture.v2Sha) })

        // 页面端交卷（固定 v2，v2 下载 503）：拒绝并停留在可恢复状态
        controller.sessionId = fixture.examId
        controller.trail = listOf(QuizPage.Library, QuizPage.Course, QuizPage.Session)
        controller.onFinish()
        await { controller.ui.value.notice != null }
        assertEquals("交卷失败，请重试", controller.ui.value.notice)
        assertTrue(controller.ui.value.page != QuizPage.Results)
        assertNull(controller.ui.value.result)
        assertEquals(fixture.examId, controller.sessionId)
        assertEquals(QuizPage.Session, controller.trail.last())
        val blocked = controller.core.current()
        assertTrue(blocked.results.isEmpty())
        assertTrue(blocked.wrong.isEmpty())
        assertTrue(blocked.completed.isEmpty())
        assertFalse(blocked.session(fixture.examId)!!.submitted)
        assertEquals(fixture.v2Sha, blocked.session(fixture.examId)!!.packSha256)

        // 恢复 v2 下载后同一页面再次交卷成功，成绩/进度/错题只写一次
        server.onBook = null
        controller.onFinish()
        await { controller.ui.value.page == QuizPage.Results && controller.ui.value.result != null }
        val result = requireNotNull(controller.ui.value.result)
        assertEquals(1, result.total)
        assertEquals(1, result.correct)
        assertEquals(0, result.wrong)
        assertEquals(100, result.score)
        val done = controller.core.current()
        assertEquals(1, done.results.size)
        assertEquals(100, done.results[fixture.examId]?.score)
        assertTrue(done.wrong.isEmpty())
        assertEquals(setOf("1001/Q1"), done.completed)
        assertNotNull(done.session(fixture.examId))
        controller.close()
    }

    private fun await(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            if (condition()) return
            Thread.sleep(5)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }
}
