package nod.client

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import nod.client.logic.SwipeReplyLogic
import nod.client.ui.SwipeToReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Swiping a message to the right answers it, as "Reply" in its options does. */
@RunWith(RobolectricTestRunner::class)
class SwipeReplyTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theMessageFollowsTheFingerSlowerPastTheThresholdAndNeverTooFar() {
        assertEquals(40f, SwipeReplyLogic.next(0f, 40f, trigger = 64f, most = 96f))
        assertEquals(0f, SwipeReplyLogic.next(10f, -40f, trigger = 64f, most = 96f))
        assertEquals(64f + 35f, SwipeReplyLogic.next(64f, 100f, trigger = 64f, most = 200f), 0.01f)
        assertEquals(96f, SwipeReplyLogic.next(90f, 100f, trigger = 64f, most = 96f))
        assertTrue(SwipeReplyLogic.armed(64f, 64f))
        assertFalse(SwipeReplyLogic.armed(63f, 64f))
        assertEquals(0.5f, SwipeReplyLogic.sign(32f, 64f))
    }

    private fun show(onReply: () -> Unit) {
        compose.setContent {
            SwipeToReply(onReply) { Text("A note from Ada", Modifier.fillMaxWidth()) }
        }
    }

    @Test
    fun aLongSwipeRepliesAndAShortOneDoesNot() {
        var replies = 0
        show { replies++ }
        compose.onNodeWithText("A note from Ada").performTouchInput { swipeRight(startX = centerX - 40f, endX = centerX - 30f) }
        compose.waitForIdle()
        assertEquals(0, replies)
        compose.onNodeWithText("A note from Ada").performTouchInput { swipeRight(startX = left + 10f, endX = right - 10f) }
        compose.waitForIdle()
        assertEquals(1, replies)
    }

    @Test
    fun talkBackOffersReply() {
        var replies = 0
        show { replies++ }
        val offersReply = SemanticsMatcher("offers Reply") { node ->
            SemanticsActions.CustomActions in node.config && node.config[SemanticsActions.CustomActions].any { it.label == "Reply" }
        }
        val node = compose.onNode(offersReply).fetchSemanticsNode()
        val reply = node.config[SemanticsActions.CustomActions].first { it.label == "Reply" }
        compose.runOnIdle { reply.action() }
        assertEquals(1, replies)
    }
}
