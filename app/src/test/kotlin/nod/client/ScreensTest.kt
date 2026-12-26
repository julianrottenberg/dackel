package nod.client

import android.Manifest
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.data.ChatTextSize
import nod.client.data.ColorChoice
import nod.client.data.DraftStore
import nod.client.data.VoiceFile
import nod.client.data.ThemeChoice
import nod.client.logic.ConnectionState
import nod.client.logic.OutgoingMessage
import nod.client.logic.SecondLook
import nod.client.model.ModelAlternative
import nod.client.model.ModelIssue
import nod.client.model.ModelParser
import nod.client.model.ModelSelection
import nod.client.model.ModelWorkspace
import nod.client.model.BrowserState
import nod.client.model.NodPreferences
import nod.client.model.ScheduleModel
import nod.client.model.TaskDetail
import nod.client.model.TaskEvent
import nod.client.ui.ChatPage
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.SAMPLE_ROUTER
import nod.client.ui.Samples
import nod.client.ui.SettingsPage
import nod.client.ui.StillSend
import nod.client.ui.SetupPage
import nod.client.ui.SetupSamples
import nod.client.ui.SignInOutcome
import nod.client.ui.TalkStep
import nod.client.ui.VoiceRecorder
import nod.client.ui.appLock
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import nod.client.model.PreparedSource
import nod.client.model.PreparedWork
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Draws every screen with made-up data and writes it to app/build/screens, to be looked at.
 * The test itself fails when a screen crashes or stays empty.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class ScreensTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    /** A sheet or a dialog is a root of its own. [inside] names a text in it. */
    private fun shoot(name: String, inside: String? = null) {
        compose.waitForIdle()
        val bitmap = if (inside == null) {
            compose.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap()
        } else {
            val node = compose.onNode(isRoot() and hasAnyDescendant(hasText(inside))).fetchSemanticsNode()
            val window = (node.root as ViewRootForTest).view.rootView
            Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888).also { drawn ->
                compose.runOnUiThread { window.draw(android.graphics.Canvas(drawn)) }
            }
        }
        val middle = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(middle, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue("$name is empty", middle.toHashSet().size > 20)
        val file = File("build/screens/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun open(route: Route) = compose.runOnUiThread { controller.open(route) }

    private fun everyScreen(look: String) {
        compose.waitForSettings(controller)
        shoot("$look-00-welcome")
        compose.runOnUiThread { Samples.chats(controller) }
        shoot("$look-01-chats")
        open(Route.Chat(null))
        shoot("$look-02-chat")
        compose.runOnUiThread { controller.type(null, "Could @") }
        shoot("$look-02a-mention")
        compose.runOnUiThread {
            controller.type(null, "")
            SetupSamples.steps(controller.setup)
            controller.setup.stepLogs = mapOf("turn-m7" to checkNotNull(controller.setup.stepLogs["u2"]))
            controller.open(Route.Steps("turn-m7"))
        }
        shoot("$look-02b-steps")
        compose.runOnUiThread { controller.scheduleEditor.startFrom(controller.appState!!.tasks.first { it.id == "t4" }) }
        shoot("$look-02c-schedule-from-task")
        compose.runOnUiThread { controller.back() }
        compose.runOnUiThread { controller.open(Route.Chat(null)) }
        assertTrue("a screen reader can scroll the chat", compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty())
        compose.runOnUiThread { controller.open(Route.Chat(null, messageId = "m4")) }
        shoot("$look-03-chat-older")
        open(Route.Chats)
        open(Route.Chat("bot-ada"))
        shoot("$look-04-helper")
        compose.runOnUiThread {
            HeldSpeech.install(controller)
            val message = checkNotNull(controller.pages[DraftStore.chatKey("bot-ada")]?.messages?.firstOrNull { it.isAssistant })
            controller.readAloud(message, "bot-ada")
        }
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        shoot("$look-04a-reading")
        compose.runOnUiThread {
            controller.stopReading()
            controller.reader.shutdown()
            controller.speechEngines = null
        }
        compose.waitForIdle()
        open(Route.Tasks)
        shoot("$look-05-tasks")
        compose.runOnUiThread { controller.scheduleEditor.start(controller.work.schedules.orEmpty()[1]) }
        shoot("$look-05a-schedule-edit")
        compose.onNodeWithText("Claude Haiku 5.5").performScrollTo()
        shoot("$look-05a-schedule-model")
        compose.onNodeWithText("Claude Haiku 5.5").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        shoot("$look-05a-model-picker", inside = compose.activity.getString(R.string.model_choose))
        compose.onNodeWithText("Claude Sonnet 5.5").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("The calendar did not answer.").performScrollTo()
        shoot("$look-05b-schedule-runs")
        compose.runOnUiThread {
            controller.back()
            controller.scheduleEditor.start(null)
            controller.scheduleEditor.change { it.copy(timing = nod.client.logic.Timing.ONCE) }
        }
        shoot("$look-05c-schedule-new")
        compose.runOnUiThread { controller.back() }
        compose.onNodeWithText(compose.activity.getString(R.string.tasks_planned)).performClick()
        compose.waitForIdle()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Water the garden"))
        shoot("$look-05d-schedule-ideas")
        val planned = controller.work.schedules
        compose.runOnUiThread { controller.work.schedules = emptyList() }
        compose.waitForIdle()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(compose.activity.getString(R.string.schedules_empty_title)))
        shoot("$look-05e-schedule-empty")
        compose.runOnUiThread { controller.work.schedules = planned }
        compose.runOnUiThread {
            controller.open(Route.Task("t1"))
        }
        // The page empties what it had when it opens, so the story is given to it after that.
        compose.waitForIdle()
        compose.runOnUiThread {
            val task = controller.appState!!.tasks.first()
            fun event(id: String, type: String, words: String, helper: Boolean = false) =
                TaskEvent(id, type, words, "example.org", helper, "2026-12-20T10:0$id:00.000Z")
            controller.setup.tasks.desk.data = TaskDetail(
                task,
                "A ticket is chosen",
                fromSchedule = true,
                createdAt = "2026-12-20T10:00:00.000Z",
                events = listOf(
                    event("1", "step", "Comparing fares"),
                    event("2", "tool_complete", "Opened a page", helper = true),
                    event("3", "tool_failed", "Could not sign in"),
                    event("4", "message", "I found **two** trains for Ben."),
                ),
            )
        }
        shoot("$look-05f-task")
        compose.onNodeWithText("Comparing fares", substring = true).performScrollTo()
        shoot("$look-05f-task-story")
        open(Route.Files)
        shoot("$look-06-files")
        compose.runOnUiThread { controller.open(Route.File(controller.files.orEmpty().first())) }
        shoot("$look-07-file")
        open(Route.Settings)
        shoot("$look-08-settings")
        for (page in SettingsPage.entries) {
            open(Route.Settings)
            if (page == SettingsPage.ALOUD) compose.runOnUiThread { HeldSpeech.install(controller) }
            open(Route.Page(page))
            shoot("$look-09-${page.name.lowercase()}")
            if (page == SettingsPage.ALOUD) {
                compose.runOnUiThread {
                    controller.reader.shutdown()
                    controller.speechEngines = null
                }
            }
        }
        // An app that reads notifications: the page names it, and says so once the owner allowed it.
        val reader = "com.example.watch/com.example.watch.Reader"
        val write = controller.writeSettings
        compose.runOnUiThread { controller.writeSettings = {} }
        android.provider.Settings.Secure.putString(compose.activity.contentResolver, "enabled_notification_listeners", reader)
        compose.runOnUiThread { controller.setHome { it.copy(notificationContent = nod.client.data.NotificationContent.FULL_TEXT) } }
        open(Route.Settings)
        open(Route.Page(SettingsPage.NOTIFICATIONS))
        compose.onNodeWithText(compose.activity.getString(R.string.notify_readers_manage)).performScrollTo()
        shoot("$look-09b-notification-readers")
        compose.onNodeWithText(compose.activity.getString(R.string.notify_readers_allow)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, controller.settings?.trustedReaders?.size)
        compose.onNodeWithText(compose.activity.getString(R.string.notify_readers_forget)).performScrollTo()
        shoot("$look-09c-notification-readers-allowed")
        compose.onNodeWithText(compose.activity.getString(R.string.notify_readers_forget)).performClick()
        compose.waitForIdle()
        assertEquals("taken back", 0, controller.settings?.trustedReaders?.size)
        compose.runOnUiThread { controller.writeSettings = write }
        for (page in SetupPage.entries) {
            open(Route.Settings)
            val setup = controller.setup
            compose.runOnUiThread {
                when (page) {
                    SetupPage.NOTE -> setup.openNote(null)
                    SetupPage.VAULT_ENTRY -> {
                        controller.open(Route.Setup(SetupPage.VAULT))
                        setup.openVaultEntry(null, card = false)
                    }
                    SetupPage.APP_SIGN_IN -> SetupSamples.browserSignIn(setup)
                    SetupPage.AGENT -> setup.helpers.openHelper(controller.appState?.bots?.first())
                    SetupPage.MODEL_KEY -> {
                        controller.open(Route.Setup(SetupPage.MODELS))
                        setup.helpers.openKey()
                        setup.helpers.keyForm?.provider = "openai"
                    }
                    SetupPage.TELEGRAM -> {
                        setup.channels.data = setup.channels.data?.copy(items = emptyList())
                        setup.openTelegram()
                    }
                    SetupPage.NOD -> {
                        controller.open(Route.Setup(page))
                        setup.behaviour.desk.data = NodPreferences(timeZone = "America/New_York", proactivePaused = false)
                    }
                    else -> controller.open(Route.Setup(page))
                }
            }
            compose.runOnUiThread { setup.unlockVault() }
            shoot("$look-15-${page.name.lowercase()}")
            if (page == SetupPage.NOD) {
                compose.onNodeWithText("America/New_York").performScrollTo()
                shoot("$look-15-nod-end")
            }
        }
        open(Route.Settings)
        open(Route.Browser())
        shoot("$look-10-browser")
        open(Route.Chats)
        open(Route.Search(null))
        shoot("$look-11-search")
        open(Route.Chats)
        open(Route.SearchAll)
        compose.runOnUiThread { controller.searchText = "the" }
        compose.mainClock.advanceTimeBy(1_500)
        shoot("$look-11-search-all")
        compose.runOnUiThread { controller.searchText = "" }
        compose.runOnUiThread { Samples.working(controller) }
        shoot("$look-12-working")
        compose.runOnUiThread { Samples.empty(controller) }
        shoot("$look-13-empty")
        compose.runOnUiThread { Samples.signIn(controller) }
        shoot("$look-14-signin")
    }

    @Test
    fun light() = everyScreen("light")

    @Test
    @Config(qualifiers = "+night")
    fun dark() = everyScreen("dark")

    @Test
    @Config(qualifiers = "+de-rDE")
    fun german() = everyScreen("german")

    @Test
    @Config(fontScale = 1.6f, qualifiers = "w360dp-h740dp-xhdpi")
    fun large() = everyScreen("large")

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun landscape() = everyScreen("land")

    private fun storedChats(look: String) {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            Samples.chats(controller)
            controller.connectionState = ConnectionState.Failed(controller.text(R.string.error_unreachable))
            controller.storedChatsAt = LocalDate.now().atTime(14, 32).atZone(ZoneId.systemDefault()).toInstant().toString()
            controller.open(Route.Chats)
        }
        shoot("$look-70-stored-chats")
        open(Route.Chat(null))
        shoot("$look-71-stored-chat")
    }

    @Test
    fun lightStoredChats() = storedChats("light")

    @Test
    @Config(qualifiers = "+night")
    fun darkStoredChats() = storedChats("dark")

    @Test
    @Config(qualifiers = "+de-rDE")
    fun germanStoredChats() = storedChats("german")

    /** Messages that could not be sent, and a connection that was not taken. */
    private fun waiting(look: String) {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            Samples.chats(controller)
            controller.outbox = listOf("Book the table for Friday.", "And ask whether dogs may come.").mapIndexed { index, text ->
                OutgoingMessage("w$index", null, text, controller.appState!!.messages.last().createdAt, threadId = "t", error = controller.text(R.string.error_unreachable))
            }
            controller.open(Route.Chats)
        }
        shoot("$look-73-waiting-list")
        open(Route.Chat(null))
        shoot("$look-74-waiting-chat")
        compose.runOnUiThread { controller.stillSend = StillSend(controller.outbox, SecondLook.NEWER_ANSWER) }
        compose.waitForIdle()
        shoot("$look-75-still-send", inside = compose.activity.getString(R.string.still_send_answer))
        compose.runOnUiThread {
            controller.stillSend = null
            controller.open(Route.Settings)
            controller.open(Route.Page(SettingsPage.CONNECTION))
            controller.connection.form.address = "https://other.example.ts.net"
            controller.connection.form.token = "synthetic-test-token"
            controller.connection.form.failure = controller.text(R.string.error_unreachable)
        }
        shoot("$look-76-not-taken")
        compose.runOnUiThread {
            controller.connection.form.failure = null
            controller.connection.form.unsent = 2
        }
        shoot("$look-77-unsent-warning")
        compose.onNodeWithText(compose.activity.getString(R.string.sign_out)).performScrollTo().performClick()
        compose.waitForIdle()
        shoot("$look-78-sign-out", inside = compose.activity.getString(R.string.sign_out_text))
    }

    @Test
    fun waitingLight() = waiting("light")

    @Test
    @Config(qualifiers = "+night")
    fun waitingDark() = waiting("dark")

    @Test
    @Config(qualifiers = "+de-rDE")
    fun waitingGerman() = waiting("german")

    /** The cards that came with Nod 0.11, two at a time so that each is seen whole. */
    private fun newCards(look: String) {
        compose.waitForSettings(controller)
        val cards = org.json.JSONArray(
            """[
            {"type":"schedule-run","title":"Morning summary","outcome":"failed","dueAt":"2026-01-02T08:00:00Z","startedAt":"2026-01-02T08:15:00Z","skipped":[{"at":"2026-01-01T08:00:00Z","reason":"paused"}],"reason":"The model did not answer.","link":"models","nextRunAt":"2026-01-03T08:00:00Z","timeZone":"UTC"},
            {"type":"apps","title":"Connect your calendar","services":["google_calendar","notion"]},
            {"type":"seats","title":"Seats to Lisbon","flight":"EX 204","aircraft":"A320","coverage":{"scope":"partial","description":"Rows 11 to 13"},"recommended":{"sectionId":"s","seatLabel":"12F"},"sections":[{"id":"s","name":"Economy","rows":[
              {"label":"11","groups":[[{"label":"11A","status":"available"},{"label":"11B","status":"unavailable"},{"label":"11C","status":"unknown"}],[{"label":"11D","status":"available"},{"label":"11E","status":"available"},{"label":"11F","status":"unavailable"}]]},
              {"label":"12","groups":[[{"label":"12A","status":"unavailable"},{"label":"12B","status":"available"},null],[{"label":"12D","status":"available"},{"label":"12E","status":"available"},{"label":"12F","status":"available","note":"Window, quiet","price":"14 €"}]]}]}]},
            {"type":"diagram","title":"How the order goes","nodes":[{"id":"a","label":"Order","detail":"by mail"},{"id":"b","label":"Print shop"},{"id":"c","label":"Pick up","detail":"Friday"}],"edges":[{"from":"a","to":"b","label":"confirms"},{"from":"b","to":"c"}]},
            {"type":"flights","title":"Flights to Lisbon","options":[{"label":"Best price","status":"booked","bookingReference":"X7K2PQ","price":"142 €","baggage":"Cabin bag","journeys":[{"label":"Out","duration":"5 h 10","segments":[
              {"airline":"Example Air","flightNumber":"EX 204","operatedBy":"Sample Jet","aircraft":"A320","cabin":"Economy","departure":{"date":"2026-02-13","time":"09:10","airport":"HAM","terminal":"1"},"arrival":{"date":"2026-02-13","time":"10:30","airport":"CDG","terminal":"2E"},"connectionAfter":{"duration":"1 h 20","airportChange":"yes","selfTransfer":"no","details":"Bus included"}},
              {"airline":"Example Air","flightNumber":"EX 310","departure":{"time":"11:50","airport":"ORY"},"arrival":{"date":"2026-02-14","time":"00:20","airport":"LIS"}}]}]}]},
            {"type":"booking","title":"Dinner on Friday","name":"Garden House","status":"confirmed","facts":[{"label":"Time","value":"19:00"}],"rating":{"value":4.6,"scale":5,"count":212,"sourceLabel":"Guide","summary":"Quiet and friendly"},"notes":["Dogs may come"],"alternatives":[{"name":"River Cafe","status":"option","facts":[{"label":"Time","value":"20:30"}],"notes":[]}]},
            {"type":"bug-report","title":"Bug report for the Nod team","draftId":"d","summary":"The calendar shows yesterday."}
            ]""",
        )
        compose.runOnUiThread {
            Samples.chats(controller)
            controller.appState = controller.appState?.copy(modelIssue = ModelIssue("The key was refused."), modelAlternative = ModelAlternative(ModelSelection("c", "m", ""), "Claude Haiku 5.5"), tasks = emptyList())
        }
        for (first in 0 until cards.length() step 2) {
            val both = org.json.JSONArray()
            for (index in first until minOf(first + 2, cards.length())) {
                both.put(
                    org.json.JSONObject().put("id", "c$index").put("role", "assistant").put("text", "").put("createdAt", "2026-01-31T10:00:00Z")
                        .put("presentation", cards.getJSONObject(index).put("version", 1).put("sources", org.json.JSONArray())),
                )
            }
            compose.runOnUiThread {
                val messages = ModelParser.parseMessages(both)
                controller.pages = controller.pages + (DraftStore.chatKey(null) to ChatPage(messages, false))
                controller.open(Route.Chats)
                controller.open(Route.Chat(null))
            }
            shoot("$look-8${first / 2}-cards")
            if (first == 0) compose.runOnUiThread { controller.appState = controller.appState?.copy(modelIssue = null, modelAlternative = null) }
        }
    }

    @Test
    fun newCardsLight() = newCards("light")

    @Test
    @Config(qualifiers = "+de-rDE-night")
    fun newCardsGermanDark() = newCards("german")

    private fun lockPage(look: String) {
        compose.waitForSettings(controller)
        shadowOf(compose.activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.runOnUiThread {
            Samples.chats(controller)
            controller.sampleMode = false
            controller.settings = controller.settings?.copy(blockScreenshots = false)
        }
        compose.waitForIdle()
        compose.runOnUiThread { appLock.screenOff() }
        compose.waitForIdle()
        shoot("$look-72-lock")
        compose.runOnUiThread { appLock.reset() }
        shadowOf(compose.activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(false)
    }

    @Test
    fun lockLight() = lockPage("light")

    @Test
    @Config(qualifiers = "+night")
    fun lockDark() = lockPage("dark")

    @Test
    @Config(qualifiers = "+de-rDE")
    fun lockGerman() = lockPage("german")

    /** Whoever connects Telegram can answer for the owner, so the page asks for the owner first. */
    private fun telegramWithoutALock(look: String) {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            controller.testApi = FakeNod().api
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
            controller.open(Route.Settings)
            controller.open(Route.Setup(SetupPage.TELEGRAM))
        }
        val connect = compose.activity.getString(R.string.connect)
        shoot("$look-47-telegram-no-lock")
        compose.onNodeWithText(compose.activity.getString(R.string.telegram_no_lock_text)).assertExists()
        compose.onNodeWithText(connect).assertDoesNotExist()

        shadowOf(compose.activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        compose.onNodeWithText(connect).assertExists()
    }

    @Test
    fun telegramNeedsAScreenLock() = telegramWithoutALock("light")

    @Test
    @Config(qualifiers = "+de-rDE")
    fun telegramNeedsAScreenLockInGerman() = telegramWithoutALock("german")

    private fun newOnes(look: String) {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            Samples.chats(controller)
            controller.sampleMode = false
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        }
        shoot("$look-95-keep-chats-offer")
        compose.runOnUiThread {
            controller.sampleMode = true
            controller.lostFiles["main"] = listOf("garden.jpg", "offer-for-the-new-kitchen-with-all-pages.pdf")
            controller.open(Route.Chat(null))
        }
        shoot("$look-96-lost-files")
        compose.runOnUiThread {
            controller.lostFiles.clear()
            controller.open(Route.Prepared("8a1b2c3d-1111-4222-8333-444455556666"))
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            controller.setup.prepared.desk.data = PreparedWork(
                title = "Reply to Ada about the garden plan",
                draft = "Hi Ada,\n\nthe plan looks good. Shall we meet on Friday at 10 and walk through the beds together?\n\nBen",
                unknowns = listOf("Whether Friday at 10 suits Ada", "Who brings the measuring tape"),
                sources = listOf(PreparedSource("Ada's mail of January 30", "https://mail.example.org/1"), PreparedSource("garden-plan.pdf", "file")),
                state = "open",
                updatedAt = "2026-01-31T09:20:00Z",
            )
        }
        shoot("$look-97-prepared")
    }

    @Test
    fun newOnesLight() = newOnes("light")

    @Test
    @Config(qualifiers = "+de-rDE-night")
    fun newOnesGermanDark() = newOnes("german")

    /** The largest letters Android offers, on a small phone, in the language with the longer words. */
    @Test
    @Config(fontScale = 2f, qualifiers = "+de-rDE-w360dp-h740dp-xhdpi")
    fun theLargestLettersInGerman() {
        compose.waitForSettings(controller)
        compose.runOnUiThread { Samples.chats(controller) }
        shoot("largest-01-chats")
        open(Route.Settings)
        shoot("largest-08-settings")
        open(Route.Chat(null))
        shoot("largest-02-chat")
        compose.runOnUiThread { controller.setup.behaviour.desk.data = NodPreferences(timeZone = "America/New_York") }
        open(Route.Setup(SetupPage.NOD))
        shoot("largest-15-nod")
    }

    @Test
    fun theChosenThemeWinsOverThePhone() {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            Samples.chats(controller)
            controller.settings = controller.settings?.copy(theme = ThemeChoice.DARK)
        }
        shoot("chosen-dark")
    }

    /** Reading through a service, before and after it is set up, and a chat that opens at its first unread answer. */
    private fun readingOnline(look: String) {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            Samples.chats(controller)
            controller.onlineVoice.client = FakeWeb { _, _, _ -> 200 to OPENROUTER_LIST.toByteArray() }.client
            controller.readOnline(true)
            controller.open(Route.Page(SettingsPage.ALOUD))
        }
        shoot("$look-31-online-empty")
        compose.runOnUiThread {
            controller.onlineVoice.setKey("test-key-1")
            controller.onlineVoice.loadModels()
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            controller.onlineVoice.models.isNotEmpty()
        }
        compose.runOnUiThread { controller.onlineVoice.setModel(controller.onlineVoice.models.first()) }
        compose.onNodeWithText("Example", substring = true, ignoreCase = true, useUnmergedTree = true).performScrollTo()
        shoot("$look-31-online-ready")
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).performScrollTo()
        shoot("$look-31-online-speed")
        fun answer(number: Int) = JSONObject().put("id", "u$number").put("role", "assistant")
            .put("createdAt", "2026-12-25T08:%02d:00.000Z".format(number))
            .put("text", (1..5).joinToString("\n\n") { "Answer $number, part $it. The train to the coast leaves at nine and stops twice on the way." })
        fun state(count: Int) = ModelParser.parseState(
            JSONObject().put("threadId", "t1").put("messages", JSONArray((1..count).map(::answer))),
        )
        compose.runOnUiThread {
            controller.open(Route.Chats)
            controller.show(state(1), null, null, emptySet())
            controller.markSeen(null)
            controller.show(state(6), null, null, emptySet())
        }
        open(Route.Chat(null))
        shoot("$look-32-unread")
    }

    @Test
    fun readingOnlineLight() = readingOnline("light")

    @Test
    @Config(qualifiers = "+de-rDE-night")
    fun readingOnlineGermanDark() = readingOnline("german")

    @Test
    @Config(fontScale = 1.6f, qualifiers = "w360dp-h740dp-xhdpi")
    fun readingOnlineLarge() = readingOnline("large")

    /** Places that only open on the way, with a drawn page instead of a real one. */
    private fun everyState(look: String) {
        compose.waitForSettings(controller)
        compose.runOnUiThread { Samples.chats(controller) }
        open(Route.Tasks)
        compose.onNodeWithText("Scheduled").performClick()
        shoot("$look-20-scheduled")
        open(Route.Chats)
        compose.runOnUiThread {
            controller.pages += DraftStore.chatKey(null) to ChatPage(ModelParser.parseMessages(JSONArray(GUARDED)), false)
        }
        open(Route.Chat(null))
        shoot("$look-28-guarded")
        compose.onNodeWithText("Open").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        shoot("$look-29-link", inside = "Copy link")
        compose.onNodeWithText("Copy link").performClick()
        open(Route.Chats)
        open(Route.Chat("bot-ada"))
        compose.onNodeWithText("Draft the plan", substring = true).performTouchInput { longClick() }
        shoot("$look-21-actions", inside = "Copy")
        compose.onNodeWithText("Reply").performClick()
        shoot("$look-21-reply")
        compose.runOnUiThread {
            controller.voice.recorder = VoiceRecorder(VoiceFile(File("unused")))
            controller.voice.recordingKey = DraftStore.chatKey("bot-ada")
        }
        shoot("$look-22-recording")
        compose.runOnUiThread {
            controller.talk.key = DraftStore.chatKey("bot-ada")
            controller.talk.step = TalkStep.LISTENING
        }
        shoot("$look-22-talk-listening")
        compose.runOnUiThread { controller.talk.step = TalkStep.READING }
        shoot("$look-22-talk-reading")
        compose.runOnUiThread {
            controller.talk.step = null
            controller.voice.recorder = null
            controller.voice.recordingKey = null
            controller.back()
            controller.open(Route.Search(null))
        }
        compose.onNode(hasSetTextAction()).performTextInput("train")
        compose.mainClock.advanceTimeBy(600)
        shoot("$look-23-found")
        open(Route.Chats)
        open(Route.Browser())
        compose.waitForIdle()
        val page = drawnPage()
        compose.runOnUiThread {
            controller.browser.state = BrowserState(true, "b1", "Comparing trains", "active", "")
            controller.browser.picture = page
        }
        shoot("$look-24-watching")
        compose.runOnUiThread {
            controller.browser.turnId = "t1"
            controller.browser.live = true
            controller.browser.site = "https://rail.example.org"
        }
        shoot("$look-25-in-control")
        compose.runOnUiThread { controller.browser.lost = true }
        shoot("$look-26-lost")
        compose.runOnUiThread {
            controller.browser.lost = false
            controller.browser.returned = true
            controller.browser.savableLogin = "rail.example.org"
        }
        shoot("$look-27-returned")
    }

    /** What opens on the setup pages: sheets, dialogs and the less common states. */
    private fun everySetupState(look: String) {
        compose.waitForSettings(controller)
        compose.runOnUiThread { Samples.chats(controller) }
        val setup = controller.setup
        open(Route.Setup(SetupPage.MEMORY))
        compose.onNodeWithText("Wants short mails", substring = true).performClick()
        shoot("$look-30-note", inside = "Where this comes from")
        compose.onNodeWithText("Move to archive").performClick()
        compose.onNodeWithText("Skills").performClick()
        shoot("$look-31-skills")
        compose.onNodeWithText("Books a table at a restaurant Ada likes.", substring = true).performClick()
        shoot("$look-31-skill-sheet", inside = "Edit")
        compose.onNodeWithText("Edit").performClick()
        shoot("$look-31-skill-edit")
        compose.runOnUiThread { controller.back() }
        compose.onNodeWithText("Archive").performClick()
        shoot("$look-32-archive")
        open(Route.Chats)
        open(Route.Setup(SetupPage.VAULT))
        shoot("$look-33-locked")
        compose.runOnUiThread { setup.unlockVault() }
        compose.onNodeWithText("Train tickets").performClick()
        shoot("$look-34-login", inside = "Copy user name")
        compose.onNodeWithText("Delete").performClick()
        shoot("$look-35-delete", inside = "Delete Train tickets?")
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnUiThread { setup.openVaultEntry(null, card = true) }
        compose.onNodeWithText("Save").performClick()
        shoot("$look-36-card-wrong")
        open(Route.Chats)
        compose.runOnUiThread { SetupSamples.keyForm(setup) }
        shoot("$look-37-key-form")
        compose.runOnUiThread { checkNotNull(setup.signIn).outcome = SignInOutcome.CONNECTED }
        shoot("$look-38-connected")
        compose.runOnUiThread {
            checkNotNull(setup.signIn).apply {
                outcome = SignInOutcome.FAILED
                error = "Weather did not accept the key."
            }
        }
        shoot("$look-39-failed")
        compose.runOnUiThread {
            SetupSamples.browserSignIn(setup)
            controller.open(Route.Setup(SetupPage.APPS))
        }
        shoot("$look-40-apps-open-sign-in")
        compose.onNodeWithText("team@example.org").performClick()
        shoot("$look-41-account", inside = "Add another account")
        open(Route.Chats)
        compose.runOnUiThread { setup.usage.data = SetupSamples.usage(limit = 12.0, reached = true) }
        open(Route.Setup(SetupPage.USAGE))
        shoot("$look-42-limit-reached")
        // The dialog with the amount is not drawn here: a text field in a dialog never comes to rest in Robolectric.
        compose.runOnUiThread { setup.usage.data = SetupSamples.usage(limit = null, reached = false) }
        shoot("$look-43-usage")
        open(Route.Setup(SetupPage.ACTIONS))
        shoot("$look-44-actions")
        compose.runOnUiThread { SetupSamples.steps(setup) }
        compose.onNodeWithText("Morning summary").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        shoot("$look-45-action-steps")
        open(Route.Chats)
        compose.runOnUiThread {
            setup.telegramLink = "https://t.me/example_nod_bot?start=sample"
            controller.open(Route.Setup(SetupPage.TELEGRAM))
        }
        shoot("$look-45-telegram-link")
        open(Route.Chats)
        open(Route.Chat(null))
        open(Route.Words(null, "m5"))
        shoot("$look-46-words")
        compose.runOnUiThread { controller.back() }
        compose.onNodeWithContentDescription("Add a picture or file").performClick()
        shoot("$look-47-add", inside = "Take photo")
    }

    /** Agents, models and the choices of how the app looks. */
    private fun everyLook(look: String) {
        compose.waitForSettings(controller)
        compose.runOnUiThread { Samples.chats(controller) }
        val helpers = controller.setup.helpers
        open(Route.Setup(SetupPage.AGENTS))
        shoot("$look-50-agents")
        compose.runOnUiThread { helpers.openHelper(null) }
        shoot("$look-51-new-agent")
        compose.onNodeWithText("Claude Sonnet 5.5").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        shoot("$look-52-pick-model", inside = "Choose a model")
        compose.onNodeWithText("DeepSeek V4").performClick()
        compose.runOnUiThread { helpers.form?.name = "" }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Add agent"))
        compose.onNodeWithText("Add agent").performClick()
        shoot("$look-53-agent-problem")
        compose.runOnUiThread { controller.back() }
        compose.runOnUiThread { helpers.openHelper(controller.appState?.bots?.first()) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Delete agent"))
        compose.onNodeWithText("Delete agent").performClick()
        shoot("$look-54-delete-agent", inside = "Delete Ada?")
        compose.onNodeWithText("Cancel").performClick()
        open(Route.Chats)
        compose.runOnUiThread {
            helpers.models.data = helpers.models.data?.copy(
                schedule = ScheduleModel.Chosen(ModelSelection(SAMPLE_ROUTER, "qwen/qwen-4-coder", "high")),
            )
        }
        open(Route.Setup(SetupPage.MODELS))
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Backups"))
        shoot("$look-55-models-own-schedule")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Add a key"))
        shoot("$look-56-models-providers")
        compose.runOnUiThread { helpers.openKey() }
        compose.onNodeWithText("Choose a provider").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        shoot("$look-57-providers", inside = "OpenRouter")
        compose.onNodeWithText("OpenRouter").performClick()
        compose.runOnUiThread { helpers.keyForm?.key = "short" }
        shoot("$look-58-key-short")
        compose.runOnUiThread {
            helpers.keyForm?.provider = "anthropic"
            helpers.keyForm?.key = "synthetic-key"
            helpers.keyForm?.workspaces = listOf(ModelWorkspace("a", "Home"), ModelWorkspace("b", "Garden"))
            helpers.keyForm?.workspace = "b"
        }
        shoot("$look-58-key-workspace")
        open(Route.Chats)
        compose.runOnUiThread {
            controller.settings = controller.settings?.copy(homeSchedules = true, tasksTab = false, filesTab = false)
        }
        shoot("$look-59-home-everything")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Scheduled next"))
        shoot("$look-60-home-scheduled")
        open(Route.Settings)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("About"))
        shoot("$look-61-settings-hidden-tabs")
        open(Route.Chats)
        compose.runOnUiThread {
            controller.settings = controller.settings?.copy(homeAsks = false, homeTasks = false, homeSchedules = false, tasksTab = true, filesTab = true)
        }
        shoot("$look-62-home-plain")
        for (choice in ColorChoice.entries) {
            compose.runOnUiThread { controller.settings = controller.settings?.copy(colors = choice) }
            open(Route.Chats)
            shoot("$look-63-colors-${choice.name.lowercase()}")
        }
        open(Route.Page(SettingsPage.APPEARANCE))
        shoot("$look-64-appearance-phone")
        compose.runOnUiThread { controller.settings = controller.settings?.copy(colors = ColorChoice.BERRY, pureBlack = true) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Largest"))
        shoot("$look-65-appearance-berry-black")
        compose.runOnUiThread { controller.settings = controller.settings?.copy(chatText = ChatTextSize.LARGEST) }
        open(Route.Chats)
        open(Route.Chat(null))
        shoot("$look-66-chat-largest")
        compose.runOnUiThread { controller.settings = controller.settings?.copy(chatText = ChatTextSize.SMALLER) }
        shoot("$look-67-chat-smaller")
    }

    @Test
    fun lightLooks() = everyLook("light")

    @Test
    @Config(qualifiers = "+night")
    fun darkLooks() = everyLook("dark")

    private fun drawnPage(): Bitmap {
        val page = Bitmap.createBitmap(1280, 800, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(page)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(android.graphics.Color.WHITE)
        paint.color = 0xFF224488.toInt()
        canvas.drawRect(0f, 0f, 1280f, 90f, paint)
        paint.color = 0xFFDDDDDD.toInt()
        for (row in 0 until 4) canvas.drawRoundRect(340f, 180f + row * 120, 940f, 260f + row * 120, 12f, 12f, paint)
        return page
    }

    private companion object {
        /** A draft that can only be read, and an approval with a character that hides something. */
        const val GUARDED = """[
            {"id":"g1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Here is the mail.","presentation":{
             "type":"draft","title":"Mail to Ben","status":"draft","via":"Mail","to":["ben@example.org"],"subject":"Friday",
             "body":"Hi Ben,\nFriday at 10 works for me.","open":"http://mail.example.ts.net/drafts/7?view=full&from=chat"}},
            {"id":"g2","role":"assistant","createdAt":"2026-01-02T08:01:00Z","text":"","approval":{"id":"a1","state":"pending",
             "title":"Pay Ben\u202E 10 €","app":"Bank","fields":[{"label":"To","value":"Ben"}]}}]"""
    }

    @Test
    fun lightStates() = everyState("light")

    @Test
    @Config(qualifiers = "+night")
    fun darkStates() = everyState("dark")

    @Test
    fun lightSetup() = everySetupState("light")

    @Test
    @Config(qualifiers = "+night")
    fun darkSetup() = everySetupState("dark")
}
