package nod.client

import nod.client.markdown.MarkdownBlock
import nod.client.markdown.MarkdownDocument
import nod.client.markdown.MarkdownSpan
import nod.client.markdown.MAX_RENDERED_CHARS
import nod.client.markdown.parseMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {
    private fun documentText(document: MarkdownDocument): String =
        document.blocks.joinToString("\n") { block ->
            when (block) {
                is MarkdownBlock.Paragraph -> block.spans.joinToString("") { it.text }
                is MarkdownBlock.Heading -> block.spans.joinToString("") { it.text }
                is MarkdownBlock.Quote -> block.spans.joinToString("") { it.text }
                is MarkdownBlock.BulletList -> block.items.joinToString("\n") { it.spans.joinToString("") { s -> s.text } }
                is MarkdownBlock.NumberedList -> block.items.joinToString("\n") { it.spans.joinToString("") { s -> s.text } }
                is MarkdownBlock.CodeBlock -> block.code
                is MarkdownBlock.PlainText -> block.text
                is MarkdownBlock.Image -> block.alt
                is MarkdownBlock.Table -> (listOf(block.header) + block.rows)
                    .joinToString("\n") { row -> row.joinToString(" | ") { cell -> cell.joinToString("") { it.text } } }
                MarkdownBlock.Rule -> "rule"
            }
        }

    private fun spansText(spans: List<MarkdownSpan>): String = spans.joinToString("") { it.text }

    /** Marks without a partner used to double the work with every one of them. */
    @Test(timeout = 20_000)
    fun marksWithoutAPartnerStayFastAndReadable() {
        val line = "def run(_self, *args, **kwargs) "
        val text = line.repeat(400).trim()
        assertEquals(text.filterNot { it in "*_" }, documentText(parseMarkdown(text)).filterNot { it in "*_" })
        for (mix in listOf("*a **b ~~c _d ", "~~**_*x ", "[[[a](", "![", "`**", "[a](b) *x **y [c](d) ")) {
            val began = System.nanoTime()
            parseMarkdown(mix.repeat(3_000))
            val millis = (System.nanoTime() - began) / 1_000_000
            assertTrue("$mix took $millis ms", millis < 1_500)
        }
    }

    @Test
    fun emptyStringHasNoBlocks() {
        assertTrue(parseMarkdown("").blocks.isEmpty())
    }

    @Test
    fun paragraphsKeepLineBreaksAndSplitOnBlankLines() {
        val document = parseMarkdown("line one\nline two\n\nsecond paragraph")
        assertEquals(2, document.blocks.size)
        val first = document.blocks[0] as MarkdownBlock.Paragraph
        assertEquals("line one\nline two", spansText(first.spans))
        val second = document.blocks[1] as MarkdownBlock.Paragraph
        assertEquals("second paragraph", spansText(second.spans))
    }

    @Test
    fun boldAndItalicRenderWithTheirStyles() {
        val bold = parseMarkdown("**bold**").blocks.single() as MarkdownBlock.Paragraph
        assertEquals(listOf(MarkdownSpan("bold", bold = true)), bold.spans)

        val star = parseMarkdown("*italic*").blocks.single() as MarkdownBlock.Paragraph
        assertEquals(listOf(MarkdownSpan("italic", italic = true)), star.spans)

        val underscore = parseMarkdown("_italic_").blocks.single() as MarkdownBlock.Paragraph
        assertEquals(listOf(MarkdownSpan("italic", italic = true)), underscore.spans)
    }

    @Test
    fun inlineCodeRendersAsCode() {
        val paragraph = parseMarkdown("use `println(1)` now").blocks.single() as MarkdownBlock.Paragraph
        assertEquals("use println(1) now", spansText(paragraph.spans))
        val code = paragraph.spans.single { it.code }
        assertEquals("println(1)", code.text)
    }

    @Test
    fun fencedCodeBlockKeepsMonospaceContent() {
        val document = parseMarkdown("before\n\n```kotlin\nval x = 1\nprintln(x)\n```\n\nafter")
        assertEquals(3, document.blocks.size)
        val code = document.blocks[1] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("val x = 1\nprintln(x)", code.code)
        assertTrue(parseMarkdown("```\nval x = 1\n```").blocks.single() is MarkdownBlock.CodeBlock)
    }

    @Test
    fun headingsHaveLevels() {
        val document = parseMarkdown("# One\n## Two\n### Three\n#### Four")
        val blocks = document.blocks
        assertEquals(4, blocks.size)
        assertEquals(1, (blocks[0] as MarkdownBlock.Heading).level)
        assertEquals("One", spansText((blocks[0] as MarkdownBlock.Heading).spans))
        assertEquals(2, (blocks[1] as MarkdownBlock.Heading).level)
        assertEquals(3, (blocks[2] as MarkdownBlock.Heading).level)
        assertEquals("Four", spansText((blocks[3] as MarkdownBlock.Heading).spans))
    }

    @Test
    fun bulletListsAcceptDashAndStar() {
        val document = parseMarkdown("- first\n* second\n- third")
        val list = document.blocks.single() as MarkdownBlock.BulletList
        assertEquals(listOf("-", "*", "-"), list.items.map { it.marker })
        assertEquals(listOf("first", "second", "third"), list.items.map { spansText(it.spans) })
    }

    @Test
    fun numberedListsKeepTheirMarkers() {
        val document = parseMarkdown("1. one\n2. two")
        val list = document.blocks.single() as MarkdownBlock.NumberedList
        assertEquals(listOf("1.", "2."), list.items.map { it.marker })
        assertEquals(listOf("one", "two"), list.items.map { spansText(it.spans) })
    }

    @Test
    fun blockQuotesKeepTheirLines() {
        val document = parseMarkdown("> first line\n> second line")
        val quote = document.blocks.single() as MarkdownBlock.Quote
        assertEquals("first line\nsecond line", spansText(quote.spans))
    }

    @Test
    fun linksShowOnlyUnderlinedText() {
        val document = parseMarkdown("see [shared notes](https://example.org/notes) now")
        val text = documentText(document)
        assertEquals("see shared notes now", text)
        assertFalse(text.contains("example.org"))
        assertFalse(text.contains("https://"))
        val paragraph = document.blocks.single() as MarkdownBlock.Paragraph
        val link = paragraph.spans.single { it.underline }
        assertEquals("shared notes", link.text)
        assertEquals("https://example.org/notes", link.linkTarget)
        assertFalse(link.bold)
        assertFalse(link.italic)
    }

    @Test
    fun onlyHttpAndHttpsTargetsBecomeLinks() {
        for (url in listOf("http://example.org/a", "https://example.org/b", "HTTPS://example.org/c")) {
            val paragraph = parseMarkdown("Ben [opens]($url) now").blocks.single() as MarkdownBlock.Paragraph
            assertEquals("Ben opens now", spansText(paragraph.spans))
            val link = paragraph.spans.single { it.text == "opens" }
            assertEquals(url, link.linkTarget)
            assertTrue(link.underline)
        }
        val blocked = listOf(
            "javascript:alert(1)",
            "intent://example.org/#Intent;scheme=https;end",
            "content://example.org/item",
            "file:///data/local/tmp/x",
            "custom-app://example.org/a",
            "example.org/a",
        )
        for (url in blocked) {
            val paragraph = parseMarkdown("Ben [opens]($url) now").blocks.single() as MarkdownBlock.Paragraph
            assertEquals(url, "Ben opens now", spansText(paragraph.spans))
            assertTrue(url, paragraph.spans.none { it.linkTarget != null || it.underline })
        }
    }

    @Test
    fun linkTargetsWithControlCharactersOrWhitespaceAreRejected() {
        val targets = listOf(
            "https://example.org/a b",
            "https://example.org/a\tb",
            "https://example.org/a\u0000b",
            "https://example.org/a\u0007b",
            "https://example.org/a\u007fb",
            "https://example.org/a\u00a0b",
            " https://example.org/a",
            "https://example.org/a ",
        )
        for (target in targets) {
            val paragraph = parseMarkdown("Ben [opens]($target) now").blocks.single() as MarkdownBlock.Paragraph
            assertEquals(target, "Ben opens now", spansText(paragraph.spans))
            assertTrue(target, paragraph.spans.none { it.linkTarget != null || it.underline })
        }
    }

    @Test
    fun nestedBracketsInLinkTextAreKept() {
        val paragraph = parseMarkdown("read [the [draft] policy](https://example.org/policy) now")
            .blocks.single() as MarkdownBlock.Paragraph
        assertEquals("read the [draft] policy now", spansText(paragraph.spans))
        val linked = paragraph.spans.filter { it.linkTarget != null }
        assertTrue(linked.isNotEmpty())
        assertEquals("the [draft] policy", linked.joinToString("") { it.text })
        assertTrue(linked.all { it.linkTarget == "https://example.org/policy" && it.underline })
    }

    @Test
    fun unclosedBracketStaysLiteral() {
        val noLink = parseMarkdown("[Ben [Ada").blocks.single() as MarkdownBlock.Paragraph
        assertEquals("[Ben [Ada", spansText(noLink.spans))
        assertTrue(noLink.spans.none { it.linkTarget != null || it.underline })

        val withUrl = parseMarkdown("[Ben](https://example.org/x").blocks.single() as MarkdownBlock.Paragraph
        assertEquals("[Ben](https://example.org/x", spansText(withUrl.spans))
        assertTrue(withUrl.spans.none { it.text == "Ben" && it.linkTarget != null })
        val bare = withUrl.spans.single { it.text == "https://example.org/x" }
        assertEquals("https://example.org/x", bare.linkTarget)
    }

    @Test
    fun bareHttpAndWwwUrlsLinkLikeTheWebClient() {
        val paragraph = parseMarkdown("see https://example.org/path, or www.example.org/page.")
            .blocks.single() as MarkdownBlock.Paragraph
        assertEquals("see https://example.org/path, or www.example.org/page.", spansText(paragraph.spans))
        val http = paragraph.spans.single { it.text == "https://example.org/path" }
        assertEquals("https://example.org/path", http.linkTarget)
        assertTrue(http.underline)
        val www = paragraph.spans.single { it.text == "www.example.org/page" }
        assertEquals("https://www.example.org/page", www.linkTarget)
        assertTrue(www.underline)
        assertFalse(paragraph.spans.any { it.linkTarget != null && it.text.contains(",") })
    }

    @Test
    fun nestedMarkersCombineStyles() {
        val boldWithItalic = parseMarkdown("**bold *italic* bold**").blocks.single() as MarkdownBlock.Paragraph
        assertEquals("bold italic bold", spansText(boldWithItalic.spans))
        val italic = boldWithItalic.spans.single { it.italic }
        assertEquals("italic", italic.text)
        assertTrue(italic.bold)
        assertTrue(boldWithItalic.spans.first().bold)

        val italicWithBold = parseMarkdown("*italic **bold** italic*").blocks.single() as MarkdownBlock.Paragraph
        assertEquals("italic bold italic", spansText(italicWithBold.spans))
        val bold = italicWithBold.spans.single { it.bold }
        assertEquals("bold", bold.text)
        assertTrue(bold.italic)

        val tricky = parseMarkdown("**bold and *italic***").blocks.single() as MarkdownBlock.Paragraph
        assertEquals("bold and italic", spansText(tricky.spans))
        assertTrue(tricky.spans.last().bold)
        assertTrue(tricky.spans.last().italic)
    }

    @Test
    fun unclosedMarkersRemainLiteralText() {
        val cases = listOf(
            "**bold" to "**bold",
            "*italic" to "*italic",
            "_italic" to "_italic",
            "`code" to "`code",
            "[text](example.org/x" to "[text](example.org/x",
        )
        for ((input, expected) in cases) {
            val document = parseMarkdown(input)
            assertEquals(input, expected, documentText(document))
            val paragraph = document.blocks.single() as MarkdownBlock.Paragraph
            assertTrue(input, paragraph.spans.all { !it.bold && !it.italic && !it.code && !it.underline })
        }
    }

    @Test
    fun unclosedCodeFenceIsLiteralTextNotCode() {
        val input = "```kotlin\nval x = 1\n**not bold**"
        val document = parseMarkdown(input)
        val block = document.blocks.single()
        assertTrue(block is MarkdownBlock.PlainText)
        assertEquals(input, (block as MarkdownBlock.PlainText).text)
    }

    @Test
    fun rawHtmlIsPlainTextAndForeignPicturesAreOnlyLinks() {
        val html = "<b>bold</b> <script>alert(1)</script>"
        val htmlDocument = parseMarkdown(html)
        assertEquals(html, documentText(htmlDocument))
        val htmlParagraph = htmlDocument.blocks.single() as MarkdownBlock.Paragraph
        assertTrue(htmlParagraph.spans.all { !it.bold && !it.italic && !it.code && !it.underline })

        val image = "![alt text](https://example.org/image.png)"
        val imageDocument = parseMarkdown(image)
        // The app loads pictures from Nod only. One from anywhere else is a link the owner can open.
        val imageParagraph = imageDocument.blocks.single() as MarkdownBlock.Paragraph
        val link = imageParagraph.spans.single()
        assertEquals("alt text", link.text)
        assertEquals("https://example.org/image.png", link.linkTarget)
    }

    @Test
    fun htmlLookingMarkdownIsNotInterpreted() {
        val input = "<a href=\"https://example.org\">plain link</a>"
        val document = parseMarkdown(input)
        assertEquals(input, documentText(document))
        val paragraph = document.blocks.single() as MarkdownBlock.Paragraph
        assertTrue(paragraph.spans.none { it.bold || it.italic || it.underline || it.code })
        val boldTag = parseMarkdown("<b>plain link</b>")
        assertEquals("<b>plain link</b>", documentText(boldTag))
        assertTrue((boldTag.blocks.single() as MarkdownBlock.Paragraph).spans.none { it.bold })
    }

    @Test
    fun veryLongLineIsHandledAndTextBeyondCapIsPlain() {
        val long = "a".repeat(100_000)
        val document = parseMarkdown(long)
        assertEquals(2, document.blocks.size)
        assertTrue(document.blocks[0] is MarkdownBlock.Paragraph)
        assertEquals(MAX_RENDERED_CHARS, spansText((document.blocks[0] as MarkdownBlock.Paragraph).spans).length)
        val tail = document.blocks[1] as MarkdownBlock.PlainText
        assertEquals(100_000 - MAX_RENDERED_CHARS, tail.text.length)

        val head = "**x** " + "a".repeat(MAX_RENDERED_CHARS - 6)
        val capped = parseMarkdown(head + "**after**")
        assertEquals(2, capped.blocks.size)
        val first = capped.blocks[0] as MarkdownBlock.Paragraph
        assertTrue(first.spans.any { it.bold && it.text == "x" })
        val overflow = capped.blocks[1] as MarkdownBlock.PlainText
        assertEquals("**after**", overflow.text)
    }

    @Test
    fun messageUsingEveryElementParsesAsOneDocument() {
        val input = """
            # One
            ## Two
            ### Three

            **bold** *italic* _italic_ `code`

            - dash
            * star

            1. first
            2. second

            > quote

            ```sh
            echo hello
            ```

            [text](https://example.org/x) <b>html</b> ![img](https://example.org/i.png)
        """.trimIndent()
        val document = parseMarkdown(input)
        val types = document.blocks.map { it::class }
        assertTrue(MarkdownBlock.Heading::class in types)
        assertTrue(MarkdownBlock.Paragraph::class in types)
        assertTrue(MarkdownBlock.BulletList::class in types)
        assertTrue(MarkdownBlock.NumberedList::class in types)
        assertTrue(MarkdownBlock.Quote::class in types)
        assertTrue(MarkdownBlock.CodeBlock::class in types)
        val text = documentText(document)
        assertFalse(text.contains("https://example.org/x"))
        assertTrue(text.contains("<b>html</b>"))
        assertTrue(text.contains("img"))
        assertFalse(text.contains("https://example.org/i.png"))
    }

    @Test
    fun picturesOfNodBecomePictures() {
        val id = "0a1b2c3d-1111-4222-8333-444455556666"
        val picture = parseMarkdown("![The garden](/api/artifacts/$id)").blocks.single()
        assertEquals(MarkdownBlock.Image(id, "The garden"), picture)
    }

    @Test
    fun tablesKeepTheirCells() {
        val table = parseMarkdown("| Day | Who |\n|---|:-:|\n| Mon | **Ben** |\n| Wed | a \\| b |").blocks.single() as MarkdownBlock.Table
        assertEquals(listOf("Day", "Who"), table.header.map(::spansText))
        assertEquals(listOf(listOf("Mon", "Ben"), listOf("Wed", "a | b")), table.rows.map { row -> row.map(::spansText) })
        assertTrue(table.rows[0][1].single().bold)
    }

    @Test
    fun rulesAndTaskListsAreRead() {
        val blocks = parseMarkdown("before\n\n---\n\n- [ ] open\n- [x] closed").blocks
        assertEquals(MarkdownBlock.Rule, blocks[1])
        val list = blocks[2] as MarkdownBlock.BulletList
        assertEquals(listOf(false, true), list.items.map { it.checked })
        assertEquals(listOf("open", "closed"), list.items.map { spansText(it.spans) })
    }
}
