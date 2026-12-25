package nod.client

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import nod.client.data.AppSettings
import nod.client.logic.NotificationRouting
import nod.client.logic.NotificationDecision
import nod.client.logic.NotificationKind
import nod.client.logic.PendingChat
import nod.client.logic.PendingNotification
import nod.client.logic.QuickAction
import nod.client.logic.QuickReplyLogic
import nod.client.logic.SeenState
import nod.client.model.ChatMessage
import nod.client.model.ModelParser
import nod.client.net.HttpResponse
import nod.client.notify.NotificationPoster
import nod.client.notify.QuickReplyActivity
import nod.client.notify.QuickReplyModel
import org.json.JSONArray
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertNotEquals
import org.junit.After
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

/** Reply, Approve and Decline on a notification open a window that asks again (ACT-6). */
@RunWith(RobolectricTestRunner::class)
class QuickReplyTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
                Manifest.permission.HIDE_OVERLAY_WINDOWS,
                Manifest.permission.POST_NOTIFICATIONS,
            )
    }

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val context get() = RuntimeEnvironment.getApplication()
    private val nod = FakeNod()

    @Before
    fun serve() {
        QuickReplyModel.testApi = nod.api
        PendingChat.take()
        nod.on("POST /api/messages", """{"ok":true}""")
    }

    @After
    fun stop() {
        QuickReplyModel.testApi = null
        QuickReplyModel.testSettings = null
    }

    private fun messages(json: String): List<ChatMessage> = ModelParser.parseMessages(JSONArray(json))

    private fun state(messages: String) {
        nod.on(
            "GET /api/state",
            """{"threadId":"t1","configuration":{"llmReady":true},"turns":[],
            "bots":[{"id":"bot-ada","name":"Ada","job":"research","status":"idle"}],"messages":$messages}""",
        )
    }

    private fun open(action: QuickAction, item: String, chat: String = "main"): ActivityScenario<QuickReplyActivity> {
        val intent = Intent(context, QuickReplyActivity::class.java)
            .setData(QuickReplyLogic.dataUri(7, chat, item, action).toUri())
            .putExtra(QuickReplyLogic.EXTRA_CHAT_ID, chat)
            .putExtra(QuickReplyLogic.EXTRA_ITEM_ID, item)
        return ActivityScenario.launch(intent)
    }

    private fun gone(scenario: ActivityScenario<QuickReplyActivity>) = compose.waitUntilFinished(scenario)

    private fun openedTheChat(chat: String) {
        val started = shadowOf(context).nextStartedActivity
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertEquals(Intent.ACTION_MAIN, started.action)
        assertNull(started.extras)
        assertEquals(chat, PendingChat.take())
    }

    @Test
    fun onlyTheAppsOwnAddressMeansAnything() {
        val reply = QuickReplyLogic.dataUri(3, "main", "m1", QuickAction.REPLY)
        // The address names the message, but nobody can read from it which one.
        assertTrue(reply, reply.matches(Regex("nod-internal://notification/3/[0-9a-f]{32}/reply")))
        assertEquals(QuickAction.REPLY, QuickReplyLogic.request(reply, "main", "m1")?.action)
        val decline = QuickReplyLogic.dataUri(3, "bot-ada", "a1", QuickAction.DECLINE)
        assertEquals("bot-ada", QuickReplyLogic.request(decline, "bot-ada", "a1")?.botId)
        assertNull(QuickReplyLogic.request(reply.replace("nod-internal://notification/", "https://example.org/"), "main", "m1"))
        assertNull(QuickReplyLogic.request(reply.replace("/reply", "/delete"), "main", "m1"))
        assertNull(QuickReplyLogic.request(QuickReplyLogic.tapUri(3, "main", "m1"), "main", "m1"))
        // An address made for one message does not open another one or another chat.
        assertNull(QuickReplyLogic.request(reply, "bot-ada", "m1"))
        assertNull(QuickReplyLogic.request(reply, "main", "m2"))
        assertNull(QuickReplyLogic.request(reply, " ", "m1"))
        assertNull(QuickReplyLogic.request(reply, "main", ""))
        assertNull(QuickReplyLogic.request(null, "main", "m1"))
    }

    @Test
    fun commandsAndCodesGoToTheFullChat() {
        assertTrue(QuickReplyLogic.sendsHere("Thanks Ada"))
        assertTrue(QuickReplyLogic.sendsHere("12 apples"))
        assertTrue(QuickReplyLogic.sendsHere("7"))
        assertFalse(QuickReplyLogic.sendsHere("/clear"))
        assertFalse(QuickReplyLogic.sendsHere("  /Clear now"))
        assertFalse(QuickReplyLogic.sendsHere("/1"))
        assertFalse(QuickReplyLogic.sendsHere("123"))
        assertFalse(QuickReplyLogic.sendsHere("4821 0913"))
        assertFalse(QuickReplyLogic.sendsHere("12-34-56"))
        assertFalse(QuickReplyLogic.sendsHere("   "))
        assertFalse(QuickReplyLogic.sendsHere("the cvv is 123"))
        val open = messages(
            """[{"id":"m1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Which day?","answerChoicesPending":true}]""",
        )
        assertTrue(QuickReplyLogic.needsFullChat(open))
        val plain = messages("""[{"id":"m1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Done."}]""")
        assertFalse(QuickReplyLogic.needsFullChat(plain))
        assertEquals("m1", QuickReplyLogic.lastAnswer(plain)?.id)
    }

    @Test
    fun cardDataIsRecognizedAndOrdinaryNumbersAreNot() {
        for (text in listOf("4111 1111 1111 1111", "it is 4111-1111-1111-1111 thanks", "378282246310005", "security code: 1234", "CVC 123", "Die Prüfnummer lautet 123", "4821")) {
            assertTrue(text, QuickReplyLogic.carriesCardData(text))
        }
        for (text in listOf("Call +49 30 1234567 at 10", "4111 1111 1111 1112", "Room 1234 please", "Order 12345", "On 2026-01-31 at 10:30", "cvv")) {
            assertFalse(text, QuickReplyLogic.carriesCardData(text))
        }
    }

    @Test
    fun otherWordsAfterAFailureAreAnotherMessage() {
        state("""[{"id":"m1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Done."}]""")
        nod.on("POST /api/messages", """{"error":"down"}""", 503)
        val scenario = open(QuickAction.REPLY, "m1")
        compose.waitUntil(5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("Thanks")
        val again = context.getString(R.string.retry)
        for ((label, count) in listOf("Send" to 1, again to 2)) {
            compose.waitUntil(5_000) { runCatching { compose.onNodeWithText(label).assertIsEnabled() }.isSuccess }
            compose.onNodeWithText(label).performClick()
            compose.waitUntil(5_000) { nod.sent("POST /api/messages").size == count }
        }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText(again).assertIsEnabled() }.isSuccess }
        compose.onNode(hasSetTextAction()).performTextReplacement("Thanks, Ada")
        nod.on("POST /api/messages", """{"ok":true}""")
        compose.onNodeWithText("Send").performClick()
        gone(scenario)
        val ids = nod.sent("POST /api/messages").map { it.getString("clientMessageId") }
        assertEquals("the same words are the same message", ids[0], ids[1])
        assertNotEquals(ids[1], ids[2])
    }

    private fun post(kind: NotificationKind, id: String, actions: Boolean? = null): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        val item = PendingNotification(kind, id, "bot-ada", "Hello Ben")
        assertEquals(1, NotificationPoster.post(context, NotificationDecision(listOf(item), SeenState()), actionsOverride = actions).posted)
        return shadowOf(manager).allNotifications.single()
    }

    @Test
    fun twoMessagesWithTheSameNumberKeepTheirOwnChats() {
        // These two ids have the same hash code, so both notifications get the same number.
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val items = listOf(
            PendingNotification(NotificationKind.MESSAGE, "Aa", "bot-ada", "Hello Ben"),
            PendingNotification(NotificationKind.MESSAGE, "BB", "main", "Lunch at noon"),
        )
        val manager = context.getSystemService(NotificationManager::class.java)
        val shown = items.map {
            manager.cancelAll()
            NotificationPoster.post(context, NotificationDecision(listOf(it), SeenState()))
            shadowOf(manager).allNotifications.single()
        }
        val replies = shown.map { shadowOf(it.actions.single().actionIntent).savedIntent }
        assertEquals(listOf("bot-ada", "main"), replies.map { it.getStringExtra(QuickReplyLogic.EXTRA_CHAT_ID) })
        assertEquals(listOf("Aa", "BB"), replies.map { it.getStringExtra(QuickReplyLogic.EXTRA_ITEM_ID) })
        val taps = shown.map { shadowOf(it.contentIntent).savedIntent }
        assertEquals(listOf("bot-ada", "main"), taps.map { it.getStringExtra(NotificationRouting.EXTRA_CHAT_ID) })
    }

    @Test
    fun messagesGetReplyApprovalsGetBothChoicesQuestionsGetNone() {
        val message = post(NotificationKind.MESSAGE, "m1")
        assertEquals(listOf("Reply"), message.actions.map { it.title.toString() })
        val reply = message.actions.single()
        assertTrue(reply.isAuthenticationRequired)
        val sent = shadowOf(reply.actionIntent)
        assertTrue(sent.isActivity)
        assertTrue(sent.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        val intent = sent.savedIntent
        assertEquals(QuickReplyActivity::class.java.name, intent.component?.className)
        assertTrue(intent.dataString!!.matches(Regex("nod-internal://notification/\\d+/[0-9a-f]{32}/reply")))
        assertEquals("bot-ada", intent.getStringExtra(QuickReplyLogic.EXTRA_CHAT_ID))
        assertEquals("m1", intent.getStringExtra(QuickReplyLogic.EXTRA_ITEM_ID))
        // The lock screen's version has no buttons.
        assertTrue(message.publicVersion?.actions.isNullOrEmpty())

        val approval = post(NotificationKind.APPROVAL, "a1")
        assertEquals(listOf("Approve…", "Decline…"), approval.actions.map { it.title.toString() })
        assertTrue(approval.actions.all { it.isAuthenticationRequired })
        val addresses = approval.actions.map { shadowOf(it.actionIntent).savedIntent.dataString!!.substringAfterLast('/') }
        assertEquals(listOf("approve", "decline"), addresses)

        assertTrue(post(NotificationKind.QUESTION, "q1").actions.isNullOrEmpty())

        assertTrue(post(NotificationKind.MESSAGE, "m2", actions = false).actions.isNullOrEmpty())
    }

    @Test
    fun aReplyIsSentOnlyOnSend() {
        state("""[{"id":"m1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Ben, the report is ready."}]""")
        val scenario = open(QuickAction.REPLY, "m1")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Ben, the report is ready.")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reply to Nod").assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("Thanks, send it to Ada")
        compose.waitForIdle()
        assertTrue(nod.sent("POST /api/messages").isEmpty())
        compose.onNodeWithText("Send").performClick()
        gone(scenario)
        val body = nod.sent("POST /api/messages").single()
        assertEquals("Thanks, send it to Ada", body.getString("text"))
        assertEquals("t1", body.getString("threadId"))
        assertFalse(body.has("botId"))
    }

    @Test
    fun aConversationThatWasResetIsShownBeforeTheReplyGoesIntoIt() {
        state("""[{"id":"m1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Ben, the report is ready."}]""")
        val scenario = open(QuickAction.REPLY, "m1")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Ben, the report is ready.")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("Yes, do that")
        nod.on("POST /api/messages", """{"error":"The conversation was reset"}""", 409)
        nod.on(
            "GET /api/state",
            """{"threadId":"t2","configuration":{"llmReady":true},"turns":[],"bots":[],
            "messages":[{"id":"m9","role":"assistant","createdAt":"2026-01-02T09:00:00Z","text":"A fresh start."}]}""",
        )
        compose.onNodeWithText("Send").performClick()
        val hint = context.getString(R.string.quick_new_chat)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(hint)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("A fresh start.").assertExists()
        assertEquals("t1", nod.sent("POST /api/messages").single().getString("threadId"))
        nod.on("POST /api/messages", """{"ok":true}""")
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        gone(scenario)
        assertEquals(listOf("t1", "t2"), nod.sent("POST /api/messages").map { it.getString("threadId") })
        assertEquals("Yes, do that", nod.sent("POST /api/messages").last().getString("text"))
    }

    @Test
    fun aCommandOrAnOpenQuestionOpensTheFullChat() {
        state("""[{"id":"m1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Done."}]""")
        val scenario = open(QuickAction.REPLY, "m1")
        compose.waitUntil(5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("/clear")
        compose.onNodeWithText("Send").performClick()
        gone(scenario)
        assertTrue(nod.sent("POST /api/messages").isEmpty())
        openedTheChat("main")

        state("""[{"id":"m2","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Which day?","answerChoicesPending":true}]""")
        gone(open(QuickAction.REPLY, "m2"))
        openedTheChat("main")
    }

    @Test
    fun turnedOffTheButtonsOpenTheChat() {
        QuickReplyModel.testSettings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token", notificationActions = false)
        state("""[{"id":"m1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Done."}]""")
        gone(open(QuickAction.REPLY, "m1"))
        openedTheChat("main")
        assertTrue(nod.requests.isEmpty())
    }

    private val approval = """[{"id":"g2","role":"assistant","createdAt":"2026-01-02T08:01:00Z","text":"","botId":"bot-ada",
        "approval":{"id":"a1","state":"pending","title":"Send the mail to Ben","app":"Mail","fields":[{"label":"To","value":"ben@example.org"}]}}]"""

    @Test
    fun anApprovalIsAnsweredOnlyByATapInTheWindow() {
        state("[]")
        nod.on("GET /api/bots/bot-ada/messages", """{"messages":$approval,"hasMore":false}""")
        val scenario = open(QuickAction.DECLINE, "a1", chat = "bot-ada")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Send the mail to Ben")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Decide for Ada").assertExists()
        assertTrue(nod.sent("POST /api/messages").isEmpty())
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Cancel") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Cancel").performClick()
        gone(scenario)
        val body = nod.sent("POST /api/messages").single()
        assertEquals("a1", body.getJSONObject("approvalAnswer").getString("approvalId"))
        assertFalse(body.getJSONObject("approvalAnswer").getBoolean("approved"))
        assertEquals("bot-ada", body.getString("botId"))
    }

    @Test
    fun anApprovalAnsweredElsewhereSaysSo() {
        val done = approval.replace("\"pending\"", "\"approved\"")
        state("[]")
        nod.on("GET /api/bots/bot-ada/messages", """{"messages":$done,"hasMore":false}""")
        open(QuickAction.APPROVE, "a1", chat = "bot-ada")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("This is no longer open.")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(nod.sent("POST /api/messages").isEmpty())
    }

    @Test
    fun wordsFromBeforeAClearWaitForASecondTap() {
        state("""[{"id":"m1","role":"assistant","text":"Lunch at noon?"}]""")
        nod.on("POST /api/messages") {
            nod.on("GET /api/state", """{"threadId":"t1","chatClearedAt":"2026-01-31T11:58:00.123456Z","turns":[],"bots":[],"messages":[]}""")
            nod.on("POST /api/messages", """{"ok":true}""")
            HttpResponse(409, emptyMap(), """{"error":"Cancelled"}""")
        }
        val scenario = open(QuickAction.REPLY, "m1")
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("Yes")
        compose.onNodeWithText("Send").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(context.getString(R.string.quick_chat_cleared))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        gone(scenario)
        val (first, second) = nod.sent("POST /api/messages")
        assertTrue(first.has("chatClearedAt") && first.isNull("chatClearedAt"))
        assertEquals("2026-01-31T11:58:00.123456Z", second.getString("chatClearedAt"))
    }
}
