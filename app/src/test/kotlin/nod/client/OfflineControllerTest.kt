package nod.client

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import nod.client.data.AppSettings
import nod.client.data.ChatArchive
import nod.client.data.DraftStore
import nod.client.logic.ConnectionState
import nod.client.logic.VisibleChat
import nod.client.net.HttpResponse
import nod.client.notify.NotificationChannels
import nod.client.notify.NotificationPoster
import nod.client.ui.ChatListScreen
import nod.client.ui.NodApp
import nod.client.ui.NodController
import nod.client.ui.ReplyTarget
import nod.client.ui.Route
import nod.client.ui.TasksScreen
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
class OfflineControllerTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() = shadowOf(RuntimeEnvironment.getApplication())
            .grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val directory = File.createTempFile("offline-controller", "").let {
        it.delete()
        File(it.parentFile, "offline-controller-${UUID.randomUUID()}").apply { mkdirs() }
    }
    private var erased: CountDownLatch? = null
    private val archive = ChatArchive(
        directory = directory,
        wrapKey = { it },
        unwrapKey = { it },
        eraseKey = { erased?.countDown() },
        isLocked = { false },
        now = { Instant.parse("2026-01-31T12:00:00Z") },
    )

    private fun message(id: String, text: String, approval: Boolean = false) = JSONObject()
        .put("id", id)
        .put("role", "assistant")
        .put("text", text)
        .put("createdAt", "2026-01-31T11:00:00Z")
        .apply {
            if (approval) {
                put("approval", JSONObject().put("id", "approval-1").put("state", "pending").put("title", "Write to Ben"))
            }
        }

    private fun state(text: String = "Hello Ben", approval: Boolean = false) = JSONObject()
        .put("threadId", "thread-1")
        .put("configuration", JSONObject().put("llmReady", true).put("conversationResetEnabled", true))
        .put("messages", JSONArray().put(message("m1", text, approval)))
        .put("bots", JSONArray())

    private fun controller(
        keepChats: Boolean = true,
        nod: FakeNod = FakeNod(),
        settings: AppSettings = AppSettings(
            serverUrl = "https://nod.example.ts.net",
            token = "synthetic-test-token",
            keepChats = keepChats,
        ),
    ): NodController {
        val controller = NodController.forTest(RuntimeEnvironment.getApplication(), settings, archive, nod.api)
        compose.waitFor {
            controller.connectionState != ConnectionState.NotSetUp
        }
        return controller
    }

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test
    fun startWithoutAConnectionShowsStoredChatsAndTheQuietLine() {
        archive.save(state())
        val controller = controller()
        controller.connectionState = ConnectionState.Failed("Try again later")

        assertEquals("Hello Ben", controller.appState?.messages?.single()?.text)
        assertNotNull(controller.storedChatsAt)
        compose.runOnUiThread {
            compose.activity.setContent { ChatListScreen(controller, onOpenLogin = {}) }
        }
        compose.onNodeWithText("Hello Ben", substring = true).assertIsDisplayed()
        compose.onNodeWithText("As of: ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Try again later", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed()
    }

    @Test
    fun theFirstLiveAnswerReplacesStoredChatsAndTheirLine() {
        archive.save(state("Stored answer"))
        val nod = FakeNod().apply { on("GET /api/state", state("Live answer").toString()) }
        val controller = controller(nod = nod)
        assertNotNull(controller.storedChatsAt)

        runBlocking { controller.refreshNow() }

        assertEquals("Live answer", controller.appState?.messages?.single()?.text)
        assertNull(controller.storedChatsAt)
        assertTrue(controller.connectionState is ConnectionState.Connected)
    }

    @Test
    fun offByDefaultReadsAndWritesNothing() {
        archive.save(state())
        erased = CountDownLatch(1)
        val nod = FakeNod().apply { on("GET /api/state", state("Live answer").toString()) }
        val controller = controller(keepChats = false, nod = nod)

        assertNull(controller.appState)
        assertTrue(erased!!.await(5, TimeUnit.SECONDS))
        assertFalse(directory.exists())
        runBlocking { controller.refreshNow() }
        controller.left()
        assertFalse(directory.exists())
    }

    @Test
    fun turningOffDeletesTheArchiveAndItsKey() {
        archive.save(state())
        erased = CountDownLatch(1)
        val controller = controller()
        assertNotNull(controller.appState)

        controller.setKeepChats(false)

        assertTrue(erased!!.await(5, TimeUnit.SECONDS))
        assertFalse(directory.exists())
        assertFalse(controller.settings!!.keepChats)
        assertNull(controller.storedChatsAt)
        assertNull("nothing on the screen is from Nod itself yet", controller.appState)
    }

    @Test
    fun changingTheServerDeletesTheArchive() {
        archive.save(state())
        erased = CountDownLatch(1)
        val controller = controller(nod = FakeNod().apply { on("GET /api/state", state("Another Nod").toString()) })
        controller.connection.form.address = "https://other.example.ts.net"
        controller.connection.form.token = "other-synthetic-test-token"
        controller.requestedChat = "bot-ada"

        controller.connection.save()
        compose.waitFor { !controller.connecting }

        assertTrue(erased!!.await(5, TimeUnit.SECONDS))
        assertFalse(directory.exists())
        assertNull("that chat is on the old server", controller.requestedChat)
    }

    @Test
    fun aStoredApprovalCannotBeAnswered() {
        archive.save(state(approval = true))
        val nod = FakeNod()
        val controller = controller(nod = nod)
        val stored = controller.appState!!.messages.single()

        controller.answerApproval(stored, approved = true, botId = null)

        assertTrue(nod.requests.isEmpty())
        assertTrue(controller.answering.isEmpty())
        assertNotNull(controller.notice)
    }

    @Test
    fun aStoredQuestionCannotBeDismissed() {
        val raw = state()
        raw.getJSONArray("messages").getJSONObject(0).put("answerChoicesPending", true)
        archive.save(raw)
        val nod = FakeNod()
        val controller = controller(nod = nod)
        val stored = controller.appState!!.messages.single()

        controller.dismiss(stored)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(nod.requests.isEmpty())
        assertNotNull(controller.notice)
    }

    @Test
    fun aWrittenReplyToAStoredQuestionIsOnlyANormalMessage() {
        val raw = state()
        raw.getJSONArray("messages").getJSONObject(0).put("answerChoicesPending", true)
        archive.save(raw)
        val nod = FakeNod().apply {
            on("POST /api/messages", "{}")
            on("GET /api/state", state("Live answer").toString())
        }
        val controller = controller(nod = nod)
        val key = DraftStore.chatKey(null)
        controller.inputs[key] = "Inside"
        controller.replies[key] = ReplyTarget("m1", "Which table?")

        controller.send(null)

        compose.waitFor {
            nod.sent("POST /api/messages").isNotEmpty()
        }
        val sent = nod.sent("POST /api/messages").single()
        assertFalse(sent.has("questionAnswer"))
        assertEquals("Inside", sent.getString("text"))
    }

    @Test
    fun aPendingHelperPageSurvivesTheNextRefresh() {
        val raw = state().put("bots", JSONArray().put(JSONObject().put("id", "bot-ada").put("name", "Ada")))
        val controller = controller()
        val key = DraftStore.chatKey("bot-ada")

        controller.keeper.queue(raw, mapOf(key to JSONArray().put(message("h1", "Ada answer"))))
        controller.keeper.queue(raw, emptyMap())
        controller.left()

        compose.waitFor {
            archive.load()?.pages?.get(key)?.messages?.singleOrNull()?.text == "Ada answer"
        }
    }

    @Test
    fun aHelperWithoutAStorableAnswerIsAskedForOnlyOnce() {
        val bots = JSONArray().put(
            JSONObject().put("id", "bot-ada").put("name", "Ada").put("latestReply", JSONObject().put("at", "2025-06-01T10:00:00Z")),
        )
        val old = JSONArray().put(message("h1", "Long ago").put("createdAt", "2025-06-01T10:00:00Z"))
        val nod = FakeNod().apply {
            on("GET /api/state", state().put("bots", bots).toString())
            on("GET /api/bots/bot-ada/messages", JSONObject().put("messages", old).put("hasMore", false).toString())
        }
        val controller = controller(nod = nod)
        val asked = { nod.requests.count { it.path.startsWith("/api/bots/bot-ada/messages") } }

        runBlocking { controller.refreshNow() }
        compose.waitFor {
            asked() == 1
        }
        repeat(3) {
            runBlocking { controller.refreshNow() }
            Thread.sleep(100)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(1, asked())
    }

    @Test
    fun storedTasksWaitForLiveStateInsteadOfClaimingToBeEmpty() {
        archive.save(state())
        val controller = controller()
        controller.sampleMode = true
        controller.connectionState = ConnectionState.Failed("Tasks need a connection")

        compose.runOnUiThread { compose.activity.setContent { TasksScreen(controller, onOpenLogin = {}) } }

        compose.onNodeWithText("Tasks need a connection").assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.tasks_empty_title)).assertDoesNotExist()
    }

    @Test
    fun storedChatsKeepNotificationsUntilLiveStateArrives() {
        archive.save(state())
        val controller = controller()
        controller.sampleMode = true
        controller.open(Route.Chat(null))
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        NotificationPoster.ensureChannels(context)
        val tag = NotificationPoster.tagFor(context, "main")
        val notification = Notification.Builder(context, NotificationChannels.MESSAGES)
            .setSmallIcon(R.drawable.ic_chats)
            .setContentTitle("Nod")
            .setContentText("Message for Ben")
            .build()
        manager.notify(tag, 77, notification)
        try {
            compose.runOnUiThread {
                compose.activity.setContent {
                    NodApp(controller, onOpenLogin = {}, onNotificationsRequested = {})
                }
            }
            compose.waitForIdle()
            assertNull(VisibleChat.current())
            assertTrue(manager.activeNotifications.any { it.tag == tag && it.id == 77 })

            compose.runOnUiThread { controller.storedChatsAt = null }
            compose.waitFor {
                manager.activeNotifications.none { it.tag == tag && it.id == 77 }
            }
            assertEquals("main", VisibleChat.current())
        } finally {
            VisibleChat.hide("main")
            manager.cancelAll()
        }
    }

    @Test
    fun aResetClearsOnlyTheStoredMainChat() {
        val withHelper = state().put(
            "bots",
            JSONArray().put(JSONObject().put("id", "bot-ada").put("name", "Ada")),
        )
        archive.save(
            withHelper,
            mapOf(DraftStore.chatKey("bot-ada") to JSONArray().put(message("h1", "Ada answer"))),
        )
        val controller = controller()
        controller.testApi = FakeNod().apply {
            on("POST /api/conversation/reset", "{}")
            on("GET /api/state", state("After reset").toString())
        }.api

        controller.resetConversation()

        compose.waitFor {
            !File(directory, "main.bin").exists()
        }
        assertFalse(File(directory, "main.bin").exists())
        assertTrue(directory.listFiles().orEmpty().any { it.name.startsWith("bot-") })
    }

    /** Every way to send something about a stored message. New text of the owner's still goes out. */
    @Test
    fun nothingInStoredChatsReachesNod() {
        val raw = state()
        raw.getJSONArray("messages").getJSONObject(0).put("retryable", true)
        raw.put("bots", JSONArray().put(JSONObject().put("id", "bot-ada").put("name", "Ada").put("status", "working")))
        archive.save(raw)
        val nod = FakeNod()
        val controller = controller(nod = nod)
        val stored = controller.appState!!.messages.single()
        assertFalse(controller.isWorking("bot-ada"))

        val tries = listOf<Pair<String, NodController.() -> Unit>>(
            "react" to { react(stored, "\uD83D\uDC4D", null) },
            "retry" to { retryTurn(stored, null) },
            "stop" to { stopTurn("bot-ada") },
            "pass" to { pass(stored) },
        )
        for ((name, attempt) in tries) {
            controller.notice = null
            compose.runOnUiThread { controller.attempt() }
            assertEquals(name, controller.text(R.string.stored_answer_unavailable), controller.notice)
        }
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(emptyList<String>(), nod.requests.map { it.method + " " + it.path })
        assertTrue(controller.outbox.isEmpty())
        assertTrue(controller.appState!!.messages.single().reactions.isEmpty())
    }

    @Test
    fun anotherTokenThatNodAcceptsTakesTheOldChatsOffTheScreen() {
        val old = FakeNod().apply { on("GET /api/state", state("Old token answer").toString()) }
        val controller = controller(nod = old)
        runBlocking { controller.refreshNow() }
        assertEquals("Old token answer", controller.appState?.messages?.single()?.text)

        val fresh = FakeNod().apply { on("GET /api/state", state("New token answer").toString()) }
        compose.runOnUiThread {
            controller.testApi = fresh.api
            controller.connection.form.address = "https://nod.example.ts.net"
            controller.connection.form.token = "second-synthetic-test-token"
            controller.connection.save()
        }
        compose.waitFor {
            controller.settings?.token == "second-synthetic-test-token" && !controller.connecting
        }
        runBlocking { controller.refreshNow() }

        assertEquals("New token answer", controller.appState?.messages?.single()?.text)
        assertEquals("New token answer", controller.messagesOf(null)?.messages?.single()?.text)
    }

    @Test
    fun aResetDoesNotLoseAHelpersAnswerThatWaitsForItsWrite() {
        var reset = false
        val nod = FakeNod()
        nod.on("GET /api/state") {
            val now = state(if (reset) "After the reset" else "Hello Ben")
                .put("threadId", if (reset) "thread-2" else "thread-1")
                .put(
                    "bots",
                    JSONArray().put(
                        JSONObject().put("id", "bot-ada").put("name", "Ada")
                            .put("latestReply", JSONObject().put("at", "2026-01-31T11:00:00Z")),
                    ),
                )
            HttpResponse(200, emptyMap(), now.toString())
        }
        nod.on("GET /api/bots/bot-ada/messages", JSONObject().put("messages", JSONArray().put(message("h1", "Ada's answer"))).put("hasMore", false).toString())
        nod.on("POST /api/conversation/reset") {
            reset = true
            HttpResponse(200, emptyMap(), "{}")
        }
        val controller = controller(nod = nod)
        fun settle(until: () -> Boolean) = compose.waitFor {
            until()
        }
        fun asked() = nod.requests.count { it.path.startsWith("/api/bots/bot-ada/messages") }
        runBlocking { controller.refreshNow() }
        settle { asked() == 1 }
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        compose.runOnUiThread { controller.resetConversation() }
        settle { controller.appState?.threadId == "thread-2" }
        settle {
            controller.left()
            archive.load()?.pages?.get("bot:bot-ada")?.messages?.singleOrNull()?.id == "h1"
        }
        assertTrue("asked ${asked()} times", asked() <= 2)
    }

    @Test
    fun offlineSearchFindsWhatIsShownOnThePhone() {
        val raw = state()
        raw.getJSONArray("messages").getJSONObject(0)
            .put("text", "raw internal words")
            .put("displayText", "Visible words on the phone")
            .put("audioCaption", null)
        archive.save(raw)
        val controller = controller()
        assertNotNull(controller.storedChatsAt)

        val shown = runBlocking { controller.searchMessages("visible words", null) }.getOrThrow().messages
        assertEquals(listOf("m1"), shown.map { it.id })
        val hidden = runBlocking { controller.searchMessages("raw internal", null) }.getOrThrow().messages
        assertTrue(hidden.isEmpty())
        assertEquals("offline search must not page", false, controller.messagesOf(null)?.hasMore)
    }
}
