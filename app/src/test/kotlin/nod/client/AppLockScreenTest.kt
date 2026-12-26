package nod.client

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import nod.client.data.AppSettings
import nod.client.data.LockAfter
import nod.client.logic.AppLock
import nod.client.logic.NotificationLogic
import nod.client.logic.PendingChat
import nod.client.logic.PendingShare
import nod.client.logic.PendingShortcut
import nod.client.logic.ShortcutRequest
import nod.client.logic.SharedItems
import nod.client.logic.VisibleChat
import nod.client.notify.QuickReplyModel
import nod.client.ui.AppLockScreen
import nod.client.ui.NodController
import nod.client.ui.OwnerCheck
import nod.client.ui.Route
import nod.client.ui.Samples
import nod.client.ui.SecureActivity
import nod.client.ui.appLock
import nod.client.ui.copySensitiveText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class AppLockScreenTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() = shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    @Before
    fun reset() {
        appLock.reset()
        PendingChat.take()
        PendingShortcut.take()
        PendingShare.current()?.let { PendingShare.done(it.id) }
        VisibleChat.current()?.let { VisibleChat.hide(it) }
        QuickReplyModel.testApi = null
        QuickReplyModel.testSettings = null
    }

    @After
    fun cleanUp() {
        appLock.reset()
        PendingChat.take()
        PendingShortcut.take()
        PendingShare.current()?.let { PendingShare.done(it.id) }
        QuickReplyModel.testApi = null
        QuickReplyModel.testSettings = null
        secure(false)
    }

    private fun secure(value: Boolean) {
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(value)
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    private fun start(route: Route = Route.Chats, after: LockAfter = LockAfter.FIVE_MINUTES, deviceSecure: Boolean = true) {
        secure(deviceSecure)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForSettings(controller)
        nod.on(
            "GET /api/state",
            """{"threadId":"sample-thread","configuration":{"llmReady":true},"turns":[],"bots":[],"messages":[]}""",
        )
        act {
            testApi = nod.api
            Samples.chats(this)
            sampleMode = false
            settings = settings?.copy(lockAfter = after)
            open(route)
            appLock.unlock()
        }
        compose.waitForIdle()
    }

    private fun engage() {
        compose.runOnUiThread { appLock.screenOff() }
        compose.waitForIdle()
        compose.onNodeWithText("Watchtide is locked").assertIsDisplayed()
    }

    private fun unlock() {
        compose.runOnUiThread { appLock.unlock() }
        compose.waitForIdle()
    }

    private fun newIntent() {
        val method = MainActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java).apply { isAccessible = true }
        compose.runOnUiThread { method.invoke(compose.activity, Intent(compose.activity, MainActivity::class.java)) }
        compose.waitForIdle()
    }

    @Test
    fun whatWasCopiedGoesWithTheLock() {
        start(Route.Chat(null))
        val clipboard = compose.activity.getSystemService(android.content.ClipboardManager::class.java)
        copySensitiveText(compose.activity, "message", "Hello Ben")
        engage()
        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun lockedPagesHaveNoSemanticsAndTheDraftComesBack() {
        start(Route.Chat(null))
        compose.onNodeWithContentDescription("Message Nod").performTextInput("A draft for Ada")
        compose.onNodeWithText("A draft for Ada").assertIsDisplayed()
        engage()
        compose.onNodeWithContentDescription("Message Nod").assertDoesNotExist()
        compose.onNodeWithText("A draft for Ada").assertDoesNotExist()
        unlock()
        compose.onNodeWithText("A draft for Ada").assertIsDisplayed()
        // With words in it the field has no label of its own, or a screen reader would read that instead of them.
        compose.onNodeWithContentDescription("Message Nod").assertDoesNotExist()
        compose.onNodeWithText("A draft for Ada").performTextClearance()
        compose.onNodeWithContentDescription("Message Nod").assertExists()
    }

    @Test
    fun linkSheetsAndNoticesLeaveWithThePages() {
        start(Route.Chat(null))
        act {
            Samples.chats(this)
            viewModelScope.cancel()
            sampleMode = false
            open(Route.Chat(null))
        }
        compose.onNode(hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText("shared notes", substring = true))
        val linkBounds = compose.onNodeWithText("shared notes", substring = true).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("shared notes", substring = true).performTouchInput {
            click(Offset(linkBounds.width * 0.85f, linkBounds.height * 0.85f))
        }
        compose.onNodeWithText("https://example.org/notes").assertIsDisplayed()
        act { notice = "Photo lost" }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Photo lost").assertExists()
        engage()
        compose.onNodeWithText("https://example.org/notes").assertDoesNotExist()
        compose.onNodeWithText("Open").assertDoesNotExist()
        compose.onNodeWithText("Photo lost").assertDoesNotExist()
    }

    @Test
    fun theScrollPlaceComesBack() {
        start(Route.Settings)
        compose.onNode(hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText("About"))
        compose.onNodeWithText("About").assertIsDisplayed()
        engage()
        unlock()
        compose.onNodeWithText("About").assertIsDisplayed()
    }

    @Test
    fun backOnTheCoverLeavesTheHiddenStackAlone() {
        start(Route.Chat(null))
        val before = controller.stack
        engage()
        val dispatcher = compose.activity.onBackPressedDispatcher
        val enabled = dispatcher.javaClass.getDeclaredField("hasEnabledCallbacks").apply { isAccessible = true }.getBoolean(dispatcher)
        assertTrue(!enabled)
        compose.runOnUiThread { dispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(before, controller.stack)
        unlock()
        assertEquals(Route.Chat(null), controller.route)
    }

    @Test
    fun aNotificationWaitsForUnlock() {
        start()
        engage()
        PendingChat.set("bot-ada")
        newIntent()
        assertEquals(Route.Chats, controller.route)
        unlock()
        assertEquals(Route.Chat("bot-ada"), controller.route)
    }

    @Test
    fun aShortcutWaitsForUnlock() {
        start()
        engage()
        PendingShortcut.set(ShortcutRequest.TASKS)
        newIntent()
        assertEquals(Route.Chats, controller.route)
        unlock()
        assertEquals(Route.Tasks, controller.route)
    }

    @Test
    fun anIncomingShareWaitsForUnlock() {
        start()
        engage()
        val shared = SharedItems("share-2", "Ada", "For Ben", emptyList())
        assertTrue(PendingShare.offer(shared))
        newIntent()
        assertEquals(Route.Chats, controller.route)
        assertNull(controller.sharing.items)
        unlock()
        assertEquals(Route.Share, controller.route)
        assertEquals(shared, controller.sharing.items)
    }

    private fun turn() {
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        compose.onNodeWithText("Watchtide is locked").assertIsDisplayed()
    }

    @Test
    fun aNotificationIsNotLostWhenThePhoneTurnsBeforeTheUnlock() {
        start()
        engage()
        PendingChat.set("bot-ada")
        newIntent()
        turn()
        unlock()
        assertEquals(Route.Chat("bot-ada"), controller.route)
    }

    @Test
    fun aShortcutIsNotLostWhenThePhoneTurnsBeforeTheUnlock() {
        start()
        engage()
        PendingShortcut.set(ShortcutRequest.TASKS)
        newIntent()
        turn()
        unlock()
        assertEquals(Route.Tasks, controller.route)
    }

    @Test
    fun aShareIsNotLostWhenThePhoneTurnsBeforeTheUnlock() {
        start()
        engage()
        val shared = SharedItems("share-3", "Ada", "For Ben", emptyList())
        assertTrue(PendingShare.offer(shared))
        newIntent()
        turn()
        unlock()
        assertEquals(Route.Share, controller.route)
        assertEquals(shared, controller.sharing.items)
    }

    @Test
    fun theLastThingTappedOpensAfterTheUnlock() {
        start()
        engage()
        PendingShortcut.set(ShortcutRequest.TASKS)
        newIntent()
        PendingChat.set("bot-ada")
        newIntent()
        unlock()
        assertEquals(Route.Chat("bot-ada"), controller.route)

        engage()
        PendingChat.set("bot-ben")
        newIntent()
        PendingShortcut.set(ShortcutRequest.TASKS)
        newIntent()
        unlock()
        assertEquals(Route.Tasks, controller.route)
        assertTrue(Route.Chat("bot-ben") !in controller.stack)
    }

    /** A page over the share would end it, and what was shared would be gone. */
    @Test
    fun aShareStaysOnTopOfANotificationTappedLater() {
        start()
        engage()
        val shared = SharedItems("share-4", "Ada", "For Ben", emptyList())
        assertTrue(PendingShare.offer(shared))
        newIntent()
        PendingChat.set("bot-ada")
        newIntent()
        unlock()
        assertEquals(Route.Share, controller.route)
        assertEquals(shared, controller.sharing.items)
        act { back() }
        assertEquals(Route.Chat("bot-ada"), controller.route)
    }

    @Test
    fun aVoiceShortcutWaitsForUnlock() {
        start()
        engage()
        PendingShortcut.set(ShortcutRequest.VOICE_MESSAGE)
        newIntent()
        assertEquals(0L, controller.voiceWanted)
        assertNull(controller.voice.recorder)
        unlock()
        assertEquals(Route.Chat(null), controller.route)
        assertNull(controller.voice.recorder)
    }

    @Test
    fun aShareWaitsForUnlockAndStaysBehindTheCover() {
        start(Route.Share)
        val shared = SharedItems("share-1", "Ada", "For Ben", emptyList())
        act { sharing.show(shared) }
        engage()
        assertEquals(shared, controller.sharing.items)
        assertEquals(Route.Share, controller.route)
        unlock()
        compose.onNodeWithText("For Ben").assertIsDisplayed()
    }

    @Test
    fun visibleChatIsEmptyWhileLocked() {
        start(Route.Chat(null))
        compose.waitFor { VisibleChat.current() == NotificationLogic.MAIN_CHAT }
        engage()
        compose.waitFor { VisibleChat.current() == null }
        unlock()
        compose.waitFor { VisibleChat.current() == NotificationLogic.MAIN_CHAT }
    }

    @Test
    fun neverAndAnInsecurePhoneDoNotShowTheCover() {
        start(after = LockAfter.NEVER)
        compose.runOnUiThread { appLock.screenOff() }
        compose.waitForIdle()
        compose.onNodeWithText("Watchtide is locked").assertDoesNotExist()
        secure(false)
        start(deviceSecure = false)
        compose.runOnUiThread { appLock.screenOff() }
        compose.waitForIdle()
        compose.onNodeWithText("Watchtide is locked").assertDoesNotExist()
    }

    @Test
    fun theAutomaticQuestionIsOnceAndTheButtonAsksAgain() {
        val lock = AppLock { 0L }
        val check = FakeOwnerCheck(compose.activity)
        compose.runOnUiThread { compose.activity.setContent { AppLockScreen(lock, check) } }
        compose.waitForIdle()
        assertEquals(1, check.asks)
        compose.onNodeWithText("Unlock").performClick()
        assertEquals(2, check.asks)
    }

    @Test
    fun turningThePhoneDoesNotAskASecondTime() {
        promptLock = AppLock { 0L }
        promptCheck = FakeOwnerCheck(RuntimeEnvironment.getApplication()).apply { finishImmediately = false }
        val prompt = org.robolectric.Robolectric.buildActivity(PromptActivity::class.java).setup()
        compose.waitFor { promptCheck.asks == 1 }
        prompt.recreate()
        compose.waitForIdle()
        assertEquals(1, promptCheck.asks)
        prompt.pause().stop().destroy()
    }

    @Test
    fun comingBackAsksAgainByItself() {
        var now = 0L
        promptLock = AppLock { now }
        promptCheck = FakeOwnerCheck(RuntimeEnvironment.getApplication()).apply { onAsk = { promptLock.promptFinished() } }
        val prompt = org.robolectric.Robolectric.buildActivity(PromptActivity::class.java).setup()
        compose.waitFor { promptCheck.asks == 1 }
        // The activity under test reports to the app's own lock, so the test tells this one.
        promptLock.activityStarted()
        prompt.pause().stop()
        promptLock.activityStopped(changingConfigurations = false)
        now = 60_000L
        promptLock.activityStarted()
        prompt.restart().start().resume()
        compose.waitFor { promptCheck.asks == 2 }
        prompt.pause().stop().destroy()
    }

    @Test
    fun noQuestionWhileTheScreenIsDark() {
        val power = shadowOf(RuntimeEnvironment.getApplication().getSystemService(PowerManager::class.java))
        power.turnScreenOn(false)
        try {
            val lock = AppLock { 0L }
            val check = FakeOwnerCheck(compose.activity)
            compose.runOnUiThread { compose.activity.setContent { AppLockScreen(lock, check) } }
            compose.waitForIdle()
            assertEquals(0, check.asks)
            assertTrue(!lock.unlockAsked)
        } finally {
            power.turnScreenOn(true)
        }
    }

    @Test
    fun aFrozenAppThatOnlyHearsTheScreenGoOnLocksToo() {
        start()
        compose.runOnUiThread { RuntimeEnvironment.getApplication().sendBroadcast(Intent(Intent.ACTION_SCREEN_ON)) }
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        compose.onNodeWithText("Watchtide is locked").assertIsDisplayed()
    }

    /** The lock engaged in the background: the old page must not be drawn for even one frame. */
    @Test
    fun theOldPageStaysInvisibleUntilTheLockIsDrawn() {
        start(Route.Chat(null))
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        appLock.screenOff()
        val seen = mutableListOf<Float>()
        val content = compose.activity.findViewById<View>(android.R.id.content)
        assertEquals(1f, content.alpha)
        val watcher = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostStarted(activity: Activity) = run { seen += content.alpha }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        compose.activity.registerActivityLifecycleCallbacks(watcher)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(listOf(0f), seen)
        assertEquals(1f, content.alpha)
        compose.onNodeWithText("Watchtide is locked").assertIsDisplayed()
    }

    /** A slow phone may need long for the lock page. The old one must not come back meanwhile. */
    @Test
    fun theOldPageDoesNotComeBackWhileTheLockPageIsLate() {
        appLock.configure(LOCKABLE, deviceSecure = true, sampleMode = false)
        val old = org.robolectric.Robolectric.buildActivity(OldPageActivity::class.java).setup()
        old.get().drawn(covered = false)
        old.pause().stop()
        appLock.screenOff()
        old.restart().start().resume()
        val content = old.get().findViewById<View>(android.R.id.content)
        assertEquals(0f, content.alpha)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(0f, content.alpha)
        // An unlock that came before the lock page was ever drawn must not leave an empty screen.
        appLock.unlock()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(1f, content.alpha)
        old.pause().stop().destroy()
    }

    @Test
    fun aBackgroundDeadlineRunsAfterTheCompositionIsGone() {
        start(after = LockAfter.ONE_MINUTE)
        compose.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        assertTrue(appLock.locked)
    }

    private class FakeOwnerCheck(context: Context) : OwnerCheck(context) {
        var asks = 0
        var finishImmediately = true
        var onAsk = {}
        override val possible: Boolean = true

        override fun ask(title: String, onYes: () -> Unit, onDone: () -> Unit): Boolean {
            asks++
            onAsk()
            if (finishImmediately) onDone()
            return true
        }
    }

    class PromptActivity : SecureActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContent { AppLockScreen(promptLock, promptCheck) }
        }
    }

    /** A page that never hears of the lock. */
    class OldPageActivity : SecureActivity()

    private companion object {
        val LOCKABLE = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        lateinit var promptLock: AppLock
        lateinit var promptCheck: FakeOwnerCheck
    }
}
