package nod.client

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.model.Artifact
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.util.Locale

/** Text files, the eye on a secret field, pasting an address, the size of things to tap, and licences. */
@RunWith(RobolectricTestRunner::class)
class SmallThingsTest {
    @get:Rule(order = 0)
    val phoneSettings = object : ExternalResource() {
        override fun before() {
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
            RuntimeEnvironment.setFontScale(1.6f)
        }
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    @Before
    fun start() {
        compose.waitForSettings(controller)
        act {
            testApi = nod.api
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        }
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    private fun string(id: Int) = compose.activity.getString(id)

    private fun file(id: String, mime: String, name: String, body: String, group: String = "g1") {
        nod.on("GET /api/artifacts/$id/metadata", """{"id":"$id","name":"$name","mimeType":"$mime","size":${body.toByteArray().size},"url":"/api/artifacts/$id","groupId":"$group"}""")
        nod.on("GET /api/artifacts/$id", body)
        nod.on("GET /api/artifacts/$group/versions", """{"versions":[]}""")
    }

    private fun open(id: String) = act { open(Route.File(Artifact(id = id, name = "", mimeType = "", size = 0, url = ""))) }

    @Test
    fun aTextFileIsShownOnItsPage() {
        file("f1", "text/csv", "fares.csv", "from,to\nAda,Ben")
        open("f1")
        compose.waitFor { compose.onAllNodesWithText("from,to\nAda,Ben").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aMarkdownFileIsRendered() {
        file("f2", "text/markdown", "note.md", "# Fares\n\nCheap **today**.")
        open("f2")
        compose.waitFor { compose.onAllNodesWithText("Fares").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aLargeFileIsNotFetched() {
        nod.on("GET /api/artifacts/f3/metadata", """{"id":"f3","name":"big.txt","mimeType":"text/plain","size":600000,"url":"/api/artifacts/f3","groupId":"g3"}""")
        nod.on("GET /api/artifacts/g3/versions", """{"versions":[]}""")
        open("f3")
        compose.waitFor { compose.onAllNodesWithText("big.txt").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        assertTrue(nod.requests.none { it.path == "/api/artifacts/f3" })
    }

    @Test
    fun anotherVersionReplacesThePage() {
        act { open(Route.Files) }
        open("f1")
        val depth = controller.stack.size
        act { replace(Route.File(Artifact(id = "f0", name = "", mimeType = "", size = 0, url = ""))) }
        assertEquals(depth, controller.stack.size)
        assertEquals("f0", (controller.route as Route.File).artifact.id)
    }

    // Secrets and addresses

    private fun SemanticsNodeInteraction.typed() = fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun theEyeShowsASecretAndLeavingHidesItAgain() {
        act { open(Route.Page(SettingsPage.CONNECTION)) }
        fun field() = compose.onNode(hasSetTextAction() and hasText(string(R.string.token_label)))
        field().performScrollTo().performTextInput("abc")
        assertEquals("•••", field().typed())
        compose.onNodeWithContentDescription(string(R.string.secret_show)).performClick()
        assertEquals("abc", field().typed())
        compose.onNodeWithContentDescription(string(R.string.secret_hide)).assertIsDisplayed()
        act { back() }
        act { open(Route.Page(SettingsPage.CONNECTION)) }
        compose.onNodeWithContentDescription(string(R.string.secret_show)).assertExists()
    }

    @Test
    fun theAddressIsPastedOnlyOnTheTap() {
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("", " https://nod.example.ts.net/callback?code=1 "))
        act { setup.finishOther() }
        assertEquals("", controller.setup.signIn!!.pasted)
        compose.onNodeWithText(string(R.string.paste_address)).performScrollTo().performClick()
        assertEquals("https://nod.example.ts.net/callback?code=1", controller.setup.signIn!!.pasted)
    }

    // Sizes

    @Test
    fun theBarsWordsStayReadableAndGrowWithTheFont() {
        act { open(Route.Chats) }
        val found = mutableListOf<TextLayoutResult>()
        val label = compose.onNodeWithText(string(R.string.settings), useUnmergedTree = true).fetchSemanticsNode()
        label.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(found)
        val style = found.single().layoutInput
        assertTrue(style.style.fontSize.value >= 11f)
        assertEquals(1.6f, style.density.fontScale, 0.001f)
    }

    private fun tall(text: String) = compose.onNodeWithText(text).assertHeightIsAtLeast(48.dp)

    @Test
    fun theChipsOfFilesAreTallEnough() {
        act { open(Route.Files) }
        tall(string(R.string.files_filter_all))
    }

    @Test
    fun theChipsOfMemoryAndSchedulesAreTallEnough() {
        act { setup.openNote(null) }
        compose.onNodeWithText(string(R.string.area_about)).assertHeightIsAtLeast(48.dp)
        act { scheduleEditor.start(null) }
        compose.onNodeWithText(string(R.string.timing_daily)).assertHeightIsAtLeast(48.dp)
    }

    // The browser and passwords

    @Test
    fun aHiddenScreenWhileNodTypesAPasswordIsNoError() {
        nod.on("GET /api/browser", """{"currentBrowser":{"browserId":"b1","title":"Sign in","status":"running"}}""")
        nod.on("GET /api/browser/screen", """{"error":"Hidden"}""", status = 423)
        act { open(Route.Browser()) }
        compose.waitFor { compose.onAllNodesWithText(string(R.string.browser_password_hidden_title)).fetchSemanticsNodes().isNotEmpty() }
    }

    // About

    @Test
    fun aboutTellsWhatIsNewInThisVersionInBothLanguages() {
        for (language in listOf("en", "de")) {
            val words = compose.activity.createConfigurationContext(
                Configuration(compose.activity.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) },
            )
            // Whoever raises the version writes this text anew.
            assertTrue(language, words.getString(R.string.whats_new_text).startsWith(BuildConfig.VERSION_NAME.substringBefore('-') + "\n"))
        }
        act { open(Route.Page(SettingsPage.ABOUT)) }
        compose.onNodeWithText(string(R.string.whats_new_text)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theLinkToTheSourceShowsItsWholeAddressFirst() {
        act { open(Route.Page(SettingsPage.ABOUT)) }
        compose.onNodeWithText(string(R.string.source_code)).performScrollTo().performClick()
        compose.waitFor { compose.onAllNodesWithText("github.com", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theLicencesAreInTheApp() {
        val notices = compose.activity.resources.openRawResource(R.raw.third_party_notices).bufferedReader().use { it.readText() }
        for (word in listOf("Apache License", "tailscale.com", "wireguard-go", "gvisor.dev/gvisor", "androidx.compose", "org.jetbrains.kotlin", "Redistribution and use")) {
            assertTrue(word, word in notices)
        }
        act { open(Route.Page(SettingsPage.ABOUT)) }
        compose.onNodeWithText(string(R.string.third_party_notices_title)).performScrollTo().assertIsDisplayed()
    }
}
