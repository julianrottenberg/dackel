package nod.client

import android.Manifest
import android.os.Looper
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import nod.client.data.AppSettings
import nod.client.data.DraftStore
import nod.client.data.VoiceFile
import nod.client.logic.ConnectionState
import nod.client.logic.LiveState
import nod.client.logic.LiveAnswer
import nod.client.logic.OutgoingMessage
import nod.client.data.Recording
import nod.client.model.ModelParser
import nod.client.net.HttpResponse
import nod.client.ui.ChatPage
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.SetupPage
import nod.client.ui.useModelAndRetry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class CardsUiTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private var stateJson = """{"threadId":"thread-1","configuration":{"llmReady":true,"conversationResetEnabled":true},"messages":[]}"""
    private val bot = "6f1c5c1e-2222-4222-8222-222222222222"
    private val picture = "0a1b2c3d-1111-4222-8333-444455556666"

    @Before
    fun start() {
        compose.waitForSettings(controller)
        nod.on("GET /api/state") { HttpResponse(200, emptyMap(), stateJson) }
        act {
            testApi = nod.api
            // These tests are about what stands at the end of a chat.
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token", unreadFirst = false)
        }
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    private fun wait(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (compose.runOnUiThread(what)) return
            assertTrue("it never happened", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    private fun serve(
        messages: String = "",
        configuration: String = """{"llmReady":true,"conversationResetEnabled":true}""",
        bots: String = "",
        tasks: String = "",
        turns: String = "",
    ) {
        stateJson = """{"threadId":"thread-1","configuration":$configuration,"messages":[$messages],"bots":[$bots],"tasks":[$tasks],"turns":[$turns]}"""
        val parsed = ModelParser.parseState(JSONObject(stateJson))
        act {
            appState = parsed
            pages = mapOf(DraftStore.chatKey(null) to ChatPage(parsed.messages, hasMore = false))
            storedChatsAt = null
            connectionState = ConnectionState.Connected
        }
    }

    private fun shows(text: String) =
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = true))
        compose.waitForIdle()
    }

    @Test
    fun theNewCardsAreDrawn() {
        val card = "0a1b2c3d-1111-4222-8333-444455556666"
        val messages = listOf(
            """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"","presentation":{"version":1,"type":"schedule-run","title":"Morning","sources":[],"scheduleId":"$card","revision":1,"outcome":"failed","dueAt":"2026-01-02T08:00:00Z","startedAt":"2026-01-02T08:15:00Z","skipped":[{"at":"2026-01-01T08:00:00Z","reason":"paused"}],"reason":"Model failed","link":"models","nextRunAt":"2026-01-03T08:00:00Z","timeZone":"Europe/Berlin"}}""",
            """{"id":"m2","role":"assistant","createdAt":"2026-01-31T10:01:00Z","text":"","presentation":{"version":1,"type":"seats","title":"Seats","sources":[],"aircraft":"A320","coverage":{"scope":"cabin","description":"Whole cabin"},"sections":[{"id":"s1","name":"Main","rows":[{"label":"1","groups":[[{"label":"1A","status":"available"},{"label":"1B","status":"unavailable"},null]]}]}],"recommended":{"sectionId":"s1","seatLabel":"1A"}}}""",
            """{"id":"m3","role":"assistant","createdAt":"2026-01-31T10:02:00Z","text":"","presentation":{"version":1,"type":"diagram","title":"Flow","sources":[],"nodes":[{"id":"n1","label":"Start","detail":"Here"},{"id":"n2","label":"End"}],"edges":[{"from":"n1","to":"n2","label":"then"}]}}""",
            """{"id":"m4","role":"assistant","createdAt":"2026-01-31T10:03:00Z","text":"","presentation":{"version":1,"type":"apps","title":"Connect","sources":[],"services":["google_calendar","gmail"]}}""",
            """{"id":"m5","role":"assistant","createdAt":"2026-01-31T10:04:00Z","text":"","presentation":{"version":1,"type":"bug-report","title":"Bug report","sources":[],"draftId":"$card","summary":"Something broke"}}""",
        ).joinToString(",")
        serve(messages = messages)
        act { open(Route.Chat(null)) }
        compose.waitForIdle()

        scrollTo("The run failed")
        assertTrue(shows("The run failed"))
        assertTrue(shows("Skipped runs"))
        assertTrue(shows("paused"))
        assertTrue(shows("Model failed"))
        assertTrue(shows("Next run:"))

        scrollTo("Recommended seat: 1A")
        assertTrue(shows("Recommended seat: 1A"))
        for (seat in listOf("1A, ", "1B, ")) {
            assertTrue(seat, compose.onAllNodesWithContentDescription(seat, substring = true).fetchSemanticsNodes().isNotEmpty())
        }

        scrollTo("Start → End (then)")
        assertTrue(shows("Start → End (then)"))
        assertTrue(compose.onAllNodesWithContentDescription("Start", substring = true).fetchSemanticsNodes().isNotEmpty())

        scrollTo("Google Calendar")
        assertTrue(shows("Google Calendar"))
        assertTrue(shows("Gmail"))
        assertTrue(shows("Open apps"))

        scrollTo("Something broke")
        assertTrue(shows("Something broke"))
        assertTrue(shows("share this summary"))
    }

    @Test
    fun theScheduleRunButtonOpensTheFixPage() {
        serve(
            messages = """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"","presentation":{"version":1,"type":"schedule-run","title":"Morning","sources":[],"scheduleId":"$picture","revision":1,"outcome":"failed","dueAt":"2026-01-02T08:00:00Z","startedAt":"2026-01-02T08:15:00Z","skipped":[],"link":"models","timeZone":"Europe/Berlin"}}""",
        )
        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        scrollTo("Models")
        compose.onNodeWithText("Models").performClick()
        compose.waitForIdle()
        assertEquals(Route.Setup(SetupPage.MODELS), controller.route)
    }

    @Test
    fun ownPageLinksOpenInAppAndComputerPagesSaySo() {
        act {
            assertTrue(openOwnLink("/"))
            assertEquals(Route.Chat(null), route)
            assertTrue(openOwnLink("/tasks"))
            assertEquals(Route.Tasks, route)
            assertTrue(openOwnLink("/artifacts"))
            assertEquals(Route.Files, route)
            assertTrue(openOwnLink("/settings"))
            assertEquals(Route.Settings, route)
            assertTrue(openOwnLink("/settings/notifications"))
            assertEquals(Route.Setup(SetupPage.NOD), route)
            assertTrue(openOwnLink("/settings/voice"))
            assertEquals(Route.Setup(SetupPage.NOD), route)
            assertTrue(openOwnLink("/settings/models"))
            assertEquals(Route.Setup(SetupPage.MODELS), route)
            assertTrue(openOwnLink("/settings/memory"))
            assertEquals(Route.Setup(SetupPage.MEMORY), route)
            assertTrue(openOwnLink("/trust"))
            assertEquals(Route.Setup(SetupPage.USAGE), route)
            assertTrue(openOwnLink("/bot/$bot"))
            assertEquals(Route.Chat(bot), route)
            assertTrue(openOwnLink("/vault?add=card"))
            assertEquals(Route.Setup(SetupPage.VAULT_ENTRY), route)
            assertTrue(setup.vaultForm?.card == true)
            assertFalse(openOwnLink("/settings/computer-use"))
            assertTrue(openOwnLink("/prepared/8a1b2c3d-1111-4222-8333-444455556666"))
            assertEquals(Route.Prepared("8a1b2c3d-1111-4222-8333-444455556666"), route)
        }
        compose.runOnUiThread {
            val facts = """{"version":1,"type":"facts","title":"Tasks","sources":[],"action":{"label":"Open Scheduled","url":"/tasks"}}"""
            val computer = """{"version":1,"type":"facts","title":"Computer","sources":[],"action":{"label":"Open computer","url":"/settings/computer-use"}}"""
            stateJson = """{"threadId":"thread-1","configuration":{"llmReady":true},"messages":[
                {"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"","presentation":$facts},
                {"id":"m2","role":"assistant","createdAt":"2026-01-31T10:01:00Z","text":"","presentation":$computer}]}"""
            val parsed = ModelParser.parseState(JSONObject(stateJson))
            controller.appState = parsed
            controller.pages = mapOf(DraftStore.chatKey(null) to ChatPage(parsed.messages, false))
            controller.storedChatsAt = null
            controller.connectionState = ConnectionState.Connected
            controller.open(Route.Chat(null))
        }
        compose.waitForIdle()
        scrollTo("Open Scheduled")
        compose.onNodeWithText("Open Scheduled").performClick()
        compose.waitForIdle()
        assertTrue(shows("A page in Nod"))
        assertFalse(shows("This link is not encrypted"))
        compose.onNodeWithText("Open").performClick()
        compose.waitForIdle()
        assertEquals(Route.Tasks, controller.route)

        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        scrollTo("Open computer")
        compose.onNodeWithText("Open computer").performClick()
        compose.waitForIdle()
        assertTrue(shows("This page of Nod exists only on the computer."))
        compose.onNodeWithText("Open").assertDoesNotExist()
    }

    @Test
    fun approvalCardShowsTheRealCutTextAndTheReason() {
        serve(
            messages = """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"","approval":{"id":"a1","state":"pending","title":"Cancel the booking","app":"Mail","slug":"mail","fields":[],"body":"Hello Ben","bodyCut":true,"reason":"check_failed","trustCheck":{"errorClass":"TimeoutError","status":504}}}""",
        )
        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        scrollTo("Only the start of this text")
        assertTrue(shows("Only the start of this text is shown here. The action still uses all of it."))
        assertTrue(shows("The action check failed (TimeoutError, HTTP 504)"))
        assertTrue(shows("No"))
        assertFalse(shows("web app"))
    }

    @Test
    fun tappingYourReactionPillTakesItAwayAndAnotherPillSetsIt() {
        val base = """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"Hi","reactions":[{"reaction":"👍","actor":"user"},{"reaction":"👍","actor":"assistant"}]}"""
        serve(messages = base)
        nod.on("POST /api/messages/m1/reaction") { request ->
            val sent = JSONObject(request.body?.toString(Charsets.UTF_8).orEmpty())
            val reactions = if (sent.isNull("reaction")) {
                """[{"reaction":"👍","actor":"assistant"}]"""
            } else {
                """[{"reaction":"👍","actor":"assistant"},{"reaction":"${sent.getString("reaction")}","actor":"user"}]"""
            }
            stateJson = """{"threadId":"thread-1","configuration":{"llmReady":true},"messages":[
                {"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"Hi","reactions":$reactions}]}"""
            HttpResponse(200, emptyMap(), "{}")
        }
        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        assertTrue(shows("👍 2"))
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("👍 2").performClick()
        compose.waitForIdle()
        wait { nod.sent("POST /api/messages/m1/reaction").isNotEmpty() }
        assertTrue(nod.sent("POST /api/messages/m1/reaction").single().isNull("reaction"))
        wait { shows("👍") && !shows("👍 2") }

        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("👍").performClick()
        compose.waitForIdle()
        wait { nod.sent("POST /api/messages/m1/reaction").size >= 2 }
        assertEquals("👍", nod.sent("POST /api/messages/m1/reaction").last().getString("reaction"))
        wait { shows("👍 2") }
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val node = compose.onNodeWithContentDescription("Remove reaction 👍").fetchSemanticsNode()
        assertTrue(node.boundsInRoot.height >= 48f * density - 1f)
    }

    @Test
    fun aSearchHitHasComposerReplyAndRetry() {
        val m1 = """{"id":"m1","role":"user","createdAt":"2026-01-31T10:00:00Z","text":"Question"}"""
        val m2 = """{"id":"m2","role":"assistant","createdAt":"2026-01-31T10:01:00Z","text":"Something broke","retryable":true,"streamId":"failure:1"}"""
        serve(messages = "$m1,$m2")
        nod.on("GET /api/messages/around/m2", "[$m1,$m2]")
        nod.on("POST /api/messages", "{}")
        act { open(Route.Chat(null, messageId = "m2")) }
        compose.waitForIdle()
        wait { shows("Something broke") }

        compose.onNode(hasSetTextAction()).assertExists()
        compose.onNodeWithText("Something broke").performTouchInput { longClick() }
        compose.waitForIdle()
        wait { shows("Reply") }
        compose.onNodeWithText("Reply").performClick()
        compose.waitForIdle()
        assertEquals("m2", controller.replies[DraftStore.chatKey(null)]?.messageId)

        compose.onNodeWithText("Try again").performClick()
        compose.waitForIdle()
        wait { nod.sent("POST /api/messages").isNotEmpty() }
        val sent = nod.sent("POST /api/messages").last()
        assertEquals("Continue", sent.getString("text"))
        assertEquals("Continue", sent.getString("displayText"))
        assertEquals("m2", sent.getString("replyToMessageId"))
    }

    @Test
    fun anOldFailureFoundBySearchIsNotTriedAgain() {
        val m1 = """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"Something broke","retryable":true,"streamId":"failure:1"}"""
        val m2 = """{"id":"m2","role":"assistant","createdAt":"2026-01-31T10:01:00Z","text":"Fine now"}"""
        serve(messages = "$m1,$m2")
        nod.on("GET /api/messages/around/m1", "[$m1]")
        act { open(Route.Chat(null, messageId = "m1")) }
        wait { shows("Something broke") }
        assertFalse(shows("Try again"))
    }

    @Test
    fun aDoubleTapOnTheOtherModelSendsOnce() {
        val config = """{"llmReady":true,"modelAlternative":{"connectionId":"c2","modelId":"m2","effort":"medium","label":"Other"},"modelIssue":{"reason":"The key was refused"}}"""
        serve(
            messages = """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"The model failed","retryable":true,"streamId":"failure:1"}""",
            configuration = config,
        )
        // Nod answers only after both taps. An answer in between would make the second one a new wish.
        val tapped = CountDownLatch(1)
        nod.on("PUT /api/models/selection") {
            tapped.await(5, TimeUnit.SECONDS)
            HttpResponse(200, emptyMap(), """{"connections":[],"selection":null,"routes":{},"backups":[],"light":null}""")
        }
        nod.on("POST /api/messages", "{}")
        act { open(Route.Chat(null)) }
        act {
            val alternative = appState!!.modelAlternative!!
            val failed = messagesOf(null)!!.messages.last()
            repeat(2) { useModelAndRetry(this, alternative, failed, null) }
            tapped.countDown()
        }
        wait { !controller.modelSwitching && nod.sent("POST /api/messages").isNotEmpty() }
        assertEquals(1, nod.sent("PUT /api/models/selection").size)
        assertEquals(1, nod.sent("POST /api/messages").size)
    }

    @Test
    fun aRecordingThatWasNotSentGoesOnlyAfterAYes() {
        serve()
        val file = File(compose.activity.cacheDir, "spoken")
        VoiceFile(file).create().use { it.write(ByteArray(3_200)) }
        act {
            outbox = listOf(
                OutgoingMessage("w1", null, "", "2026-01-31T11:30:00Z", recording = Recording(VoiceFile(file), 3_200), error = "Nod was busy"),
            )
            open(Route.Chat(null))
        }
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertTrue(shows("Delete this recording?"))
        assertEquals(1, controller.outbox.size)
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(1, controller.outbox.size)
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        compose.passDialogGuard()
        compose.onAllNodesWithText("Delete").onLast().performClick()
        compose.waitForIdle()
        assertTrue(controller.outbox.isEmpty())
    }

    /** What waits or is being written belongs to the end of the chat, not to an old place in it. */
    @Test
    fun aSearchHitShowsOnlyThePastAndSendingLeadsToThePresent() {
        val m1 = """{"id":"m1","role":"user","createdAt":"2026-01-31T10:00:00Z","text":"Question"}"""
        val m2 = """{"id":"m2","role":"assistant","createdAt":"2026-01-31T10:01:00Z","text":"Answer"}"""
        serve(messages = "$m1,$m2")
        nod.on("GET /api/messages/around/m2", "[$m1,$m2]")
        nod.on("POST /api/messages", "{}")
        act { live = LiveState(listOf(LiveAnswer("s9", "turn-9", null, "Being written", done = false))) }
        act { open(Route.Chat(null, messageId = "m2")) }
        wait { shows("Answer") }
        assertFalse(shows("Being written"))
        act {
            type(null, "And now")
            send(null)
        }
        wait { controller.route == Route.Chat(null) }
    }

    /** An old failure is history. Only the newest message can be tried again with another model. */
    @Test
    fun anOldFailureIsNotTriedAgainWithAnotherModel() {
        val config = """{"llmReady":true,"modelAlternative":{"connectionId":"c2","modelId":"m2","effort":"medium","label":"Other"},"modelIssue":{"reason":"The key was refused"}}"""
        serve(
            messages = """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"The model failed","retryable":true,"streamId":"failure:1"},
                {"id":"m2","role":"assistant","createdAt":"2026-01-31T10:01:00Z","text":"Fine now"}""",
            configuration = config,
        )
        nod.on("PUT /api/models/selection", """{"connections":[],"selection":null,"routes":{},"backups":[],"light":null}""")
        nod.on("POST /api/messages", "{}")
        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        compose.onNodeWithText("Use Other").performClick()
        wait { nod.sent("PUT /api/models/selection").isNotEmpty() && !controller.modelSwitching }
        assertTrue(nod.sent("POST /api/messages").isEmpty())
    }

    @Test
    fun openingAChatDoesNotAnnounceItsLastAnswer() {
        serve(messages = """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"Old answer"}""")
        val stored = controller.pages
        act { pages = emptyMap() }
        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        act { pages = stored }
        wait { shows("Old answer") }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithContentDescription("Old answer").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aHelperBrowserAskOpensTheBrowserAtOnce() {
        val task = """{"id":"task-1","title":"Buy","status":"needs_you","question":"Log in to the site","questionMessageId":"q-1","botId":"$bot","delegation":{"messageId":"m1","name":"Ada"},"browserHandoff":true,"updatedAt":"2026-01-31T10:00:00Z"}"""
        serve(messages = "", bots = """{"id":"$bot","name":"Ada","job":"Shops","status":"needs_you"}""", tasks = task)
        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        wait { shows("Take over the browser") }
        compose.onNodeWithText("Take over the browser").performClick()
        compose.waitForIdle()
        assertEquals(Route.Browser("q-1"), controller.route)
    }

    @Test
    fun aModelFailureOffersTheAlternativeAndTheModelsPage() {
        val config = """{"llmReady":true,"conversationResetEnabled":true,"modelAlternative":{"connectionId":"c2","modelId":"m2","effort":"medium","label":"Other · Model"}}"""
        serve(
            messages = """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"The model failed","retryable":true,"streamId":"failure:1"}""",
            configuration = config,
        )
        nod.on("PUT /api/models/selection") {
            HttpResponse(200, emptyMap(), """{"connections":[],"selection":null,"routes":{},"backups":[],"light":null}""")
        }
        nod.on("POST /api/messages", "{}")
        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        scrollTo("Use Other · Model")
        assertTrue(shows("Open models"))
        compose.onNodeWithText("Use Other · Model").performClick()
        compose.waitForIdle()
        wait { nod.sent("POST /api/messages").isNotEmpty() }
        val chosen = nod.sent("PUT /api/models/selection").single()
        assertEquals("c2", chosen.getString("connectionId"))
        assertEquals("m2", chosen.getString("modelId"))
        assertEquals("medium", chosen.getString("effort"))
        assertEquals("Continue", nod.sent("POST /api/messages").single().getString("text"))
    }

    @Test
    fun aModelIssueBannerLeadsToTheModelsPage() {
        val config = """{"llmReady":true,"conversationResetEnabled":true,"modelAlternative":{"connectionId":"c2","modelId":"m2","effort":"medium","label":"Other · Model"},"modelIssue":{"reason":"The key was refused"}}"""
        serve(
            messages = """{"id":"m1","role":"assistant","createdAt":"2026-01-31T10:00:00Z","text":"Hello"}""",
            configuration = config,
        )
        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        assertTrue(shows("Your model connection needs attention: The key was refused"))
        assertTrue(shows("Use Other · Model"))
        compose.onNodeWithText("Open models").performClick()
        compose.waitForIdle()
        assertEquals(Route.Setup(SetupPage.MODELS), controller.route)
    }

    @Test
    fun talkBackHearsWorkingAndAFinishedAnswerOnlyOnce() {
        serve(
            messages = """{"id":"m1","role":"user","createdAt":"2026-01-31T10:00:00Z","text":"Hi"}""",
            turns = """{"id":"turn-1","status":"running"}""",
        )
        act { open(Route.Chat(null)) }
        compose.waitForIdle()
        val line = compose.activity.getString(R.string.status_thinking)
        wait { shows(line) }
        val working = compose.onNode(hasText(line) and SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, working.config[SemanticsProperties.LiveRegion])

        act { live = LiveState(listOf(LiveAnswer("s1", "turn-1", null, "Hel", done = false))) }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Hel", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithContentDescription("Hel", substring = true).fetchSemanticsNodes().isEmpty())

        act { live = LiveState(listOf(LiveAnswer("s1", "turn-1", null, "Hello", done = true))) }
        compose.waitForIdle()
        wait { runCatching { compose.onNodeWithContentDescription("Hello.").fetchSemanticsNode() }.isSuccess }
        val finished = compose.onNodeWithContentDescription("Hello.").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, finished.config[SemanticsProperties.LiveRegion])

        // The stored message replacing the live one does not announce it a second time.
        val stored = ModelParser.parseState(
            JSONObject("""{"threadId":"thread-1","configuration":{"llmReady":true},"messages":[
                {"id":"m1","role":"user","createdAt":"2026-01-31T10:00:00Z","text":"Hi"},
                {"id":"m2","role":"assistant","createdAt":"2026-01-31T10:00:10Z","text":"Hello","streamId":"s1"}]}"""),
        )
        act {
            live = LiveState()
            appState = stored
            pages = mapOf(DraftStore.chatKey(null) to ChatPage(stored.messages, false))
        }
        compose.waitForIdle()
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithContentDescription("Hello.").fetchSemanticsNodes().size)
    }
}
