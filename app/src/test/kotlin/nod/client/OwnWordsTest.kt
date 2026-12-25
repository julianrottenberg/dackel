package nod.client

import android.Manifest
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import nod.client.data.AppSettings
import nod.client.data.ReadingSpeed
import nod.client.data.SettingsCodec
import nod.client.logic.ChatLogic
import nod.client.logic.OutgoingMessage
import nod.client.logic.QuestionAnswer
import nod.client.model.Approval
import nod.client.model.Artifact
import nod.client.model.ChatMessage
import nod.client.model.ModelParser
import nod.client.model.WorkParser
import nod.client.net.ApiException
import nod.client.notify.QuietPrefsStore
import nod.client.ui.NodController
import nod.client.ui.ReplyTarget
import nod.client.ui.Route
import nod.client.ui.SettingsPage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** What the owner's words set off in Nod, and what the app asks before it sends them (ACT-8). */
@RunWith(RobolectricTestRunner::class)
class OwnWordsTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private fun word(id: Int) = compose.activity.getString(id)

    @Before
    fun start() {
        compose.waitForSettings(controller)
        nod.on("GET /api/state", """{"threadId":"t1","configuration":{"llmReady":true},"turns":[],"bots":[],"messages":[]}""")
        nod.on("POST /api/messages", """{"ok":true}""")
        act {
            testApi = nod.api
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
            appState = ModelParser.parseState(JSONObject("""{"threadId":"t1"}"""))
            open(Route.Chat(null))
        }
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    private fun said(id: Int) =
        compose.waitFor { compose.onAllNodes(androidx.compose.ui.test.hasText(word(id))).fetchSemanticsNodes().isNotEmpty() }

    private fun message(json: String): ChatMessage = ModelParser.parseMessage(JSONObject(json))

    @Test
    fun clearIsToldTheWayNodDoesIt() {
        for (same in listOf("/clear", " /CLEAR\n", "\uFEFF/clear\u00A0")) assertTrue(same, ChatLogic.isClear(same))
        for (other in listOf("clear", "/clear all", "/clean", "", "\u001C/clear")) assertFalse(other, ChatLogic.isClear(other))
    }

    @Test
    fun clearWaitsForAYesAndNeverSitsInTheOutbox() {
        act {
            type(null, "/clear")
            send(null)
        }
        compose.onNodeWithText(word(R.string.clear_chat_title)).assertExists()
        assertTrue(controller.outbox.isEmpty())
        assertTrue(nod.sent("POST /api/messages").isEmpty())
        // The second tap of a double tap lands on the question that just opened (ACT-12).
        compose.onNodeWithText(word(R.string.clear_chat_action)).assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertTrue(nod.sent("POST /api/messages").isEmpty())
        compose.passDialogGuard()
        compose.onNodeWithText(word(R.string.clear_chat_action)).performClick()
        compose.waitFor { nod.sent("POST /api/messages").isNotEmpty() }
        val sent = nod.sent("POST /api/messages").single()
        assertEquals("/clear", sent.getString("text"))
        assertEquals("t1", sent.getString("threadId"))
        assertTrue(controller.outbox.isEmpty())
        assertEquals("", controller.inputs["main"].orEmpty())
    }

    @Test
    fun aClearWhoseAnswerGotLostKeepsItsNumberAndDropsTheReplyOnlyAfterAYes() {
        nod.on("POST /api/messages", """{"error":"down"}""", 502)
        act {
            replies["main"] = ReplyTarget("m1", "Shall I?")
            clearChat()
        }
        compose.waitFor { controller.inputs["main"] == "/clear" }
        assertEquals("m1", controller.replies["main"]?.messageId)
        nod.on("POST /api/messages", "{}")
        act { clearChat() }
        compose.waitFor { controller.replies["main"] == null }
        val sent = nod.sent("POST /api/messages").map { it.getString("clientMessageId") }
        assertEquals(2, sent.size)
        assertEquals(sent[0], sent[1])
    }

    @Test
    fun clearInAHelpersChatGoesNowhere() {
        act {
            type("bot-ada", "/clear")
            send("bot-ada")
        }
        assertFalse(controller.clearAsked)
        assertTrue(controller.outbox.isEmpty())
        act { replyToHelper(message("""{"id":"q1","role":"assistant","text":"What?"}"""), "/clear", "bot-ada") }
        said(R.string.clear_only_nod)
        assertTrue(nod.sent("POST /api/messages").isEmpty())
    }

    @Test
    fun theQuestionBeforeAClearGoesWhenTheChatIsLeft() {
        act {
            type(null, "/clear")
            send(null)
            open(Route.Chats)
        }
        assertFalse(controller.clearAsked)
    }

    @Test
    fun aSavedFileArrivesWholeOrNotAtAllAndLeavesNothingBehind() {
        val uri = Uri.parse("content://org.example.files/letter")
        val folder = File(compose.activity.cacheDir, "attachments")
        val artifact = Artifact(id = "f1", name = "letter.txt", mimeType = "text/plain", size = 5, url = "/api/artifacts/f1")
        val written = ByteArrayOutputStream()
        shadowOf(compose.activity.contentResolver).registerOutputStream(uri, written)
        nod.on("GET /api/artifacts/f1", """{"error":"gone"}""", 502)
        assertTrue(runBlocking { controller.library.saveToUri(artifact, uri) }.isFailure)
        assertEquals(0, written.size())
        nod.on("GET /api/artifacts/f1", "Hello")
        assertTrue(runBlocking { controller.library.saveToUri(artifact, uri) }.isSuccess)
        assertEquals("Hello", written.toString())
        assertTrue(folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun clearIsNoAnswerToAQuestion() {
        val asked = message("""{"id":"q1","role":"assistant","text":"Which one?","answerChoicesPending":true}""")
        act { answerQuestion(asked, QuestionAnswer(custom = true), "/clear", null) }
        said(R.string.clear_as_message)
        assertTrue(nod.sent("POST /api/messages").isEmpty())
    }

    @Test
    fun aMessageNodWouldRefuseStaysInTheField() {
        act {
            type(null, "x".repeat(100_001))
            send(null)
        }
        assertTrue(controller.outbox.isEmpty())
        assertEquals(100_001, controller.inputs["main"]?.length)
        act {
            type(null, "Hello Ada")
            outbox = List(100) { OutgoingMessage("c$it", null, "x", "2026-01-31T11:00:00Z", error = "no") }
            send(null)
        }
        assertEquals(100, controller.outbox.size)
        assertEquals("Hello Ada", controller.inputs["main"])
    }

    @Test
    fun theQuoteOfAReplyComesBackFromNod() {
        val own = message("""{"id":"m2","role":"user","text":"Yes","replyTo":{"id":"m1","role":"assistant","text":"Shall I?","isQuote":true}}""")
        assertEquals("m1", own.replyToMessageId)
        assertEquals("Shall I?", own.replyQuote)
        val answer = message("""{"id":"m3","role":"assistant","text":"Done","replyTo":{"id":"m2","role":"user","text":"Yes","isQuote":false}}""")
        assertEquals("Yes", answer.replyQuote)
        // Nod going on after itself: the web shows no quote there either.
        assertNull(message("""{"id":"m4","role":"assistant","text":"Also","replyTo":{"id":"m3","role":"assistant","text":"Done"}}""").replyQuote)
        assertNull(message("""{"id":"m5","role":"user","text":"Hi","replyTo":null}""").replyQuote)
    }

    @Test
    fun noReactionWhereItCouldBeAYes() {
        assertTrue(message("""{"id":"m1","role":"assistant","text":"Hello"}""").takesReaction)
        assertFalse(message("""{"id":"m1","role":"user","text":"Hello"}""").takesReaction)
        assertFalse(message("""{"id":"m1","role":"assistant","text":"Which?","answerChoicesPending":true}""").takesReaction)
        assertFalse(message("""{"id":"m1","role":"assistant","text":"","approval":{"id":"a1","state":"pending","title":"Send it"}}""").takesReaction)
        assertTrue(message("""{"id":"m1","role":"assistant","text":"","approval":{"id":"a1","state":"approved","title":"Send it"}}""").takesReaction)
    }

    @Test
    fun aButtonThatCancelsSomethingSaysWhat() {
        fun approval(title: String) = Approval("a1", "pending", title, null, "", "", emptyList(), "", false)
        assertEquals("Cancel the booking", ChatLogic.approvalLabel(approval("Cancel the booking"), "Approve"))
        assertEquals("Cancel the subscription to the weekly…", ChatLogic.approvalLabel(approval("Cancel the subscription to the weekly newsletter"), "Approve"))
        assertEquals("Send", ChatLogic.approvalLabel(approval("Send a mail to Ada"), "Approve"))
        assertEquals("Approve", ChatLogic.approvalLabel(approval(""), "Approve"))
    }

    @Test
    fun aRefusedPhoneHasNoQuietHoursAndTheSettingsSaySo() {
        val store = QuietPrefsStore(compose.activity)
        store.forget()
        assertFalse(store.refused())
        store.preferences(System.currentTimeMillis()) { throw ApiException(403, "The phone may not do this.") }
        assertTrue(store.refused())
        act { open(Route.Page(SettingsPage.NOTIFICATIONS)) }
        compose.onNodeWithText(word(R.string.notify_quiet_hours_refused)).assertExists()
        store.forget()
    }

    @Test
    fun theReadingChoicesOutliveARestart() {
        val chosen = AppSettings(aloudEngine = "org.example.tts", aloudGerman = "de-1", aloudEnglish = "en-2", aloudSpeed = ReadingSpeed.FAST)
        assertEquals(chosen, SettingsCodec.decode(SettingsCodec.encode(chosen)))
    }

    @Test
    fun theServersFreeVoicesCountOnlyOnceTheyAreThere() {
        fun speech(state: String) = WorkParser.parseSpeech(
            JSONObject(
                """{"transcription":true,"defaultVoice":"openai:coral","local":{"state":"$state"},"voices":[
                {"id":"openai:coral","name":"Coral","description":"Warm","engine":"OpenAI"},
                {"id":"local:af_heart","name":"Heart","description":"American English","engine":"Local"}]}""",
            ),
        )
        assertEquals(listOf("openai:coral"), speech("not_downloaded").voices.map { it.id })
        assertEquals(2, speech("ready").voices.size)
        assertTrue(WorkParser.parseSpeech(JSONObject("{}")).voices.isEmpty())
    }
}
