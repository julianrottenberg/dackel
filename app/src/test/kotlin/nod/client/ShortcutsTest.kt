package nod.client

import nod.client.logic.PendingChat
import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.ShortcutManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.logic.PendingShortcut
import nod.client.logic.ShortcutRequest
import nod.client.ui.NodController
import nod.client.ui.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The app icon's shortcuts: a non-exported router, three screens, and nothing sent. */
@RunWith(RobolectricTestRunner::class)
class ShortcutsTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val shortcuts get() = RuntimeEnvironment.getApplication().getSystemService(ShortcutManager::class.java)

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    private fun ready() {
        compose.waitForSettings(controller)
        act {
            testApi = nod.api
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        }
    }

    /** What happens when the router has started MainActivity again. */
    private fun comeBack() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun ids() = shortcuts.dynamicShortcuts.map { it.id }.toSet()

    @Test
    fun onlyTheThreeFixedActionsMeanAnything() {
        assertEquals(ShortcutRequest.TASKS, ShortcutRequest.of("nod.client.shortcut.TASKS"))
        assertNull(ShortcutRequest.of("android.intent.action.SEND"))
        assertNull(ShortcutRequest.of(null))
        assertEquals(3, ShortcutRequest.offered(tasksTab = true).size)
        assertFalse(ShortcutRequest.TASKS in ShortcutRequest.offered(tasksTab = false))
    }

    @Test
    fun theRouterPassesOnlyTheActionAndStartsTheAppBare() {
        PendingShortcut.take()
        val intent = Intent(ShortcutRequest.NEW_MESSAGE.action).putExtra("text", "Hello from Ben")
        val router = Robolectric.buildActivity(ShortcutRouterActivity::class.java, intent).setup().get()
        val started = shadowOf(router).nextStartedActivity
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertEquals(Intent.ACTION_MAIN, started.action)
        assertNull(started.extras?.getString("text"))
        assertTrue(router.isFinishing)
        assertEquals(ShortcutRequest.NEW_MESSAGE, PendingShortcut.take())

        Robolectric.buildActivity(ShortcutRouterActivity::class.java, Intent("example.org.OTHER")).setup()
        assertNull(PendingShortcut.take())
    }

    @Test
    fun theAppOffersItsShortcutsOnlyWhileSetUpAndHidesTasksWithItsTab() {
        ready()
        compose.waitFor { ids() == setOf("new-message", "voice-message", "tasks") }
        assertTrue(shortcuts.dynamicShortcuts.all { it.intent?.component?.className == ShortcutRouterActivity::class.java.name })
        act { settings = settings!!.copy(tasksTab = false) }
        compose.waitFor { ids() == setOf("new-message", "voice-message") }
        act { settings = AppSettings() }
        compose.waitFor { ids().isEmpty() }
    }

    @Test
    fun eachShortcutOpensItsScreenAndSendsNothing() {
        ready()
        PendingShortcut.set(ShortcutRequest.TASKS)
        comeBack()
        assertEquals(Route.Tasks, controller.route)

        PendingShortcut.set(ShortcutRequest.NEW_MESSAGE)
        comeBack()
        assertEquals(Route.Chat(null), controller.route)
        compose.waitFor { controller.composerWanted == 0L }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasText("Message Nod")).assertIsFocused()

        act { open(Route.Tasks) }
        PendingShortcut.set(ShortcutRequest.VOICE_MESSAGE)
        comeBack()
        assertEquals(Route.Chat(null), controller.route)
        assertTrue(nod.requests.none { it.method != "GET" })
    }

    @Test
    fun newMessageAlsoWorksInTheChatThatIsOpen() {
        ready()
        act { open(Route.Chat(null)) }
        val field = compose.onNode(hasSetTextAction() and hasText("Message Nod"))
        field.assertIsNotFocused()
        PendingShortcut.set(ShortcutRequest.NEW_MESSAGE)
        comeBack()
        compose.waitFor { controller.composerWanted == 0L }
        compose.waitForIdle()
        field.assertIsFocused()
    }

    @Test
    fun aVoiceWishCountsOnceAndOnlyWhileFresh() {
        ready()
        act { voiceWanted = 1_000L }
        assertTrue(controller.takeVoiceWish(now = 5_000L))
        assertFalse(controller.takeVoiceWish(now = 5_000L))
        act { voiceWanted = 1_000L }
        assertFalse(controller.takeVoiceWish(now = 60_000L))
    }

    @Test
    fun aVoiceWishWaitsUntilThePhoneIsUnlocked() {
        ready()
        val keyguard = shadowOf(compose.activity.getSystemService(KeyguardManager::class.java))
        keyguard.setIsDeviceLocked(true)
        act {
            canRecord = true
            openShortcut(ShortcutRequest.VOICE_MESSAGE)
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertTrue("nothing starts below the lock screen", controller.voiceWanted > 0L)
        assertNull(controller.voice.recorder)
        keyguard.setIsDeviceLocked(false)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitFor { controller.voiceWanted == 0L }
    }

    @Test
    fun aVoiceWishIsDroppedWhenThePhoneStaysLocked() {
        ready()
        shadowOf(compose.activity.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(true)
        act {
            canRecord = true
            openShortcut(ShortcutRequest.VOICE_MESSAGE)
        }
        compose.mainClock.advanceTimeBy(25_000)
        compose.waitFor { controller.voiceWanted == 0L }
        assertNull(controller.voice.recorder)
        assertNull("the microphone is not even asked for", shadowOf(compose.activity).lastRequestedPermission)
    }

    /** Both taps came before the app looked once. */
    @Test
    fun ofAShortcutAndANotificationTheLastTapIsKept() {
        PendingShortcut.set(ShortcutRequest.TASKS)
        PendingChat.set("bot-ada")
        assertNull(PendingShortcut.take())
        assertEquals("bot-ada", PendingChat.take())

        PendingChat.set("bot-ada")
        PendingShortcut.set(ShortcutRequest.TASKS)
        assertNull(PendingChat.take())
        assertEquals(ShortcutRequest.TASKS, PendingShortcut.take())
    }
}
