package cn.nynu.campusdemo.feature.library

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * P2-03 图书馆目录 UI 回归：Robolectric + Compose UI Test，真实 CatalogueScreen + 合成检索数据。
 * 不访问学校接口、不续借、不保存真实账号；异步结果通过语义节点轮询等待。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryCatalogueUiTest {
    @get:Rule val compose = createComposeRule()

    private fun page(vararg titles: String, total: Int = titles.size, more: Boolean = false): JSONObject {
        val rows = JSONArray()
        titles.forEachIndexed { index, title ->
            rows.put(JSONObject()
                .put("recordId", "r${index + 1}")
                .put("title", title)
                .put("author", "Synthetic Author")
                .put("publisher", "Synthetic Press")
                .put("publishYear", "2026")
                .put("onShelfCountI", 2)
                .put("duxiuImageUrl", "")) // no remote cover fetch in UI tests; covers op is synthetic
        }
        val data = JSONObject().put("numFound", total).put("searchResult", rows)
        return JSONObject().put("data", data).put("more", more)
    }

    private fun setScreen(fetch: suspend (String, JSONObject) -> JSONObject) {
        compose.setContent {
            MaterialTheme {
                LibraryHarness(fetch)
            }
        }
    }

    @Composable
    private fun LibraryHarness(fetch: suspend (String, JSONObject) -> JSONObject) {
        val scope = rememberCoroutineScope()
        val controller = remember(scope) { CatalogueAccess.Guest.controller(scope, { null }, {}) { op, body -> fetch(op, body) } }
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
            CatalogueScreen(controller)
        }
    }

    private fun search(keyword: String) {
        compose.onNode(hasSetTextAction()).performTextInput(keyword)
        compose.onNodeWithText("检索").performClick()
    }

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun search_showsSyntheticResults_andCount() {
        setScreen { op, _ ->
            if (op == "covers") JSONObject().put("success", true).put("data", JSONObject())
            else page("Synthetic Algorithms")
        }
        search("algorithms")
        waitForText("Synthetic Algorithms")
        compose.onNodeWithText("检索结果").assertIsDisplayed()
        compose.onNodeWithText("共 1 条").assertIsDisplayed()
        compose.onNodeWithText("Synthetic Algorithms").assertIsDisplayed()
    }

    @Test fun emptyResult_showsExplicitEmptyState() {
        setScreen { _, _ -> page(total = 0) }
        search("no-such-book")
        waitForText("未找到相关图书")
        compose.onNodeWithText("未找到相关图书").assertIsDisplayed()
    }

    @Test fun failedSearch_showsRetryableError_andRetrySucceeds() {
        var attempts = 0
        setScreen { _, _ ->
            attempts++
            if (attempts == 1) throw java.io.IOException("synthetic failure") else page("Recovered Book")
        }
        search("retry-book")
        waitForText("检索失败，请重试")
        compose.onNodeWithText("检索失败，请重试").assertIsDisplayed()
        compose.onNodeWithText("检索").performClick()
        waitForText("Recovered Book")
        compose.onNodeWithText("Recovered Book").assertIsDisplayed()
    }

    @Test fun loadMore_requestsSecondPage_andAppendsRows() {
        val first = Array(10) { "First Page Book ${it + 1}" }
        val secondPageRequested = java.util.concurrent.atomic.AtomicBoolean(false)
        setScreen { _, params ->
            when (params.getInt("page")) {
                1 -> page(*first, total = 11)
                else -> {
                    secondPageRequested.set(true)
                    page("Second Page Book", total = 11).also {
                        it.getJSONObject("data").getJSONArray("searchResult").getJSONObject(0).put("recordId", "r11")
                    }
                }
            }
        }
        search("paging")
        waitForText("检索结果")
        compose.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(androidx.compose.ui.test.hasText("First Page Book 10"))
        // Scrolling near the end triggers the existing auto-load-more path with page=2.
        compose.waitUntil(10_000) { secondPageRequested.get() }
        compose.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(androidx.compose.ui.test.hasText("Second Page Book"))
        compose.onNodeWithText("Second Page Book").assertIsDisplayed()
    }
}
