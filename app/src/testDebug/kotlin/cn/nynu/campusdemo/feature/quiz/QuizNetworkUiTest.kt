package cn.nynu.campusdemo.feature.quiz

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import cn.nynu.campusdemo.feature.quiz.core.QuizCourseInfo
import cn.nynu.campusdemo.feature.quiz.core.QuizCoursePack
import cn.nynu.campusdemo.feature.quiz.core.QuizManifest
import cn.nynu.campusdemo.feature.quiz.core.QuizMemoryStorage
import cn.nynu.campusdemo.feature.quiz.core.QuizOption
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestion
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestionSource
import cn.nynu.campusdemo.feature.quiz.core.QuizType as CoreType
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 目录/题包加载失败与下载中的页面状态：保留原界面组件，补重试入口。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuizNetworkUiTest {
    @get:Rule val compose = createComposeRule()

    private class UiSource : QuizQuestionSource {
        @Volatile var failCatalog = false
        @Volatile var failBook = false
        @Volatile var gate: CountDownLatch? = null
        val info = QuizCourseInfo(
            "1001", "思想道德与法治", "思修", 1,
            mapOf(CoreType.Single to 2, CoreType.Multiple to 0, CoreType.Judgment to 0, CoreType.Fill to 0),
            packSha256 = "a".repeat(64), bytes = 128,
        )
        val manifest = QuizManifest("v1", listOf(info))
        val questions = listOf("A-1", "A-2").map { id ->
            QuizQuestion(
                "1001", id, CoreType.Single, "第一章", 1, "题干$id",
                listOf(QuizOption("A", "甲"), QuizOption("B", "乙")),
                setOf("A"), emptyList(), "A", "", "",
            )
        }
        override suspend fun manifest(): QuizManifest {
            if (failCatalog) throw IOException("offline")
            return manifest
        }
        override suspend fun loadCourse(courseId: String): List<QuizQuestion> = questions
        override suspend fun loadCourseVersion(courseId: String, packSha256: String): QuizCoursePack? {
            gate?.await(10, TimeUnit.SECONDS)
            if (failBook) throw IOException("book failed")
            return QuizCoursePack(info, questions)
        }
    }

    private fun startController(source: UiSource): QuizController {
        val app = RuntimeEnvironment.getApplication() as Application
        val controller = QuizController(app, "ui-net", { true }, {}, source, QuizMemoryStorage())
        controller.start()
        compose.setContent {
            val state by controller.ui.collectAsState()
            MaterialTheme { QuizPageHost(controller, state) }
        }
        return controller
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

    @Test
    fun catalogFailureShowsRetryCardAndRecoversOnRetry() {
        val source = UiSource().apply { failCatalog = true }
        val controller = startController(source)
        waitFor("题库目录加载失败")
        waitFor("重试")
        source.failCatalog = false
        compose.onNodeWithText("重试").performClick()
        waitFor("思政课程题库")
        waitFor("思想道德与法治")
        assertTrue(controller.ui.value.ready && !controller.ui.value.libraryError)
        controller.close()
    }

    @Test
    fun courseDownloadShowsLoadingThenOverviewAndFailureShowsRetry() {
        val source = UiSource().apply { gate = CountDownLatch(1) }
        val controller = startController(source)
        waitFor("思政课程题库")
        compose.onNodeWithText("思想道德与法治").performClick()
        waitFor("正在下载题库…")
        source.gate?.countDown()
        waitFor("开始练习")
        assertTrue(controller.ui.value.page == QuizPage.Course && !controller.ui.value.courseLoading)
        controller.close()
    }

    @Test
    fun courseDownloadFailureShowsRetryCardAndRecovers() {
        val source = UiSource()
        val controller = startController(source)
        waitFor("思政课程题库")
        source.failBook = true
        compose.onNodeWithText("思想道德与法治").performClick()
        waitFor("题库下载失败")
        waitFor("重试")
        assertTrue(controller.ui.value.courseError)
        source.failBook = false
        compose.onNodeWithText("重试").performClick()
        waitFor("开始练习")
        assertTrue(!controller.ui.value.courseError && !controller.ui.value.courseLoading)
        controller.close()
    }
}
