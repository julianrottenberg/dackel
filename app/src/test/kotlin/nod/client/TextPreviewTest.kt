package nod.client

import nod.client.logic.TextPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextPreviewTest {
    @Test
    fun textCodeCsvAndMarkdownUpToHalfAMegabyteArePreviewed() {
        for ((mime, name) in listOf(
            "text/plain" to "a.txt", "text/csv" to "a.csv", "text/markdown" to "a.md", "application/json" to "a.json",
            "text/x-python; charset=utf-8" to "a.py", "application/octet-stream" to "run.kt", "" to "notes.MD",
        )) {
            assertTrue(mime + name, TextPreview.fits(mime, name, 100))
        }
        for ((mime, name) in listOf("application/pdf" to "a.pdf", "image/png" to "a.png", "application/zip" to "a.zip", "application/octet-stream" to "a.bin")) {
            assertFalse(mime + name, TextPreview.fits(mime, name, 100))
        }
        assertTrue(TextPreview.fits("text/plain", "a", TextPreview.MAX_BYTES))
        assertFalse(TextPreview.fits("text/plain", "a", TextPreview.MAX_BYTES + 1))
        assertFalse("Nod does not hand out an empty file", TextPreview.fits("text/plain", "a", 0))
        assertEquals(512 * 1024L, TextPreview.MAX_BYTES)
    }

    @Test
    fun onlyWhatIsReallyTextIsRead() {
        assertEquals("Grüße\n", TextPreview.decode("Grüße\n".toByteArray()))
        assertEquals("a", TextPreview.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 'a'.code.toByte())))
        assertNull(TextPreview.decode(byteArrayOf(1, 0, 2)))
        assertNull(TextPreview.decode(byteArrayOf(0xC3.toByte(), 0x28)))
    }

    @Test
    fun markdownIsToldApart() {
        assertTrue(TextPreview.isMarkdown("text/markdown", "a"))
        assertTrue(TextPreview.isMarkdown("text/plain", "Report.MD"))
        assertFalse(TextPreview.isMarkdown("text/plain", "a.txt"))
    }

    /** A list only lays out what is on the screen, so the text comes in pieces that lose nothing. */
    @Test
    fun aLongTextComesInPieces() {
        val text = (1..1000).joinToString("\n") { "line $it" } + "\n" + "x".repeat(10_000)
        val pieces = TextPreview.pieces(text)
        assertTrue(pieces.size > 5)
        assertTrue(pieces.all { it.length <= 4_000 })
        assertEquals(text.replace("\n", ""), pieces.joinToString("").replace("\n", ""))
    }
}
