package nod.client

import nod.client.markdown.parseMarkdown
import nod.client.markdown.MarkdownBlock
import nod.client.logic.ClipboardText
import nod.client.logic.SpokenText
import nod.client.model.ModelParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SpokenTextTest {
    private fun message(json: String) = ModelParser.parseMessage(JSONObject(json))

    @Test
    fun plainTextDropsFormattingAndKeepsTheWords() {
        val markdown = "# This week\n\nSome **bold** and *italic* text with `code`.\n\n- Draft the plan\n- Send it to Ben"
        val plain = SpokenText.plain(markdown, "Code block")
        assertFalse(plain.contains('*'))
        assertFalse(plain.contains('#'))
        assertFalse(plain.contains('`'))
        assertTrue(plain.startsWith("This week."))
        assertTrue(plain.contains("Some bold and italic text with code."))
        assertTrue(plain.contains("Draft the plan."))
        assertTrue(plain.contains("Send it to Ben."))
    }

    @Test
    fun linksBecomeTheirLabelAndBareAddressesTheirHost() {
        val plain = SpokenText.plain(
            "Read the [shared notes](https://example.org/notes) or https://example.org/plan?day=1 and www.example.org/trains.",
            "Code block",
        )
        assertTrue(plain.contains("shared notes"))
        assertFalse(plain.contains("https://"))
        assertFalse(plain.contains("/notes"))
        assertTrue(plain.contains("example.org"))
        assertFalse(plain.contains("plan?day"))
        assertFalse(plain.contains("trains"))
    }

    @Test
    fun tableRowsAreReadWithCommas() {
        val plain = SpokenText.plain("| Day | Who |\n| --- | --- |\n| Mon | Ben |\n| Wed | Ada |", "Code block")
        assertEquals("Day, Who. Mon, Ben. Wed, Ada.", plain)
    }

    @Test
    fun codeBlocksBecomeTheShortLabelAndImagesNothing() {
        val markdown = "Before\n\n```kotlin\nval secret = \"code text\"\n```\n\n![Ben](/api/artifacts/11111111-1111-4111-8111-111111111111)\n\nAfter"
        val english = SpokenText.plain(markdown, "Code block")
        assertTrue(english.contains("Code block."))
        assertFalse(english.contains("secret"))
        assertFalse(english.contains("Ben"))
        assertFalse(english.contains("Before Ben"))
        val german = SpokenText.plain("```\ncode text\n```", "Codeblock")
        assertEquals("Codeblock.", german)
        assertEquals("Before After.", SpokenText.plain("![Alt text](https://example.org/a.png)\n\nBefore After", "Code block"))
    }

    @Test
    fun emojisAreLeftOutAndHtmlIsGone() {
        val plain = SpokenText.plain("Hello 👍🏽 **Ada** ❤️!\n\n<p>Ben &amp; you</p>", "Code block")
        assertFalse(plain.contains("👍"))
        assertFalse(plain.contains("❤"))
        assertFalse(plain.contains("<p>"))
        assertFalse(plain.contains("</p>"))
        assertTrue(plain.startsWith("Hello Ada!"))
        assertTrue(plain.contains("Ben & you"))
    }

    @Test
    fun onlyAnswersWithReadableTextAreOffered() {
        val answer = message("""{"id":"m1","role":"assistant","text":"## Plan\n\nSend it to Ben."}""")
        assertEquals("Plan. Send it to Ben.", SpokenText.of(answer, "Code block"))
        assertNull(SpokenText.of(message("""{"id":"m2","role":"user","text":"Hello Ben"}"""), "Code block"))
        assertNull(
            SpokenText.of(
                message("""{"id":"m3","role":"assistant","text":"I wrote it.","approval":{"id":"a1","state":"pending","title":"Send"}}"""),
                "Code block",
            ),
        )
        assertNull(SpokenText.of(message("""{"id":"m4","role":"assistant","text":"123456"}"""), "Code block"))
        assertNull(SpokenText.of(message("""{"id":"m5","role":"assistant","text":"**1234**"}"""), "Code block"))
        assertNull(
            SpokenText.of(
                message("""{"id":"m6","role":"assistant","text":"![Ben](/api/artifacts/11111111-1111-4111-8111-111111111111)"}"""),
                "Code block",
            ),
        )
    }

    @Test
    fun longTextIsSplitAtSentenceEndsBelowTheLimit() {
        val text = "One two three. Four five six. Seven eight nine."
        val parts = SpokenText.parts(text, 20)
        assertEquals(listOf("One two three.", "Four five six.", "Seven eight nine."), parts)
        assertTrue(parts.all { it.length < 20 })
        assertEquals(text, parts.joinToString(" "))
    }

    @Test
    fun aSplitNeverBreaksASurrogatePair() {
        val text = "aaaaa😀bbbbbbbb🎵cccccc"
        for (limit in 5..30) {
            val parts = SpokenText.parts(text, limit)
            assertTrue(parts.isNotEmpty())
            for (part in parts) {
                assertFalse("starts with a low surrogate: $part", part.first().isLowSurrogate())
                assertFalse("ends with a high surrogate: $part", part.last().isHighSurrogate())
            }
            assertEquals(text, parts.joinToString(""))
        }
    }

    @Test
    fun aTagEndsAfterItsQuotesAndNotInsideThem() {
        assertFalse(SpokenText.plain("<img alt=\"hidden > Ben's private place\">", "Code").contains("private place"))
        assertFalse(SpokenText.plain("Look <a title='x > secret'>here</a>.", "Code").contains("secret"))
        assertEquals("It's 3 <y and Ben's.", SpokenText.plain("It's 3 <y and Ben's.", "Code"))
        // Many opened tags without an end must not take long.
        val many = "<a b='".repeat(4_000)
        val started = System.nanoTime()
        SpokenText.plain(many, "Code")
        assertTrue("it took too long", System.nanoTime() - started < 3_000_000_000L)
    }

    @Test
    fun everyPieceOnTheScreenLeadsToItsWords() {
        val text = "# Plan\n\nFirst one. Then **another** one.\n\n- Milk\n- Milk\n\n| Day | Who |\n|---|---|\n| Mon | Ben |\n\n```\nx = 1\n```\n\nThe end 🎉 is here. Bye."
        val document = parseMarkdown(text)
        val spoken = SpokenText.plain(text, "Code")
        val places = SpokenText.places(document, "Code", spoken)
        fun words(piece: Any) = places.of(piece)?.let { spoken.substring(it) }
        val blocks = document.blocks
        val first = (blocks[1] as MarkdownBlock.Paragraph).spans
        assertEquals("First one. Then another one.", words(first))
        assertEquals(spoken.indexOf("Then"), places.at(first, "First one. Then ano"))
        assertEquals(spoken.indexOf("First"), places.at(first, "Fir"))
        val list = blocks.filterIsInstance<MarkdownBlock.BulletList>().single().items
        assertEquals("the second of two equal lines", spoken.lastIndexOf("Milk"), places.of(list[1].spans)?.first)
        val table = blocks.filterIsInstance<MarkdownBlock.Table>().single()
        assertEquals("Ben", words(table.rows.single()[1]))
        assertEquals("Code", words(blocks.filterIsInstance<MarkdownBlock.CodeBlock>().single()))
        val last = (blocks.last() as MarkdownBlock.Paragraph).spans
        assertEquals(spoken.indexOf("Bye"), places.at(last, "The end 🎉 is here. By"))
    }

    @Test
    fun partsKnowWhereTheyStand() {
        val text = (1..60).joinToString(" ") { "Sentence $it is short." }
        for (part in SpokenText.placed(text, SpokenText.partsShortFirst(text, 250, 500))) {
            assertEquals(part.text, text.substring(part.start, part.start + part.text.length))
        }
        assertEquals(text.indexOf("Sentence 7 "), SpokenText.sentenceStart(text, text.indexOf("7 is short") + 3))
        assertEquals(0, SpokenText.sentenceStart(text, 2))
    }

    @Test
    fun longAddressesAndHiddenCharactersDoNotShiftTheTap() {
        val text = "See https://example.org/a/very/long/path/that/goes/on/and/on/forever and\u200B\u200B\u200B wait. Second one. Third one. Fourth one."
        val document = parseMarkdown(text)
        val spoken = SpokenText.plain(text, "Code")
        val spans = (document.blocks.single() as MarkdownBlock.Paragraph).spans
        val shown = spans.joinToString("") { ClipboardText.mark(it.text, keepEmoji = true) }
        val places = SpokenText.places(document, "Code", spoken)
        for (word in listOf("Second", "Third", "Fourth")) assertEquals(spoken.indexOf(word), places.at(spans, shown.indexOf(word) + 2))
        assertEquals("the first letter counts too", spoken.indexOf("Third"), places.at(spans, shown.indexOf("Third")))
        assertEquals(0, places.at(spans, 30))
    }
}
