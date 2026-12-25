package nod.client

import nod.client.data.DraftStore
import nod.client.data.OutboxStore
import nod.client.data.Recording
import nod.client.data.SealedFile
import nod.client.data.VoiceFile
import nod.client.logic.OutgoingMessage
import nod.client.logic.UploadedAttachment
import nod.client.model.Artifact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class DraftStoreTest {
    private fun testFile(): File =
        File(RuntimeEnvironment.getApplication().cacheDir, "drafts-test-${UUID.randomUUID()}.bin")

    private fun testStore(file: File): DraftStore {
        val flip: (ByteArray) -> ByteArray = { bytes -> ByteArray(bytes.size) { (bytes[it].toInt() xor 0x5A).toByte() } }
        return DraftStore(file, flip, flip)
    }

    @Test
    fun savesRestoresAndSeparatesChats() {
        val file = testFile()
        val store = testStore(file)
        store.save(DraftStore.chatKey(null), "Message for Ben")
        store.save(DraftStore.chatKey("bot-ada"), "Draft for Ada")
        assertEquals("Message for Ben", store.load(DraftStore.chatKey(null)))
        assertEquals("Draft for Ada", store.load(DraftStore.chatKey("bot-ada")))
        assertEquals("", store.load(DraftStore.chatKey("bot-other")))

        val reopened = testStore(file)
        assertEquals("Message for Ben", reopened.load(DraftStore.chatKey(null)))
        assertEquals("Draft for Ada", reopened.load(DraftStore.chatKey("bot-ada")))
        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(raw.contains("Message for Ben"))
        assertFalse(raw.contains("Draft for Ada"))
    }

    @Test
    fun clearAfterSuccessfulSendRemovesOnlyThatDraft() {
        val file = testFile()
        val store = testStore(file)
        store.save(DraftStore.chatKey(null), "Sent to Ben")
        store.save(DraftStore.chatKey("bot-ada"), "Still typing to Ada")
        store.clear(DraftStore.chatKey(null))
        assertEquals("", store.load(DraftStore.chatKey(null)))
        assertEquals("Still typing to Ada", store.load(DraftStore.chatKey("bot-ada")))
        store.save(DraftStore.chatKey("bot-ada"), "")
        assertEquals("", store.load(DraftStore.chatKey("bot-ada")))
        assertFalse(file.isFile)
    }

    @Test
    fun corruptStorageIsIgnoredAndCanBeReplaced() {
        val file = testFile()
        file.writeText("not encrypted")
        val store = testStore(file)
        assertEquals("", store.load(DraftStore.chatKey(null)))
        store.save(DraftStore.chatKey(null), "Hello Ben")
        assertEquals("Hello Ben", store.load(DraftStore.chatKey(null)))
        assertTrue(file.isFile)
    }

    // Messages on their way

    @Test
    fun theOutboxComesBackWithoutItsRecordings() {
        val file = testFile()
        val flip: (ByteArray) -> ByteArray = { bytes -> ByteArray(bytes.size) { (bytes[it].toInt() xor 0x5A).toByte() } }
        val store = OutboxStore(SealedFile(file, flip, flip))
        val picture = UploadedAttachment(Artifact("f1", "garden.png", "image/png", 12, "/api/artifacts/f1"), 99)
        val written = OutgoingMessage("c1", "bot-ada", "Water the plants", "2026-01-02T08:00:00Z", listOf(picture), "m1", "the garden")
        val spoken = OutgoingMessage("c2", null, "", "", recording = Recording(VoiceFile(File("unused")), 10))
        store.save(listOf(written, spoken, OutgoingMessage("c3", null, "Hello Ben", "")))
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("plants"))
        assertEquals(listOf(written, OutgoingMessage("c3", null, "Hello Ben", "")), store.load())
        store.save(listOf(spoken))
        assertFalse(file.isFile)
        assertEquals(emptyList<OutgoingMessage>(), store.load())
        file.writeText("not encrypted")
        assertEquals(emptyList<OutgoingMessage>(), store.load())
    }

    @Test
    fun chatKeyDistinguishesMainFromHelpers() {
        assertEquals("main", DraftStore.chatKey(null))
        assertEquals("main", DraftStore.chatKey(" "))
        assertEquals("bot:bot-ada", DraftStore.chatKey("bot-ada"))
    }
}
