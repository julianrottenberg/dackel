package nod.client

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
class BackNavigationTest {
    // Android grants it at the install, Robolectric does not.
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun openSampleChats() {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Sample chats (connected)").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Sample chats (connected)").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Ada").assertIsDisplayed()
    }

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun backFromChatReturnsToChatsAndKeepsAppOpen() {
        openSampleChats()
        compose.onNodeWithText("Ada").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Chats").assertIsDisplayed()

        pressBack()

        assertFalse(compose.activity.isFinishing)
        compose.onNodeWithText("Helpers").assertIsDisplayed()
    }

    @Test
    fun backFromSettingsReturnsToChatsAndKeepsAppOpen() {
        openSampleChats()
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Agents").assertIsDisplayed()

        pressBack()

        assertFalse(compose.activity.isFinishing)
        compose.onNodeWithText("Ada").assertIsDisplayed()
    }

    @Test
    fun backFromASettingsPageReturnsToSettingsFirst() {
        openSampleChats()
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Connected").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Nod server").assertIsDisplayed()

        pressBack()

        compose.onNodeWithText("Agents").assertIsDisplayed()
        assertFalse(compose.activity.isFinishing)
    }

    /** Turning the phone keeps the page. It used to start over at the chats. */
    @Test
    fun aNewActivityKeepsThePageAndTheContent() {
        openSampleChats()
        compose.onNodeWithText("Ada").performClick()
        compose.waitForIdle()

        compose.activityRule.scenario.recreate()
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Chats").assertIsDisplayed()
        compose.onNodeWithContentDescription("Message Ada").assertIsDisplayed()
    }

    @Test
    fun backFromChatsLeavesTheApp() {
        openSampleChats()

        pressBack()

        assertTrue(compose.activity.isFinishing)
    }
}
