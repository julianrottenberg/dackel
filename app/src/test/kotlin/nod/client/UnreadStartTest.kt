package nod.client

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import nod.client.model.AppState
import nod.client.model.ChatMessage
import nod.client.model.MessagePage
import nod.client.model.ModelParser
import nod.client.net.DownloadResult
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.NodApiClient
import nod.client.net.StreamResult
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.Samples
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A chat with unread answers opens at the beginning of the first one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class UnreadStartTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    private fun message(number: Int, role: String = "assistant", paragraphs: Int = 8) = JSONObject()
        .put("id", "m$number")
        .put("role", role)
        .put("createdAt", "2026-12-25T08:%02d:00.000Z".format(number))
        .put("text", (1..paragraphs).joinToString("\n\n") { "Answer $number, paragraph $it. ".repeat(4).trim() })

    private fun state(vararg messages: JSONObject, earlier: Boolean = false): AppState = ModelParser.parseState(
        JSONObject().put("threadId", "t1").put("messages", JSONArray(messages.toList())).put("hasEarlierMessages", earlier),
    )

    /** The owner has read the first answer in Nod's chat and is on the chat list. */
    private fun startRead() {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            Samples.chats(controller)
            controller.open(Route.Chats)
            controller.show(state(message(1)), null, null, emptySet())
        }
        compose.waitForIdle()
        compose.runOnUiThread { controller.markSeen(null) }
        assertFalse(controller.hasNews(null))
    }

    private fun arrive(vararg messages: JSONObject) {
        compose.runOnUiThread { controller.show(state(*messages), null, null, emptySet()) }
        compose.waitForIdle()
    }

    private fun openChat() {
        compose.runOnUiThread { controller.open(Route.Chat(null)) }
        compose.waitForIdle()
    }

    private fun showsTop(number: Int) {
        compose.onNodeWithText("New from here").assertIsDisplayed()
        compose.onNodeWithText("Answer $number, paragraph 1.", substring = true).assertIsDisplayed()
    }

    @Test
    fun severalUnreadAnswersStartAtTheFirst() {
        startRead()
        arrive(message(1), message(2), message(3), message(4))
        assertTrue(controller.hasNews(null))
        openChat()
        showsTop(2)
        assertTrue("the last one was not on the screen yet", controller.hasNews(null))
        repeat(12) { compose.onNode(hasScrollAction()).performTouchInput { swipeUp() } }
        compose.waitForIdle()
        assertFalse(controller.hasNews(null))
    }

    @Test
    fun oneLongAnswerStartsAtItsBeginning() {
        startRead()
        arrive(message(1), message(2, paragraphs = 20))
        openChat()
        showsTop(2)
        assertTrue(controller.hasNews(null))
    }

    @Test
    fun aShortUnreadAnswerIsReadAtOnce() {
        startRead()
        arrive(message(1), message(2, paragraphs = 1))
        openChat()
        showsTop(2)
        assertFalse(controller.hasNews(null))
    }

    @Test
    fun whereReadingStoppedTheNextVisitGoesOn() {
        startRead()
        arrive(message(1), message(2, paragraphs = 1), message(3, paragraphs = 1), message(4, paragraphs = 20))
        openChat()
        showsTop(2)
        compose.onNode(hasScrollAction()).performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f, durationMillis = 900) }
        compose.waitForIdle()
        assertTrue(controller.hasNews(null))
        compose.runOnUiThread { controller.open(Route.Chats) }
        compose.waitForIdle()
        openChat()
        showsTop(4)
    }

    @Test
    fun comingBackToTheAppWithTheChatOpenStartsThereToo() {
        startRead()
        openChat()
        compose.onNodeWithText("New from here").assertDoesNotExist()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        arrive(message(1), message(2), message(3))
        showsTop(2)
        assertTrue(controller.hasNews(null))
    }

    @Test
    fun anAnswerThatComesWhileTheChatIsOpenChangesNothing() {
        startRead()
        openChat()
        arrive(message(1), message(2, paragraphs = 1))
        compose.onNodeWithText("New from here").assertDoesNotExist()
        assertFalse(controller.hasNews(null))
    }

    @Test
    fun turningThePhoneKeepsThePlace() {
        startRead()
        arrive(message(1), message(2), message(3), message(4))
        openChat()
        repeat(3) { compose.onNode(hasScrollAction()).performTouchInput { swipeUp(durationMillis = 600) } }
        compose.waitForIdle()
        val place = checkNotNull(controller.unread.place)
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        assertEquals(place, controller.unread.place)
        assertTrue(place.placed)
    }

    @Test
    fun switchedOffTheChatOpensAtItsEnd() {
        startRead()
        compose.runOnUiThread { controller.setHome { it.copy(unreadFirst = false) } }
        arrive(message(1), message(2), message(3))
        openChat()
        compose.onNodeWithText("New from here").assertDoesNotExist()
        compose.onNodeWithText("Answer 3, paragraph 8.", substring = true).assertIsDisplayed()
        assertFalse(controller.hasNews(null))
    }

    @Test
    fun theOwnersOwnScrollWins() {
        startRead()
        openChat()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        compose.onNode(hasScrollAction()).performTouchInput { swipeDown() }
        compose.waitForIdle()
        arrive(message(1), message(2), message(3))
        assertNull(controller.unread.place)
    }

    @Test
    fun aHelpersPageThatIsBehindIsWaitedFor() {
        compose.waitForSettings(controller)
        fun bots(at: String) = ModelParser.parseState(
            JSONObject().put("threadId", "t1").put("messages", JSONArray())
                .put("bots", JSONArray(listOf(JSONObject().put("id", "ada").put("name", "Ada").put("latestReply", JSONObject().put("at", at).put("text", "Hi."))))),
        )
        fun page(vararg all: JSONObject): MessagePage = MessagePage(all.map<JSONObject, ChatMessage> { ModelParser.parseMessage(it) }, hasMore = false)
        compose.runOnUiThread {
            Samples.chats(controller)
            controller.sampleMode = false
            controller.show(bots("2026-12-25T08:01:00.000Z"), "ada", page(message(1)), emptySet())
            controller.markSeen("ada")
            controller.show(bots("2026-12-25T08:03:00.000Z"), null, null, emptySet())
            controller.unread.arrived("ada")
            assertTrue("the page still ends at the first answer", controller.unread.holds("bot:ada"))
            assertNull(controller.unread.place)
            controller.show(bots("2026-12-25T08:03:00.000Z"), "ada", page(message(1), message(2), message(3)), emptySet())
        }
        assertEquals("m2", controller.unread.place?.messageId)
        assertNotNull(controller.unread.goesTo("bot:ada"))
    }

    /** Nod's chat with only its newest answer here, and [answer] for whoever asks for older ones. */
    private fun olderAskedFor(answer: (Int) -> HttpResponse): MutableList<String> {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        startRead()
        compose.runOnUiThread {
            controller.testApi = NodApiClient(
                object : HttpTransport {
                    override fun execute(request: HttpRequest): HttpResponse {
                        if (!request.path.startsWith("/api/messages?")) return HttpResponse(404, emptyMap(), """{"error":"Not here"}""")
                        asked += request.path
                        return answer(asked.size)
                    }

                    override fun stream(request: HttpRequest, onLine: (String) -> Unit) = StreamResult(404, "")
                    override fun download(request: HttpRequest, onHeaders: (Int, Map<String, String>) -> Unit, onBytes: (ByteArray, Int) -> Unit) =
                        DownloadResult(404, "")
                },
                "test-token",
            )
            controller.sampleMode = false
            controller.pages = emptyMap()
            controller.show(state(message(4), earlier = true), null, null, emptySet())
            controller.unread.arrived(null)
        }
        compose.waitUntil(10_000) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            controller.unread.place != null
        }
        return asked
    }

    @Test
    fun olderPagesAreFetchedUntilTheFirstUnreadIsHere() {
        val asked = olderAskedFor { count ->
            val all = if (count == 1) listOf(message(3)) else listOf(message(1), message(2))
            HttpResponse(200, emptyMap(), JSONObject().put("messages", JSONArray(all)).put("hasMore", count == 1).toString())
        }
        assertEquals("m2", controller.unread.place?.messageId)
        assertEquals(2, asked.size)
    }

    @Test
    fun aFailureEndsTheSearchWithoutAWord() {
        val asked = olderAskedFor { HttpResponse(500, emptyMap(), """{"error":"Broken"}""") }
        assertEquals("m4", controller.unread.place?.messageId)
        assertEquals(1, asked.size)
        assertNull(controller.notice)
        compose.onNodeWithText("Broken", substring = true).assertDoesNotExist()
    }

    @Test
    fun aChatOpenedAtAQuestionIsNotHiddenAfterComingBack() {
        startRead()
        arrive(message(1), message(2), message(3))
        compose.runOnUiThread { controller.open(Route.Chat(null, askId = "m3")) }
        compose.waitForIdle()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        arrive(message(1), message(2), message(3), message(4))
        assertNull("nothing left to go to, so the list is drawn", controller.unread.goesTo("main"))
        assertFalse(controller.unread.holds("main"))
    }

    @Test
    fun withoutAnAnswerFromNodWhatIsHereCountsAndTheSearchGoesOnLater() {
        startRead()
        compose.runOnUiThread {
            controller.unread.left()
            controller.unread.arrived(null)
            assertTrue(controller.unread.holds("main"))
            controller.unread.refreshFailed()
            assertFalse("read what is here", controller.unread.holds("main"))
            controller.show(state(message(1), message(2), message(3)), null, null, emptySet())
        }
        assertEquals("m2", controller.unread.place?.messageId)
    }

    @Test
    fun withoutAnAnswerFromNodUnreadOnesThatAreHereAreStillFound() {
        startRead()
        arrive(message(1), message(2), message(3))
        compose.runOnUiThread {
            controller.unread.left()
            controller.unread.arrived(null)
            assertNull(controller.unread.place)
            controller.unread.refreshFailed()
        }
        assertEquals("m2", controller.unread.place?.messageId)
    }

    @Test
    fun screenshotsThatAreFoldedTogetherLeadToTheRowTheyAreIn() {
        fun picture(number: Int) = message(number, paragraphs = 0).put("turnId", "t").put("text", "").put(
            "attachments",
            JSONArray(listOf(JSONObject().put("id", "p$number").put("name", "p$number.png").put("mimeType", "image/png").put("size", 9)
                .put("url", "/api/artifacts/p$number").put("source", "browser_screenshot"))),
        )
        startRead()
        arrive(message(1), picture(2))
        compose.runOnUiThread { controller.markSeen(null) }
        arrive(message(1), picture(2), picture(3))
        compose.runOnUiThread { controller.unread.arrived(null) }
        assertEquals("m2", controller.unread.place?.messageId)
    }
}
