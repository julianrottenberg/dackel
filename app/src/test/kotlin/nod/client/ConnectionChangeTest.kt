package nod.client

import android.Manifest
import android.content.Context
import android.os.Looper
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import nod.client.data.AppSettings
import nod.client.data.ChatArchive
import nod.client.data.DraftStore
import nod.client.logic.ConnectionState
import nod.client.logic.OutgoingMessage
import nod.client.net.ApiException
import nod.client.net.HttpResponse
import nod.client.net.NodApiClient
import nod.client.net.PhoneKey
import nod.client.net.TransportException
import nod.client.net.WAY_REFUSED
import nod.client.ts.TailscaleNode
import nod.client.ts.TailscaleStart
import nod.client.ui.ConnectProblem
import nod.client.ui.NodController
import nod.client.ui.signInEnds
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** A new address or token counts only once Nod has answered to it. */
@RunWith(RobolectricTestRunner::class)
class ConnectionChangeTest {
    private val key = "phone_" + "k".repeat(43)
    private val home = "https://nod.example.ts.net"
    private val other = "https://other.example.ts.net"
    private val directory = File(System.getProperty("java.io.tmpdir"), "connection-${UUID.randomUUID()}").apply { mkdirs() }
    private val archive = ChatArchive(directory = directory, wrapKey = { it }, unwrapKey = { it }, eraseKey = {}, isLocked = { false }, now = { Instant.parse("2026-01-31T12:00:00Z") })
    private val old = FakeNod()
    private val new = FakeNod()
    private val written = CopyOnWriteArrayList<AppSettings>()
    private var writable = true
    private val before = AppSettings(serverUrl = home, token = key, tailscalePeerId = "peer-old", keepChats = true)

    private class FakeNode : TailscaleNode {
        val calls = CopyOnWriteArrayList<String>()
        @Volatile var answer: TailscaleStart = TailscaleStart.Running(1, "", "peer-new")
        @Volatile var other: TailscaleStart? = null
        @Volatile var changed = false
        private fun reply(word: String, settings: AppSettings): TailscaleStart {
            calls += "$word ${settings.serverHost} ${settings.tailscalePeerId}".trim()
            return other?.takeIf { settings.serverHost == "other.example.ts.net" } ?: answer
        }
        override fun start(context: Context, settings: AppSettings, authKey: String?) = reply("start", settings)
        override fun restart(context: Context, settings: AppSettings, authKey: String?) = reply("restart", settings)
        override fun refresh(context: Context, settings: AppSettings) = reply("refresh", settings)
        override fun recheck(context: Context, settings: AppSettings) = reply("recheck", settings)
        @Volatile var told = true
        @Volatile var pins = true
        override fun signOut(context: Context) = told.also { calls += "signOut" }
        override fun pin(peer: String) = pins.also { calls += "pin $peer" }
        override fun loginUrl() = "https://login.example.org/a"
        override fun peerChanged() = changed
    }

    private val node = FakeNode()

    private fun state(text: String) = JSONObject().put("threadId", "t").put("bots", JSONArray())
        .put("messages", JSONArray().put(JSONObject().put("id", "m1").put("role", "assistant").put("text", text).put("createdAt", "2026-01-31T11:00:00Z")))

    @Before
    fun start() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        old.on("GET /phone/api/state", state("Old").toString())
        old.on("GET /api/state", state("Old").toString())
        new.on("GET /api/state", state("New").toString())
    }

    @After
    fun cleanUp() {
        PhoneKey.accept()
        directory.deleteRecursively()
    }

    private fun controller(settings: AppSettings = before): NodController {
        archive.save(state("Stored"))
        val controller = NodController.forTest(RuntimeEnvironment.getApplication(), settings, archive, old.api) {
            check(writable) { "disk full" }
            written += it
        }
        controller.testApiFor = { NodApiClient(if (it.serverUrl == other) new else old, it.token) }
        controller.node = node
        settle { controller.connectionState != ConnectionState.NotSetUp || !settings.isValid() }
        if (settings.isValid()) runBlocking { controller.refreshNow() }
        return controller
    }

    private fun settle(until: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (until()) return
            check(System.currentTimeMillis() < end) { "nothing happened" }
            Thread.sleep(5)
        }
    }

    private fun NodController.change(address: String, token: String) {
        connection.form.address = address
        connection.form.token = token
        connection.save()
        settle { !connecting }
    }

    private fun message() = OutgoingMessage("c1", null, "Not sent yet", "2026-01-31T11:00:00Z", error = "offline")

    @Test
    fun aServerThatDoesNotAcceptTheTokenChangesNothing() {
        new.on("GET /api/state", """{"error":"bad token"}""", 401)
        val controller = controller()
        controller.outbox = listOf(message())
        controller.change(other, "typed-token")
        assertEquals("told first, nothing tried", 1, controller.connection.form.unsent)
        assertTrue(new.requests.isEmpty())
        controller.connection.save()
        settle { !controller.connecting }

        assertEquals(1, new.requests.size)
        assertEquals(before, controller.settings)
        assertTrue(written.isEmpty())
        assertEquals("Not sent yet", controller.outbox.single().text)
        assertEquals("Old", controller.appState?.messages?.single()?.text)
        assertTrue(directory.list().orEmpty().joinToString(), File(directory, "main.bin").exists())
        assertTrue(controller.connectionState is ConnectionState.Connected)
        assertNotNull(controller.connection.form.failure)
        assertEquals("typed-token", controller.connection.form.token)
        assertEquals("start nod.example.ts.net peer-old", node.calls.last())
        assertTrue("restart nod.example.ts.net peer-old" in node.calls)
    }

    @Test
    fun aServerThatAnswersReplacesTheOldOne() {
        val controller = controller()
        val seen = nod.client.notify.AlertStore(RuntimeEnvironment.getApplication())
        seen.save(nod.client.logic.SeenState(initialized = true))
        controller.inputs[DraftStore.chatKey(null)] = "For the old server"
        controller.change(other, "typed-token")
        assertFalse("the next server's old messages are not news", seen.load().initialized)
        settle { !File(directory, "main.bin").exists() || controller.appState?.messages?.single()?.text == "New" }
        assertEquals(other, controller.settings?.serverUrl)
        assertEquals("typed-token", controller.settings?.token)
        assertEquals("peer-new", controller.settings?.tailscalePeerId)
        assertTrue("the running node holds to the new computer at once", "pin peer-new" in node.calls)
        assertTrue("a draft for the old server is not offered to the new one", controller.inputs.isEmpty())
        assertTrue(controller.connectionState is ConnectionState.Connected)
        assertEquals("", controller.connection.form.token)
        assertEquals(other, written.last().serverUrl)
    }

    @Test
    fun aPhoneThatCannotWriteKeepsTheOldConnection() {
        val controller = controller()
        writable = false
        controller.change(other, "typed-token")
        assertEquals(before, controller.settings)
        assertEquals(RuntimeEnvironment.getApplication().getString(R.string.settings_not_saved), controller.connection.form.failure)
        assertEquals("Old", controller.appState?.messages?.single()?.text)
    }

    @Test
    fun aNewTokenForTheSameServerGivesTheOldKeyBack() {
        old.on("POST /phone/unpair", "", 204)
        val controller = controller()
        controller.outbox = listOf(message())
        controller.change(home, "typed-token")
        assertEquals("typed-token", controller.settings?.token)
        assertEquals("the pin stays", "peer-old", controller.settings?.tailscalePeerId)
        assertEquals("what waits stays", 1, controller.outbox.size)
        assertEquals("Bearer $key", old.requests.single { it.path == "/phone/unpair" }.headers["Authorization"])
        assertTrue("the node keeps running", node.calls.none { it.startsWith("restart") })
    }

    @Test
    fun theFirstSetupThatFailsKeepsWhatWasTyped() {
        new.on("GET /api/state", """{"error":"bad token"}""", 401)
        val controller = controller(AppSettings())
        controller.change(other, "typed-token")
        assertFalse(controller.settings!!.isValid())
        assertEquals("typed-token", controller.connection.form.token)
        assertNotNull(controller.connection.form.failure)
        assertTrue(written.isEmpty())
    }

    @Test
    fun theFirstSetupSurvivesTheWayThroughTheBrowser() {
        node.other = TailscaleStart.NeedsLogin("https://login.example.org/a")
        val controller = controller(AppSettings())
        controller.change(other, "typed-token")
        settle { controller.connectionState == ConnectionState.NeedsSignIn }
        assertEquals("typed-token", written.last().token)
        assertEquals("https://login.example.org/a", controller.loginUrl)
        node.other = null
        controller.connection.checkAgain()
        settle { controller.connectionState is ConnectionState.Connected }
        assertEquals("New", controller.appState?.messages?.single()?.text)
    }

    @Test
    fun aChangeThatNeedsASignInWaitsForIt() {
        node.other = TailscaleStart.NeedsLogin("https://login.example.org/a")
        val controller = controller()
        controller.change(other, "typed-token")
        assertEquals(ConnectionState.NeedsSignIn, controller.connectionState)
        assertEquals("nothing is given up yet", before, controller.settings)
        runBlocking { controller.refreshNow() }
        assertEquals(before, controller.settings)
        node.other = null
        controller.connection.checkAgain()
        settle { !controller.connecting }
        assertEquals(other, controller.settings?.serverUrl)
    }

    @Test
    fun aMissingTokenForAnotherServerIsAskedFor() {
        val controller = controller()
        controller.change(other, "")
        assertEquals(ConnectProblem.TOKEN, controller.connection.form.problem)
        assertEquals(before, controller.settings)
    }

    @Test
    fun anotherComputerUnderNodsNameIsAcceptedOnlyWithTheTokenTypedAgain() {
        val controller = controller()
        node.changed = true
        old.on("GET /phone/api/state") { throw TransportException("no", refused = true) }
        runBlocking { controller.refreshNow() }
        assertTrue(controller.peerChanged)
        assertEquals(
            RuntimeEnvironment.getApplication().getString(R.string.error_peer_changed),
            (controller.connectionState as ConnectionState.Failed).reason,
        )
        controller.change(home, "")
        assertEquals("without a token the pin stays", "peer-old", controller.settings?.tailscalePeerId)
        assertTrue(controller.peerChanged)
        controller.change(home, "typed-token")
        assertEquals("peer-new", controller.settings?.tailscalePeerId)
        assertFalse(controller.peerChanged)
    }

    @Test
    fun aRefusedTunnelHasACodeOfItsOwn() {
        old.on("GET /phone/api/state") { throw TransportException("no", refused = true) }
        val error = runCatching { NodApiClient(old, key).state() }.exceptionOrNull() as ApiException
        assertEquals(WAY_REFUSED, error.code)
        old.on("GET /phone/api/state") { throw TransportException("no") }
        assertNull((runCatching { NodApiClient(old, key).state() }.exceptionOrNull() as ApiException).code)
    }

    @Test
    fun aSignInThatRanOutIsAskedForAgain() {
        val controller = controller()
        old.on("GET /phone/api/state") { throw TransportException("no") }
        node.answer = TailscaleStart.Running(1, "", "peer-old")
        runBlocking { controller.refreshNow() }
        assertTrue(controller.connectionState is ConnectionState.Failed)
        val dead = object : TailscaleNode by node {
            override fun recheck(context: Context, settings: AppSettings) = TailscaleStart.NeedsLogin("https://login.example.org/b")
        }
        controller.node = dead
        runBlocking { controller.refreshNow() }
        assertEquals(ConnectionState.NeedsSignIn, controller.connectionState)
        assertEquals("https://login.example.org/b", controller.loginUrl)
    }

    @Test
    fun aComputerTheNodeDoesNotHoldToIsNotWrittenDown() {
        node.pins = false
        val controller = controller()
        controller.change(other, "typed-token")
        assertEquals("", controller.settings?.tailscalePeerId)
    }

    @Test
    fun signingOutWithoutTailscaleSaysWhatIsLeftToDo() {
        old.on("POST /phone/unpair", "", 204)
        node.told = false
        val controller = controller()
        controller.connection.signOut()
        settle { !controller.connecting }
        assertEquals(RuntimeEnvironment.getApplication().getString(R.string.signed_out_tailnet), controller.connection.form.failure)
    }

    @Test
    fun signingOutLeavesNothingBehind() {
        old.on("POST /phone/unpair", "", 204)
        val controller = controller()
        controller.outbox = listOf(message())
        controller.inputs[DraftStore.chatKey(null)] = "Half a sentence"
        controller.connection.signOut()
        settle { !controller.connecting }
        assertFalse(controller.settings!!.isValid())
        assertEquals("", written.last().token)
        assertEquals("", written.last().tailscalePeerId)
        assertTrue(controller.outbox.isEmpty())
        assertTrue(controller.inputs.isEmpty())
        assertNull(controller.appState)
        settle { !File(directory, "main.bin").exists() }
        assertTrue("signOut" in node.calls)
        assertEquals("Bearer $key", old.requests.last().headers["Authorization"])
        assertNull(controller.connection.form.failure)
        assertEquals(ConnectionState.NotSetUp, controller.connectionState)
    }

    @Test
    fun signingOutWithoutNodSaysThatTheKeyStillCounts() {
        old.on("POST /phone/unpair") { throw TransportException("offline") }
        val controller = controller()
        controller.connection.signOut()
        settle { !controller.connecting }
        assertFalse(controller.settings!!.isValid())
        assertEquals(RuntimeEnvironment.getApplication().getString(R.string.signed_out_untold), controller.connection.form.failure)
    }

    @Test
    fun theEndOfTheSignInIsNamedWhenItIsNear() {
        val now = Instant.parse("2026-01-01T10:00:00Z")
        assertNull(signInEnds("", now, ZoneOffset.UTC))
        assertNull(signInEnds("2026-05-01T10:00:00Z", now, ZoneOffset.UTC))
        assertEquals(LocalDate.of(2026, 1, 9), signInEnds("2026-01-09T10:00:00Z", now, ZoneOffset.UTC))
    }

    @Test
    fun anUnreadableAnswerIsNoAcceptance() {
        new.on("GET /api/state") { HttpResponse(200, emptyMap(), "<html>") }
        val controller = controller()
        controller.change(other, "typed-token")
        assertEquals(before, controller.settings)
    }
}
