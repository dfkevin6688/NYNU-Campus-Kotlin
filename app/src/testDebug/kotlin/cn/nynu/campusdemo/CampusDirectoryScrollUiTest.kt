package cn.nynu.campusdemo

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import cn.nynu.campusdemo.feature.academic.Academic
import cn.nynu.campusdemo.feature.home.CampusDirectoryPage
import cn.nynu.campusdemo.feature.home.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CampusDirectoryScrollUiTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var viewport: ScrollState
    private var opened: String? by mutableStateOf(null)

    @Composable
    private fun Harness() {
        // Same scope as CampusShell: state lives above the internal-page/other-tab branch.
        val scroll = rememberScrollState()
        SideEffect { viewport = scroll }
        MaterialTheme {
            Box(Modifier.fillMaxSize()) {
                if (opened == null) CampusDirectoryPage(
                    academic = { opened = it.name }, service = { opened = it.name },
                    learning = {}, openMap = {}, scrollState = scroll,
                ) else Button(onClick = { opened = null }) { Text("回到校园") }
            }
        }
    }

    private fun navigateAndReturn(label: String, route: String) {
        compose.onNodeWithText(label).performScrollTo()
        var before = 0
        compose.runOnIdle { before = viewport.value; assertTrue("test must scroll", before > 0) }
        compose.onNodeWithText(label).performClick()
        compose.runOnIdle { assertEquals(route, opened) }
        compose.onNodeWithText("回到校园").performClick()
        compose.runOnIdle { assertEquals("return must not clamp or reset viewport", before, viewport.value) }
    }

    @Test fun academicDetailAndAgendaTabReturnKeepExactScroll() {
        compose.setContent { Harness() }
        navigateAndReturn(Academic.Trace.title, Academic.Trace.name)
        navigateAndReturn(Tile.Agenda.label, Tile.Agenda.name)
    }

    @Test fun restoredDirectoryDoesNotClampToDeferredHeader() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Harness() }
        compose.onNodeWithText(Academic.Trace.title).performScrollTo()
        var before = 0
        compose.runOnIdle { before = viewport.value; assertTrue(before > 0) }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(before, viewport.value) }
    }
}
