package cn.nynu.campusdemo.feature.quiz

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import cn.nynu.campusdemo.feature.quiz.core.QuizCourseInfo
import cn.nynu.campusdemo.feature.quiz.core.QuizManifest
import cn.nynu.campusdemo.feature.quiz.core.QuizMemorySource
import cn.nynu.campusdemo.feature.quiz.core.QuizMemoryStorage
import cn.nynu.campusdemo.feature.quiz.core.QuizOption
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestion
import cn.nynu.campusdemo.feature.quiz.core.QuizType as CoreType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 正式页面 UI 回归：合成题包驱动真实 QuizCourseLibrary / QuizCourseOverview / QuizSessionScreen。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuizServiceUiTest {
    @get:Rule val compose = createComposeRule()

    private fun q(
        course: String, id: String, type: CoreType, stem: String, answer: String,
        options: List<QuizOption> = listOf(QuizOption("A", "甲"), QuizOption("B", "乙"), QuizOption("C", "丙"), QuizOption("D", "丁")),
        explanation: String = "",
    ) = QuizQuestion(course, id, type, "第一章", 1, stem, options, answer.map { it.toString() }.toSet(),
        emptyList(), answer, explanation, "")

    private fun source(): QuizMemorySource {
        val judgment = listOf(QuizOption("A", "正确"), QuizOption("B", "错误"))
        return QuizMemorySource(
            QuizManifest("ui-test", listOf(
                QuizCourseInfo("1001", "思想道德与法治", "思修", 1,
                    mapOf(CoreType.Single to 2, CoreType.Multiple to 1, CoreType.Judgment to 1, CoreType.Fill to 0)),
                QuizCourseInfo("1002", "中国近现代史纲要", "近代史", 2,
                    mapOf(CoreType.Single to 1, CoreType.Multiple to 0, CoreType.Judgment to 1, CoreType.Fill to 0)),
            )),
            mapOf(
                "1001" to listOf(
                    q("1001", "A-1", CoreType.Single, "中国特色社会主义进入新时代", "B", explanation = "解析一"),
                    q("1001", "A-2", CoreType.Single, "新时代的青年要担当民族复兴大任", "A"),
                    q("1001", "A-3", CoreType.Multiple, "下列属于总体布局的有", "AB"),
                    q("1001", "A-4", CoreType.Judgment, "新时代是我国发展新的历史方位", "A", judgment),
                ),
                "1002" to listOf(
                    q("1002", "B-1", CoreType.Single, "中国特色社会主义最本质的特征", "A"),
                    q("1002", "B-2", CoreType.Judgment, "新时代坚持党的领导", "A", judgment),
                ),
            ),
        )
    }

    private fun setUp(block: (QuizController) -> Unit) {
        val app = RuntimeEnvironment.getApplication() as Application
        val controller = QuizController(app, "ui-owner", { true }, {}, source(), QuizMemoryStorage())
        controller.start()
        compose.setContent {
            val state by controller.ui.collectAsState()
            MaterialTheme { QuizReadyPage(controller, state) }
        }
        waitFor("思政课程题库")
        block(controller)
        controller.close()
    }

    private fun waitFor(text: String, timeout: Long = 12_000) {
        val deadline = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            compose.waitForIdle()
            if (compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(5)
        }
        throw AssertionError("text not found: " + text)
    }


    private fun awaitState(timeout: Long = 8000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(5)
        }
        throw AssertionError("state condition not met")
    }

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        compose.waitForIdle()
    }

    @Test
    fun fillInputSurvivesOlderStorageAcknowledgements() {
        val prompt = QuizPrompt("fill", QuizType.Fill, "测试", "请填空")
        val view = QuizSessionView(
            QuizMode.Sequence, prompt, 0, 1, emptySet(), emptySet(), emptyList(), false, false, null,
            pageAt = { error("only one page") },
        )
        val saved = androidx.compose.runtime.mutableStateOf(view)
        var latest = ""
        compose.setContent {
            MaterialTheme {
                QuizSessionScreen(saved.value, {}, {}, { _, text -> latest = text }, {}, {}, {}, {})
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput("1234")
        compose.onNode(hasSetTextAction()).performTextInput("5678")
        assertEquals("12345678", latest)
        compose.runOnIdle { saved.value = view.copy(blanks = listOf("1234"), canConfirmAnswer = true) }
        compose.onNodeWithText("12345678").assertExists()
        compose.onNodeWithText("确认答案").assertIsNotEnabled()
        compose.runOnIdle { saved.value = view.copy(blanks = listOf(latest), canConfirmAnswer = true) }
        compose.onNodeWithText("确认答案").assertIsEnabled()
    }

    @Test
    fun libraryAndCourseOverviewShowCountsAndEntries() {
        setUp { controller ->
            compose.onNodeWithText("2 门课程  ·  6 题").assertExists()
            compose.onNodeWithText("思想道德与法治").performClick()
            waitFor("开始练习")
            compose.onNodeWithText("已练 0 / 4 题").assertExists()
            compose.onNodeWithText("顺序刷题").assertExists()
            scrollTo("模拟考试")
            compose.onNodeWithText("随机刷题").assertExists()
            compose.onNodeWithText("模拟考试").assertExists()
            scrollTo("收藏题")
            compose.onNodeWithText("错题本").assertExists()
            compose.onNodeWithText("收藏题").assertExists()
            assertTrue(controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading)
        }
    }

    @Test
    fun practiceLocksAnswerAndShowsFeedbackOnSingleChoice() {
        setUp { controller ->
            compose.onNodeWithText("思想道德与法治").performClick()
            awaitState { controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading }
            waitFor("顺序刷题")
            compose.onNodeWithText("顺序刷题").performClick()
            awaitState { controller.ui.value.page == QuizPage.Session && controller.ui.value.session != null }
            waitFor("第 1 / 4 题")
            val header = compose.onNodeWithText("答题卡").fetchSemanticsNode().boundsInRoot
            val pager = compose.onNodeWithTag("quiz-pager").fetchSemanticsNode().boundsInRoot
            compose.onNodeWithText("甲").performClick()
            awaitState { controller.ui.value.session?.feedback?.correct == false }
            compose.onNodeWithText("确认答案").assertDoesNotExist()
            compose.onNodeWithText("回答错误").assertExists()
            compose.onNodeWithText("解析一").performScrollTo()
            compose.onNodeWithText("B. 乙").assertExists()
            compose.onNodeWithText("解析一").assertExists()
            compose.onNodeWithText("上一题").assertDoesNotExist()
            compose.onNodeWithText("下一题").assertDoesNotExist()
            assertTrue(controller.ui.value.session?.feedback?.correct == false)

            compose.onNodeWithTag("quiz-pager").performTouchInput { swipeLeft() }
            awaitState { controller.ui.value.session?.position == 1 }
            waitFor("第 2 / 4 题")
            assertEquals(header, compose.onNodeWithText("答题卡").fetchSemanticsNode().boundsInRoot)
            assertEquals(pager, compose.onNodeWithTag("quiz-pager").fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithText("回答错误").assertDoesNotExist()
            compose.onNodeWithText("乙").performClick()
            awaitState { controller.ui.value.session?.feedback?.correct == false }
            compose.onNodeWithTag("quiz-pager").performTouchInput { swipeRight() }
            awaitState { controller.ui.value.session?.position == 0 }
            waitFor("回答错误")
            assertEquals(header, compose.onNodeWithText("答题卡").fetchSemanticsNode().boundsInRoot)
            assertEquals(pager, compose.onNodeWithTag("quiz-pager").fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithText("B. 乙").assertExists()
            compose.onNodeWithTag("quiz-pager").performTouchInput { swipeRight() }
            assertTrue(controller.ui.value.session?.position == 0)
        }
    }

    @Test
    fun wrongBookCanRemoveAnItem() {
        setUp { controller ->
            compose.onNodeWithText("思想道德与法治").performClick()
            awaitState { controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading }
            compose.onNodeWithText("顺序刷题").performClick()
            awaitState { controller.ui.value.session != null }
            compose.onNodeWithText("甲").performClick()
            awaitState { controller.ui.value.session?.feedback?.correct == false }
            controller.back()
            awaitState { controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading }
            scrollTo("错题本")
            compose.onNodeWithText("错题本").performClick()
            waitFor("共 1 道题")
            compose.onNodeWithText("移出").performClick()
            waitFor("移出错题本？")
            compose.onNodeWithText("确认移出").performClick()
            waitFor("暂无错题本")
        }
    }

    @Test
    fun examCountValidationHidesAnswersAndSubmitsFromDialog() {
        setUp { controller ->
            compose.onNodeWithText("思想道德与法治").performClick()
            awaitState { controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading }
            waitFor("顺序刷题")
            scrollTo("模拟考试")
            compose.onNodeWithText("模拟考试").performClick()
            awaitState { controller.ui.value.page == QuizPage.ExamSetup }
            waitFor("试卷题量")
            compose.onNodeWithText("当前可抽取 4 题").assertExists()
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNode(hasSetTextAction()).performTextInput("9")
            compose.onNodeWithText("开始考试").assertIsNotEnabled()
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNode(hasSetTextAction()).performTextInput("2")
            compose.onNodeWithText("开始考试").assertIsEnabled().performClick()
            awaitState { controller.ui.value.page == QuizPage.Session && controller.ui.value.session?.mode == QuizMode.Exam }
            waitFor("第 1 / 2 题")
            assertTrue(compose.onAllNodesWithText("参考答案").fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodesWithText("回答正确").fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodesWithText("回答错误").fetchSemanticsNodes().isEmpty())
            compose.onNodeWithTag("quiz-pager").performTouchInput { swipeLeft() }
            awaitState { controller.ui.value.session?.position == 1 }
            waitFor("第 2 / 2 题")
            compose.onNodeWithTag("quiz-pager").performTouchInput { swipeLeft() }
            compose.onNodeWithText("确认交卷？").assertDoesNotExist()
            compose.onNodeWithText("交卷").performClick()
            waitFor("确认交卷？")
            compose.onNodeWithText("确认交卷").performClick()
            awaitState { controller.ui.value.page == QuizPage.Results && controller.ui.value.result != null }
            waitFor("考试成绩")
            compose.onNodeWithText("共 2 题").assertExists()
            scrollTo("未答")
            compose.onNodeWithText("未答").assertExists()
            assertTrue(controller.ui.value.result?.unanswered == 2)
        }
    }

    @Test
    fun searchShowsCountsAndEmptyState() {
        setUp { controller ->
            compose.onNodeWithText("思想道德与法治").performClick()
            awaitState { controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading }
            waitFor("搜索题干或选项")
            compose.onNodeWithText("搜索题干或选项").performClick()
            awaitState { controller.ui.value.page == QuizPage.Search }
            compose.onNode(hasSetTextAction()).performTextInput("新时代")
            awaitState { !controller.ui.value.searching && controller.ui.value.searchTotal == 3 }
            waitFor("找到 3 道题")
            compose.onNodeWithText("没有匹配的题目").assertDoesNotExist()
            scrollTo("答案  B. 乙")
            waitFor("答案  B. 乙")
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNode(hasSetTextAction()).performTextInput("甲")
            awaitState { !controller.ui.value.searching && controller.ui.value.searchTotal == 3 }
            waitFor("匹配选项  A. 甲")
            scrollTo("答案  B. 乙")
            waitFor("答案  B. 乙")
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNode(hasSetTextAction()).performTextInput("不存在的关键词")
            awaitState { !controller.ui.value.searching && controller.ui.value.searchTotal == 0 }
            waitFor("没有匹配的题目")
        }
    }

    @Test
    fun searchUsesCurrentTypeSettingsIncludingAnExistingQuery() {
        setUp { controller ->
            controller.openCourse("1001")
            awaitState { controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading }
            controller.openSearch()
            controller.onQuery("甲")
            awaitState { !controller.ui.value.searching && controller.ui.value.searchTotal == 3 }
            controller.back()
            awaitState { controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading }
            controller.openSettings()
            controller.toggleDraft(QuizType.Multiple)
            controller.toggleDraft(QuizType.Judgment)
            controller.applySettings()
            awaitState { controller.ui.value.page == QuizPage.Course && controller.ui.value.filters == setOf(QuizType.Single) && !controller.ui.value.courseLoading }
            controller.openSearch()
            awaitState { !controller.ui.value.searching && controller.ui.value.searchTotal == 2 }
            waitFor("单选题")
            compose.onNode(hasContentDescription("题型设置，单选题")).assertExists()
            waitFor("找到 2 道题")
            assertTrue(controller.ui.value.searchMatches.all { it.prompt.type == QuizType.Single })
            compose.onNode(hasContentDescription("题型设置，单选题")).performClick()
            waitFor("保存设置")
            compose.onNodeWithText("多选题").performClick()
            compose.onNodeWithText("保存设置").performClick()
            awaitState { controller.ui.value.page == QuizPage.Search && !controller.ui.value.searching &&
                controller.ui.value.searchTotal == 3 }
            assertEquals("甲", controller.ui.value.searchQuery)
        }
    }
}
