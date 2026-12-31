package cn.nynu.campusdemo.feature.quiz

import android.app.Application
import android.os.Looper
import cn.nynu.campusdemo.feature.quiz.core.QuizMemorySource
import cn.nynu.campusdemo.feature.quiz.core.QuizMemoryStorage
import cn.nynu.campusdemo.feature.quiz.core.QuizOption
import cn.nynu.campusdemo.feature.quiz.core.QuizCourseInfo
import cn.nynu.campusdemo.feature.quiz.core.QuizManifest
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestion
import cn.nynu.campusdemo.feature.quiz.core.QuizType as CoreType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 生产宿主回归：合成题包 + 内存存储，覆盖导航、续做、考试、搜索代次与作用域守卫。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuizControllerTest {
    private val app: Application get() = RuntimeEnvironment.getApplication() as Application

    private fun q(
        course: String, id: String, type: CoreType, stem: String, answer: String,
        options: List<QuizOption> = listOf(QuizOption("A", "甲"), QuizOption("B", "乙"), QuizOption("C", "丙"), QuizOption("D", "丁")),
        explanation: String = "",
    ) = QuizQuestion(course, id, type, "第一章", 1, stem, options, answer.map { it.toString() }.toSet(),
        emptyList(), answer, explanation, "")

    private fun source(): QuizMemorySource {
        val judgmentOptions = listOf(QuizOption("A", "正确"), QuizOption("B", "错误"))
        val a = listOf(
            q("1001", "A-1", CoreType.Single, "中国特色社会主义进入新时代", "B", explanation = "解析一"),
            q("1001", "A-2", CoreType.Single, "新时代的青年要担当民族复兴大任", "A"),
            q("1001", "A-3", CoreType.Multiple, "下列属于总体布局的有", "AB"),
            q("1001", "A-4", CoreType.Judgment, "新时代是我国发展新的历史方位", "A", judgmentOptions),
        )
        val b = listOf(
            q("1002", "B-1", CoreType.Single, "中国特色社会主义最本质的特征", "A"),
            q("1002", "B-2", CoreType.Judgment, "新时代坚持党的领导", "A", judgmentOptions),
        )
        val manifest = QuizManifest("test", listOf(
            QuizCourseInfo("1001", "思想道德与法治", "思修", 1,
                mapOf(CoreType.Single to 2, CoreType.Multiple to 1, CoreType.Judgment to 1, CoreType.Fill to 0)),
            QuizCourseInfo("1002", "中国近现代史纲要", "近代史", 2,
                mapOf(CoreType.Single to 1, CoreType.Multiple to 0, CoreType.Judgment to 1, CoreType.Fill to 0)),
        ))
        return QuizMemorySource(manifest, mapOf("1001" to a, "1002" to b))
    }

    private fun await(timeoutMs: Long = 8000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            if (condition()) return
            Thread.sleep(5)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }

    private fun controller(
        storage: QuizMemoryStorage = QuizMemoryStorage(),
        allowed: () -> Boolean = { true },
        onExit: () -> Unit = {},
    ) = QuizController(app, "owner-a", allowed, onExit, source(), storage)

    @Test
    fun previewAndQuickReverseKeepTheAnswerAndLastSettledPosition() {
        val storage = QuizMemoryStorage()
        val c = controller(storage)
        c.start()
        await { c.ui.value.ready }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.startPractice(QuizMode.Sequence)
        await { c.ui.value.page == QuizPage.Session }
        val before = storage.payload
        val neighbor = requireNotNull(c.ui.value.session).pageAt(1)
        assertEquals("1001/A-2", neighbor.prompt.id)
        assertNull(neighbor.feedback)
        assertEquals(before, storage.payload)
        c.onChoice("A")
        c.onJump(1)
        c.onJump(0)
        c.back()
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.resume()
        await { c.ui.value.page == QuizPage.Session }
        val resumed = requireNotNull(c.ui.value.session)
        assertEquals(0, resumed.position)
        assertEquals(setOf("B"), resumed.feedback?.correctKeys)
        assertNull(resumed.pageAt(1).feedback)
        assertEquals(setOf(0), resumed.answeredPositions)
        storage.rejectWrites = true
        c.onJump(1)
        await { c.ui.value.session?.pagerReset == 1 }
        assertEquals(0, c.ui.value.session?.position)
        c.close()
    }

    @Test
    fun libraryCourseAndTypeSettingsFlow() {
        val c = controller()
        c.start()
        await { c.ui.value.ready }
        assertFalse(c.ui.value.unavailable)
        assertEquals(listOf("思想道德与法治", "中国近现代史纲要"), c.ui.value.courses.map { it.title })
        assertEquals(4, c.ui.value.courses[0].total)
        assertEquals(2, c.ui.value.courses[0].counts[QuizType.Single])

        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && c.ui.value.course?.id == "1001" && !c.ui.value.courseLoading }
        assertEquals(setOf(QuizType.Single, QuizType.Multiple, QuizType.Judgment), c.ui.value.filters)

        c.openSettings()
        await { c.ui.value.page == QuizPage.Settings }
        c.toggleDraft(QuizType.Multiple)
        assertFalse(QuizType.Multiple in c.ui.value.settingsDraft)
        c.applySettings()
        await { c.ui.value.page == QuizPage.Course && c.ui.value.filters == setOf(QuizType.Single, QuizType.Judgment) && !c.ui.value.courseLoading }

        // 题型设置的持久化会带入下一次打开
        c.openExamSetup()
        await { c.ui.value.page == QuizPage.ExamSetup }
        assertEquals(3, c.ui.value.examAvailable)
        c.close()
    }

    @Test
    fun sequenceSessionResumesWithSameOrderAndInputAfterReopen() {
        val storage = QuizMemoryStorage()
        val c = controller(storage)
        c.start()
        await { c.ui.value.ready }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.startPractice(QuizMode.Sequence)
        await { c.ui.value.page == QuizPage.Session && c.ui.value.session != null }
        val view = c.ui.value.session!!
        assertEquals("1001/A-1", view.prompt.id)
        assertEquals(4, view.total)
        assertNull(view.feedback)
        c.onChoice("A")
        await { c.ui.value.session?.feedback?.correct == false }
        assertEquals(setOf("A"), c.ui.value.session?.choiceKeys)
        assertEquals("B. 乙", c.ui.value.session?.feedback?.answer)
        assertEquals("解析一", c.ui.value.session?.feedback?.explanation)

        // 新控制器模拟杀进程重开：同一存储恢复同一会话
        val reopened = controller(storage)
        reopened.start()
        await { reopened.ui.value.ready }
        reopened.openCourse("1001")
        await { reopened.ui.value.page == QuizPage.Course && reopened.ui.value.course != null && !reopened.ui.value.courseLoading }
        assertEquals("顺序刷题 · 第 1 题", reopened.ui.value.course?.resumeLabel)
        assertEquals(1, reopened.ui.value.course?.completed)
        reopened.resume()
        await { reopened.ui.value.page == QuizPage.Session && reopened.ui.value.session != null }
        val resumed = reopened.ui.value.session!!
        assertEquals("1001/A-1", resumed.prompt.id)
        assertEquals(setOf("A"), resumed.choiceKeys)
        assertEquals(false, resumed.feedback?.correct)
        assertEquals(setOf(0), resumed.answeredPositions)
        reopened.close()
        c.close()
    }

    @Test
    fun examRejectsInvalidCountsAndScoresAfterSubmitOnly() {
        val c = controller()
        c.start()
        await { c.ui.value.ready }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.openExamSetup()
        await { c.ui.value.page == QuizPage.ExamSetup }
        assertEquals(4, c.ui.value.examAvailable)

        c.startExam(0)
        await { c.ui.value.notice != null }
        assertEquals(QuizPage.ExamSetup, c.ui.value.page)
        c.dismissNotice()
        c.startExam(5)
        await { c.ui.value.notice != null }
        assertEquals(QuizPage.ExamSetup, c.ui.value.page)
        c.dismissNotice()

        c.startExam(2)
        await { c.ui.value.page == QuizPage.Session && c.ui.value.session != null }
        val first = c.ui.value.session!!
        assertEquals(QuizMode.Exam, first.mode)
        assertNull(first.feedback)
        // 第一题答对
        val correct = when (first.prompt.id) {
            "1001/A-1" -> listOf("B")
            "1001/A-2" -> listOf("A")
            "1001/A-3" -> listOf("A", "B")
            else -> listOf("A")
        }
        for (key in correct) {
            c.onChoice(key)
            await { key in (c.ui.value.session?.choiceKeys ?: emptySet()) }
        }
        assertNull(c.ui.value.session?.feedback)
        assertNull(c.ui.value.session?.pageAt(1)?.feedback)
        c.onJump(1)
        await { c.ui.value.session?.position == 1 }
        val second = c.ui.value.session!!
        assertNull(second.feedback)
        val wrong = if (second.prompt.type == QuizType.Judgment) "B" else "C"
        c.onChoice(wrong)
        await { wrong in (c.ui.value.session?.choiceKeys ?: emptySet()) }
        assertNull(c.ui.value.session?.feedback)

        c.onFinish()
        await { c.ui.value.page == QuizPage.Results && c.ui.value.result != null }
        val result = c.ui.value.result!!
        assertEquals(2, result.total)
        assertEquals(1, result.correct)
        assertEquals(1, result.wrong)
        assertEquals(0, result.unanswered)
        assertEquals(50, result.score)
        assertEquals(1, c.ui.value.resultWrong.size)
        assertEquals(second.prompt.id, c.ui.value.resultWrong.single().prompt.id)
        c.close()
    }

    @Test
    fun searchDebouncesKeepsLatestQueryAndIsScopedToCourse() {
        val c = controller()
        c.start()
        await { c.ui.value.ready }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.openSearch()
        await { c.ui.value.page == QuizPage.Search }

        // 快速连续输入：只采纳最后一次查询与结果
        c.onQuery("新")
        c.onQuery("新时代")
        await { !c.ui.value.searching && c.ui.value.searchTotal == 3 }
        assertEquals("新时代", c.ui.value.searchQuery)
        assertTrue(c.ui.value.searchMatches.all { it.prompt.stem.contains("新时代") })
        assertTrue(c.ui.value.searchMatches.all { it.prompt.id.startsWith("1001/") })
        assertFalse(c.ui.value.searchMatches.any { it.prompt.id.startsWith("1002/") })

        c.onQuery("最本质")
        await { !c.ui.value.searching && c.ui.value.searchTotal == 0 }
        assertTrue(c.ui.value.searchMatches.isEmpty())

        // 返回后保留查询词；再进入搜索页仍可见
        c.back()
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        assertEquals("最本质", c.ui.value.searchQuery)
        c.openSearch()
        await { c.ui.value.page == QuizPage.Search }
        assertEquals("最本质", c.ui.value.searchQuery)

        c.back()
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.back()
        await { c.ui.value.page == QuizPage.Library }
        c.openCourse("1002")
        await { c.ui.value.course?.id == "1002" }
        c.openSearch()
        assertEquals("", c.ui.value.searchQuery)
        assertTrue(c.ui.value.searchMatches.isEmpty())
        c.close()
    }

    @Test
    fun scopeGuardStopsUpdatesWhenDisallowedOrClosed() {
        var allow = true
        val c = controller(allowed = { allow })
        c.start()
        await { c.ui.value.ready }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.openSearch()
        await { c.ui.value.page == QuizPage.Search }

        allow = false
        c.onQuery("新时代")
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))
        assertEquals("", c.ui.value.searchQuery)
        assertTrue(c.ui.value.searchMatches.isEmpty())
        assertEquals(QuizPage.Search, c.ui.value.page)

        allow = true
        c.onQuery("新时代")
        await { !c.ui.value.searching && c.ui.value.searchTotal == 3 }

        c.close()
        c.onQuery("新时代青年")
        Thread.sleep(250)
        assertEquals("新时代", c.ui.value.searchQuery)
    }

    @Test
    fun wrongAndFavoriteBooksOpenQuestionAndToggleFavorite() {
        val storage = QuizMemoryStorage()
        val c = controller(storage)
        c.start()
        await { c.ui.value.ready }
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.startPractice(QuizMode.Sequence)
        await { c.ui.value.page == QuizPage.Session }
        c.onChoice("A")
        await { c.ui.value.session?.feedback?.correct == false }
        assertEquals(setOf("A"), c.ui.value.session?.choiceKeys)
        c.back()
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        assertEquals(1, c.ui.value.course?.wrongCount)

        c.openWrong()
        await { c.ui.value.page == QuizPage.Wrong && c.ui.value.reviewItems.size == 1 }
        assertEquals("1001/A-1", c.ui.value.reviewItems.single().prompt.id)
        assertEquals(1, c.ui.value.reviewItems.single().wrongAttempts)
        c.openQuestion(c.ui.value.reviewItems.single().prompt)
        await { c.ui.value.page == QuizPage.Question && c.ui.value.detailPrompt != null }
        assertEquals("B. 乙", c.ui.value.detailFeedback?.answer)
        assertNull(c.ui.value.detailFeedback?.correct)
        c.toggleDetailFavorite()
        await { c.ui.value.detailFavorite }
        c.back()
        await { c.ui.value.page == QuizPage.Wrong }
        c.removeWrong(c.ui.value.reviewItems.single().prompt)
        await { c.ui.value.reviewItems.isEmpty() }
        c.back()
        await { c.ui.value.page == QuizPage.Course && c.ui.value.course?.favoriteCount == 1 && !c.ui.value.courseLoading }
        assertEquals(0, c.ui.value.course?.wrongCount)
        assertEquals(1, c.ui.value.course?.completed)

        c.openFavorites()
        await { c.ui.value.page == QuizPage.Favorites && c.ui.value.reviewItems.size == 1 }
        c.openQuestion(c.ui.value.reviewItems.single().prompt)
        await { c.ui.value.page == QuizPage.Question && c.ui.value.detailFavorite }
        c.toggleDetailFavorite()
        await { !c.ui.value.detailFavorite }
        c.back()
        await { c.ui.value.page == QuizPage.Favorites }
        c.back()
        await { c.ui.value.page == QuizPage.Course && c.ui.value.course?.favoriteCount == 0 && !c.ui.value.courseLoading }

        // 收藏与进度按账号作用域隔离
        val other = QuizController(app, "owner-b", { true }, {}, source(), storage)
        other.start()
        await { other.ui.value.ready }
        assertEquals(0, other.ui.value.courses.first { it.id == "1001" }.favoriteCount)
        other.close()
        c.close()
    }

    @Test
    fun failedCatalogShowsRetryStateInsteadOfDemoData() {
        var fail = true
        val flaky = object : cn.nynu.campusdemo.feature.quiz.core.QuizQuestionSource {
            override suspend fun manifest(): QuizManifest {
                if (fail) throw java.io.IOException("offline")
                return source().manifest()
            }
            override suspend fun loadCourse(courseId: String): List<QuizQuestion> = source().loadCourse(courseId)
        }
        val c = QuizController(app, "owner-a", { true }, {}, flaky, QuizMemoryStorage())
        c.start()
        await { c.ui.value.ready }
        assertTrue(c.ui.value.libraryError)
        assertFalse(c.ui.value.unavailable)
        assertTrue(c.ui.value.courses.isEmpty())
        fail = false
        c.retryLibrary()
        await { c.ui.value.ready && !c.ui.value.libraryError && c.ui.value.courses.size == 2 }
        assertFalse(c.ui.value.unavailable)
        c.close()
    }

    @Test
    fun missingSourceShowsUnavailableStateInsteadOfDemoData() {
        val c = QuizController(app, "owner-a", { true }, {}, QuizMissingSource, QuizMemoryStorage())
        c.start()
        await { c.ui.value.ready }
        assertTrue(c.ui.value.unavailable)
        assertFalse(c.ui.value.libraryError)
        assertTrue(c.ui.value.courses.isEmpty())
        c.close()
    }

    @Test
    fun exitCallbackOnlyFromLibraryRoot() {
        var exits = 0
        val c = controller(onExit = { exits++ })
        c.start()
        await { c.ui.value.ready }
        c.back()
        assertEquals(1, exits)
        c.openCourse("1001")
        await { c.ui.value.page == QuizPage.Course && !c.ui.value.courseLoading }
        c.back()
        assertEquals(1, exits)
        assertNotNull(c.ui.value.courses)
        c.close()
    }
}
