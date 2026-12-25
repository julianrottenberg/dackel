package nod.client

import nod.client.data.ChatArchive
import nod.client.data.DraftStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class ChatArchiveTest {
    private var now = Instant.parse("2026-01-31T12:00:00Z")
    private val directory = File.createTempFile("chat-archive", "").let {
        it.delete()
        File(it.parentFile, "chat-archive-${UUID.randomUUID()}").apply { mkdirs() }
    }
    private var locked = false

    private fun archive(wrap: (ByteArray) -> ByteArray = { it }, unwrap: (ByteArray) -> ByteArray = { it }) = ChatArchive(
        directory = directory,
        wrapKey = wrap,
        unwrapKey = unwrap,
        eraseKey = {},
        isLocked = { locked },
        now = { now },
    )

    private fun message(id: String, text: String = "Message $id", at: String = "2026-01-31T11:00:00Z") = JSONObject()
        .put("id", id)
        .put("role", "assistant")
        .put("text", text)
        .put("createdAt", at)

    private fun state(thread: String = "thread-1", messages: JSONArray = JSONArray(), bots: JSONArray = JSONArray()) = JSONObject()
        .put("threadId", thread)
        .put("hasEarlierMessages", true)
        .put("configuration", JSONObject().put("llmReady", true).put("conversationResetEnabled", true))
        .put("messages", messages)
        .put("bots", bots)

    private fun bot(id: String = "bot-ada") = JSONObject()
        .put("id", id)
        .put("name", "Ada")
        .put("job", "Plans the week")
        .put("lastMessage", JSONObject().put("from", "bot").put("text", "Done").put("at", "2026-01-31T11:00:00Z"))

    private fun files(): List<File> = directory.listFiles().orEmpty().filter { it.isFile && it.name != "data-key.bin" }

    private fun plain(file: File): String {
        val blob = file.readBytes()
        assertEquals(1, blob[0].toInt())
        val key = File(directory, "data-key.bin").readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, blob.copyOfRange(1, 13)),
        )
        cipher.updateAAD(file.name.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(blob.copyOfRange(13, blob.size)).toString(Charsets.UTF_8)
    }

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test
    fun aHelpersWordsKeepTheHelpersName() {
        val fromAda = message("m1").put("speakerBotId", "bot-ada").put("speakerName", "Ada")
        archive().save(state(messages = JSONArray().put(fromAda).put(message("m2")), bots = JSONArray().put(bot())))
        val stored = archive().load()!!.state.messages
        assertEquals(listOf("bot-ada", null), stored.map { it.speakerBotId })
        assertEquals(listOf("Ada", null), stored.map { it.speakerName })
    }

    @Test
    fun allowListLeavesSecretsTransientValuesAndAttachmentsOut() {
        val approval = JSONObject()
            .put("id", "approval-1")
            .put("state", "pending")
            .put("title", "Write to Ben")
            .put("connectionToken", "approval-secret")
        val item = message("m1", "Hello Ben")
            .put("turnId", "turn-1")
            .put("approval", approval)
            .put("attachments", JSONArray().put(JSONObject().put("id", "file-1").put("name", "plan.pdf").put("mimeType", "application/pdf").put("size", 12).put("url", "file-secret")))
            .put("streamId", "stream-1")
            .put("vaultValue", "vault-secret")
        val raw = state(messages = JSONArray().put(item), bots = JSONArray().put(bot()))
            .put("turns", JSONArray().put(JSONObject().put("id", "running-turn").put("status", "running")))
            .put("activity", JSONArray().put(JSONObject().put("title", "activity-secret")))
            .put("tasks", JSONArray().put(JSONObject().put("title", "task-secret")))
            .put("vault", JSONObject().put("password", "state-vault-secret"))
            .put("connectionToken", "state-connection-secret")
        raw.getJSONObject("configuration").put("apiKey", "configuration-secret")

        archive().save(raw)

        val decrypted = files().joinToString("\n", transform = ::plain)
        for (secret in listOf(
            "approval-secret", "file-secret", "vault-secret", "activity-secret", "task-secret",
            "state-vault-secret", "state-connection-secret", "configuration-secret",
        )) {
            assertFalse("stored $secret", decrypted.contains(secret))
        }
        val stored = archive().load()!!
        assertTrue(stored.state.turns.isEmpty())
        assertTrue(stored.state.activity.isEmpty())
        assertTrue(stored.state.tasks.isEmpty())
        val attachment = stored.state.messages.single().attachments.single()
        assertEquals("plan.pdf", attachment.name)
        assertEquals("application/pdf", attachment.mimeType)
        assertEquals(12L, attachment.size)
        assertEquals("", attachment.url)
        assertEquals("Write to Ben", stored.state.messages.single().approval?.title)
        assertEquals("Hello Ben", stored.state.messages.single().text)
        assertEquals("turn-1", stored.state.messages.single().turnId)
        assertEquals("stream-1", stored.state.messages.single().streamId)
    }

    @Test
    fun keepsOnlyTwoHundredMessagesFromTheLastThirtyDays() {
        val messages = JSONArray()
        for (index in 0 until 205) {
            messages.put(message("m$index", at = Instant.parse("2026-01-30T12:00:00Z").plusSeconds(index.toLong()).toString()))
        }
        messages.put(message("old", at = "2025-12-31T12:00:00Z"))

        archive().save(state(messages = messages))

        val stored = archive().load()!!.state.messages
        assertEquals(200, stored.size)
        assertEquals("m5", stored.first().id)
        assertEquals("m204", stored.last().id)
        assertTrue(stored.none { it.id == "old" })
    }

    @Test
    fun olderMessagesStayAndTheNewAnswerDecidesTheRest() {
        val store = archive()
        store.save(state(messages = JSONArray().put(message("m0")).put(message("m1", "First")).put(message("m2", "Dismissed"))))
        store.save(state(messages = JSONArray().put(message("m1", "Updated")).put(message("m3", "Third"))))

        val stored = store.load()!!.state.messages
        assertEquals("m2 is gone in Nod", listOf("m0", "m1", "m3"), stored.map { it.id })
        assertEquals("Updated", stored[1].text)
    }

    @Test
    fun aPageThatDoesNotReachTheStoredPartLeavesNoHole() {
        val store = archive()
        val chat = DraftStore.chatKey("bot-ada")
        val bots = JSONArray().put(bot())
        store.save(state(messages = JSONArray().put(message("m1")), bots = bots), mapOf(chat to JSONArray().put(message("h1"))))
        store.save(state(messages = JSONArray().put(message("m90")), bots = bots), mapOf(chat to JSONArray().put(message("h90"))))

        val stored = store.load()!!
        assertEquals(listOf("m90"), stored.state.messages.map { it.id })
        assertEquals(listOf("h90"), stored.pages[chat]?.messages?.map { it.id })
    }

    @Test
    fun whatBecameTooOldLeavesTheFileWithTheNextStart() {
        val chat = DraftStore.chatKey("bot-ada")
        archive().save(
            state(messages = JSONArray().put(message("m1")), bots = JSONArray().put(bot())),
            mapOf(chat to JSONArray().put(message("h1", at = "2026-01-10T11:00:00Z")).put(message("h2"))),
        )
        now = Instant.parse("2026-02-20T12:00:00Z")

        assertEquals(listOf("h2"), archive().load()!!.pages[chat]?.messages?.map { it.id })
        val file = files().single { it.name.startsWith("bot-") }
        assertFalse(plain(file).contains("h1"))
        assertTrue(plain(file).contains("h2"))
    }

    @Test
    fun theTimeFollowsTheLastContactEvenWhenNothingChanged() {
        val store = archive()
        val raw = state(messages = JSONArray().put(message("m1")))
        store.save(raw)
        now = now.plusSeconds(60)
        store.save(raw)
        assertEquals("2026-01-31T12:00:00Z", store.load()?.savedAt)
        now = now.plusSeconds(3_600)
        store.save(raw)
        assertEquals("2026-01-31T13:01:00Z", store.load()?.savedAt)
    }

    @Test
    fun aNewThreadReplacesOnlyTheMainChat() {
        val store = archive()
        store.save(
            state(messages = JSONArray().put(message("m1")), bots = JSONArray().put(bot())),
            mapOf(DraftStore.chatKey("bot-ada") to JSONArray().put(message("h1"))),
        )
        store.save(state(thread = "thread-2", messages = JSONArray().put(message("m2")), bots = JSONArray().put(bot())))

        val stored = store.load()!!
        assertEquals(listOf("m2"), stored.state.messages.map { it.id })
        assertEquals(listOf("h1"), stored.pages[DraftStore.chatKey("bot-ada")]?.messages?.map { it.id })
    }

    @Test
    fun aDeletedHelpersMessagesAreDeletedToo() {
        val store = archive()
        store.save(
            state(bots = JSONArray().put(bot())),
            mapOf(DraftStore.chatKey("bot-ada") to JSONArray().put(message("h1"))),
        )
        store.save(state())

        assertNull(store.load()!!.pages[DraftStore.chatKey("bot-ada")])
        assertTrue(files().none { it.name.startsWith("bot-") })
    }

    @Test
    fun swappedFilesCannotBeReadAndAreDeleted() {
        val store = archive()
        store.save(
            state(messages = JSONArray().put(message("m1")), bots = JSONArray().put(bot())),
            mapOf(DraftStore.chatKey("bot-ada") to JSONArray().put(message("h1"))),
        )
        val main = files().single { it.name == "main.bin" }
        val helper = files().single { it.name.startsWith("bot-") }
        val mainBytes = main.readBytes()
        main.writeBytes(helper.readBytes())
        helper.writeBytes(mainBytes)

        assertNull(store.load())
        assertFalse(main.exists())
        assertFalse(helper.exists())
    }

    @Test
    fun aBrokenFileIsDeletedButALockedPhoneKeepsIt() {
        val store = archive()
        store.save(state(messages = JSONArray().put(message("m1"))))
        val main = files().single { it.name == "main.bin" }
        main.writeBytes(byteArrayOf(1, 2, 3))
        locked = true
        assertNull(store.load())
        assertTrue(main.isFile)
        locked = false
        assertNull(store.load())
        assertFalse(main.exists())
    }

    @Test
    fun aKeyStoreRefusalWhileLockedKeepsEveryFile() {
        archive().save(state(messages = JSONArray().put(message("m1"))))
        val before = files().associate { it.name to it.readBytes().toList() }
        val refusing = ChatArchive(
            directory = directory,
            wrapKey = { it },
            unwrapKey = {
                locked = true
                throw IllegalStateException("locked")
            },
            eraseKey = {},
            isLocked = { locked },
            now = { now },
        )

        assertNull(refusing.load())
        assertEquals(before.keys, files().map { it.name }.toSet())
        for ((name, bytes) in before) assertEquals(bytes, File(directory, name).readBytes().toList())
    }

    @Test
    fun everyWriteUsesANewIvAndNoPlainTextAppearsInTheFiles() {
        val store = archive()
        store.save(state(messages = JSONArray().put(message("m1", "Private words for Ben"))))
        val main = files().single { it.name == "main.bin" }
        val first = main.readBytes()
        store.save(state(messages = JSONArray().put(message("m1", "Private words for Ada"))))
        val second = main.readBytes()

        assertNotEquals(first.copyOfRange(1, 13).toList(), second.copyOfRange(1, 13).toList())
        for (file in files()) {
            val bytes = file.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(bytes.contains("Private words"))
            assertFalse(bytes.contains("Ben"))
            assertFalse(bytes.contains("Ada"))
        }
    }

    @Test
    fun unchangedInputAndNewestAnswerLookupsDoNotDecryptAgain() {
        var unwraps = 0
        val store = ChatArchive(
            directory = directory,
            wrapKey = { it },
            unwrapKey = { bytes -> unwraps++; bytes },
            eraseKey = {},
            isLocked = { false },
            now = { now },
        )
        val raw = state(
            messages = JSONArray().put(message("m1")),
            bots = JSONArray().put(bot()),
        )
        store.save(raw, mapOf(DraftStore.chatKey("bot-ada") to JSONArray().put(message("h1"))))
        val before = files().associate { it.name to it.readBytes().toList() }

        repeat(3) {
            raw.put("activity", JSONArray().put(JSONObject().put("title", "Transient $it")))
            store.save(raw)
            assertEquals("2026-01-31T11:00:00Z", store.newestAnswerAt("bot-ada"))
        }

        assertEquals(0, unwraps)
        for ((name, bytes) in before) assertEquals(bytes, File(directory, name).readBytes().toList())
    }

    @Test
    fun deleteRemovesTheWrappedKeyBeforeAnyContentFile() {
        File(directory, "state.bin").writeText("state")
        File(directory, "main.bin").writeText("main")
        File(directory, "data-key.bin").writeText("wrapped")
        val watcher = java.nio.file.FileSystems.getDefault().newWatchService()
        directory.toPath().register(watcher, java.nio.file.StandardWatchEventKinds.ENTRY_DELETE)
        archive().delete()
        val deleted = ArrayList<String>()
        while (deleted.size < 3) {
            val key = watcher.poll(5, TimeUnit.SECONDS) ?: break
            deleted += key.pollEvents().map { it.context().toString() }
            key.reset()
        }
        watcher.close()
        assertEquals("data-key.bin", deleted.first())
    }

    @Test
    fun deleteWaitsForAWriteAndLeavesNothingBehind() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = archive(
            wrap = { key ->
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                key
            },
        )
        val writer = thread { store.save(state(messages = JSONArray().put(message("m1")))) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val deleter = thread { store.delete() }
        release.countDown()
        writer.join(5_000)
        deleter.join(5_000)

        assertFalse(writer.isAlive)
        assertFalse(deleter.isAlive)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
        assertNull(store.load())
    }

    /** An empty chat with a time on it would look like a chat in which nothing was ever said. */
    @Test
    fun aMainChatThatDoesNotOpenTakesTheArchiveAlong() {
        archive().save(state(messages = JSONArray().put(message("m1"))))
        File(directory, "main.bin").writeBytes(byteArrayOf(1, 2, 3))

        assertNull(archive().load())
        assertEquals(emptyList<File>(), files())

        archive().save(state(messages = JSONArray().put(message("m2"))))
        assertEquals("m2", archive().load()?.state?.messages?.single()?.id)
    }

    @Test
    fun anOldPreviewInTheChatListLeavesTheFileToo() {
        val open = bot().put("question", "Which day, Ben?")
        archive().save(state(messages = JSONArray().put(message("m1")), bots = JSONArray().put(open)))
        assertTrue(plain(File(directory, "state.bin")).contains("Done"))
        now = Instant.parse("2026-03-05T12:00:00Z")

        val stored = archive().load()

        assertEquals("Ada", stored?.state?.bots?.single()?.name)
        val kept = plain(File(directory, "state.bin"))
        assertFalse(kept, kept.contains("Done"))
        assertFalse(kept, kept.contains("Which day"))
        // Nod still sends it with every state. It must not come back that way either.
        archive().save(state(messages = JSONArray().put(message("m1")), bots = JSONArray().put(open)))
        assertFalse(plain(File(directory, "state.bin")).contains("Done"))
    }

    @Test
    fun cardsAndStreamFieldsSurviveOffline() {
        val presentation = JSONObject()
            .put("version", 1)
            .put("type", "schedule-run")
            .put("title", "Morning")
            .put("sources", JSONArray())
            .put("outcome", "failed")
            .put("reason", "Model failed")
            .put("skipped", JSONArray().put(JSONObject().put("at", "2026-01-31T10:00:00Z").put("reason", "paused")))
        val item = message("m1", "Here")
            .put("turnId", "turn-1")
            .put("streamId", "stream-1")
            .put("audioCaption", "Spoken words")
            .put("presentation", presentation)
        archive().save(state(messages = JSONArray().put(item)))

        val stored = archive().load()!!.state.messages.single()
        assertEquals("turn-1", stored.turnId)
        assertEquals("stream-1", stored.streamId)
        assertEquals("Spoken words", stored.audioCaption)
        assertEquals("Spoken words", stored.shownText)
        val body = stored.presentation?.body as? nod.client.model.PresentationBody.ScheduleRun
        assertNotNull(body)
        assertEquals("failed", body!!.outcome)
        assertEquals("paused", body.skipped.single().reason)
    }

    @Test
    fun storedPagesNeverAskForOlderMessages() {
        val chat = DraftStore.chatKey("bot-ada")
        val messages = JSONArray()
        for (index in 0 until 205) {
            messages.put(message("h$index", at = Instant.parse("2026-01-30T12:00:00Z").plusSeconds(index.toLong()).toString()))
        }
        archive().save(state(messages = JSONArray().put(message("m1")), bots = JSONArray().put(bot())), mapOf(chat to messages))

        val stored = archive().load()!!
        assertFalse("the main chat pages from a stored page", stored.state.hasEarlierMessages)
        assertEquals(200, stored.pages.getValue(chat).messages.size)
        assertFalse("a stored helper page pages", stored.pages.getValue(chat).hasMore)
    }

    @Test
    fun theArchiveStillHoldsLargeCardsWithinItsLimits() {
        val big = "x".repeat(23_000)
        val messages = JSONArray()
        for (index in 0 until 205) {
            val presentation = JSONObject()
                .put("version", 1)
                .put("type", "facts")
                .put("title", "Card $index")
                .put("sources", JSONArray())
                .put("items", JSONArray().put(JSONObject().put("label", "Text").put("value", "y".repeat(400))))
                .put("note", big)
            messages.put(
                message("m$index", "Answer $index", at = Instant.parse("2026-01-30T12:00:00Z").plusSeconds(index.toLong()).toString())
                    .put("presentation", presentation),
            )
        }
        archive().save(state(messages = messages))

        val stored = archive().load()!!
        assertEquals(200, stored.state.messages.size)
        assertEquals("m5", stored.state.messages.first().id)
        assertEquals("Card 204", stored.state.messages.last().presentation?.title)
        assertEquals(big, stored.state.messages.last().presentation?.note)
    }

    @Test
    fun anOldArchiveWithoutTheNewFieldsStillLoads() {
        val old = message("m1", "Old answer")
            .put("approval", JSONObject().put("id", "a1").put("state", "done").put("title", "Old approval"))
        archive().save(state(messages = JSONArray().put(old)))

        val stored = archive().load()!!
        assertEquals("Old answer", stored.state.messages.single().text)
        assertEquals("Old approval", stored.state.messages.single().approval?.title)
        assertNull(stored.state.messages.single().presentation)
        assertNull(stored.state.messages.single().turnId)
    }

    @Test
    fun filesWithoutTheirKeyAreDeleted() {
        archive().save(state(messages = JSONArray().put(message("m1")), bots = JSONArray().put(bot())))
        File(directory, "data-key.bin").delete()

        assertNull(archive().load())
        assertEquals(emptyList<File>(), files())
    }

    @Test
    fun aKeyStoreThatFailsForAMomentCostsNothing() {
        archive().save(state(messages = JSONArray().put(message("m1"))))

        assertNull(archive(unwrap = { error("busy") }).load())

        assertEquals("m1", archive().load()?.state?.messages?.single()?.id)
    }

    @Test
    fun aKeyThatNeverOpensAgainIsReplacedWithTheNextWrite() {
        archive().save(state(messages = JSONArray().put(message("m1")), bots = JSONArray().put(bot())), mapOf("bot:bot-ada" to JSONArray().put(message("h1"))))
        val before = files().map { it.name }.toSet()
        assertEquals(3, before.size)
        var broken = true
        val store = archive(unwrap = { if (broken) error("gone") else it })
        store.save(state(messages = JSONArray().put(message("m2"))))
        broken = false

        assertEquals("m2", archive().load()?.state?.messages?.single()?.id)
        assertEquals(setOf("state.bin", "main.bin"), files().map { it.name }.toSet())
    }
}
