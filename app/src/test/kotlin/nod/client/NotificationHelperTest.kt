package nod.client

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import nod.client.data.AppSettings
import nod.client.data.NotificationContent
import nod.client.logic.ChatUiLogic
import nod.client.logic.NotificationDecision
import nod.client.logic.NotificationKind
import nod.client.logic.NotificationLogic
import nod.client.logic.NotificationRouting
import nod.client.logic.SeenState
import nod.client.logic.SeenCodec
import nod.client.model.AppState
import nod.client.model.ModelParser
import nod.client.notify.NotificationPoster
import nod.client.notify.NotificationRouterActivity
import nod.client.notify.QuickReplyActivity
import nod.client.notify.QuickReplyModel
import nod.client.notify.AlertStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File

/** Helper chats and non-text answers in notifications, from the shapes /api/state really sends. */
@RunWith(RobolectricTestRunner::class)
class NotificationHelperTest {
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
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val nod = FakeNod()

    private val adaId = "6f1c5c1e-2222-4222-8222-222222222222"
    private val benId = "6f1c5c1e-3333-4333-8333-333333333333"

    @Before
    fun clean() {
        manager.cancelAll()
        File(context.noBackupFilesDir, "bg/seen.json").delete()
    }

    @After
    fun stop() {
        QuickReplyModel.testApi = null
        QuickReplyModel.testSettings = null
        manager.cancelAll()
    }

    /** Shapes from src/server/app.ts (/api/state), src/server/bots.ts and src/server/tasks.ts. */
    private fun parseState(
        messages: String = "[]",
        bots: String = "[]",
        tasks: String = "[]",
        hasEarlier: Boolean = false,
    ): AppState = ModelParser.parseState(
        JSONObject(
            """{"threadId":"t1","configuration":{"llmReady":true},"messages":$messages,"bots":$bots,
            "tasks":$tasks,"turns":[],"hasEarlierMessages":$hasEarlier}""",
        ),
    )

    private fun botJson(
        id: String,
        name: String,
        status: String,
        question: String? = null,
        replyId: String,
        replyAt: String,
        lastFrom: String = "bot",
        lastText: String = question.orEmpty(),
        lastAt: String = replyAt,
    ): String {
        val last = """{"from":"$lastFrom","text":"$lastText","at":"$lastAt"}"""
        return """{"id":"$id","name":"$name","job":"Helps","status":"$status",
            "question":${if (question == null) "null" else JSONObject.quote(question)},
            "latestReply":{"id":"$replyId","at":"$replyAt"},"lastMessage":$last}"""
    }

    @Test
    fun helperNeedsYouNotifiesOnceAndTapOpensHelperChatWithoutButtons() {
        val idle = botJson(adaId, "Ada", "idle", replyId = "m0", replyAt = "2026-12-24T09:00:00.000Z", lastText = "Done earlier")
        val baseline = NotificationLogic.decide(SeenState(), parseState(bots = "[$idle]")).next

        val asking = botJson(adaId, "Ada", "needs_you", question = "Tea or coffee?", replyId = "m1", replyAt = "2026-12-24T10:00:00.000Z")
        val first = NotificationLogic.decide(baseline, parseState(bots = "[$asking]"))
        assertEquals(1, first.items.size)
        val item = first.items.single()
        assertEquals(adaId, item.chatKey)
        assertEquals(NotificationKind.QUESTION, item.kind)
        assertEquals("Tea or coffee?", item.previewText)

        val repeat = NotificationLogic.decide(first.next, parseState(bots = "[$asking]"))
        assertTrue("same id stays same across polls, so nothing alerts twice", repeat.items.isEmpty())

        assertEquals(1, NotificationPoster.post(context, first).posted)
        val posted = manager.activeNotifications.single { it.id != NotificationPoster.SUMMARY_ID }.notification
        assertTrue("helper ask must not carry buttons the quick reply window cannot resolve", posted.actions.isNullOrEmpty())
        val tap = shadowOf(posted.contentIntent).savedIntent
        assertEquals(NotificationRouterActivity::class.java.name, tap.component?.className)
        assertEquals(adaId, tap.getStringExtra(NotificationRouting.EXTRA_CHAT_ID))
    }

    /** The helper's text can be there one check before its status says that it waits. */
    @Test
    fun aKnownReplyThatTurnsIntoAQuestionStillAlertsAndItsAnswerIsNoNewReply() {
        val at = "2026-12-24T10:00:00.000Z"
        val idle = botJson(adaId, "Ada", "idle", replyId = "m0", replyAt = "2026-12-24T09:00:00.000Z", lastText = "Done earlier")
        val baseline = NotificationLogic.decide(SeenState(), parseState(bots = "[$idle]")).next
        val writing = botJson(adaId, "Ada", "working", replyId = "m1", replyAt = at, lastText = "Tea or coffee?")
        val reply = NotificationLogic.decide(baseline, parseState(bots = "[$writing]"))
        assertEquals(NotificationKind.MESSAGE, reply.items.single().kind)
        val asking = botJson(adaId, "Ada", "needs_you", question = "Tea or coffee?", replyId = "m1", replyAt = at)
        val ask = NotificationLogic.decide(reply.next, parseState(bots = "[$asking]"))
        assertEquals(NotificationKind.QUESTION, ask.items.single().kind)
        val done = botJson(adaId, "Ada", "working", replyId = "m1", replyAt = at, lastText = "Tea or coffee?")
        val after = NotificationLogic.decide(ask.next, parseState(bots = "[$done]"))
        assertTrue(after.items.isEmpty())
        assertEquals(1, after.withdraw.size)
    }

    @Test
    fun helperApprovalWithBlankTextStillAlertsAndNeverGetsApproveButtons() {
        val idle = botJson(adaId, "Ada", "idle", replyId = "m0", replyAt = "2026-12-24T09:00:00.000Z")
        val baseline = NotificationLogic.decide(SeenState(), parseState(bots = "[$idle]")).next
        // bots.ts: question is null when the waiting assistant message has empty text (an approval card).
        // lastMessage is the owner's own earlier message (m.text <> ''), latestReply is the approval card.
        val approvalAsk = botJson(
            adaId, "Ada", "needs_you", question = null, replyId = "ap-msg-1",
            replyAt = "2026-12-24T10:05:00.000Z", lastFrom = "owner", lastText = "Check my mail", lastAt = "2026-12-24T09:59:00.000Z",
        )
        val decision = NotificationLogic.decide(baseline, parseState(bots = "[$approvalAsk]"))
        assertEquals(1, decision.items.size)
        assertNotEquals(NotificationKind.APPROVAL, decision.items.single().kind)
        assertEquals(adaId, decision.items.single().chatKey)
        assertNotEquals("Check my mail", decision.items.single().previewText)
        NotificationPoster.post(context, decision)
        assertTrue(manager.activeNotifications.all { it.notification.actions.isNullOrEmpty() })
    }

    @Test
    fun tasksWaitingForTheOwnerNotifyWithoutDuplicatingMessagesOrBotAsks() {
        val baseline = NotificationLogic.decide(
            SeenState(),
            parseState(bots = "[${botJson(adaId, "Ada", "idle", replyId = "m0", replyAt = "2026-12-24T09:00:00Z")}]"),
        ).next

        val mainQuestion = """{"id":"q-main","role":"assistant","text":"Which Monday?","createdAt":"2026-12-24T10:00:00Z",
            "answerChoicesPending":true,"answerChoices":{"options":[{"id":"c1","label":"Monday"}],"multiple":false}}"""
        val adaAsk = botJson(adaId, "Ada", "needs_you", question = "Budget limit?", replyId = "qm-ada", replyAt = "2026-12-24T10:01:00.000Z")
        val benIdle = botJson(benId, "Ben", "idle", replyId = "bm0", replyAt = "2026-12-24T09:00:00.000Z")
        val tasks = """[
            {"id":"t1","title":"Main task","status":"needs_you","question":"Which Monday?","questionMessageId":"q-main","updatedAt":"2026-12-24T10:00:00Z"},
            {"id":"t2","title":"Delegated present","status":"needs_you","question":"Budget limit?","questionMessageId":"qm-ada","botId":"$adaId",
             "updatedAt":"2026-12-24T10:01:00Z","delegation":{"messageId":"root1","resultId":null,"name":"Ada","parentId":null}},
            {"id":"t3","title":"Ben own ask","status":"needs_you","question":"Pick a date","questionMessageId":"qm-ben","botId":"$benId","updatedAt":"2026-12-24T10:02:00Z"},
            {"id":"t4","title":"Waiting on mail from Ben","status":"waiting","waitingFor":[{"who":"Ben","via":"Mail"}],"botId":"$benId","updatedAt":"2026-12-24T10:03:00Z"},
            {"id":"t5","title":"Still working","status":"working","botId":"$adaId","updatedAt":"2026-12-24T10:04:00Z"}
        ]"""
        val state = parseState(messages = "[$mainQuestion]", bots = "[$adaAsk,$benIdle]", tasks = tasks)
        val decision = NotificationLogic.decide(baseline, state)

        assertEquals("main", decision.items.first { it.id == "q-main" }.chatKey)
        assertEquals(1, decision.items.count { it.chatKey == "main" })
        assertEquals("Ada's bot ask and her delegated task are one ask", 1, decision.items.count { it.chatKey == adaId })
        assertEquals(1, decision.items.count { it.chatKey == benId })
        assertEquals(3, decision.items.size)
        // Nothing twice on the next poll.
        assertTrue(NotificationLogic.decide(decision.next, state).items.isEmpty())
    }

    @Test
    fun taskMatchingMainApprovalInMessagesUsesTheRealApprovalButtonsOnce() {
        val approvalMsg = """{"id":"m-ap","role":"assistant","text":"","createdAt":"2026-12-24T10:00:00Z",
            "approval":{"id":"ap-real","state":"pending","title":"Send mail to Ben","app":"Mail","fields":[]}}"""
        val task = """{"id":"t1","title":"Mail task","status":"needs_you","question":"Send mail to Ben?","messageId":"m-ap","questionMessageId":"m-ap","updatedAt":"2026-12-24T10:00:01Z"}"""
        val baseline = NotificationLogic.decide(SeenState(), parseState()).next
        val decision = NotificationLogic.decide(baseline, parseState(messages = "[$approvalMsg]", tasks = "[$task]"))
        assertEquals(1, decision.items.size)
        assertEquals(NotificationKind.APPROVAL, decision.items.single().kind)
        assertEquals("ap-real", decision.items.single().id)
        NotificationPoster.post(context, decision)
        val posted = manager.activeNotifications.first { it.id != NotificationPoster.SUMMARY_ID }.notification
        assertEquals(2, posted.actions.size)
    }

    @Test
    fun firstRunIsSilentAboutOldHelpersTasksAndMainMessages() {
        val ada = botJson(adaId, "Ada", "needs_you", question = "Old question?", replyId = "m1", replyAt = "2026-12-24T08:00:00.000Z")
        val task = """{"id":"t1","title":"Old","status":"needs_you","question":"Old task?","questionMessageId":"qm1","botId":"$benId","updatedAt":"2026-12-24T08:00:00Z"}"""
        val msg = """{"id":"m-old","role":"assistant","text":"Old main answer","createdAt":"2026-12-24T07:00:00Z"}"""
        val first = NotificationLogic.decide(SeenState(), parseState(messages = "[$msg]", bots = "[$ada]", tasks = "[$task]"))
        assertTrue(first.items.isEmpty())
        assertTrue(first.next.initialized)
        assertTrue(first.next.helpersInitialized)
        assertTrue(first.withdraw.isEmpty())
    }

    @Test
    fun updateFrom013WithOldSeenFileIsSilentAboutOldHelpersButStillAlertsForNewMainNews() {
        // Exact JSON 0.13.0 wrote: no helpersInitialized and no helper entries.
        val seen013 = SeenCodec.decode(
            """{"initialized":true,"messageIds":["m1"],"approvalIds":[],"chatMessageIds":{"main":["m1"]},"chatApprovalIds":{}}""",
        )!!
        val oldAda = botJson(adaId, "Ada", "needs_you", question = "Old question?", replyId = "m-old-a", replyAt = "2026-12-24T08:00:00.000Z")
        val task = """{"id":"t1","title":"Old","status":"needs_you","question":"Old task?","questionMessageId":"qm1","botId":"$benId","updatedAt":"2026-12-24T08:00:00Z"}"""
        val m1 = """{"id":"m1","role":"assistant","text":"Already seen main","createdAt":"2026-12-24T07:00:00Z"}"""
        val mNew = """{"id":"m-new","role":"assistant","text":"Fresh main news","createdAt":"2026-12-24T10:00:00Z"}"""
        val decision = NotificationLogic.decide(
            seen013,
            parseState(messages = "[$m1,$mNew]", bots = "[$oldAda]", tasks = "[$task]"),
        )
        assertEquals(listOf("m-new"), decision.items.map { it.id })
        assertEquals("main", decision.items.single().chatKey)
        assertTrue(decision.next.helpersInitialized)
    }

    @Test
    fun seenStoreWritesIdsOnlyNeverTextOrNames() {
        val secretText = "Confidential tea blend for Ben"
        val secretName = "AdaSecretName"
        val ada = botJson(adaId, secretName, "needs_you", question = "Secret helper question $secretText", replyId = "m9", replyAt = "2026-12-24T10:00:00Z")
        val task = """{"id":"t1","title":"Secret task title","status":"needs_you","question":"Secret task question","questionMessageId":"qm-secret","botId":"$benId","updatedAt":"2026-12-24T10:00:00Z"}"""
        val msg = """{"id":"m1","role":"assistant","text":"$secretText","createdAt":"2026-12-24T10:00:00Z"}"""
        val baseline = NotificationLogic.decide(SeenState(), parseState()).next
        val decision = NotificationLogic.decide(baseline, parseState(messages = "[$msg]", bots = "[$ada]", tasks = "[$task]"))
        assertTrue(decision.items.isNotEmpty())
        AlertStore(context).save(decision.next)
        val onDisk = File(context.noBackupFilesDir, "bg/seen.json").readText(Charsets.UTF_8)
        for (forbidden in listOf("Confidential", "Secret helper", "Secret task", secretName)) {
            assertFalse("seen.json must not hold text: $forbidden", onDisk.contains(forbidden))
        }
    }

    @Test
    fun answersWithoutTextNotifyWithPreviewFromChatUiLogic() {
        val baseline = NotificationLogic.decide(SeenState(), parseState()).next
        val pic = """{"id":"m-pic","role":"assistant","text":"","createdAt":"2026-12-24T10:00:00Z",
            "attachments":[{"id":"art1","name":"garden.png","mimeType":"image/png","size":12345,"url":"/api/artifacts/art1"}]}"""
        val file = """{"id":"m-file","role":"assistant","text":"","createdAt":"2026-12-24T10:01:00Z",
            "attachments":[{"id":"art2","name":"report.pdf","mimeType":"application/pdf","size":2048,"url":"/api/artifacts/art2"}]}"""
        val card = """{"id":"m-card","role":"assistant","text":"","createdAt":"2026-12-24T10:02:00Z",
            "presentation":{"type":"image","title":"Garden layout","artifactId":"art1"}}"""
        val trulyEmpty = """{"id":"m-none","role":"assistant","text":"","createdAt":"2026-12-24T10:03:00Z"}"""
        val messages = listOf(
            ModelParser.parseMessage(JSONObject(pic)),
            ModelParser.parseMessage(JSONObject(file)),
            ModelParser.parseMessage(JSONObject(card)),
        )
        val decision = NotificationLogic.decide(
            baseline,
            parseState(messages = "[$pic,$file,$card,$trulyEmpty]"),
        )
        assertEquals(3, decision.items.size)
        for (message in messages) {
            val item = decision.items.first { it.id == message.id }
            assertEquals(NotificationKind.MESSAGE, item.kind)
            assertEquals(ChatUiLogic.messagePreview(message), item.previewText)
        }
        NotificationPoster.post(context, decision, contentOverride = NotificationContent.FULL_TEXT)
        val texts = manager.activeNotifications.map { it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() }
        assertTrue(texts.contains("garden.png"))
        assertTrue(texts.contains("report.pdf"))
        assertTrue(texts.contains("Garden layout"))
    }

    @Test
    fun helperPlainMessageReplyButtonResolvesInQuickReplyWindow() {
        val replyAt = "2026-12-24T10:00:00.000Z"
        val baselineBot = botJson(adaId, "Ada", "idle", replyId = "m0", replyAt = "2026-12-24T09:00:00.000Z", lastText = "Earlier")
        val baseline = NotificationLogic.decide(SeenState(), parseState(bots = "[$baselineBot]")).next
        val freshBot = botJson(adaId, "Ada", "idle", replyId = "m-new", replyAt = replyAt, lastText = "Booked for Friday")
        val decision = NotificationLogic.decide(baseline, parseState(bots = "[$freshBot]"))
        assertEquals(1, decision.items.size)

        NotificationPoster.post(context, decision, contentOverride = NotificationContent.FULL_TEXT)
        val notification = manager.activeNotifications.first { it.id != NotificationPoster.SUMMARY_ID }.notification
        assertEquals(listOf("Reply"), notification.actions.map { it.title.toString() })
        val replyIntent = shadowOf(notification.actions.single().actionIntent).savedIntent

        QuickReplyModel.testApi = nod.api
        QuickReplyModel.testSettings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        nod.on(
            "GET /api/state",
            """{"threadId":"t1","configuration":{"llmReady":true},"turns":[],"bots":[{"id":"$adaId","name":"Ada","job":"Helps","status":"idle"}],"messages":[]}""",
        )
        nod.on(
            "GET /api/bots/$adaId/messages",
            """{"hasMore":false,"messages":[{"id":"m-new","role":"assistant","createdAt":"$replyAt","text":"Booked for Friday","botId":"$adaId"}]}""",
        )
        val scenario = ActivityScenario.launch<QuickReplyActivity>(replyIntent)
        try {
            compose.waitUntil(5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Booked for Friday").assertExists()
        } finally {
            scenario.close()
        }
    }

}
