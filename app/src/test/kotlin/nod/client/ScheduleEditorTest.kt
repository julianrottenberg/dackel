package nod.client

import android.Manifest
import android.os.Looper
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.R
import nod.client.model.AgentParser
import nod.client.model.ModelParser
import nod.client.model.ModelSelection
import nod.client.model.WorkParser
import nod.client.net.TransportException
import nod.client.net.HttpResponse
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.ScheduleEditor
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
import java.time.Duration
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Making and changing schedules, and their past runs, against a made-up server. */
@RunWith(RobolectricTestRunner::class)
class ScheduleEditorTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val editor: ScheduleEditor get() = controller.scheduleEditor

    private val ada = "6f1c5c1e-2222-4222-8222-222222222222"
    private val id = "7a2d6d2f-4444-4444-8444-444444444444"
    private val runs = "GET /api/schedule-runs?scheduleId=$id&limit=10"

    private val keys = "00000000-0000-4000-8000-00000000c001"
    private val big = """{"connectionId":"$keys","modelId":"big","effort":"high"}"""
    private val small = """{"connectionId":"$keys","modelId":"small","effort":"low"}"""

    private val models = """
        {"connections":[
          {"id":"$keys","provider":"anthropic","method":"api_key","label":"","status":"connected","keyEnding":"x7Qa","models":[
            {"id":"big","name":"Big","efforts":["low","medium","high"]},
            {"id":"small","name":"Small","efforts":["off","low"]}]}],
         "selection":{"connectionId":"$keys","modelId":"big","effort":"medium"},
         "routes":{"schedule":null},"backups":[],"light":{"connectionId":"$keys","modelId":"small","effort":"low"}}
    """.trimIndent()

    private fun schedule(revision: Int, title: String = "Morning", model: String? = null): String {
        val extra = if (model == null) "" else ""","model":$model"""
        return """{"id":"$id","title":"$title","prompt":"Sum up the mail","kind":"recurring","cron":"0 8 * * *",
         "timeZone":"Europe/Berlin","enabled":true,"revision":$revision,"nextRun":"2031-07-02T06:00:00Z","botId":"$ada"$extra}"""
    }

    @Before
    fun start() {
        compose.waitForSettings(controller)
        nod.on("GET /api/schedules", "[${schedule(4)}]")
        nod.on(
            runs,
            """{"runs":[{"id":"r1","scheduleId":"$id","scheduledFor":"2031-07-01T06:00:00Z","createdAt":"2031-07-01T06:00:01Z",
            "status":"succeeded","error":null,"messageId":"m9","messagePreview":"The garden needs water."}],"nextCursor":null}""",
        )
        act {
            testApi = nod.api
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
            appState = ModelParser.parseState(JSONObject("""{"bots":[{"id":"$ada","name":"Ada","status":"idle"}]}"""))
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

    private fun stored(json: String = schedule(4)) = WorkParser.parseSchedule(JSONObject(json))!!

    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    @Test
    fun aNewScheduleIsMadeOnlyOnSave() {
        nod.on("POST /api/schedules", schedule(1))
        act { editor.start(null) }
        assertEquals(Route.Schedule(null), controller.route)
        tap("Create schedule")
        compose.onNodeWithText("Give it a name.").assertExists()
        compose.onNodeWithText("Say what Nod should do.").assertExists()
        assertTrue("nothing is sent while something is missing", nod.sent("POST /api/schedules").isEmpty())

        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Plants")
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("Water the plants")
        tap("Ada")
        tap("Weekdays")
        val nine = java.time.LocalTime.of(9, 0)
            .format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))
        compose.onNodeWithText("Weekdays at $nine").assertExists()
        tap("Create schedule")
        wait { controller.route !is Route.Schedule }

        val made = nod.sent("POST /api/schedules").single()
        assertEquals(setOf("kind", "cron", "timeZone", "title", "prompt", "botId"), made.keys().asSequence().toSet())
        assertEquals("Plants", made.getString("title"))
        assertEquals("Water the plants", made.getString("prompt"))
        assertEquals("recurring", made.getString("kind"))
        assertEquals("0 9 * * 1-5", made.getString("cron"))
        assertEquals(ZoneId.systemDefault().id, made.getString("timeZone"))
        assertEquals(ada, made.getString("botId"))
        wait { controller.work.schedules?.size == 1 }
    }

    @Test
    fun aChangeCarriesItsRevisionAndAConflictSaysSo() {
        val patches = AtomicInteger()
        nod.on("PATCH /api/schedules/$id") {
            if (patches.incrementAndGet() == 1) {
                HttpResponse(409, emptyMap(), """{"error":"The schedule changed. Review it before asking again."}""")
            } else {
                HttpResponse(200, emptyMap(), schedule(6, "Garden"))
            }
        }
        act { editor.start(stored()) }
        assertEquals(Route.Schedule(id), controller.route)
        wait { editor.runs != null }
        compose.onNodeWithText("The garden needs water.").assertExists()

        // Someone else changed the prompt meanwhile.
        nod.on("GET /api/schedules", "[${schedule(5)}]")
        act { editor.change { it.copy(title = "Garden") } }
        tap("Save")
        wait { editor.error != null }
        compose.onNodeWithText("This schedule changed somewhere else. Save again to replace that change with yours.").assertExists()
        assertEquals(Route.Schedule(id), controller.route)
        assertEquals("Garden", editor.form.title)

        tap("Save")
        wait { controller.route !is Route.Schedule }
        val sent = nod.sent("PATCH /api/schedules/$id")
        assertEquals(listOf(4, 5), sent.map { it.getInt("expectedRevision") })
        for (body in sent) assertEquals(setOf("title", "expectedRevision"), body.keys().asSequence().toSet())
    }

    @Test
    fun nothingChangedSendsNothing() {
        act { editor.start(stored()) }
        tap("Save")
        wait { controller.route !is Route.Schedule }
        assertTrue(nod.sent("PATCH /api/schedules/$id").isEmpty())
    }

    @Test
    fun theNextRunIsAskedForWhenTheTimeMoves() {
        nod.on("POST /api/schedules/$id/preview", """{"nextRun":"2031-07-02T05:00:00Z"}""")
        act { editor.start(stored()) }
        act { editor.change { it.copy(hour = 7) } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        wait { editor.nextRun == "2031-07-02T05:00:00Z" }
        val asked = nod.sent("POST /api/schedules/$id/preview").single()
        assertEquals("0 7 * * *", asked.getString("cron"))
        assertEquals("Europe/Berlin", asked.getString("timeZone"))
        assertEquals(setOf("cron", "timeZone"), asked.keys().asSequence().toSet())

        // A one-off time is another kind; Nod's preview can't judge it before Save.
        tap("Once")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        compose.waitForIdle()
        assertNull(editor.nextRun)
        assertEquals(1, nod.sent("POST /api/schedules/$id/preview").size)
    }

    @Test
    fun aRunOpensItsAnswerInTheChat() {
        act { editor.start(stored()) }
        wait { editor.runs != null }
        tap("Show in chat")
        assertEquals(Route.Chat(ada, messageId = "m9"), controller.route)
    }

    @Test
    fun theTasksPageOpensTheEditor() {
        act {
            work.schedules = listOf(stored())
            open(Route.Tasks)
        }
        compose.onNodeWithText("Scheduled").performClick()
        compose.onNodeWithText("New schedule").performClick()
        assertEquals(Route.Schedule(null), controller.route)
        act { back() }
        compose.onNodeWithText("Scheduled").performClick()
        compose.onNodeWithText("Morning").performClick()
        assertEquals(Route.Schedule(id), controller.route)
        assertEquals("Sum up the mail", editor.form.prompt)
    }

    @Test
    fun sampleSchedulesChangeOnThePhoneOnly() {
        act {
            sampleMode = true
            work.schedules = listOf(stored())
            editor.start(null)
            editor.change { it.copy(title = "Plants", prompt = "Water the plants") }
            editor.save()
        }
        assertEquals("Plants", controller.work.schedules?.first()?.title)
        act {
            editor.start(stored())
            editor.change { it.copy(title = "Garden") }
            editor.save()
        }
        assertEquals(listOf("Plants", "Garden"), controller.work.schedules?.map { it.title })
        assertTrue(nod.requests.none { it.path.startsWith("/api/schedule") })
    }

    @Test
    fun aNewScheduleSendsItsChosenModelInThePost() {
        nod.on("GET /api/models", models)
        nod.on("POST /api/schedules", schedule(1, model = big))
        act { editor.start(null) }
        assertTrue("models load only when the row opens", nod.sent("GET /api/models").isEmpty())
        compose.onAllNodes(androidx.compose.ui.test.hasText("As usual")).fetchSemanticsNodes().let {
            assertEquals("the row starts as usual", 1, it.size)
        }
        tap("As usual")
        wait { controller.setup.helpers.models.data != null }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, nod.sent("GET /api/models").size)
        compose.onNodeWithText("Big").performClick()
        compose.waitForIdle()
        assertEquals(ModelSelection(keys, "big", "medium"), editor.form.model)

        act { editor.change { it.copy(title = "Plants", prompt = "Water the plants") } }
        tap("Create schedule")
        wait { controller.route !is Route.Schedule }
        val made = nod.sent("POST /api/schedules").single()
        assertEquals(setOf("kind", "cron", "timeZone", "title", "prompt", "model"), made.keys().asSequence().toSet())
        val sentModel = made.getJSONObject("model")
        assertEquals(keys, sentModel.getString("connectionId"))
        assertEquals("big", sentModel.getString("modelId"))
        assertEquals("medium", sentModel.getString("effort"))
    }

    @Test
    fun openingTheModelRowLoadsTheListAndShowsItsError() {
        nod.on("GET /api/models", """{"error":"Models are away."}""", 500)
        act { editor.start(null) }
        assertTrue(nod.sent("GET /api/models").isEmpty())
        tap("As usual")
        wait { controller.setup.helpers.models.error != null }
        compose.waitForIdle()
        assertTrue("the picker's own error state", compose.onAllNodes(androidx.compose.ui.test.hasText("Models are away.")).fetchSemanticsNodes().isNotEmpty())
        nod.on("GET /api/models", models)
        tap("Retry")
        wait { controller.setup.helpers.models.data != null }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Choose a model").assertExists()
        compose.onNodeWithText("Big").assertExists()
        assertEquals(2, nod.sent("GET /api/models").size)
    }

    @Test
    fun aFailedModelLoadDoesNotOpenThePickerByItselfLater() {
        nod.on("GET /api/models", """{"error":"Models are away."}""", 500)
        act { editor.start(null) }
        tap("As usual")
        wait { controller.setup.helpers.models.error != null }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Choose a model")).fetchSemanticsNodes().size)
        nod.on("GET /api/models", models)
        act { setup.helpers.models.refresh() }
        wait { controller.setup.helpers.models.data != null }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("still no picker after another load", 0, compose.onAllNodes(androidx.compose.ui.test.hasText("Choose a model")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Big")).fetchSemanticsNodes().size)
    }

    @Test
    fun theChosenModelRowUsesTheListAndKeepsAnUnknownOneAsItsId() {
        nod.on("GET /api/models", models)
        val gone = """{"connectionId":"$keys","modelId":"gone","effort":"high"}"""
        act { editor.start(stored(schedule(4, model = gone))) }
        assertEquals("the id is shown before the list is read", "gone", editor.form.model?.modelId)
        compose.onNodeWithText("gone").performScrollTo().assertExists()
        compose.onNodeWithText("gone").performScrollTo().performClick()
        wait { controller.setup.helpers.models.data != null }
        compose.waitForIdle()
        compose.onNodeWithText("gone").assertExists()
        compose.onNodeWithText("This model isn't connected any more").assertExists()
        act { editor.change { it.copy(title = "Garden") } }
        nod.on("PATCH /api/schedules/$id", schedule(5, "Garden", gone))
        tap("Save")
        wait { controller.route !is Route.Schedule }
        assertEquals(setOf("title", "expectedRevision"), nod.sent("PATCH /api/schedules/$id").single().keys().asSequence().toSet())
        assertTrue("the unknown model stays unless changed", nod.sent("PUT /api/schedules/$id/model").isEmpty())
    }

    @Test
    fun onlyTheModelChangedSendsOnlyThePut() {
        val put = AtomicInteger()
        nod.on("PUT /api/schedules/$id/model") { request ->
            val sent = JSONObject(String(request.body!!))
            assertEquals(setOf("model"), sent.keys().asSequence().toSet())
            assertEquals(put.incrementAndGet(), 1)
            val model = if (sent.isNull("model")) JSONObject.NULL else sent.getJSONObject("model")
            HttpResponse(200, emptyMap(), schedule(4, model = if (model == JSONObject.NULL) null else model.toString()))
        }
        act { editor.start(stored(schedule(4, model = big))) }
        wait { editor.runs != null }
        act { editor.change { it.copy(model = ModelSelection(keys, "small", "low")) } }
        tap("Save")
        wait { controller.route !is Route.Schedule }
        assertTrue(nod.sent("PATCH /api/schedules/$id").isEmpty())
        assertTrue(nod.sent("POST /api/schedules").isEmpty())
        val sent = nod.sent("PUT /api/schedules/$id/model").single()
        assertEquals("small", sent.getJSONObject("model").getString("modelId"))
        assertEquals("low", sent.getJSONObject("model").getString("effort"))
    }

    @Test
    fun theModelCanBeSetBackToAsUsual() {
        nod.on("PUT /api/schedules/$id/model", schedule(4))
        act { editor.start(stored(schedule(4, model = big))) }
        wait { editor.runs != null }
        act { editor.change { it.copy(model = null) } }
        tap("Save")
        wait { controller.route !is Route.Schedule }
        val sent = nod.sent("PUT /api/schedules/$id/model").single()
        assertEquals(setOf("model"), sent.keys().asSequence().toSet())
        assertTrue("null means as usual", sent.isNull("model"))
        assertTrue(nod.sent("PATCH /api/schedules/$id").isEmpty())
    }

    @Test
    fun aTitleAndTheModelSendThePatchThenThePut() {
        nod.on("PATCH /api/schedules/$id", schedule(5, "Garden", big))
        nod.on("PUT /api/schedules/$id/model", schedule(5, "Garden", small))
        act { editor.start(stored(schedule(4, model = big))) }
        wait { editor.runs != null }
        act {
            editor.change {
                it.copy(title = "Garden", model = ModelSelection(keys, "small", "low"))
            }
        }
        tap("Save")
        wait { controller.route !is Route.Schedule }
        val schedules = nod.requests.filter { it.method in setOf("PATCH", "PUT", "POST") && it.path.startsWith("/api/schedules") }
        assertEquals(listOf("PATCH", "PUT"), schedules.map { it.method })
        val patch = nod.sent("PATCH /api/schedules/$id").single()
        assertEquals(setOf("title", "expectedRevision"), patch.keys().asSequence().toSet())
        assertEquals(4, patch.getInt("expectedRevision"))
        val put = nod.sent("PUT /api/schedules/$id/model").single()
        assertEquals(setOf("model"), put.keys().asSequence().toSet())
        assertEquals("small", put.getJSONObject("model").getString("modelId"))
    }

    @Test
    fun whenThePatchWorksAndThePutFailsOnlyThePutIsTriedAgain() {
        val puts = AtomicInteger()
        nod.on("PATCH /api/schedules/$id", schedule(5, "Garden", big))
        nod.on("PUT /api/schedules/$id/model") { request ->
            if (puts.incrementAndGet() == 1) throw TransportException("The answer was lost")
            val sent = JSONObject(String(request.body!!))
            assertEquals("small", sent.getJSONObject("model").getString("modelId"))
            HttpResponse(200, emptyMap(), schedule(5, "Garden", small))
        }
        act { editor.start(stored(schedule(4, model = big))) }
        wait { editor.runs != null }
        act {
            editor.change {
                it.copy(title = "Garden", model = ModelSelection(keys, "small", "low"))
            }
        }
        tap("Save")
        wait { editor.error != null && !editor.saving }
        assertEquals(controller.text(R.string.schedule_saved_model), editor.error)
        assertEquals(Route.Schedule(id), controller.route)
        assertEquals("Garden", editor.form.title)
        assertEquals(ModelSelection(keys, "small", "low"), editor.form.model)
        assertEquals(1, nod.sent("PATCH /api/schedules/$id").size)
        assertEquals(1, nod.sent("PUT /api/schedules/$id/model").size)

        tap("Save")
        wait { controller.route !is Route.Schedule }
        assertEquals("the change was not sent twice", 1, nod.sent("PATCH /api/schedules/$id").size)
        assertEquals("only the model is tried again", 2, nod.sent("PUT /api/schedules/$id/model").size)
        assertTrue("no second schedule", nod.sent("POST /api/schedules").isEmpty())
    }

    @Test
    fun anOlderNodCannotGiveAScheduleItsOwnModel() {
        nod.on("PUT /api/schedules/$id/model", """{"error":"Route not found."}""", 404)
        act { editor.start(stored()) }
        wait { editor.runs != null }
        act { editor.change { it.copy(model = ModelSelection(keys, "small", "low")) } }
        tap("Save")
        wait { editor.error != null && !editor.saving }
        assertEquals(controller.text(R.string.schedule_model_old), editor.error)
        assertEquals(Route.Schedule(id), controller.route)

        nod.on("PUT /api/schedules/$id/model", """{"error":"The model is gone."}""", 400)
        tap("Save")
        wait { nod.sent("PUT /api/schedules/$id/model").size == 2 && !editor.saving }
        assertEquals("a 400 is not an older Nod", "The model is gone.", editor.error)
        assertEquals(Route.Schedule(id), controller.route)
    }

    @Test
    fun aMissingScheduleGetsNodsOwnError() {
        nod.on("GET /api/schedules", "[]")
        nod.on("PUT /api/schedules/$id/model", """{"error":"Schedule not found."}""", 404)
        act { editor.start(stored()) }
        wait { editor.runs != null }
        act { editor.change { it.copy(model = ModelSelection(keys, "small", "low")) } }
        tap("Save")
        wait { editor.error != null && !editor.saving }
        assertEquals("Schedule not found.", editor.error)
        assertEquals(Route.Schedule(id), controller.route)
    }

    @Test
    fun aRejectedModelAfterASavedTitleSaysOnlyTheModelWasNotSaved() {
        nod.on("PATCH /api/schedules/$id", schedule(5, "Garden", big))
        nod.on("PUT /api/schedules/$id/model", """{"error":"The model is gone."}""", 400)
        act { editor.start(stored(schedule(4, model = big))) }
        wait { editor.runs != null }
        act {
            editor.change {
                it.copy(title = "Garden", model = ModelSelection(keys, "small", "low"))
            }
        }
        tap("Save")
        wait { editor.error != null && !editor.saving }
        assertEquals(controller.text(R.string.schedule_saved_model), editor.error)
        assertEquals(Route.Schedule(id), controller.route)
        assertEquals(1, nod.sent("PATCH /api/schedules/$id").size)
        assertEquals(1, nod.sent("PUT /api/schedules/$id/model").size)
    }

    @Test
    fun whenTheOwnerLeavesWhileSavingBothRequestsStillGoOut() {
        val patchStarted = CountDownLatch(1)
        val releasePatch = CountDownLatch(1)
        nod.on("PATCH /api/schedules/$id") {
            patchStarted.countDown()
            assertTrue("the test did not release the patch", releasePatch.await(10, TimeUnit.SECONDS))
            HttpResponse(200, emptyMap(), schedule(5, "Garden", big))
        }
        nod.on("PUT /api/schedules/$id/model", """{"error":"Nope."}""", 500)
        act { editor.start(stored(schedule(4, model = big))) }
        wait { editor.runs != null }
        act {
            editor.change {
                it.copy(title = "Garden", model = ModelSelection(keys, "small", "low"))
            }
        }
        tap("Save")
        assertTrue("the patch started", patchStarted.await(10, TimeUnit.SECONDS))
        act { open(Route.Chats) }
        releasePatch.countDown()
        wait { nod.sent("PUT /api/schedules/$id/model").size == 1 }
        wait { compose.onAllNodes(androidx.compose.ui.test.hasText(controller.text(R.string.schedule_saved_model))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, nod.sent("PATCH /api/schedules/$id").size)
        assertEquals(1, nod.sent("PUT /api/schedules/$id/model").size)
        assertTrue("the list is read again", nod.requests.any { it.method == "GET" && it.path == "/api/schedules" })
        assertTrue("no second schedule", nod.sent("POST /api/schedules").isEmpty())
    }

    @Test
    fun aSlowOlderSaveCannotOverwriteANewerModel() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val saved = java.util.concurrent.CopyOnWriteArrayList<String>()
        nod.on("PUT /api/schedules/$id/model") { request ->
            val model = JSONObject(String(request.body!!)).optJSONObject("model")?.getString("modelId") ?: "none"
            if (model == "small") {
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            saved += model
            HttpResponse(200, emptyMap(), schedule(4, model = if (model == "small") small else null))
        }
        act { editor.start(stored(schedule(4, model = big))) }
        act { editor.change { it.copy(model = ModelSelection(keys, "small", "low")) } }
        tap("Save")
        assertTrue(started.await(10, TimeUnit.SECONDS))
        act { open(Route.Chats) }
        act {
            editor.start(stored(schedule(4, model = big)))
            editor.change { it.copy(model = null) }
            editor.save()
        }
        assertTrue("the newer save waits for the older one", editor.saving)
        release.countDown()
        wait { controller.route !is Route.Schedule }

        assertEquals(listOf("small", "none"), saved)
    }

    @Test
    fun aSaveForOneServerNeverReachesTheNextOne() {
        val patchStarted = CountDownLatch(1)
        val releasePatch = CountDownLatch(1)
        nod.on("PATCH /api/schedules/$id") {
            patchStarted.countDown()
            releasePatch.await(10, TimeUnit.SECONDS)
            HttpResponse(200, emptyMap(), schedule(5, "Garden", big))
        }
        val next = FakeNod()
        next.on("GET /api/schedules", "[]")
        act { editor.start(stored(schedule(4, model = big))) }
        act { editor.change { it.copy(title = "Garden", model = ModelSelection(keys, "small", "low")) } }
        tap("Save")
        assertTrue(patchStarted.await(10, TimeUnit.SECONDS))
        act {
            // What a new server does, without the tailnet.
            editor.clear()
            testApi = next.api
        }
        releasePatch.countDown()
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }

        assertTrue(next.requests.none { it.method == "PUT" })
        assertTrue(nod.sent("PUT /api/schedules/$id/model").isEmpty())
        assertNull(controller.notice)
    }

    @Test
    fun thePlannedListNamesAModelOnlyWhenTheScheduleHasItsOwn() {
        act {
            setup.helpers.models.data = AgentParser.models(JSONObject(models))
            work.schedules = listOf(
                stored(schedule(4, "Morning")),
                stored(schedule(4, "Garden", big).replace(id, "8b2d6d2f-4444-4444-8444-444444444444")),
            )
            open(Route.Tasks)
        }
        compose.onNodeWithText("Scheduled").performClick()
        compose.waitForIdle()
        compose.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText("Big"))
        assertEquals(1, compose.onAllNodes(androidx.compose.ui.test.hasText("Big")).fetchSemanticsNodes().size)
    }
}
