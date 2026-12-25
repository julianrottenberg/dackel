package nod.client

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.data.DraftStore
import nod.client.logic.AskLogic
import nod.client.logic.ChatRows
import nod.client.logic.ConnectionState
import nod.client.logic.MentionLogic
import nod.client.model.Bot
import nod.client.model.ModelParser
import nod.client.model.WorkParser
import nod.client.ui.ChatPage
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.components.TAP_GUARD_MS
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** 0.13.0: the steps behind an answer, schedules from finished tasks, helpers in Nod's chat, the quick settings tile. */
@RunWith(RobolectricTestRunner::class)
class HelpersInChatTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    private val ada = "6f1c5c1e-2222-4222-8222-222222222222"
    private val ben = "6f1c5c1e-3333-4333-8333-333333333333"
    private val ask = "7a2d6d2f-5555-4555-8555-555555555555"
    private val task = "7a2d6d2f-6666-4666-8666-666666666666"
    private val turn = "7a2d6d2f-7777-4777-8777-777777777777"
    private val around = "GET /api/messages/around/$ask?limit=1&botId=$ada"

    private fun waiting(extra: String = "") = """{"id":"$task","title":"Find a present","status":"needs_you","botId":"$ada",
        "question":"How much may it cost?","questionMessageId":"$ask","updatedAt":"2026-12-23T10:00:00Z",
        "delegation":{"messageId":"m1","resultId":null,"name":"Ada","parentId":null}$extra}"""

    private fun state(tasks: String = "") = """{"threadId":"main","configuration":{"llmReady":true},
        "bots":[{"id":"$ada","name":"Ada","job":"Plans the week","status":"needs_you"},{"id":"$ben","name":"Ben Two","job":"Sorts mail","status":"idle"}],
        "messages":[$messages],"tasks":[$tasks]}"""

    private val messages = """{"id":"m1","role":"user","text":"Hello","createdAt":"2026-12-23T09:00:00Z","turnId":"$turn"},
        {"id":"m2","role":"assistant","text":"The answer","createdAt":"2026-12-23T09:01:00Z","turnId":"$turn"},
        {"id":"m3","role":"assistant","text":"From the helper","createdAt":"2026-12-23T09:02:00Z","speakerBotId":"$ada","speakerName":"Ada"}"""

    @Before
    fun start() {
        compose.waitForSettings(controller)
        serve("")
        act {
            testApi = nod.api
            // These tests are about what stands at the end of a chat.
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token", unreadFirst = false)
        }
    }

    private fun serve(tasks: String) {
        nod.on("GET /api/state", state(tasks))
        act {
            connectionState = ConnectionState.Connected
            appState = ModelParser.parseState(JSONObject(state(tasks)))
            pages = mapOf(DraftStore.chatKey(null) to ChatPage(appState!!.messages, hasMore = false))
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

    private fun shows(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    // The steps behind an answer

    @Test
    fun anAnswerOpensItsStepsAndTheyAreReadAnewEachTime() {
        val steps = "GET /api/trust/entries/$turn/steps"
        nod.on(steps, """{"steps":[{"at":"2026-12-23T09:00:10Z","kind":"read","title":"Read the calendar"}],"total":1}""")
        act { open(Route.Chat(null)) }
        compose.onNodeWithText("The answer").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("What Nod did").performScrollTo().performClick()
        assertEquals(Route.Steps(turn), controller.route)
        wait { controller.setup.stepLogs[turn]?.read == true }
        compose.onNodeWithText("Read the calendar").assertExists()

        act { back() }
        assertTrue("nothing of it stays", controller.setup.stepLogs.isEmpty())
        act { setup.showSteps(turn) }
        wait { controller.setup.stepLogs[turn]?.read == true }
        assertEquals(2, nod.sent(steps).size)
    }

    @Test
    fun aMessageOfTheOwnersOffersNoSteps() {
        act { open(Route.Chat(null)) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Hello"))
        compose.onNodeWithText("Hello").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.waitFor { shows("Copy") }
        assertFalse(shows("What Nod did"))
    }

    // A schedule from a finished task

    private fun finished(extra: String = "") =
        WorkParser.parseTask(JSONObject("""{"id":"$task","title":"Compare lamps","status":"done","botId":"$ada"$extra}"""))!!

    @Test
    fun aFinishedTaskFillsTheFormAndNothingIsSentBeforeSave() {
        nod.on(
            "GET /api/tasks/$task/schedule-draft",
            """{"title":"Compare lamps","prompt":"Compare three lamps","omittedSensitive":true,"hasAttachments":false}""",
        )
        act { scheduleEditor.startFrom(finished()) }
        wait { controller.route == Route.Schedule(null) }
        val form = controller.scheduleEditor.form
        assertEquals("Compare lamps", form.title)
        assertEquals("Compare three lamps", form.prompt)
        assertEquals("the helper that did it does it again", ada, form.botId)
        assertTrue(shows("Nod left out codes"))
        assertFalse(shows("The files from back then"))
        assertTrue(nod.requests.none { it.method == "POST" })

        act { scheduleEditor.start(null) }
        assertNull("a form of its own has no notes", controller.scheduleEditor.draft)
        assertEquals("", controller.scheduleEditor.form.prompt)
    }

    @Test
    fun aTaskNodGaveAwayBecomesNodsOwnSchedule() {
        nod.on("GET /api/tasks/$task/schedule-draft", """{"title":"T","prompt":"P"}""")
        act { scheduleEditor.startFrom(finished(""","delegation":{"messageId":"m1","name":"Ada"}""")) }
        wait { controller.route == Route.Schedule(null) }
        assertNull(controller.scheduleEditor.form.botId)
    }

    @Test
    fun aDraftThatComesTooLateOrNotAtAllOpensNothing() {
        act { scheduleEditor.startFrom(finished()) }
        wait { controller.scheduleEditor.drafting == null }
        compose.waitFor { shows("Nod has no request for this task any more.") }
        assertFalse(controller.route is Route.Schedule)

        nod.on("GET /api/tasks/$task/schedule-draft", """{"title":"T","prompt":"P"}""")
        act {
            scheduleEditor.startFrom(finished())
            open(Route.Settings)
        }
        wait { controller.scheduleEditor.drafting == null }
        assertEquals(Route.Settings, controller.route)
    }

    // Helpers in Nod's chat

    private val bots = listOf("Ada" to "Plans the week", "Ben Two" to "Sorts mail", "Adam" to "Garden").map { (name, job) ->
        Bot(id = name, name = name, job = job, status = "idle", question = "", lastMessageText = "", lastMessageAt = "")
    }

    private fun offered(text: String, cursor: Int = text.length) = MentionLogic.offered(bots, MentionLogic.openAt(text, cursor)).map { it.name }

    @Test
    fun anAtSignOffersHelpersByNameAndJob() {
        assertEquals(listOf("Ada", "Ben Two", "Adam"), offered("@"))
        assertEquals(listOf("Ada", "Adam"), offered("Hello @ad"))
        assertEquals("names come before jobs", listOf("Ben Two"), offered("(@mail"))
        assertEquals(listOf("Ben Two"), offered("@ben t"))
        assertEquals("a mail address is no helper", emptyList<String>(), offered("ada@ad"))
        assertEquals(emptyList<String>(), offered("@ ada"))
        assertEquals(emptyList<String>(), offered("@Ada please"))
        assertEquals(emptyList<String>(), offered("@Ada "))
        assertEquals("where the cursor is counts", listOf("Ada", "Adam"), offered("@ad and more", cursor = 3))
        assertNull(MentionLogic.openAt("@a", 9))
    }

    @Test
    fun theChosenNameTakesThePlaceOfWhatWasTyped() {
        val text = "Ask @be about it"
        val mention = MentionLogic.openAt(text, 7)!!
        assertEquals("Ask @Ben Two about it" to 13, MentionLogic.put(text, mention, "Ben Two"))
    }

    @Test
    fun onlyNodsOwnChatOffersHelpersWhileWriting() {
        act { open(Route.Chat(null)) }
        compose.onNode(hasSetTextAction()).performTextInput("@be")
        compose.waitForIdle()
        compose.onNodeWithText("Ben Two").performClick()
        compose.waitForIdle()
        assertEquals("@Ben Two ", controller.inputs.values.first { it.isNotEmpty() })
        assertFalse(shows("Sorts mail"))

        act { open(Route.Chat(ada)) }
        compose.onNode(hasSetTextAction()).performTextInput("@be")
        compose.waitForIdle()
        assertFalse(shows("Sorts mail"))
    }

    @Test
    fun aHelpersWordsCarryItsNameAndStartARunOfTheirOwn() {
        val rows = ChatRows.of(ModelParser.parseMessages(JSONArray("[$messages]")), "Today", "Yesterday")
        assertEquals(listOf(true, true, true), rows.map { it.first })
        act { open(Route.Chat(null)) }
        compose.onNodeWithText("Ada").performClick()
        assertEquals(Route.Chat(ada), controller.route)
    }

    @Test
    fun onlyDelegatedTasksThatWaitShowInNodsChat() {
        fun tasks(vararg json: String) = AskLogic.ofHelpers(WorkParser.parseTasks(JSONArray(json.toList().toString())))
        assertEquals(1, tasks(waiting()).size)
        assertTrue(tasks("""{"id":"1","status":"needs_you","botId":"$ada","questionMessageId":"q"}""").isEmpty())
        assertTrue(tasks(waiting().replace("needs_you", "working")).isEmpty())
    }

    @Test
    fun aHelpersChoiceIsAnsweredFromNodsChatInTheHelpersName() {
        nod.on(
            around,
            """[{"id":"$ask","role":"assistant","botId":"$ada","text":"How much?","createdAt":"2026-12-23T10:00:00Z","answerChoicesPending":true,
            "answerChoices":{"multiple":false,"options":[{"id":"low","label":"Up to 20"},{"id":"mid","label":"Up to 50"}]}}]""",
        )
        nod.on("POST /api/messages", "{}")
        serve(waiting())
        act { open(Route.Chat(null)) }
        wait { controller.helperAsks[ask]?.message != null }
        assertTrue(shows("Ada has a question"))
        compose.waitFor { runCatching { compose.onNodeWithText("Up to 50").assertIsEnabled() }.isSuccess }
        compose.onNodeWithText("Up to 50").performClick()
        wait { nod.sent("POST /api/messages").isNotEmpty() && controller.answering.isEmpty() }
        val sent = nod.sent("POST /api/messages").single()
        assertEquals(ada, sent.getString("botId"))
        assertEquals(ask, sent.getString("replyToMessageId"))
        assertEquals("mid", sent.getJSONObject("questionAnswer").getJSONArray("choiceIds").getString(0))
        assertEquals("the question is read again after the answer", 2, nod.sent(around).size)
    }

    @Test
    fun aHelpersQuestionCanBeDismissedFromNodsChat() {
        nod.on(
            around,
            """[{"id":"$ask","role":"assistant","text":"How much?","createdAt":"2026-12-23T10:00:00Z","answerChoicesPending":true,
            "answerChoices":{"multiple":false,"options":[{"id":"low","label":"Up to 20"},{"id":"mid","label":"Up to 50"}]}}]""",
        )
        nod.on("POST /api/messages/$ask/dismiss?botId=$ada", "{}")
        serve(waiting())
        act { open(Route.Chat(null)) }
        wait { shows("Dismiss") }
        compose.onNodeWithText("Dismiss").performScrollTo().performClick()
        wait { nod.requests.any { it.method == "POST" } }
        assertEquals("/api/messages/$ask/dismiss?botId=$ada", nod.requests.last { it.method == "POST" }.path)
    }

    @Test
    fun aHelpersApprovalShowsWhatItWillDoAndGoesToTheHelper() {
        nod.on(
            around,
            """[{"id":"$ask","role":"assistant","botId":"$ada","text":"","createdAt":"2026-12-23T10:00:00Z",
            "approval":{"id":"ap9","state":"pending","title":"Send it to Ben","app":"Mail","slug":"mail","fields":[{"label":"To","value":"ben@example.org"}],"body":"Hi Ben","bodyCut":false}}]""",
        )
        nod.on("POST /api/messages", "{}")
        serve(waiting())
        act { open(Route.Chat(null)) }
        wait { controller.helperAsks[ask]?.message != null }
        assertTrue(shows("ben@example.org") && shows("Hi Ben") && shows("Ada needs your approval"))
        act { answerApproval(helperAsks[ask]!!.message!!, approved = false, botId = ada) }
        wait { nod.sent("POST /api/messages").isNotEmpty() && controller.answering.isEmpty() }
        val sent = nod.sent("POST /api/messages").single()
        assertEquals(ada, sent.getString("botId"))
        assertEquals(ask, sent.getString("seenMessageId"))
        assertFalse(sent.getJSONObject("approvalAnswer").getBoolean("approved"))
    }

    @Test
    fun anOpenQuestionIsAnsweredWithWordsAndTheSameWordsKeepTheirId() {
        nod.on(around, """[{"id":"$ask","role":"assistant","botId":"$ada","text":"How much?","createdAt":"2026-12-23T10:00:00Z"}]""")
        nod.on("POST /api/messages", """{"error":"Not now"}""", status = 503)
        serve(waiting())
        act { open(Route.Chat(null)) }
        wait { controller.helperAsks[ask]?.message != null }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("About 30")
        compose.mainClock.advanceTimeBy(2 * TAP_GUARD_MS)
        compose.onNodeWithText("Send answer").performSemanticsAction(SemanticsActions.OnClick)
        wait { nod.sent("POST /api/messages").size == 1 && controller.answering.isEmpty() }
        assertEquals("what was typed stays after a failure", "About 30", controller.begunAnswers[ask]?.written)
        nod.on("POST /api/messages", "{}")
        compose.mainClock.advanceTimeBy(2 * TAP_GUARD_MS)
        compose.onNodeWithText("Send answer").performSemanticsAction(SemanticsActions.OnClick)
        wait { nod.sent("POST /api/messages").size == 2 && controller.answering.isEmpty() }
        val sent = nod.sent("POST /api/messages")
        assertEquals("About 30", sent[1].getString("text"))
        assertEquals(ada, sent[1].getString("botId"))
        assertEquals(sent[0].getString("clientMessageId"), sent[1].getString("clientMessageId"))
        assertNull(controller.begunAnswers[ask])
    }

    @Test
    fun aTapOnSendAnswerCountsOnlyOnceTheButtonHasStoodStill() {
        nod.on(around, """[{"id":"$ask","role":"assistant","botId":"$ada","text":"How much?","createdAt":"2026-12-23T10:00:00Z"}]""")
        nod.on("POST /api/messages", "{}")
        serve(waiting())
        act { open(Route.Chat(null)) }
        wait { controller.helperAsks[ask]?.message != null }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("About 30")
        val button = compose.onNodeWithText("Send answer")
        button.performScrollTo()
        compose.mainClock.advanceTimeBy(2 * TAP_GUARD_MS)
        button.assertIsEnabled()
        // The chat is moved, so the button stands somewhere else.
        compose.mainClock.autoAdvance = false
        compose.onAllNodes(hasScrollAction())[0].performTouchInput {
            down(topCenter + Offset(0f, 20f))
            repeat(4) { moveBy(Offset(0f, 8f)) }
            advanceEventTime(300)
            up()
        }
        compose.mainClock.advanceTimeBy(100)
        button.assertIsNotEnabled()
        button.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(100)
        assertTrue("a tap meant for the old place", controller.answering.isEmpty() && nod.sent("POST /api/messages").isEmpty())
        compose.mainClock.advanceTimeBy(2 * TAP_GUARD_MS)
        button.assertIsEnabled()
        button.performTouchInput { click() }
        compose.mainClock.autoAdvance = true
        wait { nod.sent("POST /api/messages").size == 1 }
        assertEquals("About 30", nod.sent("POST /api/messages").single().getString("text"))
    }

    @Test
    fun hiddenCharactersInAHelpersNameAreShown() {
        nod.on(around, """[{"id":"$ask","role":"assistant","botId":"$ada","text":"How much?","createdAt":"2026-12-23T10:00:00Z"}]""")
        serve(waiting())
        act {
            appState = appState!!.copy(bots = appState!!.bots.map { if (it.id == ada) it.copy(name = "Ada\u202E") else it })
            open(Route.Chat(null))
        }
        assertTrue("on the question", shows("Ada[U+202E] has a question"))
        act { type(null, "@") }
        val names = compose.onAllNodesWithText("Ada[U+202E]").fetchSemanticsNodes().size
        assertTrue("in the picker", names >= 1)
        assertFalse(shows("Ada\u202E"))
    }

    @Test
    fun aBrowserTaskAndAnUnreadableQuestionLeadToTheHelpersChat() {
        serve(waiting(""","browserHandoff":true"""))
        act { open(Route.Chat(null)) }
        assertTrue(shows("How much may it cost?"))
        assertTrue("the browser opens without reading the helper's chat", nod.sent(around).isEmpty())
        compose.onNodeWithText("Take over the browser").performClick()
        assertEquals(Route.Browser(ask), controller.route)

        serve(waiting())
        act { open(Route.Chat(null)) }
        wait { controller.helperAsks[ask]?.error != null }
        assertTrue(shows("How much may it cost?") && shows("Open chat"))
    }

    // The quick settings tile

    @Test
    fun onlyTheSystemCanBindTheTileAndItStartsTheVoiceShortcut() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getServiceInfo(ComponentName(app, VoiceTileService::class.java), 0)
        assertTrue(info.exported)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", info.permission)

        val target: PendingIntent = VoiceTileService.target(app)
        val intent = shadowOf(target).savedIntent
        assertTrue(target.isImmutable)
        assertEquals(ShortcutRouterActivity::class.java.name, intent.component?.className)
        assertEquals("nod.client.shortcut.VOICE_MESSAGE", intent.action)
        assertNull(intent.extras)
        assertNotNull(Robolectric.buildService(VoiceTileService::class.java).create().get())
    }
}
