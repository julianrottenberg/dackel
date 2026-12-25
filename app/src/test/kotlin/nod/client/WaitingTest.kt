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
import nod.client.logic.QuestionAnswer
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
        controller.outbox = listOf(waiting("one").copy(clearedAt = ""), waiting("two").copy(clearedAt = ""))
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

    private fun clearedState(at: String?) = JSONObject(state(answer("a1", "2026-01-31T11:00:00Z"))).putOpt("chatClearedAt", at).toString()

    @Test
    fun aMessageFromBeforeAClearSaysSoAndIsAskedAbout() {
        var cleared: String? = null
        nod.on("GET /api/state") { HttpResponse(200, emptyMap(), clearedState(cleared)) }
        nod.on("POST /api/messages") {
            cleared = CLEARED
            HttpResponse(409, emptyMap(), """{"error":"This message was cancelled when the chat was cleared."}""")
        }
        val controller = controller()
        write(controller, "yes")
        settle { controller.outbox.singleOrNull()?.error == context.getString(R.string.error_chat_cleared) }
        val first = nod.sent("POST /api/messages").single()
        assertTrue("a chat that was never cleared is named as that", first.has("chatClearedAt") && first.isNull("chatClearedAt"))
        nod.on("POST /api/messages", "{}")
        controller.resend(controller.outbox.single())
        assertEquals(SecondLook.NEW_CHAT, controller.stillSend?.look)
        controller.sendAnyway(controller.stillSend!!)
        settle { controller.outbox.isEmpty() }
        assertEquals(CLEARED, nod.sent("POST /api/messages").last().getString("chatClearedAt"))
    }

    @Test
    fun whileTheMarkAfterMyOwnClearIsUnknownTheNextWordsWait() {
        nod.on("POST /api/messages", "{}")
        val controller = controller()
        // Nod's new state has not arrived yet when the next words go out.
        nod.on("GET /api/state") { throw TransportException("offline") }
        controller.clearChat()
        write(controller, "Hello again")
        settle { controller.outbox.singleOrNull()?.failed == true }
        assertEquals("only the clear went out", 1, texts().size)
        nod.on("GET /api/state", clearedState("2026-01-31T11:58:00.123456Z"))
        controller.refreshByHand()
        settle { controller.connectionState is ConnectionState.Connected && !controller.refreshing }
        controller.resend(controller.outbox.single())
        settle { controller.outbox.isEmpty() }
        assertEquals(CLEARED, nod.sent("POST /api/messages").last().getString("chatClearedAt"))
    }

    private fun rewritten(archive: ChatArchive, change: (JSONObject) -> Unit) {
        val file = File(directory, "state.bin")
        val key = File(directory, "data-key.bin").readBytes()
        fun method(name: String, vararg types: Class<*>) = ChatArchive::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }
        val root = method("readObject", File::class.java, ByteArray::class.java).invoke(archive, file, key) as JSONObject
        change(root)
        method("writeJson", File::class.java, Any::class.java, ByteArray::class.java).invoke(archive, file, root, key)
    }

    /** An archive of 0.18.0 does not say when its chat was last cleared, only when it was stored. */
    private fun sentFromAnOldArchive(clearedAt: String?, state: (() -> HttpResponse)? = null): NodController {
        val old = ChatArchive(directory, { it }, { it }, {}, { false }, { Instant.parse("2026-01-31T11:30:00Z") })
        old.save(JSONObject(clearedState(null)))
        rewritten(old) { it.getJSONObject("state").remove("chatClearedAt") }
        nod.on("GET /api/state") { state?.invoke() ?: HttpResponse(200, emptyMap(), clearedState(clearedAt)) }
        nod.on("POST /api/messages", "{}")
        val settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token", keepChats = true)
        val controller = NodController.forTest(context, settings, archive, nod.api)
        settle { controller.storedChatsAt != null }
        write(controller, "yes")
        return controller
    }

    @Test
    fun wordsUnderAnOldArchiveWaitWhenTheChatWasClearedSince() {
        val controller = sentFromAnOldArchive(CLEARED)
        settle { controller.outbox.singleOrNull()?.error == context.getString(R.string.error_chat_cleared) }
        assertTrue(texts().isEmpty())
        controller.resend(controller.outbox.single())
        assertEquals(SecondLook.NEW_CHAT, controller.stillSend?.look)
        controller.sendAnyway(controller.stillSend!!)
        settle { controller.outbox.isEmpty() }
        assertEquals(CLEARED, nod.sent("POST /api/messages").single().getString("chatClearedAt"))
    }

    @Test
    fun wordsUnderAnOldArchiveGoOutWhenNothingWasCleared() {
        sentFromAnOldArchive("2026-01-31T09:00:00Z")
        settle { texts().size == 1 }
        assertEquals("2026-01-31T09:00:00Z", nod.sent("POST /api/messages").single().getString("chatClearedAt"))
    }

    /** The app ended before Nod answered, so the message comes back from the disk. */
    @Test
    fun wordsUnderAnOldArchiveStillAskAfterARestart() {
        val offline = sentFromAnOldArchive(null) { throw TransportException("offline") }
        settle { offline.outbox.singleOrNull()?.failed == true }
        val kept = offline.outbox.single()
        assertNull(kept.clearedAt)
        val disk = SealedFile(File(directory, "restart.bin"), { it }, { it })
        OutboxStore(disk, directory).save(listOf(kept))
        val back = OutboxStore(disk, directory).load().map { it.copy(createdAt = "2026-01-31T11:50:00Z", error = "closed") }
        // Cleared after the chat was stored, and before the words were written.
        nod.on("GET /api/state", clearedState("2026-01-31T11:40:00Z"))
        val controller = controller()
        controller.outbox = back
        controller.resend(controller.outbox.single())
        assertEquals(SecondLook.NEW_CHAT, controller.stillSend?.look)
        assertTrue(texts().isEmpty())
        controller.sendAnyway(controller.stillSend!!)
        settle { controller.outbox.isEmpty() }
        assertEquals("2026-01-31T11:40:00Z", nod.sent("POST /api/messages").single().getString("chatClearedAt"))
    }

    @Test
    fun whatAnOlderVersionLeftWaitingAsksOnceTheChatWasCleared() {
        val disk = SealedFile(File(directory, "older.bin"), { it }, { it })
        disk.write("""[{"id":"m","text":"yes","at":"2026-01-31T11:50:00Z","thread":"t1"}]""")
        val back = OutboxStore(disk, directory).load().single()
        assertEquals(SecondLook.NEW_CHAT, Outbox.secondLook(back, emptyList(), "t1", noon, "2026-01-31T11:40:00Z"))
        assertNull(Outbox.secondLook(back, emptyList(), "t1", noon, ""))
        // Written right after the own clear, it was under no stored chat.
        OutboxStore(disk, directory).save(listOf(waiting("n", at = "2026-01-31T11:50:00Z")))
        assertNull(Outbox.secondLook(OutboxStore(disk, directory).load().single(), emptyList(), "t1", noon, "2026-01-31T11:40:00Z"))
    }

    @Test
    fun onceNodNamesTheNewMarkTheNextWordsCarryIt() {
        val controller = controller()
        nod.on("POST /api/messages") {
            nod.on("GET /api/state", clearedState(CLEARED))
            HttpResponse(200, emptyMap(), "{}")
        }
        // Written at once, before the state from after the clear is there.
        controller.clearChat()
        write(controller, "Hello again")
        settle { texts().size == 2 }
        assertEquals(CLEARED, nod.sent("POST /api/messages").last().getString("chatClearedAt"))
    }

    @Test
    fun afterAClearAndAResetTheMarkIsStillSent() {
        val controller = controller()
        nod.on("POST /api/messages") {
            nod.on("GET /api/state", clearedState(CLEARED))
            HttpResponse(200, emptyMap(), "{}")
        }
        controller.clearChat()
        settle { controller.appState?.chatClearedAt == CLEARED }
        // The new conversation was never cleared, like the one before the clear.
        nod.on("GET /api/state", JSONObject(clearedState(null)).put("threadId", "t2").toString())
        controller.refreshByHand()
        settle { controller.appState?.threadId == "t2" }
        write(controller, "Hello")
        settle { texts().size == 2 }
        val sent = nod.sent("POST /api/messages").last()
        assertTrue(sent.has("chatClearedAt") && sent.isNull("chatClearedAt"))
    }

    @Test
    fun aResetConversationIsNotCalledACleared() {
        nod.on("GET /api/state", clearedState(CLEARED))
        val controller = controller()
        nod.on("POST /api/messages") {
            nod.on("GET /api/state", JSONObject(clearedState(null)).put("threadId", "t2").toString())
            HttpResponse(409, emptyMap(), """{"error":"This conversation was reset."}""")
        }
        write(controller, "yes")
        settle { controller.outbox.singleOrNull()?.failed == true && controller.appState?.threadId == "t2" && !controller.refreshing }
        assertEquals("This conversation was reset.", controller.outbox.single().error)
    }

    @Test
    fun anAnswerFromBeforeAClearSaysSo() {
        val question = answer("q1", "2026-01-31T11:00:00Z") { put("answerChoicesPending", true) }
        nod.on("GET /api/state", state(question))
        val controller = controller()
        nod.on("POST /api/messages") {
            nod.on("GET /api/state", clearedState(CLEARED))
            HttpResponse(409, emptyMap(), """{"error":"This message was cancelled when the chat was cleared."}""")
        }
        controller.answerQuestion(controller.appState!!.messages.single(), QuestionAnswer(custom = true), "Monday", null)
        settle { controller.notice == context.getString(R.string.error_chat_cleared) }
        assertEquals(1, texts().size)
    }

    /** What the owner sees after a start can be hours old, so Nod has to hear which chat it was (ACT-10). */
    @Test
    fun wordsWrittenUnderStoredChatsNameTheClearTheseHad() {
        archive.save(JSONObject(clearedState(CLEARED)))
        assertEquals(CLEARED, sentFromStoredChats().getString("chatClearedAt"))
    }

    @Test
    fun storedChatsThatWereNeverClearedSaySo() {
        archive.save(JSONObject(clearedState(null)))
        val sent = sentFromStoredChats()
        assertTrue(sent.has("chatClearedAt") && sent.isNull("chatClearedAt"))
    }

    private fun sentFromStoredChats(): JSONObject {
        nod.on("GET /api/state") { throw TransportException("offline") }
        nod.on("POST /api/messages", "{}")
        val settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token", keepChats = true)
        val controller = NodController.forTest(context, settings, archive, nod.api)
        settle { controller.storedChatsAt != null }
        write(controller, "yes")
        settle { texts().size == 1 }
        return nod.sent("POST /api/messages").single()
    }

    @Test
    fun aHelpersChatHasNoClearMark() {
        nod.on("POST /api/messages", "{}")
        nod.on("GET /api/state", clearedState(CLEARED))
        val controller = controller()
        controller.type("bot-ada", "Hi")
        controller.send("bot-ada")
        settle { texts().size == 1 }
        assertFalse(nod.sent("POST /api/messages").single().has("chatClearedAt"))
    }

    @Test
    fun whatWaitedFromBeforeAClearAsksAgain() {
        val shown = ModelParser.parseMessages(JSONArray())
        fun look(mark: String?, now: String, bot: String? = null) =
            Outbox.secondLook(waiting("m").copy(clearedAt = mark, botId = bot), shown, "t1", noon, now)
        assertEquals(SecondLook.NEW_CHAT, look("", CLEARED))
        assertEquals("written offline, before the clear", SecondLook.NEW_CHAT, look(null, CLEARED))
        assertNull("written offline, after the clear", look(null, "2026-01-31T11:20:00.123456Z"))
        assertNull(look(CLEARED, CLEARED))
        assertNull("a helper's chat is never cleared", look("", CLEARED, bot = "bot-ada"))
    }

    @Test
    fun theClearMarkSurvivesTheEndOfTheApp() {
        val store = OutboxStore(SealedFile(File(directory, "marks.bin"), { it }, { it }), directory)
        val kept = listOf(waiting("a").copy(clearedAt = CLEARED), waiting("b").copy(clearedAt = ""), waiting("c"))
        store.save(kept)
        assertEquals(listOf(CLEARED, "", null), store.load().map { it.clearedAt })
    }

    private companion object {
        const val CLEARED = "2026-01-31T11:58:00.123456Z"
    }
}
