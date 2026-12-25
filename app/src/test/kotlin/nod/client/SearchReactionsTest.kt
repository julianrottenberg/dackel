package nod.client

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class SearchReactionsTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun openSampleChat(title: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Sample chats (connected)").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Sample chats (connected)").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(title).performClick()
        compose.waitForIdle()
    }

    @Test
    fun searchFindsMessagesAndOpensTheResultInChat() {
        openSampleChat("Ada")
        compose.onNodeWithContentDescription("Search messages").performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("the notes")
        compose.mainClock.advanceTimeBy(400)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Can you write the notes for this week?").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Can you write the notes for this week?").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Can you write the notes for this week?").assertIsDisplayed()
    }

    @Test
    fun searchShowsAnEmptyStateWhenNothingMatches() {
        openSampleChat("Ada")
        compose.onNodeWithContentDescription("Search messages").performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("zzzz-no-match")
        compose.mainClock.advanceTimeBy(400)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("No results").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("No results").assertIsDisplayed()
    }

    @Test
    fun longPressOffersEmojiAndShowsTheChosenReaction() {
        openSampleChat("Ada")
        compose.onNodeWithText("Draft the plan", substring = true).performTouchInput { longClick() }
        compose.waitForIdle()
        // The sheet has only just slid under the finger (ACT-12).
        compose.onNodeWithContentDescription("React with 👍").assertIsNotEnabled()
        compose.passDialogGuard()
        compose.onNodeWithContentDescription("React with 👍").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("React with 👍").assertDoesNotExist()
        compose.onNodeWithText("👍").assertIsDisplayed()
    }
}
