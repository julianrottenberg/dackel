package nod.client

import android.Manifest
import android.app.NotificationManager
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.logic.NotificationLogic
import nod.client.logic.SeenState
import nod.client.logic.VisibleChat
import nod.client.model.AppState
import nod.client.model.ChatMessage
import nod.client.notify.NotificationPoster
import nod.client.ui.NodController
import nod.client.ui.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The app on the screen takes away the notifications of the chat it shows. */
@RunWith(RobolectricTestRunner::class)
class NotificationClearTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
                Manifest.permission.HIDE_OVERLAY_WINDOWS,
                Manifest.permission.POST_NOTIFICATIONS,
            )
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    private fun message(id: String, botId: String?) = ChatMessage(
        id, "assistant", "Hello Ben", "2026-01-02T03:04:05Z", "turn", botId, null,
        answerChoicesPending = false, interactionOpen = false,
    )

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    /** Clearing runs off the main thread. */
    private fun settled(what: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < end) Thread.sleep(10)
        return what()
    }

    @Test
    fun openingAChatTakesItsNotificationsAway() {
        // An earlier test class in this process may have ended inside a chat.
        VisibleChat.current()?.let { VisibleChat.hide(it) }
        compose.waitForSettings(controller)
        act {
            testApi = nod.api
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        }
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        val baseline = NotificationLogic.decide(SeenState(), AppState("thread", emptyList(), emptyList(), true)).next
        val decision = NotificationLogic.decide(
            baseline,
            AppState("thread", listOf(message("m1", null), message("a1", "bot-ada")), emptyList(), true),
        )
        assertEquals(2, NotificationPoster.post(context, decision).posted)

        act { open(Route.Chat("bot-ada")) }
        assertEquals("bot-ada", VisibleChat.current())
        settled { manager.activeNotifications.size == 1 }
        assertEquals(
            "only the notification of Nod's own chat is left",
            listOf(NotificationPoster.tagFor(context, NotificationLogic.MAIN_CHAT)),
            manager.activeNotifications.map { it.tag },
        )

        act { back() }
        assertNull("the chat list is no chat", VisibleChat.current())
        assertEquals(1, manager.activeNotifications.size)

        act { open(Route.Chat(null, messageId = "m0")) }
        assertNull("an old message from search shows nothing new", VisibleChat.current())
        assertEquals(1, manager.activeNotifications.size)
        act { back() }

        act { open(Route.Chat(null)) }
        assertEquals(NotificationLogic.MAIN_CHAT, VisibleChat.current())
        assertTrue(settled { manager.activeNotifications.isEmpty() })
        act { back() }
    }
}
