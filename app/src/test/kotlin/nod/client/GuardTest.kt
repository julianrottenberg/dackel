package nod.client

import android.Manifest
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.data.DraftStore
import nod.client.data.VoiceFile
import nod.client.model.BrowserState
import nod.client.model.ModelParser
import nod.client.model.Turn
import nod.client.ui.ChatPage
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.Samples
import nod.client.ui.SettingsPage
import nod.client.ui.SetupPage
import nod.client.ui.blocksScreenshots
import nod.client.ui.components.MainButton
import nod.client.ui.components.SensitiveControl
import nod.client.ui.components.TAP_GUARD_MS
import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.random.Random

/** Nothing is decided, opened or typed without the owner meaning it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class GuardTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val controller get() = ViewModelProvider(compose.activity)[NodController::class.java]

    private fun start() {
        compose.waitForSettings(controller)
        compose.runOnUiThread { Samples.chats(controller) }
        compose.waitForIdle()
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    /** A chat with one answer. [extra] is what Nod sends along with it. */
    private fun showAnswer(text: String, extra: String) {
        val message = ModelParser.parseMessages(JSONArray("""[{"id":"x1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"$text",$extra}]"""))
        act {
            pages = pages + (DraftStore.chatKey(null) to ChatPage(message, false))
            open(Route.Chat(null))
        }
    }

    @Test
    fun aTapCountsOnlyOnceTheButtonHasStoodStill() {
        var space by mutableIntStateOf(0)
        var taps = 0
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            compose.activity.setContent {
                Column {
                    Spacer(Modifier.height(space.dp))
                    SensitiveControl { guard -> MainButton("Approve", onClick = { taps++ }, guard = guard) }
                }
            }
        }
        val button = compose.onNodeWithText("Approve")
        compose.mainClock.advanceTimeBy(200)
        button.assertIsNotEnabled()
        button.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(0, taps)
        compose.mainClock.advanceTimeBy(TAP_GUARD_MS)
        button.assertIsEnabled()
        button.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, taps)
        // Something new pushes it down. A tap aimed at the old picture does nothing.
        compose.runOnUiThread {
            space = 120
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(100)
        button.assertIsNotEnabled()
        button.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, taps)
        compose.mainClock.advanceTimeBy(TAP_GUARD_MS)
        button.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(2, taps)
    }

    @Test
    fun aDraftCanOnlyBeRead() {
        start()
        showAnswer(
            "Here is the mail.",
            """"presentation":{"type":"draft","title":"Mail to Ben","status":"draft","to":["ben@example.org\u202E"],
            "subject":"Hello","body":"Hi Ben","open":"https://mail.example.org/d/1"}""",
        )
        compose.onNodeWithText("Send it").assertDoesNotExist()
        compose.onNodeWithText("So this phone doesn't send it.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("ben@example.org[U+202E]").assertIsDisplayed()
        // Nod takes a reaction or a reply as permission, so neither is offered.
        compose.onNodeWithText("Here is the mail.").performScrollTo().performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("Copy").assertIsDisplayed()
        compose.onNodeWithText("Reply").assertDoesNotExist()
        compose.onNodeWithContentDescription("React with 👍").assertDoesNotExist()
    }

    @Test
    fun cardLinksShowTheirAddressFirst() {
        start()
        showAnswer(
            "Booked.",
            """"presentation":{"type":"booking","title":"Hotel","name":"Sea view","status":"confirmed","url":"https://other.example.org/b"}""",
        )
        compose.onNodeWithText("Open").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("https://other.example.org/b").assertIsDisplayed()
        assertNull(shadowOf(compose.activity).nextStartedActivity)
    }

    @Test
    fun hiddenCharactersShowOnAnApproval() {
        start()
        showAnswer("", """"approval":{"id":"a1","state":"pending","title":"Pay Ben\u202E 10"}""")
        compose.onNodeWithText("Pay Ben[U+202E] 10").assertIsDisplayed()
    }

    @Test
    fun aBegunAnswerSurvivesTurningThePhone() {
        start()
        act { open(Route.Chat(null)) }
        compose.onAllNodes(hasSetTextAction() and !hasContentDescription("Message Nod"))[0].performTextInput("Neither")
        compose.waitForIdle()
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        compose.onNodeWithText("Neither").assertIsDisplayed()
        compose.onNodeWithText("Send answer").assertIsDisplayed()
    }

    @Test
    fun theKeyboardIsAskedNotToLearn() {
        start()
        act { open(Route.Chat("bot-ada")) }
        compose.onNodeWithContentDescription("Message Ada").performClick()
        compose.waitForIdle()
        val info = EditorInfo()
        compose.runOnUiThread { assertNotNull(textView(compose.activity.window.decorView).onCreateInputConnection(info)) }
        assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertFalse(compose.activity.window.decorView.isImportantForAutofill)
        assertFalse(compose.activity.window.decorView.isImportantForContentCapture)
    }

    /** The view that holds the whole Compose tree. */
    private fun textView(view: View): View {
        if (view.javaClass.simpleName == "AndroidComposeView") return view
        val group = view as? ViewGroup ?: error("no Compose view")
        for (index in 0 until group.childCount) runCatching { return textView(group.getChildAt(index)) }
        error("no Compose view")
    }

    @Test
    fun picturesOfKeysAndPasswordsAreNeverAllowed() {
        val open = AppSettings(blockScreenshots = false)
        assertFalse(blocksScreenshots(open, welcome = false, Route.Chats))
        assertTrue(blocksScreenshots(open.copy(blockScreenshots = true), welcome = false, Route.Chats))
        assertTrue(blocksScreenshots(open, welcome = true, Route.Chats))
        assertTrue(blocksScreenshots(open, welcome = false, Route.Page(SettingsPage.CONNECTION)))
        assertFalse(blocksScreenshots(open, welcome = false, Route.Page(SettingsPage.ALOUD)))
        assertTrue(blocksScreenshots(open.copy(aloudOnline = true), welcome = false, Route.Page(SettingsPage.ALOUD)))
        assertTrue(blocksScreenshots(open, welcome = false, Route.Browser()))
        assertTrue(blocksScreenshots(open, welcome = false, Route.Share))
        assertTrue(blocksScreenshots(null, welcome = false, Route.Chats))
        val secret = setOf(SetupPage.VAULT, SetupPage.VAULT_ENTRY, SetupPage.APP_SIGN_IN, SetupPage.TELEGRAM, SetupPage.MODEL_KEY)
        for (page in SetupPage.entries) assertEquals(page.name, page in secret, blocksScreenshots(open, welcome = false, Route.Setup(page)))
    }

    @Test
    fun onlyTheRequestTheOwnerCameFromHandsOverTheBrowser() {
        start()
        val turns = listOf(
            Turn(id = "t0", status = "running"),
            Turn(id = "t1", status = "running", handoffMessageId = "m1"),
            Turn(id = "t2", status = "running", handoffMessageId = "m2"),
        )
        val browser = controller.browser
        browser.reset("m2")
        assertEquals("t2", browser.requestIn(turns))
        browser.reset("gone")
        assertNull(browser.requestIn(turns))
        browser.reset(null)
        assertEquals("t1", browser.requestIn(turns))
    }

    @Test
    fun aLongAddressIsShownToItsEnd() {
        start()
        act { open(Route.Browser()) }
        val host = "bank.example.org.sign-in.account-check.a-very-long-name-that-hides-the-end.example.com"
        act {
            browser.state = BrowserState(true, "b1", "Bank", "active", "")
            browser.turnId = "t1"
            browser.live = true
        }
        compose.onNodeWithText("Address unknown").assertIsDisplayed()
        compose.onNodeWithContentDescription("Paste").assertIsNotEnabled()
        act { browser.site = "https://$host" }
        val lines = ArrayList<TextLayoutResult>()
        compose.onNodeWithText(host).assertIsDisplayed().fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(lines)
        assertFalse(lines.single().hasVisualOverflow)
        assertTrue(lines.single().lineCount > 1)
        compose.onNodeWithContentDescription("Paste").assertIsEnabled()
    }

    @Test
    fun soundOnTheDiskIsEncryptedAndReadableFromAnyPlace() {
        val file = File.createTempFile("sound", null)
        val sound = VoiceFile(file)
        val plain = Random(7).nextBytes(10_000)
        sound.create().use { it.write(plain) }
        assertEquals(10_000L, sound.length)
        assertFalse(file.readBytes().contentEquals(plain))
        for ((position, size) in listOf(0 to 16, 0 to 10_000, 1 to 1, 15 to 2, 4_097 to 333, 9_990 to 10)) {
            val into = ByteArray(size + 3)
            assertEquals(size, sound.read(position.toLong(), into, 3, size))
            assertArrayEquals(plain.copyOfRange(position, position + size), into.copyOfRange(3, size + 3))
        }
        assertEquals(10, sound.read(9_990, ByteArray(64), 0, 64))
        assertEquals(-1, sound.read(10_000, ByteArray(8), 0, 8))
        sound.delete()
    }
}
