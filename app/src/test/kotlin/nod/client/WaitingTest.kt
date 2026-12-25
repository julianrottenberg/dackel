package nod.client

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Looper
import java.io.File
import java.time.Instant
import java.util.UUID
import nod.client.data.AppSettings
import nod.client.data.ChatArchive
import nod.client.data.DraftStore
import nod.client.data.OutboxStore
import nod.client.data.Recording
import nod.client.data.SealedFile
import nod.client.data.ShareStaging
import nod.client.data.VoiceFile
import nod.client.logic.ConnectionState
import nod.client.logic.Outbox
import nod.client.logic.OutgoingMessage
import nod.client.logic.PendingShare
import nod.client.logic.SecondLook
import nod.client.logic.ShareRate
import nod.client.logic.StagedFile
import nod.client.model.ModelParser
import nod.client.net.HttpResponse
import nod.client.net.TransportException
import nod.client.ui.NodController
import nod.client.ui.ReplyTarget
import nod.client.ui.UploadState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** What could not be sent stays on the phone, and goes out only when the owner says so (ACT-10). */
@RunWith(RobolectricTestRunner::class)
class WaitingTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val directory = File(System.getProperty("java.io.tmpdir"), "waiting-${UUID.randomUUID()}").apply { mkdirs() }
    private val archive = ChatArchive(directory = directory, wrapKey = { it }, unwrapKey = { it }, eraseKey = {}, isLocked = { false }, now = Instant::now)
    private val nod = FakeNod()
    private val noon = Instant.parse("2026-01-31T12:00:00Z")

    private fun answer(id: String, at: String, more: JSONObject.() -> Unit = {}) = JSONObject()
        .put("id", id).put("role", "assistant").put("text", "Fine").put("createdAt", at).apply(more)

    private fun state(vararg messages: JSONObject) = JSONObject().put("threadId", "t1").put("bots", JSONArray())
        .put("messages", JSONArray().apply { messages.forEach(::put) }).toString()

    private fun waiting(id: String, text: String = id, at: String = "2026-01-31T11:30:00Z", reply: String? = null) =
        OutgoingMessage(id, null, text, at, threadId = "t1", replyToMessageId = reply, error = "offline")

    @Before
    fun start() {
        shadowOf(context).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        PendingShare.current()?.let { PendingShare.done(it.id) }
        nod.on("GET /api/state", state(answer("a1", "2026-01-31T11:00:00Z")))
    }

    @After
    fun cleanUp() {
        ShareActivity.allowWithoutSetup = false
        directory.deleteRecursively()
        PendingShare.current()?.let { PendingShare.done(it.id) }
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

    private fun controller(): NodController {
        val settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        val controller = NodController.forTest(context, settings, archive, nod.api)
        controller.clock = { noon.toEpochMilli() }
        settle { controller.connectionState != ConnectionState.NotSetUp }
        controller.refreshByHand()
        settle { controller.connectionState is ConnectionState.Connected && !controller.refreshing }
        return controller
    }

    private fun texts() = nod.sent("POST /api/messages").map { it.getString("text") }

    @Test
    fun whatWaitedAsksAgainWhenItCouldMeanSomethingElseNow() {
        fun look(message: OutgoingMessage, vararg shown: JSONObject, thread: String = "t1", now: Instant = noon) =
            Outbox.secondLook(message, ModelParser.parseMessages(JSONArray().apply { shown.forEach(::put) }), thread, now)
        val before = answer("a1", "2026-01-31T11:00:00Z")
        val after = answer("a2", "2026-01-31T11:45:00Z")
        val question = answer("q1", "2026-01-31T11:00:00Z") { put("answerChoicesPending", true) }
        assertNull(look(waiting("m"), before))
        assertEquals(SecondLook.NEWER_ANSWER, look(waiting("m"), before, after))
        assertEquals(SecondLook.OPEN_QUESTION, look(waiting("m"), question))
        assertNull("an answer to that very question", look(waiting("m", reply = "q1"), question))
        assertEquals(SecondLook.NEW_CHAT, look(waiting("m"), before, thread = "t2"))
        assertEquals(SecondLook.OLD, look(waiting("m"), before, now = noon.plusSeconds(13 * 3600)))
        assertEquals(SecondLook.OLD, look(waiting("m", at = ""), before))
    }

    @Test
    fun oneTapSendsWhatWaitsInItsOrderAndNothingGoesByItself() {
        nod.on("POST /api/messages", "{}")
        val controller = controller()
        controller.outbox = listOf(waiting("one"), waiting("two"), waiting("three"))
        controller.refreshByHand()
        settle { !controller.refreshing }
        assertTrue("a connection alone sends nothing", texts().isEmpty())
        controller.sendWaiting(null)
        assertNull(controller.stillSend)
        settle { texts().size == 3 }
        assertEquals(listOf("one", "two", "three"), texts())
    }

    @Test
    fun withoutAConnectionTheRestKeepsWaiting() {
        val controller = controller()
        nod.on("POST /api/messages") { throw TransportException("offline") }
        nod.on("GET /api/state") { throw TransportException("offline") }
        controller.outbox = listOf(waiting("one"), waiting("two"))
        controller.sendWaiting(null)
        settle { controller.connectionState is ConnectionState.Failed && controller.outbox.all { it.failed } }
        assertEquals(listOf("one"), texts())
        assertEquals(listOf("one", "two"), controller.outbox.map { it.text })
    }

    @Test
    fun anOlderMessageGoesOutOnlyAfterASecondYes() {
        nod.on("POST /api/messages", "{}")
        nod.on("GET /api/state", state(answer("a2", "2026-01-31T11:45:00Z")))
        val controller = controller()
        controller.outbox = listOf(waiting("one"))
        controller.resend(controller.outbox.single())
        assertEquals(SecondLook.NEWER_ANSWER, controller.stillSend?.look)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts().isEmpty())
        controller.sendAnyway(controller.stillSend!!)
        settle { texts().size == 1 }
        assertNull(controller.stillSend)
    }

    @Test
    fun filesThatWereInAMessageAreNamedAfterAndroidEndedTheApp() {
        val drafts = DraftStore(File(directory, "drafts.bin"), { it }, { it })
        val controller = controller()
        drafts.save("files:main", "garden.jpg")
        controller.drafts = drafts
        controller.prepareChat(null)
        settle { controller.lostFiles["main"] == listOf("garden.jpg") }
        write(controller, "Without the picture")
        settle { "main" !in controller.lostFiles && drafts.load("files:main").isEmpty() }
    }

    @Test
    fun cardDataIsNeverWrittenDownAsADraft() {
        val drafts = DraftStore(File(directory, "drafts.bin"), { it }, { it })
        val controller = controller()
        controller.drafts = drafts
        controller.type(null, "Pay with")
        settle { drafts.load("main") == "Pay with" }
        controller.type(null, "Pay with 4111 1111 1111 1111")
        settle { drafts.load("main").isEmpty() }
        assertEquals("Pay with 4111 1111 1111 1111", controller.inputs["main"])
    }

    private fun write(controller: NodController, text: String) {
        controller.type(null, text)
        controller.send(null)
    }

    @Test
    fun aMessageForAResetConversationWaitsForTheOwner() {
        var thread = "t1"
        nod.on("GET /api/state") { HttpResponse(200, emptyMap(), JSONObject(state(answer("a1", "2026-01-31T11:00:00Z"))).put("threadId", thread).toString()) }
        nod.on("POST /api/messages") {
            thread = "t2"
            HttpResponse(409, emptyMap(), """{"error":"This conversation has been reset. Reload it before continuing."}""")
        }
        val controller = controller()
        write(controller, "yes")
        settle { controller.outbox.singleOrNull()?.failed == true && controller.appState?.threadId == "t2" }
        assertEquals("nothing goes into the new conversation by itself", 1, texts().size)
        nod.on("POST /api/messages", "{}")
        controller.resend(controller.outbox.single())
        assertEquals(SecondLook.NEW_CHAT, controller.stillSend?.look)
        controller.sendAnyway(controller.stillSend!!)
        settle { controller.outbox.isEmpty() }
        assertEquals("t2", nod.sent("POST /api/messages").last().getString("threadId"))
    }

    @Test
    fun sentAnywayItAnswersNoQuestionAnyMore() {
        nod.on("POST /api/messages", "{}")
        nod.on("GET /api/state", state(answer("a2", "2026-01-31T11:45:00Z")))
        val controller = controller()
        controller.outbox = listOf(waiting("Yes, the blue one", reply = "q1").copy(seenMessageId = "q1", answers = true))
        controller.resend(controller.outbox.single())
        controller.sendAnyway(controller.stillSend!!)
        settle { texts().size == 1 }
        val sent = nod.sent("POST /api/messages").single()
        assertEquals("a2", sent.getString("seenMessageId"))
        assertTrue(sent.toString(), !sent.has("questionAnswer") && !sent.has("replyToMessageId") && !sent.has("replyQuote"))
    }

    @Test
    fun nothingGoesOutAgainWhileOnlyStoredChatsAreShown() {
        nod.on("POST /api/messages", "{}")
        val controller = controller()
        controller.outbox = listOf(waiting("one"))
        controller.storedChatsAt = "2026-01-31T11:00:00Z"
        controller.resend(controller.outbox.single())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts().isEmpty())
        assertTrue(controller.outbox.single().failed)
        controller.storedChatsAt = null
        controller.resend(controller.outbox.single())
        settle { texts() == listOf("one") }
    }

    @Test
    fun aSecondTrySaysTheSameAsTheFirst() {
        nod.on("GET /api/state", state(answer("q1", "2026-01-31T11:00:00Z") { put("answerChoicesPending", true) }))
        nod.on("POST /api/messages", """{"error":"Busy"}""", 503)
        nod.on("GET /api/messages/around/") { HttpResponse(404, emptyMap(), "{}") }
        val controller = controller()
        controller.reply(null, ReplyTarget("q1", "Which one?"))
        write(controller, "The blue one")
        settle { controller.outbox.singleOrNull()?.failed == true }
        nod.on("GET /api/state", state(answer("q1", "2026-01-31T11:00:00Z"), answer("a9", "2026-01-31T11:50:00Z")))
        controller.refreshByHand()
        settle { controller.messagesOf(null)?.messages?.size == 2 }
        nod.on("POST /api/messages", "{}")
        val waiting = controller.outbox.single()
        controller.resend(waiting)
        controller.stillSend?.let(controller::sendAnyway)
        settle { controller.outbox.isEmpty() }
        val (first, second) = nod.sent("POST /api/messages")
        assertEquals(first.toString(), second.toString())
        assertEquals("q1", second.getString("seenMessageId"))
    }

    @Test
    fun aMessageNodHasAlreadyIsNotCalledUnsent() {
        nod.on("POST /api/messages") {
            val id = nod.sent("POST /api/messages").last().getString("clientMessageId")
            nod.on("GET /api/messages/around/$id", """[{"id":"$id","role":"user","text":"Hi","createdAt":"2026-01-31T11:59:00Z"}]""")
            throw TransportException("the answer got lost")
        }
        val controller = controller()
        write(controller, "Hi")
        settle { texts().isNotEmpty() && controller.outbox.isEmpty() }
        assertEquals(1, texts().size)
    }

    @Test
    fun aSharedFileThatDidNotArriveCanBeSentAgain() {
        var tries = 0
        val bodies = ArrayList<ByteArray>()
        nod.on("POST /api/uploads") { request ->
            bodies += request.bodySource!!.open().use { it.readBytes() }
            if (tries++ == 0) HttpResponse(503, emptyMap(), """{"error":"Busy"}""")
            else HttpResponse(200, emptyMap(), """{"id":"77777777-7777-4777-8777-777777777777","name":"menu.pdf","mimeType":"application/pdf","size":4}""")
        }
        val controller = controller()
        val file = File(ShareStaging.dir(context), UUID.randomUUID().toString())
        val sealed = VoiceFile(file).apply { create().use { it.write("menu".toByteArray()) } }
        controller.uploadStaged(null, StagedFile(sealed, "menu.pdf", "application/pdf", 4))
        settle { controller.uploads.single().state == UploadState.FAILED }
        assertTrue("the copy waits for the next try", file.isFile)
        controller.retryUpload(controller.uploads.single())
        settle { controller.uploads.single().state == UploadState.READY }
        assertArrayEquals("menu".toByteArray(), bodies.last())
        assertFalse(file.exists())
        assertNull(controller.uploads.single().source)
    }

    @Test
    fun aPickedFileKeepsACopyForTheNextTryAndLosesItWhenTakenOut() {
        nod.on("POST /api/uploads", """{"error":"Busy"}""", 503)
        Robolectric.setupContentProvider(ShareTest.Files::class.java, "org.example.files")
        val controller = controller()
        controller.upload(null, Uri.parse("content://org.example.files/letter"))
        settle { controller.uploads.single().state == UploadState.FAILED }
        val kept = controller.uploads.single()
        assertNotNull("another app's file may be gone by then", kept.source)
        assertEquals("ben.png", kept.name)
        assertTrue(File(kept.source!!.sealed.path).isFile)
        controller.removeUpload(kept.localId)
        settle { !File(kept.source.sealed.path).exists() }
    }

    @Test
    fun aRecordingThatWaitsSurvivesTheEndOfTheApp() {
        val flip: (ByteArray) -> ByteArray = { bytes -> ByteArray(bytes.size) { (bytes[it].toInt() xor 0x5A).toByte() } }
        val list = File(directory, "outbox.bin")
        val store = OutboxStore(SealedFile(list, flip, flip), directory)
        val sound = ByteArray(5_000) { it.toByte() }
        val file = File(directory, UUID.randomUUID().toString())
        val voice = VoiceFile(file).apply { create().use { it.write(sound) } }
        store.save(listOf(waiting("spoken").copy(text = "", seenMessageId = "a1", answers = true, recording = Recording(voice, sound.size.toLong()))))
        assertFalse("the sound lies there encrypted", file.readBytes().contentEquals(sound))
        val back = OutboxStore(SealedFile(list, flip, flip), directory).load().single()
        assertEquals("t1", back.threadId)
        assertEquals("a1", back.seenMessageId)
        assertTrue(back.answers)
        assertArrayEquals(sound, back.recording!!.open().use { it.readBytes() }.copyOfRange(44, 44 + sound.size))
        file.delete()
        assertTrue("without its sound there is nothing to send", store.load().isEmpty())
    }

    @Test
    fun aPausedRecordingGoesOnWhereItStopped() {
        val file = File(directory, UUID.randomUUID().toString())
        val voice = VoiceFile(file)
        val first = ByteArray(101) { 1 }
        val second = ByteArray(300) { 2 }
        voice.create().use { it.write(first + ByteArray(7) { 9 }) }
        voice.append(first.size.toLong()).use { it.write(second) }
        assertArrayEquals(first + second, voice.open().use { it.readBytes() })
    }

    @Test
    fun recordingsNobodyWaitsForAreDeleted() {
        val folder = VoiceFile.recordings(context).apply { mkdirs() }
        val kept = File(folder, "kept").apply { writeText("a") }
        val left = File(folder, "left").apply { writeText("b") }
        VoiceFile.purgeRecordings(context, setOf(kept.absolutePath))
        assertTrue(kept.exists())
        assertFalse(left.exists())
    }

    @Test
    fun markedTextOpensTheSharePageAndSendsNothing() {
        ShareActivity.allowWithoutSetup = true
        ShareActivity.rate = ShareRate()
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, " What does this mean? ")
            .putExtra(Intent.EXTRA_TEXT, "not read")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://org.example.files/letter"))
        Robolectric.buildActivity(ShareActivity::class.java, intent).create()
        settle { PendingShare.current() != null }
        val shared = PendingShare.current()!!
        assertEquals("What does this mean?", shared.text)
        assertTrue(shared.files.isEmpty())
        assertTrue(nod.requests.isEmpty())
    }
}
