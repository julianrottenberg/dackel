package nod.client

import android.Manifest
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.logic.HelperLogic
import nod.client.logic.HelperProblem
import nod.client.model.AgentParser
import nod.client.model.ModelParser
import nod.client.model.ModelSelection
import nod.client.model.ScheduleModel
import nod.client.net.HttpResponse
import nod.client.ui.HelperSetup
import nod.client.ui.ModelKeyScreen
import nod.client.ui.ModelPicker
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.SetupPage
import nod.client.ui.theme.NodTheme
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

/** Making, changing and deleting helpers, and choosing models, against a made-up server. */
@RunWith(RobolectricTestRunner::class)
class AgentsPagesTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val helpers: HelperSetup get() = controller.setup.helpers

    private val keys = "00000000-0000-4000-8000-00000000c001"
    private val router = "00000000-0000-4000-8000-00000000c002"
    private val ada = "6f1c5c1e-2222-4222-8222-222222222222"
    private val kim = "6f1c5c1e-3333-4333-8333-333333333333"

    private val models = """
        {"connections":[
          {"id":"$keys","provider":"anthropic","method":"api_key","label":"","status":"connected","keyEnding":"x7Qa","models":[
            {"id":"big","name":"Big","efforts":["low","medium","high"]},
            {"id":"small","name":"Small","efforts":["off","low"]}]},
          {"id":"$router","provider":"openrouter","method":"api_key","label":"","status":"connected","models":[
            {"id":"open","name":"Open","efforts":[]}]}],
         "selection":{"connectionId":"$keys","modelId":"big","effort":"medium"},
         "routes":{"schedule":null},"backups":[],"light":{"connectionId":"$keys","modelId":"small","effort":"low"}}
    """.trimIndent()

    @Before
    fun start() {
        compose.waitForSettings(controller)
        nod.on("GET /api/models", models)
        act {
            testApi = nod.api
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "")
            appState = ModelParser.parseState(
                JSONObject(
                    """{"bots":[{"id":"$ada","name":"Ada","job":"Plans the week","instructions":"Sundays only","status":"idle",
                       "avatar":"clay:cat:mint","model":{"connectionId":"$keys","modelId":"big","effort":"high"}}]}""",
                ),
            )
        }
    }

    /** Draws one page without the rest of the app around it. */
    private fun page(content: @Composable () -> Unit) {
        compose.runOnUiThread { compose.activity.setContent { NodTheme(content = content) } }
        compose.waitForIdle()
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    private fun wait(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            compose.waitForIdle()
            if (compose.runOnUiThread(what)) return
            assertTrue("it never happened", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    private fun openModels() {
        act {
            open(Route.Setup(SetupPage.MODELS))
            helpers.models.refresh()
        }
        wait { helpers.models.data != null }
    }

    @Test
    fun aNewHelperIsMadeAndThenGetsItsJob() {
        nod.on("POST /api/bots", """{"id":"$kim","name":"Kim"}""")
        nod.on("PATCH /api/bots/$kim", """{"id":"$kim"}""")
        act { helpers.openHelper(null) }
        assertEquals(Route.Setup(SetupPage.AGENT), controller.route)
        wait { helpers.models.data != null }
        val form = helpers.form!!
        assertNotEquals("the new one does not take Ada's name", "Ada", form.name)
        assertNotEquals("nor her face", "clay:cat:mint", form.avatar)
        act {
            form.name = "  Kim  "
            form.job = " Waters the garden "
            form.avatar = "clay:frog:leaf"
            helpers.saveHelper()
        }
        wait { controller.route != Route.Setup(SetupPage.AGENT) }
        val made = nod.sent("POST /api/bots").single()
        assertEquals(setOf("name", "avatar", "model"), made.keys().asSequence().toSet())
        assertEquals("Kim", made.getString("name"))
        assertEquals("clay:frog:leaf", made.getString("avatar"))
        assertEquals("Nod's own model", "big", made.getJSONObject("model").getString("modelId"))
        val changed = nod.sent("PATCH /api/bots/$kim").single()
        assertEquals("Waters the garden", changed.getString("job"))
        assertEquals("", changed.getString("instructions"))
        assertNull("the form is gone with its page", helpers.form)
    }

    @Test
    fun aHelperWithoutJobIsMadeInOneStep() {
        nod.on("POST /api/bots", """{"id":"$kim","name":"Kim"}""")
        act { helpers.openHelper(null) }
        wait { helpers.models.data != null }
        act {
            helpers.form!!.name = "Kim"
            helpers.saveHelper()
        }
        wait { controller.route != Route.Setup(SetupPage.AGENT) }
        assertEquals(1, nod.sent("POST /api/bots").size)
        assertTrue(nod.sent("PATCH /api/bots/$kim").isEmpty())
    }

    @Test
    fun changingAHelperSendsOnlyWhatChanged() {
        nod.on("PATCH /api/bots/$ada", """{"id":"$ada"}""")
        val bot = controller.appState!!.bots.single()
        act { helpers.openHelper(bot) }
        val form = helpers.form!!
        assertEquals("Sundays only", form.instructions)
        assertEquals(ModelSelection(keys, "big", "high"), form.model)
        act {
            form.instructions = "Sundays and Wednesdays"
            form.model = ModelSelection(keys, "small", "low")
            helpers.saveHelper()
        }
        wait { controller.route != Route.Setup(SetupPage.AGENT) }
        val change = nod.sent("PATCH /api/bots/$ada").single()
        assertEquals(setOf("instructions", "model"), change.keys().asSequence().toSet())
        assertEquals("small", change.getJSONObject("model").getString("modelId"))
    }

    @Test
    fun aProblemIsShownAndNothingGoesOut() {
        act { helpers.openHelper(null) }
        wait { helpers.models.data != null }
        val before = nod.requests.size
        act {
            helpers.form!!.name = "ada"
            helpers.saveHelper()
        }
        assertEquals(HelperProblem.NAME_TAKEN, helpers.form!!.problem)
        assertEquals(Route.Setup(SetupPage.AGENT), controller.route)
        assertEquals(before, nod.requests.size)
    }

    @Test
    fun nodsRefusalStaysOnThePage() {
        nod.on("PATCH /api/bots/$ada", """{"error":"Pick another name."}""", 409)
        act { helpers.openHelper(controller.appState!!.bots.single()) }
        act {
            helpers.form!!.name = "Ada Two"
            helpers.saveHelper()
        }
        wait { helpers.form?.error != null }
        assertEquals("Pick another name.", helpers.form!!.error)
        assertFalse(helpers.form!!.saving)
        assertEquals(Route.Setup(SetupPage.AGENT), controller.route)
    }

    @Test
    fun aHelperMadeWithoutItsJobGetsTheJobOnTheNextSave() {
        nod.on("POST /api/bots", """{"id":"$kim","name":"Kim"}""")
        nod.on("PATCH /api/bots/$kim", """{"error":"Not now."}""", 400)
        act { helpers.openHelper(null) }
        wait { helpers.models.data != null }
        val form = helpers.form!!
        act {
            form.name = "Kim"
            form.job = "Waters the garden"
            helpers.saveHelper()
        }
        wait { form.error != null && !form.saving }
        assertEquals(Route.Setup(SetupPage.AGENT), controller.route)
        assertEquals("the form now changes the helper Nod made", kim, form.bot?.id)
        nod.on("PATCH /api/bots/$kim", """{"id":"$kim"}""")
        act { helpers.saveHelper() }
        wait { controller.route != Route.Setup(SetupPage.AGENT) }
        assertEquals("Nod made it only once", 1, nod.sent("POST /api/bots").size)
        val last = nod.sent("PATCH /api/bots/$kim").last()
        assertEquals("Waters the garden", last.getString("job"))
        assertFalse("its name stays", last.has("name"))
    }

    @Test
    fun deletingAHelperClosesItsPage() {
        nod.on("DELETE /api/bots/$ada", """{"ok":true}""")
        val bot = controller.appState!!.bots.single()
        act {
            open(Route.Setup(SetupPage.AGENTS))
            helpers.openHelper(bot)
            helpers.deleteHelper(bot)
        }
        wait { controller.route == Route.Setup(SetupPage.AGENTS) }
        assertEquals(1, nod.requests.count { it.method == "DELETE" && it.path == "/api/bots/$ada" })
        assertTrue(helpers.leaving.isEmpty())
    }

    @Test
    fun choosingModelsSendsTheWholeChoice() {
        nod.on("PUT /api/models/selection", models)
        nod.on("PUT /api/models/routes", models)
        // Nod answers with what it now keeps.
        nod.on("PUT /api/models/backups") { request ->
            val kept = JSONObject(String(request.body!!)).getJSONArray("backups")
            HttpResponse(200, emptyMap(), JSONObject(models).put("backups", kept).toString())
        }
        openModels()
        act { helpers.chooseModel(ModelSelection(router, "open", "medium")) }
        wait { nod.sent("PUT /api/models/selection").isNotEmpty() }
        assertEquals("open", nod.sent("PUT /api/models/selection").single().getString("modelId"))
        act { helpers.chooseSchedule(ScheduleModel.Light) }
        wait { nod.sent("PUT /api/models/routes").isNotEmpty() }
        assertEquals("light", nod.sent("PUT /api/models/routes").single().getString("route"))
        wait { "schedule" !in helpers.models.busy }
        for (each in listOf("big", "small", "open", "big")) {
            val connection = if (each == "open") router else keys
            act { helpers.addBackup(ModelSelection(connection, each, "low")) }
            wait { "backups" !in helpers.models.busy }
        }
        val last = nod.sent("PUT /api/models/backups")
        assertEquals("the same model is not added twice", 3, last.size)
        assertEquals(3, last.last().getJSONArray("backups").length())
    }

    @Test
    fun aKeyIsCheckedByNodAndThenForgotten() {
        nod.on("POST /api/models/keys", """{"error":"The provider refused the key."}""", 400)
        openModels()
        act { helpers.openKey() }
        val form = helpers.keyForm!!
        act {
            form.provider = "openai"
            form.key = "sk-made-up-key"
            helpers.saveKey()
        }
        wait { form.error != null }
        assertEquals("The provider refused the key.", form.error)
        assertEquals("the owner can fix it", "sk-made-up-key", form.key)
        nod.on("POST /api/models/keys", models)
        act { helpers.saveKey() }
        wait { controller.route == Route.Setup(SetupPage.MODELS) }
        assertEquals("", form.key)
        assertNull(helpers.keyForm)
        val sent = nod.sent("POST /api/models/keys").last()
        assertEquals("openai", sent.getString("provider"))
        assertEquals("sk-made-up-key", sent.getString("key"))
    }

    @Test
    fun aKeyIsGoneWhenItsPageIsLeft() {
        openModels()
        act { helpers.openKey() }
        val form = helpers.keyForm!!
        act {
            form.provider = "openai"
            form.key = "sk-made-up-key"
            back()
        }
        assertEquals("", form.key)
        assertNull(helpers.keyForm)
        assertTrue(nod.sent("POST /api/models/keys").isEmpty())
    }

    @Test
    fun aShortKeyIsNotSent() {
        openModels()
        act { helpers.openKey() }
        act {
            helpers.keyForm!!.provider = "openai"
            helpers.keyForm!!.key = "short"
            helpers.saveKey()
        }
        assertTrue(nod.sent("POST /api/models/keys").isEmpty())
        assertNotNull(helpers.keyForm)
    }

    private fun assertNotEquals(message: String, unexpected: Any?, actual: Any?) =
        org.junit.Assert.assertNotEquals(message, unexpected, actual)

    @Test
    fun aKeyOfSeveralWorkspacesAsksWhichOne() {
        nod.on("POST /api/models/keys", """{"error":"Choose an Anthropic workspace to connect.","workspaces":[{"id":"wrkspc_a","name":"Home"},{"id":"wrkspc_b","name":"Garden"}]}""", 400)
        openModels()
        act { helpers.openKey() }
        val form = helpers.keyForm!!
        act {
            form.provider = "anthropic"
            form.key = "sk-made-up-key"
            helpers.saveKey()
        }
        wait { form.workspaces.isNotEmpty() }
        assertNull("a question, not an error", form.error)
        assertFalse(form.ready)
        act { helpers.saveKey() }
        assertEquals(1, nod.sent("POST /api/models/keys").size)
        page { ModelKeyScreen(controller) }
        compose.onNodeWithText("Garden").performScrollTo().performClick()
        nod.on("POST /api/models/keys", models)
        act { helpers.saveKey() }
        wait { controller.route == Route.Setup(SetupPage.MODELS) }
        assertEquals("wrkspc_b", nod.sent("POST /api/models/keys").last().getString("workspaceId"))
        assertTrue(form.workspaces.isEmpty())
    }

    @Test
    fun anotherErrorOfAKeyDoesNotAskForAWorkspace() {
        nod.on("POST /api/models/keys", """{"error":"Anthropic is unavailable right now."}""", 502)
        openModels()
        act { helpers.openKey() }
        val form = helpers.keyForm!!
        act {
            form.provider = "anthropic"
            form.key = "sk-made-up-key"
            helpers.saveKey()
        }
        wait { form.error != null }
        assertFalse(form.asksWorkspaceId)
    }

    @Test
    fun aNewHelperStartsOnTheTextModelNextToASpeakingOne() {
        val view = AgentParser.models(
            JSONObject(models.replace("""{"id":"small",""", """{"id":"voice","name":"Voice","efforts":["low"],"audio":true,"textModelName":"Big"},{"id":"small",""")),
        )
        fun start(model: String, effort: String) = HelperLogic.startModel(view.copy(selection = ModelSelection(keys, model, effort)))
        assertEquals(ModelSelection(keys, "big", "low"), start("voice", "low"))
        assertEquals("a text model stays", ModelSelection(keys, "small", "off"), start("small", "off"))
        val alone = view.copy(connections = view.connections.map { each -> each.copy(models = each.models.filter { it.audio }) })
        assertNull("nothing fits, so the owner picks", HelperLogic.startModel(alone.copy(selection = ModelSelection(keys, "voice", "low"))))
    }

    @Test
    fun aWorkspaceNodCannotFindIsTyped() {
        nod.on("POST /api/models/keys", """{"error":"Enter its Workspace ID from the Claude Console."}""", 400)
        openModels()
        act { helpers.openKey() }
        val form = helpers.keyForm!!
        act {
            form.provider = "anthropic"
            form.key = "sk-made-up-key"
        }
        assertFalse(form.asksWorkspaceId)
        act { helpers.saveKey() }
        wait { form.error != null }
        assertTrue(form.asksWorkspaceId)
        act {
            form.workspace = " wrkspc_c "
            helpers.saveKey()
        }
        wait { nod.sent("POST /api/models/keys").size == 2 }
        assertEquals("wrkspc_c", nod.sent("POST /api/models/keys").last().getString("workspaceId"))
        wait { form.error != null }
        act { form.forgetWorkspace() }
        assertEquals("another key has other workspaces", "", form.workspace)
    }

    /** One provider with hundreds of models must not bury the others. */
    @Test
    fun aLongListOfModelsIsSearchedAndFilteredByProvider() {
        val many = (1..300).joinToString(",") { """{"id":"zen-$it","name":"Zen $it","efforts":[]}""" }
        nod.on("GET /api/models", models.replace("""{"id":"open","name":"Open","efforts":[]}""", many))
        openModels()
        var picked: ModelSelection? = null
        var closed = false
        page { ModelPicker(helpers.models.data!!, null, onClose = { closed = true }) { picked = it } }
        fun text(id: Int) = compose.activity.getString(id)
        compose.onNodeWithText("Big").assertIsDisplayed()
        compose.onNode(hasText("OpenRouter") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Big").assertDoesNotExist()
        compose.onNodeWithText("Zen 1").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("small")
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.choice_none)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.model_search_everywhere)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Small").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("zen 287")
        compose.waitForIdle()
        compose.onNodeWithText("Zen 287").performClick()
        compose.waitForIdle()
        assertEquals("zen-287", picked?.modelId)
        assertEquals(router, picked?.connectionId)
        assertTrue(closed)
    }

    @Test
    fun theSheetSaysWhenEveryModelIsTakenAndSurvivesDoubledIds() {
        openModels()
        val view = helpers.models.data!!
        val all = view.connections.flatMap { connection -> connection.models.map { ModelSelection(connection.id, it.id, "") } }
        page { ModelPicker(view, null, onClose = {}, leaveOut = all) {} }
        compose.onNodeWithText(compose.activity.getString(R.string.model_none_left)).assertIsDisplayed()
        page { ModelPicker(view.copy(connections = view.connections + view.connections), null, onClose = {}) {} }
        compose.onAllNodesWithText("Big")[0].assertIsDisplayed()
    }
}
