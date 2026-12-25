package nod.client

import nod.client.data.Recording
import nod.client.data.VoiceFile
import nod.client.logic.BrowserInput
import nod.client.logic.BrowserInput.Press
import nod.client.logic.BrowserInputs
import nod.client.logic.PageView
import nod.client.logic.Wav
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class BrowserInputTest {
    private fun queue(vararg inputs: BrowserInput) =
        inputs.fold(emptyList<BrowserInput>()) { queue, next -> BrowserInputs.add(queue, next) }

    @Test
    fun movesAndScrollsAndTypingAreJoined() {
        assertEquals(
            listOf(BrowserInput.Pointer(Press.MOVE, 0.3f, 0.3f), BrowserInput.Pointer(Press.DOWN, 0.3f, 0.3f)),
            queue(
                BrowserInput.Pointer(Press.MOVE, 0.1f, 0.1f),
                BrowserInput.Pointer(Press.MOVE, 0.3f, 0.3f),
                BrowserInput.Pointer(Press.DOWN, 0.3f, 0.3f),
            ),
        )
        assertEquals(listOf(BrowserInput.Wheel(1, 30)), queue(BrowserInput.Wheel(1, 10), BrowserInput.Wheel(0, 20)))
        assertEquals(
            listOf(BrowserInput.Text("ab"), BrowserInput.Key("Enter"), BrowserInput.Text("c")),
            queue(BrowserInput.Text("a"), BrowserInput.Text("b"), BrowserInput.Key("Enter"), BrowserInput.Text("c")),
        )
    }

    @Test
    fun oneRequestCarriesSixtyInputsAtMost() {
        val keys = List(70) { BrowserInput.Key("Backspace") }
        val (now, later) = BrowserInputs.batch(keys)
        assertEquals(60, now.size)
        assertEquals(10, later.size)
    }

    @Test
    fun aTapIsMoveDownAndUp() {
        val json = BrowserInputs.toJson(BrowserInputs.tap(0.5f, 1.5f))
        assertEquals(listOf("move", "down", "up"), (0 until 3).map { json.getJSONObject(it).getString("event") })
        assertFalse(json.getJSONObject(0).has("button"))
        assertEquals("left", json.getJSONObject(1).getString("button"))
        assertEquals(1.0, json.getJSONObject(2).getDouble("y"), 0.0)
    }

    @Test
    fun longTextsGoInPiecesThatKeepEmojiWhole() {
        val text = "x".repeat(1_999) + "🌻" + "y".repeat(10)
        val pieces = BrowserInputs.paste(text).map { (it as BrowserInput.Text).text }
        assertEquals(text, pieces.joinToString(""))
        assertEquals(2, pieces.size)
        assertTrue(pieces.all { it.length <= 2_000 && !it.last().isHighSurrogate() })
        assertEquals(listOf(BrowserInput.Text("a\nb")), BrowserInputs.paste("a\r\nb\r\n"))
        assertEquals(emptyList<BrowserInput>(), BrowserInputs.paste(""))
    }

    @Test
    fun theKeyboardsCorrectionsReachThePage() {
        val back = BrowserInput.Key(BrowserInputs.BACKSPACE)
        assertEquals(listOf(BrowserInput.Text("lo")), BrowserInputs.retype("hel", "hello"))
        assertEquals(listOf(back, back, BrowserInput.Text("e")), BrowserInputs.retype("thhh", "the"))
        assertEquals(listOf(back), BrowserInputs.retype("a🌻", "a"))
        assertEquals(emptyList<BrowserInput>(), BrowserInputs.retype("same", "same"))
    }

    @Test
    fun typedTextNeverShowsUpInALog() {
        val input = BrowserInput.Text("made-up password")
        assertFalse(input.toString().contains("password"))
        assertFalse(listOf(input).toString().contains("password"))
    }

    @Test
    fun aTouchFindsItsPlaceOnThePage() {
        // A 1000x500 page in a 500x500 frame: half size, 125 pixels of air above and below.
        val view = PageView(500f, 500f, 1_000, 500)
        assertEquals(0.5f to 0.5f, view.at(250f, 250f))
        assertEquals(0f to 0f, view.at(0f, 125f))
        assertNull(view.at(250f, 100f))
        assertNull(PageView(0f, 0f, 0, 0).at(1f, 1f))
    }

    @Test
    fun zoomingKeepsThePlaceBetweenTheFingers() {
        val view = PageView(500f, 500f, 1_000, 1_000)
        val zoomed = view.zoomBy(2f, 100f, 400f)
        assertEquals(view.at(100f, 400f)!!.first, zoomed.at(100f, 400f)!!.first, 0.001f)
        assertEquals(view.at(100f, 400f)!!.second, zoomed.at(100f, 400f)!!.second, 0.001f)
        assertEquals(6f, view.zoomBy(50f, 0f, 0f).zoom, 0f)
        val back = zoomed.zoomBy(0.01f, 0f, 0f)
        assertEquals(1f, back.zoom, 0f)
        assertEquals(0f, back.panX, 0f)
    }

    @Test
    fun whatThePictureCannotMoveIsLeftForThePageToScroll() {
        val view = PageView(500f, 500f, 1_000, 1_000)
        val (still, _, rest) = view.pan(0f, -80f)
        assertEquals(0f, still.panY, 0f)
        assertEquals(-80f, rest, 0f)
        val (moved, _, left) = view.zoomBy(2f, 250f, 250f).pan(0f, -300f)
        assertEquals(-250f, moved.panY, 0.01f)
        assertEquals(-50f, left, 0.01f)
    }

    // Recordings

    @Test
    fun recordingsGetAReadableHeader() {
        val header = ByteBuffer.wrap(Wav.header(32_000)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, header.array().size)
        assertEquals("RIFF", String(header.array(), 0, 4))
        assertEquals(32_036, header.getInt(4))
        assertEquals("WAVEfmt ", String(header.array(), 8, 8))
        assertEquals(16_000, header.getInt(24))
        assertEquals(32_000, header.getInt(40))
        assertEquals(1_000L, Wav.millisOf(32_000))
        assertEquals("1:05", Wav.clock(65_400))
    }

    @Test
    fun aRecordingIsNeverReadableOnTheDisk() {
        val file = File.createTempFile("voice", "")
        val sound = ByteArray(32_000) { (it % 7).toByte() }
        val voice = VoiceFile(file)
        voice.create().use { it.write(sound) }
        assertEquals(32_000L, file.length())
        assertFalse(file.readBytes().contentEquals(sound))
        val recording = Recording(voice, sound.size.toLong())
        assertEquals(1_000L, recording.millis)
        val sent = recording.open().use { it.readBytes() }
        assertEquals(recording.length, sent.size.toLong())
        assertArrayEquals(Wav.header(32_000) + sound, sent)
        recording.delete()
        assertFalse(file.exists())
    }

    @Test
    fun aRecordingEndsBeforeNodRefusesIt() = assertEquals(300_000L, Wav.millisOf(Wav.MAX_DATA_BYTES))

    @Test
    fun loudnessGoesFromZeroToOne() {
        assertEquals(0f, Wav.peak(ByteArray(8), 8), 0f)
        assertEquals(1f, Wav.peak(byteArrayOf(0, 0x80.toByte()), 2), 0f)
        assertEquals(0.5f, Wav.peak(byteArrayOf(0, 0, 0, 0x40), 4), 0.001f)
        assertEquals(0f, Wav.peak(byteArrayOf(1), 1), 0f)
    }
}
