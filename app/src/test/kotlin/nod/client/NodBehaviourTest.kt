package nod.client

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import nod.client.logic.ConnectionState
import nod.client.model.ModelParser
import nod.client.data.AppSettings
import nod.client.net.HttpResponse
import nod.client.net.NodApiClient
import nod.client.model.PreferencesParser
import nod.client.net.appVersion
import nod.client.notify.QuietPrefsStore
import nod.client.notify.AlertStore
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.SettingsPage
import nod.client.ui.SetupPage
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Nod's behaviour, a task's page and the word about a newer app, against a made-up server. */
@RunWith(RobolectricTestRunner::class)
class NodBehaviourTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val phone = NodApiClient(nod, "phone_" + "a".repeat(43))
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private var now = 1_000_000_000_000L

    /** The door's answer: the six fields and no more. */
    private fun preferences(paused: Boolean = true, quiet: Boolean = true) =
        """{"quietHoursEnabled":$quiet,"quietStart":"22:00","quietEnd":"08:00","timeZone":"Europe/Berlin","proactivePaused":$paused,"speechReply":"auto"}"""

    @Before
    fun start() {
        compose.waitForSettings(controller)
        act {
            // The phone's memory of when it last asked outlives a test.
            setup.update.clear()
            testApi = phone
            clock = { now }
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        }
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    private fun wait(what: () -> Boolean) = compose.waitFor { compose.runOnUiThread(what) }

    /** The notice is taken off the controller as soon as it is on the screen, so the screen is asked. */
    private fun said(id: Int) =
        compose.waitFor { compose.onAllNodesWithText(compose.activity.getString(id)).fetchSemanticsNodes().isNotEmpty() }

    private fun openBehaviour() {
        nod.on("GET /phone/api/preferences", preferences())
        act { open(Route.Setup(SetupPage.NOD)) }
        wait { controller.setup.behaviour.desk.data != null }
    }

    @Test
    fun aChangeShowsAtOnceAndSendsOnlyThatField() {
        openBehaviour()
        nod.on("PATCH /phone/api/preferences", preferences(paused = false))
        act { setup.behaviour.change(JSONObject().put("proactivePaused", false)) }
        assertFalse(controller.setup.behaviour.desk.data!!.proactivePaused)
        wait { controller.setup.behaviour.desk.busy.isEmpty() }
        assertEquals("""{"proactivePaused":false}""", nod.sent("PATCH /phone/api/preferences").single().toString())
    }

    @Test
    fun theVoiceOfNodsVoiceMessagesIsChosenFromWhatTheServerHas() {
        nod.on(
            "GET /phone/api/speech",
            """{"transcription":true,"defaultVoice":"kokoro:one","voices":[
            {"id":"kokoro:one","name":"One","engine":"kokoro","language":"en"},{"id":"openai:two","name":"Two","engine":"openai"}]}""",
        )
        nod.on("GET /phone/api/state", "{}")
        openBehaviour()
        // A check that began before may still report that nobody answered.
        wait {
            if (controller.connectionState != ConnectionState.Connected) controller.connectionState = ConnectionState.Connected
            controller.setup.behaviour.speech != null
        }
        nod.on("PATCH /phone/api/preferences", preferences().dropLast(1) + ""","speechVoice":"openai:two"}""")
        compose.onNodeWithText(compose.activity.getString(R.string.nod_voice)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Two", substring = true).performClick()
        wait { nod.sent("PATCH /phone/api/preferences").isNotEmpty() && controller.setup.behaviour.desk.busy.isEmpty() }
        assertEquals("""{"speechVoice":"openai:two"}""", nod.sent("PATCH /phone/api/preferences").single().toString())
        assertEquals("openai:two", controller.setup.behaviour.desk.data?.speechVoice)
    }

    @Test
    fun theBackgroundChecksAskAgainAfterAChange() {
        val context = RuntimeEnvironment.getApplication()
        var asked = 0
        fun hours() = QuietPrefsStore(context).preferences(now) { asked++; PreferencesParser.parse(JSONObject(preferences())) }
        hours()
        hours()
        assertEquals("kept between two checks", 1, asked)
        openBehaviour()
        nod.on("PATCH /phone/api/preferences", preferences(quiet = false))
        act { setup.behaviour.change(JSONObject().put("quietHoursEnabled", false)) }
        wait { controller.setup.behaviour.desk.busy.isEmpty() }
        hours()
        assertEquals("not kept over a change", 2, asked)
        AlertStore(context).clear()
        hours()
        assertEquals("not kept for the next server", 3, asked)
    }

    @Test
    fun theLastWishCountsWhileTheFirstIsOnItsWay() {
        openBehaviour()
        val gate = java.util.concurrent.CountDownLatch(1)
        nod.on("PATCH /phone/api/preferences") {
            gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
            HttpResponse(200, emptyMap(), preferences(quiet = nod.sent("PATCH /phone/api/preferences").last().getBoolean("quietHoursEnabled")))
        }
        act { setup.behaviour.change(JSONObject().put("quietHoursEnabled", false)) }
        act { setup.behaviour.change(JSONObject().put("quietHoursEnabled", true)) }
        assertTrue(controller.setup.behaviour.desk.data!!.quietHoursEnabled)
        gate.countDown()
        wait { nod.sent("PATCH /phone/api/preferences").size == 2 && controller.setup.behaviour.desk.busy.isEmpty() }
        assertTrue(controller.setup.behaviour.desk.data!!.quietHoursEnabled)
    }

    @Test
    fun aRefusedChangeGoesBack() {
        openBehaviour()
        nod.on("PATCH /phone/api/preferences", """{"error":"The phone may not do this.","code":"not_allowed"}""", status = 403)
        nod.on("GET /phone/api/preferences") { HttpResponse(500, emptyMap(), "{}") }
        act { setup.behaviour.change(JSONObject().put("quietHoursEnabled", false)) }
        wait { controller.setup.behaviour.desk.busy.isEmpty() }
        said(R.string.server_needs_update)
        assertTrue("back as it was", controller.setup.behaviour.desk.data!!.quietHoursEnabled)
    }

    @Test
    fun anOlderDoorSaysTheServerNeedsAnUpdate() {
        nod.on("GET /phone/api/preferences", """{"error":"The phone may not do this."}""", status = 403)
        act { open(Route.Setup(SetupPage.NOD)) }
        wait { controller.setup.behaviour.desk.error != null }
        compose.onNodeWithText(compose.activity.getString(R.string.server_needs_update)).assertIsDisplayed()
    }

    @Test
    fun thePageSaysWhatProactiveWorkCosts() {
        openBehaviour()
        compose.onNodeWithText(compose.activity.getString(R.string.nod_proactive_text)).performScrollTo().assertIsDisplayed()
    }

    // The task page

    private val task = """{"id":"t1","title":"Find a train","status":"working","now":"Looking","result":"","question":null,""" +
        """"waitingFor":[],"nextCheck":null,"updatedAt":"2026-12-20T10:00:00.000Z","closedAt":null,"doneWhen":"A ticket is chosen"}"""

    @Test
    fun aTaskShowsWhatHappenedStepByStep() {
        nod.on(
            "GET /phone/api/tasks/t1",
            """{"task":$task,"events":[{"id":"e1","type":"step","summary":"Comparing fares","site":null,"runId":null,""" +
                """"parentRunId":null,"createdAt":"2026-12-20T10:00:00.000Z"}]}""",
        )
        act { open(Route.Task("t1")) }
        wait { controller.setup.tasks.desk.data != null }
        compose.onNodeWithText("Comparing fares").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Find a train").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.task_go_to_chat)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.task_stop_this)).performScrollTo().assertIsDisplayed()
        act { back() }
        assertNull("the story is not kept", controller.setup.tasks.desk.data)
    }

    private fun openTask(json: String) {
        nod.on("GET /phone/api/tasks/t1", """{"task":$json,"events":[]}""")
        act { open(Route.Task("t1")) }
        wait { controller.setup.tasks.desk.data != null }
    }

    @Test
    fun aFinishedTaskCanBecomeAScheduleAndLeadsToItsResult() {
        openTask("""{"id":"t1","title":"Find a train","status":"done","messageId":"m1","finishMessageId":"m9","updatedAt":"2026-12-20T10:00:00Z"}""")
        compose.onNodeWithText(compose.activity.getString(R.string.schedule_from_task)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.task_go_to_chat)).performScrollTo().performClick()
        assertEquals("m9", (controller.route as Route.Chat).askId)
    }

    @Test
    fun aTaskThatNeedsTheBrowserOpensIt() {
        openTask("""{"id":"t1","title":"Log in","status":"needs_you","questionMessageId":"q1","browserHandoff":true,"updatedAt":"2026-12-20T10:00:00Z"}""")
        compose.onNodeWithText(compose.activity.getString(R.string.browser_open)).performScrollTo().performClick()
        assertEquals(Route.Browser("q1"), controller.route)
    }

    @Test
    fun preparedWorkOpensOnThePhone() {
        val id = "0b6cf1d2-1111-4222-8333-444455556666"
        nod.on("GET /phone/api/prepared/$id", """{"id":"$id","title":"Reply to Ada","draft":"Dear Ada, **yes**.","unknowns":["Is Friday free?"],"sources":[{"label":"Mail from Ada","url":"https://example.org/m"},{"label":"Notes"}],"state":"resolved","updatedAt":"2026-12-20T10:00:00Z"}""")
        act { assertTrue(openOwnLink("/prepared/$id")) }
        wait { controller.setup.prepared.desk.data != null }
        compose.onNodeWithText("Dear Ada, **yes**.").assertIsDisplayed()
        compose.onNodeWithText("• Is Friday free?").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mail from Ada").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.prepared_resolved)).assertExists()
        act { back() }
        assertNull(controller.setup.prepared.desk.data)
    }

    @Test
    fun theOfferToKeepChatsComesOnceAndLeadsToItsSetting() {
        act { appState = ModelParser.parseState(JSONObject("""{"threadId":"t1","bots":[],"messages":[]}""")) }
        compose.onNodeWithText(compose.activity.getString(R.string.keep_chats_offer_yes)).performClick()
        assertEquals(Route.Page(SettingsPage.PRIVACY), controller.route)
        assertEquals("the switch stays the owner's", false, controller.settings?.keepChats)
        act { back() }
        compose.onNodeWithText(compose.activity.getString(R.string.keep_chats_offer)).assertDoesNotExist()
    }

    // A newer app

    private fun check() = act { setup.update.check(phone) }

    private fun asked() = nod.requests.count { it.path == "/phone/app-version" }

    /** The app may have asked by itself while it started. That was two days ago from here on. */
    private fun twoDaysLater(): Int {
        now += 48 * 3_600_000L
        return asked()
    }

    @Test
    fun aNewerVersionIsMentionedAndAskedForOnceADay() {
        nod.on("GET /phone/app-version", """{"code":999,"name":"9.9.0"}""")
        val before = twoDaysLater()
        check()
        wait { controller.setup.update.newer == "9.9.0" }
        now += 60_000
        check()
        assertEquals(before + 1, asked())
        now += 24 * 3_600_000L
        nod.on("GET /phone/app-version", """{"code":1,"name":"0.0.1"}""")
        check()
        wait { controller.setup.update.newer == null }
        assertEquals(before + 2, asked())
    }

    @Test
    fun aFailedQuestionIsAskedAgainWithinTheHour() {
        nod.on("GET /phone/app-version", "{}", status = 502)
        val before = twoDaysLater()
        check()
        wait { asked() == before + 1 }
        compose.waitForIdle()
        nod.on("GET /phone/app-version", """{"code":999,"name":"9.9.0"}""")
        now += 61 * 60_000L
        // The first question may still be putting its answer away. It asks once that is done.
        wait {
            controller.setup.update.check(phone)
            controller.setup.update.newer == "9.9.0"
        }
    }

    @Test
    fun anOlderDoorMeansNoHintAndNoError() {
        nod.on("GET /phone/app-version", """{"error":"The phone may not do this."}""", status = 403)
        val before = twoDaysLater()
        check()
        wait { asked() == before + 1 }
        compose.waitForIdle()
        assertNull(controller.setup.update.newer)
        assertNull(controller.notice)
    }

    @Test
    fun aPhoneWithoutItsOwnKeyDoesNotAsk() {
        val before = twoDaysLater()
        act { setup.update.check(nod.api) }
        compose.waitForIdle()
        assertEquals(before, asked())
    }

    @Test
    fun onlyANumberAndAPlainNameAreRead() {
        for (body in listOf("""{"code":999}""", """{"code":0,"name":"1"}""", """{"code":999,"name":"see https://example.org"}""", "x")) {
            nod.on("GET /phone/app-version", body)
            assertNull(body, runCatching { phone.appVersion() }.getOrNull())
        }
        nod.on("GET /phone/app-version", """{"code":15,"name":"0.14.0"}""")
        assertNotNull(phone.appVersion())
    }

    @Test
    fun theHintStandsInSettings() {
        nod.on("GET /phone/app-version", """{"code":999,"name":"9.9.0"}""")
        twoDaysLater()
        check()
        wait { controller.setup.update.newer != null }
        act { open(Route.Settings) }
        compose.onNodeWithText(compose.activity.getString(R.string.app_version_available, "9.9.0")).assertIsDisplayed()
    }

    // The voice shortcut

    @Test
    fun aVoiceShortcutSaysWhenTheServerCannotTranscribe() {
        nod.on("GET /phone/api/speech", """{"transcription":false}""")
        nod.on("GET /phone/api/state", "{}")
        act {
            voiceWanted = System.currentTimeMillis()
            loadSpeech()
        }
        said(R.string.voice_no_transcription)
    }
}
