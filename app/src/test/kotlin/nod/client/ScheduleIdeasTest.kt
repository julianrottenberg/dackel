package nod.client

import android.Manifest
import android.os.Looper
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import nod.client.data.AppSettings
import nod.client.data.DraftStore
import nod.client.logic.ConnectionState
import nod.client.logic.ScheduleIdeaLogic
import nod.client.model.ModelParser
import nod.client.model.ScheduleIdea
import nod.client.model.WorkParser
import nod.client.net.HttpResponse
import nod.client.ui.NodController
import nod.client.ui.Route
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
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Nod's ideas for schedules: when they load, what they show, and what a tap puts into the chat. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class ScheduleIdeasTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val id = "7a2d6d2f-4444-4444-8444-444444444444"
    private val runs = "GET /api/schedule-runs?scheduleId=$id&limit=10"
    private val mainKey = DraftStore.chatKey(null)
    private val modelKey = "00000000-0000-4000-8000-00000000c001"
    private val ideas = """{"ideas":[
        {"title":"Plan the week with Ben","when":"Sunday afternoon","app":"Mail","sensitive":true},
        {"title":"Check train prices","when":"Friday morning","app":"Browser"},
        {"title":"Water the garden","when":"Every second morning"}
    ]}""".trimIndent()

    private fun stored() = WorkParser.parseSchedule(
        JSONObject(
            """{"id":"$id","title":"Morning","prompt":"Sum up the mail","kind":"recurring","cron":"0 8 * * *",
            "timeZone":"Europe/Berlin","enabled":true,"revision":4,"nextRun":"2031-07-02T06:00:00Z"}""",
        ),
    )!!

    @Before
    fun start() {
        compose.waitForSettings(controller)
        nod.on("GET /api/schedules", "[${
            """{"id":"$id","title":"Morning","prompt":"Sum up the mail","kind":"recurring","cron":"0 8 * * *",
            "timeZone":"Europe/Berlin","enabled":true,"revision":4,"nextRun":"2031-07-02T06:00:00Z"}"""
        }]")
        nod.on(
            runs,
            """{"runs":[{"id":"r1","scheduleId":"$id","scheduledFor":"2031-07-01T06:00:00Z","createdAt":"2031-07-01T06:00:01Z",
            "status":"succeeded","error":null,"messageId":null,"messagePreview":"Done."}],"nextCursor":null}""",
        )
        act {
            testApi = nod.api
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
            appState = ModelParser.parseState(JSONObject("""{"bots":[]}"""))
            work.schedules = listOf(stored())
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

    private fun openPlanned(connect: Boolean = true) {
        if (connect) {
            // The app refreshes by itself. Without an answer that would end the connection set below.
            nod.on("GET /api/state", """{"bots":[]}""")
            compose.runOnUiThread { controller.node = NodController.Companion.AlwaysRunning }
        }
        act { open(Route.Tasks) }
        if (connect) compose.runOnUiThread { controller.connectionState = ConnectionState.Connected }
        compose.onNodeWithText("Scheduled").performClick()
        compose.waitForIdle()
    }

    private fun fixedIdeas(): List<ScheduleIdea> {
        val a = compose.activity
        return listOf(
            ScheduleIdea(a.getString(R.string.schedule_idea_fixed_plan_title), a.getString(R.string.schedule_idea_fixed_plan_when), null, false),
            ScheduleIdea(a.getString(R.string.schedule_idea_fixed_recap_title), a.getString(R.string.schedule_idea_fixed_recap_when), null, false),
            ScheduleIdea(a.getString(R.string.schedule_idea_fixed_news_title), a.getString(R.string.schedule_idea_fixed_news_when), null, false),
            ScheduleIdea(a.getString(R.string.schedule_idea_fixed_price_title), a.getString(R.string.schedule_idea_fixed_price_when), null, false),
            ScheduleIdea(a.getString(R.string.schedule_idea_fixed_invoices_title), a.getString(R.string.schedule_idea_fixed_invoices_when), null, false),
            ScheduleIdea(a.getString(R.string.schedule_idea_fixed_competitors_title), a.getString(R.string.schedule_idea_fixed_competitors_when), null, false),
        )
    }

    private fun expectedFixed() = ScheduleIdeaLogic.withFixed(
        server = emptyList(),
        scheduleTitles = listOf("Morning"),
        fixed = fixedIdeas(),
        dayOfYear = LocalDate.now().dayOfYear,
    )

    @Test
    fun ideasLoadOnceWhenPlannedOpensAndAtMostOnceAnHour() {
        val now = AtomicLong(0L)
        val calls = AtomicInteger()
        val second = CountDownLatch(1)
        nod.on("GET /api/schedules/ideas") {
            if (calls.incrementAndGet() > 1) second.countDown()
            HttpResponse(200, emptyMap(), ideas)
        }
        act { clock = { now.get() } }
        act { open(Route.Tasks) }
        compose.waitForIdle()
        assertEquals("the Now tab never asks", 0, calls.get())

        openPlanned()
        wait { controller.work.ideas.size == 3 && !controller.work.ideasLoading }
        compose.waitForIdle()
        assertEquals(1, calls.get())
        assertTrue(compose.onAllNodes(hasText("Plan the week with Ben")).fetchSemanticsNodes().isNotEmpty())
        assertEquals(1, compose.onAllNodes(hasText("Mail")).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodes(hasText("Browser")).fetchSemanticsNodes().size)

        // Going back to Now and Planned again within the hour sends nothing new.
        compose.onNodeWithText("Now").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Scheduled").performClick()
        compose.waitForIdle()
        act { work.loadIdeas() }
        wait { !controller.work.ideasLoading }
        assertFalse("no second request within the hour", second.await(300, TimeUnit.MILLISECONDS))
        assertEquals(1, calls.get())

        now.addAndGet(3_600_000L)
        compose.onNodeWithText("Now").performClick()
        compose.waitForIdle()
        compose.runOnUiThread { controller.connectionState = ConnectionState.Connected }
        compose.onNodeWithText("Scheduled").performClick()
        wait { calls.get() == 2 && !controller.work.ideasLoading }
        assertTrue("a second request after an hour", second.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun emptyOrFailedAnswersTryAgainOnlyAfterTwoMinutes() {
        val calls = AtomicInteger()
        val now = AtomicLong(0L)
        nod.on("GET /api/schedules/ideas") {
            when (calls.incrementAndGet()) {
                1 -> HttpResponse(500, emptyMap(), """{"error":"No ideas today."}""")
                2 -> HttpResponse(200, emptyMap(), """{"ideas":[]}""")
                else -> HttpResponse(200, emptyMap(), ideas)
            }
        }
        act { clock = { now.get() } }
        openPlanned()
        wait { calls.get() == 1 && !controller.work.ideasLoading }
        compose.waitForIdle()
        assertTrue(controller.work.ideas.isEmpty())
        val fixed = expectedFixed()
        assertEquals(3, fixed.size)
        assertTrue("the section is there with fixed ideas", compose.onAllNodes(hasText("Ideas")).fetchSemanticsNodes().isNotEmpty())
        assertTrue("a fixed idea shows at once", compose.onAllNodes(hasText(fixed[0].title)).fetchSemanticsNodes().isNotEmpty())
        assertTrue("the error is not shown", compose.onAllNodes(hasText("No ideas today.")).fetchSemanticsNodes().isEmpty())

        now.set(119_000L)
        act { work.loadIdeas() }
        wait { !controller.work.ideasLoading }
        compose.waitForIdle()
        assertEquals("no retry before two minutes", 1, calls.get())

        now.set(120_000L)
        act { work.loadIdeas() }
        wait { calls.get() == 2 && !controller.work.ideasLoading }
        compose.waitForIdle()
        assertTrue("an empty answer keeps nothing", controller.work.ideas.isEmpty())

        now.set(239_000L)
        act { work.loadIdeas() }
        wait { !controller.work.ideasLoading }
        compose.waitForIdle()
        assertEquals("no retry before two minutes after an empty answer", 2, calls.get())

        now.set(240_000L)
        act { work.loadIdeas() }
        wait { calls.get() == 3 && controller.work.ideas.size == 3 && !controller.work.ideasLoading }
    }

    @Test
    fun ideasWaitForTheConnection() {
        val calls = AtomicInteger()
        nod.on("GET /api/schedules/ideas") {
            calls.incrementAndGet()
            HttpResponse(200, emptyMap(), """{"ideas":[{"title":"Plan with Ben","when":"Friday"}]}""")
        }
        act { connectionState = ConnectionState.Failed("No way through") }
        openPlanned(connect = false)
        compose.waitForIdle()
        assertEquals("nothing is asked while not connected", 0, calls.get())

        act { connectionState = ConnectionState.Connected }
        wait { calls.get() == 1 && controller.work.ideas.size == 1 && !controller.work.ideasLoading }
    }

    @Test
    fun fixedIdeasShowWithoutARequestWhenNotConnected() {
        val calls = AtomicInteger()
        val called = CountDownLatch(1)
        nod.on("GET /api/schedules/ideas") {
            calls.incrementAndGet()
            called.countDown()
            HttpResponse(200, emptyMap(), ideas)
        }
        act { connectionState = ConnectionState.Failed("No way through") }
        openPlanned(connect = false)
        compose.waitForIdle()
        assertFalse("no request while not connected", called.await(200, TimeUnit.MILLISECONDS))
        val expected = expectedFixed()
        assertTrue(compose.onAllNodes(hasText("Ideas")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasText(expected[0].title)).fetchSemanticsNodes().isNotEmpty())
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(expected[2].title))
        assertTrue(compose.onAllNodes(hasText(expected[2].title)).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun ideaAppsShowTheirProperNames() {
        nod.on(
            "GET /api/schedules/ideas",
            """{"ideas":[{"title":"Team sync","when":"Monday","app":"googlecalendar"},{"title":"Ping","when":"Tuesday","app":"mybot"}]}""",
        )
        openPlanned()
        wait { controller.work.ideas.size == 2 && !controller.work.ideasLoading }
        compose.waitForIdle()
        compose.onNodeWithText("Google Calendar").assertExists()
        compose.onNodeWithText("Mybot").assertExists()
    }

    @Test
    fun aTapWithoutWhenLeavesOutTheComma() {
        nod.on("GET /api/schedules/ideas", """{"ideas":[{"title":"Call Ben","app":"gmail"}]}""")
        openPlanned()
        wait { controller.work.ideas.size == 1 && !controller.work.ideasLoading }
        compose.waitForIdle()
        compose.onNodeWithText("Call Ben").performClick()
        wait { controller.route == Route.Chat(null) && controller.inputs[mainKey]?.contains("Call Ben") == true }
        assertEquals(
            "Help me schedule this: Call Ben. Ask me one question at a time for anything you need.",
            controller.inputs[mainKey],
        )
        assertTrue(nod.sent("POST /api/messages").isEmpty())
    }

    @Test
    fun aTapPutsThePromptIntoNodsChatAndSendsNothing() {
        nod.on("GET /api/schedules/ideas", ideas)
        openPlanned()
        wait { controller.work.ideas.size == 3 && !controller.work.ideasLoading }
        compose.waitForIdle()
        compose.onNodeWithText("Reads private things").assertExists()
        compose.onNodeWithText("Check train prices").performClick()
        wait { controller.route == Route.Chat(null) && controller.inputs[mainKey]?.contains("Help me schedule this: Check train prices, Friday morning.") == true }
        assertEquals(
            "Help me schedule this: Check train prices, Friday morning. Ask me one question at a time for anything you need.",
            controller.inputs[mainKey],
        )
        wait { controller.composerWanted == 0L }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        assertTrue("nothing is sent", nod.sent("POST /api/messages").isEmpty())
    }

    @Test
    fun whatIsTypedAfterAnIdeaStandsBehindIt() {
        nod.on("GET /api/schedules/ideas", """{"ideas":[{"title":"Call Ben"}]}""")
        openPlanned()
        wait { controller.work.ideas.size == 1 && !controller.work.ideasLoading }
        compose.onNodeWithText("Call Ben").performClick()
        wait { controller.route == Route.Chat(null) && controller.composerWanted == 0L }
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput(" On Friday")
        field.performTextInput(", please.")
        compose.waitForIdle()
        assertEquals(
            "Help me schedule this: Call Ben. Ask me one question at a time for anything you need. On Friday, please.",
            controller.inputs[mainKey],
        )
        // A draft that comes back later is no different.
        act { inputs[mainKey] = "Ask Ada" }
        field.performTextInput(" first")
        compose.waitForIdle()
        assertEquals("Ask Ada first", controller.inputs[mainKey])
    }

    @Test
    fun aScheduleShowsTheNameOfItsModel() {
        val calls = AtomicInteger()
        nod.on("GET /api/models") {
            calls.incrementAndGet()
            HttpResponse(
                200,
                emptyMap(),
                """{"connections":[{"id":"$modelKey","provider":"anthropic","method":"api_key","label":"","status":"connected",
                    "models":[{"id":"small-1-5","name":"Small 1.5","efforts":["low"]}]}],"routes":{"schedule":null},"backups":[]}""",
            )
        }
        openPlanned()
        compose.waitForIdle()
        assertEquals("without a model of its own nothing asks for the names", 0, calls.get())

        nod.on(
            "GET /api/schedules",
            """[{"id":"$id","title":"Morning","prompt":"Sum up the mail","kind":"recurring","cron":"0 8 * * *","timeZone":"Europe/Berlin",
                "enabled":true,"revision":5,"nextRun":"2031-07-02T06:00:00Z",
                "model":{"connectionId":"$modelKey","modelId":"small-1-5","effort":"low"}}]""",
        )
        act { viewModelScope.launch { work.loadSchedules() } }
        wait { controller.work.schedules?.single()?.model != null }
        act { connectionState = ConnectionState.Connected }
        wait { compose.onAllNodes(hasText("Small 1.5")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, calls.get())
    }

    @Test
    fun typedTextStaysWhenAnIdeaIsAdded() {
        nod.on("GET /api/schedules/ideas", ideas)
        act { inputs[mainKey] = "Ben wrote this first" }
        openPlanned()
        wait { controller.work.ideas.size == 3 && !controller.work.ideasLoading }
        compose.waitForIdle()
        compose.onNodeWithText("Plan the week with Ben").performClick()
        wait { controller.route == Route.Chat(null) && controller.inputs[mainKey]?.contains("Help me schedule this:") == true }
        assertEquals(
            "Ben wrote this first\n\n" +
                "Help me schedule this: Plan the week with Ben, Sunday afternoon. Ask me one question at a time for anything you need.",
            controller.inputs[mainKey],
        )
        assertTrue(nod.sent("POST /api/messages").isEmpty())
    }

    @Test
    fun longAndStrangeIdeaTextIsShortPlainAndSafe() {
        val title = "**Plan** [Ben](https://example.org) " + "x".repeat(300) + "\n\u202E"
        val whenText = "Every\n morning\t" + "y".repeat(150)
        val app = "z".repeat(100)
        val json = JSONObject().put(
            "ideas",
            org.json.JSONArray().put(
                JSONObject().put("title", title).put("when", whenText).put("app", app).put("sensitive", true),
            ),
        ).toString()
        nod.on("GET /api/schedules/ideas", json)
        openPlanned()
        wait { controller.work.ideas.size == 1 && !controller.work.ideasLoading }
        compose.waitForIdle()
        val idea = controller.work.ideas.single()
        assertEquals(200, idea.title.length)
        assertEquals(100, idea.whenText.length)
        assertEquals(60, idea.app!!.length)
        assertFalse(idea.title.any { it == '\n' || it == '\u202E' })
        assertTrue(idea.title.startsWith("**Plan** [Ben](https://example.org) "))
        assertTrue("kept as plain text", compose.onAllNodes(hasText(idea.title)).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText(idea.title).performClick()
        wait { controller.route == Route.Chat(null) && controller.inputs[mainKey]?.contains("Help me schedule this:") == true }
        assertTrue(controller.inputs[mainKey]!!.contains("**Plan** [Ben](https://example.org) "))
        assertTrue(nod.sent("POST /api/messages").isEmpty())
    }

    @Test
    fun aSlowIdeaRequestDoesNotBlockOtherRequestsAndSurvivesLeavingTheTab() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        nod.on("GET /api/schedules/ideas") {
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
            HttpResponse(200, emptyMap(), """{"ideas":[{"title":"Plan with Ben","when":"Friday"}]}""")
        }
        val fresh = """[{"id":"$id","title":"Garden","prompt":"Sum up the mail","kind":"recurring","cron":"0 8 * * *",
            "timeZone":"Europe/Berlin","enabled":true,"revision":4,"nextRun":"2031-07-02T06:00:00Z"}]"""
        nod.on("GET /api/schedules", fresh)
        openPlanned()
        assertTrue("the idea request started", started.await(10, TimeUnit.SECONDS))
        act { open(Route.Chats) }
        act {
            viewModelScope.launch { work.loadSchedules() }
        }
        wait { controller.work.schedules?.firstOrNull()?.title == "Garden" }
        assertTrue("still loading while the other answer arrives", controller.work.ideasLoading)
        release.countDown()
        wait { controller.work.ideas.size == 1 && !controller.work.ideasLoading }
        assertEquals("Plan with Ben", controller.work.ideas.single().title)
    }

    @Test
    fun ideasGoAwayWithTheServer() {
        nod.on("GET /api/schedules/ideas", ideas)
        openPlanned()
        wait { controller.work.ideas.size == 3 && !controller.work.ideasLoading }
        compose.runOnUiThread { controller.forgetServer() }
        compose.waitForIdle()
        assertTrue(controller.work.ideas.isEmpty())
        assertTrue(controller.work.ideasLoading.not())
        val calls = AtomicInteger()
        nod.on("GET /api/schedules/ideas") {
            calls.incrementAndGet()
            HttpResponse(200, emptyMap(), ideas)
        }
        act { work.loadIdeas() }
        wait { calls.get() == 1 && controller.work.ideas.size == 3 && !controller.work.ideasLoading }
    }
}
