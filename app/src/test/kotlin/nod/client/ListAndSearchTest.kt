package nod.client

import android.Manifest
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.logic.ConnectionState
import nod.client.model.ModelParser
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.SetupPage
import nod.client.ui.TasksScreen
import org.json.JSONObject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Pages that show what the server lists or finds, with the app signed in. */
@RunWith(RobolectricTestRunner::class)
class ListAndSearchTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    @Before
    fun start() {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            controller.testApi = nod.api
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        }
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    private fun waitForText(text: String) {
        compose.waitFor { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun anEntryIdCannotCollideWithAnActionsHeaderKey() {
        nod.on(
            "GET /api/trust",
            """{"week":{"things":1,"actions":0},"entries":[{"id":"week","title":"Reserved id","actions":[]}]}""",
        )

        act { open(Route.Setup(SetupPage.ACTIONS)) }
        compose.waitFor { controller.setup.usage.data != null }

        compose.onNodeWithText("Reserved id").assertExists()
    }

    @Test
    fun aNewQueryDoesNotKeepShowingTheOldAnswer() {
        nod.on(
            "GET /api/messages/search?q=first",
            """[{"id":"m1","role":"assistant","text":"First result","createdAt":"2026-12-22T10:00:00Z"}]""",
        )
        nod.on("GET /api/messages/search?q=second", "[]")
        act {
            appState = ModelParser.parseState(JSONObject("""{"thread":{"id":"t"},"messages":[],"tasks":[],"bots":[]}"""))
            open(Route.SearchAll)
            searchText = "first"
        }
        compose.mainClock.advanceTimeBy(1_500)
        waitForText("First result")

        act { searchText = "second" }

        compose.onNodeWithText("First result").assertDoesNotExist()
    }

    @Test
    fun theTasksPageSaysThatTailscaleNeedsASignIn() {
        act {
            sampleMode = true
            appState = null
            loginUrl = "https://login.example.org/a"
            connectionState = ConnectionState.NeedsSignIn
        }
        compose.runOnUiThread { compose.activity.setContent { TasksScreen(controller, onOpenLogin = {}) } }

        compose.onNodeWithText("Open Tailscale sign-in").assertExists()
    }
}
