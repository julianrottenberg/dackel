package nod.client

import nod.client.logic.ClipboardText
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipboardTextTest {
    @Test
    fun removesInvisibleAndBidiControlCharacters() {
        val invisible = buildString {
            for (code in 0x200B..0x200F) append(code.toChar())
            for (code in 0x202A..0x202E) append(code.toChar())
            for (code in 0x2060..0x2064) append(code.toChar())
            for (code in 0x2066..0x2069) append(code.toChar())
            append('\uFEFF')
            append('\u00AD')
            append('\u061C')
            append('\uFE00')
            appendCodePoint(0xE0067)
        }
        assertEquals("", ClipboardText.stripInvisible(invisible))
    }

    @Test
    fun removesControlsAroundVisibleText() {
        assertEquals(
            "Ben sent example.org",
            ClipboardText.stripInvisible("Be\u200Bn \u202Esent\u202C example\u2060.org"),
        )
    }

    @Test
    fun whatTheOwnerDecidesOnShowsHiddenCharacters() {
        assertEquals("Pay Ben[U+202E] 10", ClipboardText.mark("Pay Ben\u202E 10"))
        assertEquals("a[U+200B]b[U+E0067]", ClipboardText.mark("a\u200Bb" + String(Character.toChars(0xE0067))))
        assertEquals("Grüße, 100 €", ClipboardText.mark("Grüße, 100 €"))
        // A sun and a family are drawn with them. Between letters they are still shown.
        val emoji = "\u2600\uFE0F \uD83D\uDC68\u200D\uD83D\uDC67"
        assertEquals(emoji, ClipboardText.mark(emoji, keepEmoji = true))
        assertEquals("\u2600[U+FE0F]", ClipboardText.mark("\u2600\uFE0F"))
        assertEquals("a[U+200D]b[U+FE0F]", ClipboardText.mark("a\u200Db\uFE0F", keepEmoji = true))
    }

    @Test
    fun keepsVisibleTextUnchanged() {
        val visible = "Hello Ben,\nÄÖÜ 123\t🙂 café: [a](https://example.org)."
        assertEquals(visible, ClipboardText.stripInvisible(visible))
        assertEquals("", ClipboardText.stripInvisible(""))
    }
}
