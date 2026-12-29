package cn.nynu.campusdemo.feature.timetable

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TimetableActionsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlySyncIsDisabledWhileBusy() {
        compose.setContent {
            MaterialTheme { TimetableActions("12:00", true, {}, {}, {}, {}) }
        }
        compose.onNodeWithText("同步课表").assertIsNotEnabled()
        for (label in listOf("考试课", "课表设置", "学期信息")) {
            compose.onNodeWithText(label).assertIsEnabled()
        }
    }

    @Test fun eachRowInvokesItsOwnActionExactlyOnce() {
        val actions = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                TimetableActions("12:00", false, { actions.add("exams") }, { actions.add("settings") },
                    { actions.add("term") }, { actions.add("sync") })
            }
        }
        for (label in listOf("考试课", "课表设置", "学期信息", "同步课表")) {
            compose.onNodeWithText(label).assertIsEnabled().performClick()
        }
        compose.runOnIdle { assertEquals(listOf("exams", "settings", "term", "sync"), actions) }
    }
}
