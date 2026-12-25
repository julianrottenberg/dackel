package nod.client

import android.Manifest
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import nod.client.logic.LinkLogic
import nod.client.markdown.safeLinkTarget
import nod.client.ui.LinkHost
import nod.client.ui.MarkdownText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class LinkInteractionTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun showMessage(text: String) {
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    LinkHost { MarkdownText(text = text) }
                }
            }
        }
        compose.waitForIdle()
    }

    /** The words on a link are Nod's. The address is what counts, so it is shown first. */
    @Test
    fun aTapShowsTheAddressAndOnlyOpenLeavesTheApp() {
        showMessage("[Ben](https://example.org/path)")
        compose.onNodeWithText("Ben").performTouchInput { click(Offset(0f, center.y)) }
        compose.waitForIdle()
        compose.onNodeWithText("https://example.org/path").assertIsDisplayed()
        assertNull(shadowOf(compose.activity).nextStartedActivity)
        compose.onNodeWithText("Open").performClick()
        compose.waitForIdle()
        val started = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://example.org/path", started.dataString)
        assertNull(shadowOf(compose.activity).nextStartedActivity)
        compose.onNodeWithText("Open").assertDoesNotExist()
    }

    /** Nod repeats what strangers wrote. Characters that hide or turn letters show up as markers, emoji stay whole. */
    @Test
    fun hiddenCharactersInAnAnswerAreShown() {
        showMessage("Pay to \u202Egro.elpmaxe now \uD83D\uDC4D\uFE0F")
        compose.onNodeWithText("Pay to [U+202E]gro.elpmaxe now \uD83D\uDC4D\uFE0F").assertIsDisplayed()
    }

    @Test
    fun longPressShowsFullUrl() {
        showMessage("[Ben](https://example.org/very/long/path?q=1)")
        compose.onNodeWithText("Ben").performTouchInput { longClick(Offset(0f, center.y)) }
        compose.waitForIdle()
        compose.onNodeWithText("Open this link?").assertIsDisplayed()
        compose.onNodeWithText("https://example.org/very/long/path?q=1").assertIsDisplayed()
        assertNull(shadowOf(compose.activity).nextStartedActivity)
    }

    @Test
    fun theSheetWarnsAboutTheOwnNetworkAndMissingEncryption() {
        showMessage("[Ben](http://192.168.1.1/reboot)")
        compose.onNodeWithText("Ben").performTouchInput { click(Offset(0f, center.y)) }
        compose.waitForIdle()
        compose.onNodeWithText("This link points into your own network").assertIsDisplayed()
        compose.onNodeWithText("This link is not encrypted.").assertIsDisplayed()
    }

    @Test
    fun factsAboutLinks() {
        for (own in listOf("10.0.0.1", "100.64.0.8", "172.20.0.1", "127.0.0.1", "[::1]", "nod.example.ts.net", "localhost")) {
            assertTrue(own, LinkLogic.factsOf("https://$own/x").ownNetwork)
        }
        for (other in listOf("example.org", "100.1.2.3", "172.40.0.1", "8.8.8.8", "ts.net.example.org")) {
            assertFalse(other, LinkLogic.factsOf("https://$other/x").ownNetwork)
        }
        assertNull(safeLinkTarget("https://example.org/" + "a".repeat(3_000)))
    }
}
