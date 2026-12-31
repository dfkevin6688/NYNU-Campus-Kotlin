package cn.nynu.campusdemo.feature.quiz

import android.app.Application
import android.os.Looper
import cn.nynu.campusdemo.feature.quiz.core.QuizMemoryStorage
import cn.nynu.campusdemo.feature.quiz.core.submitExam
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestionSource
import cn.nynu.campusdemo.feature.quiz.core.QuizStorage
import java.io.File
import java.nio.file.Files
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
import org.robolectric.annotation.GraphicsMode

/** 端到端网络流程（真实 HTTP 数据源 + 本地模拟服务端）：按需下载、升级/回滚、断网续做与考试固定版本。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuizNetworkFlowTest {
    private val app: Application get() = RuntimeEnvironment.getApplication() as Application
    private lateinit var server: MockQuizServer
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        server = MockQuizServer()
        cacheDir = Files.createTempDirectory("quiz-flow-cache").toFile()
    }

    @After
    fun tearDown() {
        runCatching { server.close() }
        cacheDir.deleteRecursively()
    }

    private fun httpSource() = QuizHttpSource(server.origin, cacheDir)

    private fun controller(source: QuizQuestionSource, storage: QuizStorage) =
        QuizController(app, "owner-flow", { true }, {}, source, storage)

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

    private fun v1Packs() = listOf(
        MockQuizData.pack(
            "1001", "思想道德与法治", "思修", 1,
            listOf(
                MockQuizData.single("A-001", "第一版一", "B"),
                MockQuizData.single("A-002", "第一版二", "A"),
            ),
        ),
        MockQuizData.pack(
            "1002", "中国近现代史纲要", "近代史", 2,
            listOf(MockQuizData.single("B-001", "第二门课单选题", "A")),
        ),
    )

    private fun v2Packs(): List<MockPack> {
        val p1002 = v1Packs()[1]
        val p1001 = MockQuizData.pack(
            "1001", "思想道德与法治", "思修", 1,
            listOf(
                MockQuizData.single("A-001", "第二版一", "A"),
                MockQuizData.single("A-003", "第二版新增", "C"),
            ),
        )
        return listOf(p1001, p1002)
    }

    @Test
    fun libraryLoadsOnlyCatalogAndOpenCourseDownloadsOnlyThatCourse() {
        val packs = v1Packs()
        server.publish("release-v1", packs)
        val c = controller(httpSource(), QuizMemoryStorage())
        c.start()
        await { c.ui.value.ready && c.ui.value.courses.size == 2 }
        assertEquals(listOf("/v1/quiz/catalog"), server.requests.map { it.path })

        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading && c.ui.value.course?.id == "1001" }
        assertFalse(c.ui.value.courseError)
        val bookRequests = server.requests.filter { it.path.startsWith("/v1/quiz/books/") }
        assertEquals(listOf("/v1/quiz/books/1001"), bookRequests.map { it.path })
        assertEquals("version=release-v1", bookRequests.single().query)
        assertTrue(server.requests.none { it.path == "/v1/quiz/books/1002" })
        assertEquals(2, c.ui.value.course?.total)
        assertEquals(setOf(QuizType.Single), c.ui.value.filters)
        c.close()
    }

    @Test
    fun upgradeDuringPracticeKeepsOldPackForPinnedSessionAndNewSessionUsesNewPack() {
        val v1 = v1Packs()
        server.publish("release-v1", v1)
        val storage = QuizMemoryStorage()
        val c = controller(httpSource(), storage)
        c.start()
        await { c.ui.value.ready }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading && c.ui.value.filters.isNotEmpty() }
        c.startPractice(QuizMode.Sequence)
        await { c.ui.value.page == QuizPage.Session && c.ui.value.session != null }
        assertEquals("1001/A-001", c.ui.value.session?.prompt?.id)
        assertEquals("第一版一", c.ui.value.session?.prompt?.stem)
        c.onChoice("B") // 第一版 A-001 正确答案 B
        await { c.ui.value.session?.feedback?.correct == true }
        c.onFavorite()
        await { c.ui.value.session?.favorite == true }
        c.onJump(1)
        await { c.ui.value.session?.prompt?.id == "1001/A-002" }
        c.onChoice("B") // 第一版 A-002 正确答案 A → 答错记错题
        await { c.ui.value.session?.feedback?.correct == false }

        // 服务端升级到第二版：题干/答案变化，A-002 删除换成 A-003
        server.publish("release-v2", v2Packs())
        c.back() // 会话 → 课程页
        await { c.ui.value.page == QuizPage.Course }
        c.back() // 课程页 → 课程库
        await { c.ui.value.page == QuizPage.Library && !c.ui.value.courseLoading }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading && c.ui.value.filters.isNotEmpty() }
        val v2Request = server.requests.last { it.path == "/v1/quiz/books/1001" }
        assertEquals("version=release-v2", v2Request.query)

        // 进行中的练习仍固定第一版：题序、题干、判分与进度/错题/收藏都不受升级影响
        c.resume()
        await { c.ui.value.page == QuizPage.Session && c.ui.value.session != null }
        val resumed = requireNotNull(c.ui.value.session)
        assertEquals("1001/A-002", resumed.prompt.id)
        assertEquals("第一版二", resumed.prompt.stem)
        assertEquals("第一版一", resumed.pageAt(0).prompt.stem)
        assertEquals(2, resumed.total)
        assertEquals(setOf(0, 1), resumed.answeredPositions)
        val state = c.core.current()
        assertEquals(setOf("1001/A-001", "1001/A-002"), state.completed)
        assertEquals(1, state.wrong["1001/A-002"])
        assertTrue("1001/A-001" in state.favorites)

        // 重新进入应用（新控制器 + 新数据源实例，复用磁盘缓存与持久化状态）仍按第一版恢复会话
        c.close()
        val restarted = controller(httpSource(), storage)
        restarted.start()
        await { restarted.ui.value.ready && restarted.ui.value.courses.size == 2 }
        restarted.openCourse("1001")
        await { restarted.ui.value.page == QuizPage.Course && !restarted.ui.value.courseLoading && restarted.ui.value.filters.isNotEmpty() }
        restarted.resume()
        await { restarted.ui.value.page == QuizPage.Session && restarted.ui.value.session != null }
        assertEquals("第一版二", restarted.ui.value.session?.pageAt(1)?.prompt?.stem)
        assertEquals(2, restarted.ui.value.session?.total)

        // 新开的会话使用第二版（A-003 出现，A-002 不再出现）
        restarted.back()
        await { restarted.ui.value.page == QuizPage.Course && !restarted.ui.value.courseLoading }
        restarted.startPractice(QuizMode.Random)
        await { restarted.ui.value.page == QuizPage.Session && restarted.ui.value.session?.mode == QuizMode.Random }
        val fresh = requireNotNull(restarted.ui.value.session)
        assertEquals(2, fresh.total)
        val freshIds = (0 until fresh.total).map { fresh.pageAt(it).prompt.id }.toSet()
        assertEquals(setOf("1001/A-001", "1001/A-003"), freshIds)
        // 随机练习题序在创建会话时打乱，不假设第一题固定
        assertEquals(setOf("第二版一", "第二版新增"), (0 until fresh.total).map { fresh.pageAt(it).prompt.stem }.toSet())
        // 用户状态未被升级清空
        val after = restarted.core.current()
        assertEquals(setOf("1001/A-001", "1001/A-002"), after.completed)
        assertEquals(1, after.wrong["1001/A-002"])
        assertTrue("1001/A-001" in after.favorites)
        restarted.close()
    }

    @Test
    fun ongoingExamIsGradedAgainstPinnedVersionAfterUpgrade() {
        val v1 = v1Packs()
        server.publish("release-v1", v1)
        val storage = QuizMemoryStorage()
        val c = controller(httpSource(), storage)
        c.start()
        await { c.ui.value.ready }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading && c.ui.value.filters.isNotEmpty() }
        c.openExamSetup()
        await { c.ui.value.page == QuizPage.ExamSetup && c.ui.value.examAvailable == 2 }
        c.startExam(2)
        await { c.ui.value.page == QuizPage.Session && c.ui.value.session?.mode == QuizMode.Exam }
        val examId = requireNotNull(c.sessionId)
        val first = requireNotNull(c.ui.value.session).prompt
        // 第一题按第一版答案选对（A-001 选 B，A-002 选 A），不提交前不显示答案
        assertNull(c.ui.value.session?.feedback)
        c.onChoice(if (first.id == "1001/A-001") "B" else "A")
        await { c.ui.value.session?.answeredPositions == setOf(0) }
        c.onJump(1)
        await { c.ui.value.session?.position == 1 }
        c.onChoice("C") // 第二题无论 A-001/B 还是 A-002/A，选 C 都错
        await { c.ui.value.session?.answeredPositions == setOf(0, 1) }
        assertNull(c.ui.value.session?.feedback)

        // 升级并下载第二版（两题答案互换：若用第二版判分将得 0 分）
        server.publish("release-v2", v2Packs())
        c.back()
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.retryCourse() // 重验证目录并下载第二版题包
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading && c.ui.value.courseError.not() }
        assertTrue(server.requests.any { it.path == "/v1/quiz/books/1001" && it.query == "version=release-v2" })

        // 回到原考试会话，仍是第一版题目与输入
        c.sessionId = examId
        c.trail = listOf(QuizPage.Library, QuizPage.Course, QuizPage.Session)
        c.launch { c.refreshSession() }
        await { c.ui.value.page == QuizPage.Session && c.ui.value.session != null }
        assertEquals(2, c.ui.value.session?.total)
        val stems = (0 until 2).map { c.ui.value.session?.pageAt(it)?.prompt?.stem }
        assertEquals(setOf("第一版一", "第一版二"), stems.toSet())
        assertEquals(setOf(0, 1), c.ui.value.session?.answeredPositions)
        c.onFinish()
        await { c.ui.value.page == QuizPage.Results && c.ui.value.result != null }
        val result = requireNotNull(c.ui.value.result)
        assertEquals(2, result.total)
        assertEquals(1, result.correct)
        assertEquals(1, result.wrong)
        assertEquals(0, result.unanswered)
        assertEquals(50, result.score)
        assertEquals(1, c.ui.value.resultWrong.size)
        val saved = c.core.current()
        assertEquals(50, saved.results[examId]?.score)
        assertEquals(1, saved.wrong.size)
        assertTrue(saved.wrong.keys.single().startsWith("1001/A-00"))
        // 重复交卷幂等：结果与错题不重复入库
        val again = kotlinx.coroutines.runBlocking { c.core.submitExam(examId) }
        assertNotNull(again)
        assertTrue(again!!.alreadySubmitted)
        assertEquals(1, c.core.current().wrong.values.sum())
        c.close()
    }

    @Test
    fun offlineRestartUsesCachedCatalogAndPacksAndMissingCourseStaysRetryable() {
        val packs = v1Packs()
        server.publish("release-v1", packs)
        val storage = QuizMemoryStorage()
        val online = controller(httpSource(), storage)
        online.start()
        await { online.ui.value.ready }
        online.openCourse("1001")
        await { online.ui.value.page == QuizPage.Course && !online.ui.value.courseLoading && online.ui.value.filters.isNotEmpty() }
        online.close()

        // 断网后重新进入应用：缓存目录与已下载课程可用，未下载课程显示重试入口
        server.close()
        val offline = controller(httpSource(), storage)
        offline.start()
        await { offline.ui.value.ready && offline.ui.value.courses.size == 2 }
        assertFalse(offline.ui.value.libraryError)
        ok@ run {
            offline.openCourse("1001")
            await { offline.ui.value.page == QuizPage.Course && !offline.ui.value.courseLoading && offline.ui.value.filters.isNotEmpty() }
            assertFalse(offline.ui.value.courseError)
        }
        offline.startPractice(QuizMode.Sequence)
        await { offline.ui.value.page == QuizPage.Session && offline.ui.value.session != null }
        assertEquals("第一版一", offline.ui.value.session?.prompt?.stem)

        offline.back()
        await { offline.ui.value.page == QuizPage.Course && !offline.ui.value.courseLoading }
        offline.back()
        await { offline.ui.value.page == QuizPage.Library && !offline.ui.value.courseLoading }
        offline.openCourse("1002")
        await { offline.ui.value.page == QuizPage.Course && offline.ui.value.courseError }
        assertFalse(offline.ui.value.courseLoading)
        assertTrue(offline.ui.value.courses.any { it.id == "1002" })
        offline.retryCourse()
        await { offline.ui.value.courseError && !offline.ui.value.courseLoading }
        offline.close()
    }

    @Test
    fun catalogAndBookFailuresExposeRetryStatesAndRecover() {
        server.onCatalog = { server.failure(503, "quiz_catalog_unavailable") }
        val storage = QuizMemoryStorage()
        val c = controller(httpSource(), storage)
        c.start()
        await { c.ui.value.ready && c.ui.value.libraryError }
        assertFalse(c.ui.value.unavailable)
        assertTrue(c.ui.value.courses.isEmpty())

        // 服务恢复后重试目录
        server.onCatalog = null
        server.publish("release-v1", v1Packs())
        c.retryLibrary()
        await { c.ui.value.ready && !c.ui.value.libraryError && c.ui.value.courses.size == 2 }

        // 首次下载课程失败 → 课程页错误态可重试，不弹回课程库
        server.onBook = { _, _ -> server.failure(503, "quiz_book_unavailable") }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && c.ui.value.courseError }
        assertEquals("1001", c.ui.value.course?.id)
        assertFalse(c.ui.value.courseLoading)

        server.onBook = null
        c.retryCourse()
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseError && !c.ui.value.courseLoading && c.ui.value.filters.isNotEmpty() }
        c.startPractice(QuizMode.Sequence)
        await { c.ui.value.page == QuizPage.Session && c.ui.value.session != null }
        assertEquals(2, c.ui.value.session?.total)
        c.close()
    }
}
