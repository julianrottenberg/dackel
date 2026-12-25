package nod.client.logic

import java.util.IdentityHashMap
import nod.client.markdown.MarkdownBlock
import nod.client.markdown.MarkdownDocument
import nod.client.markdown.MarkdownSpan
import nod.client.markdown.parseMarkdown
import nod.client.model.ChatMessage

/** One part of a text that is read, and where it begins in the whole. */
data class PlacedPart(val start: Int, val text: String)

/** Leads from the words on the screen to the words that are read. */
class SpokenPlaces(private val spoken: String, private val found: Map<Any, IntRange>) {
    /** [piece] is the very object the screen draws. */
    fun of(piece: Any): IntRange? = found[piece]

    /** The beginning of the sentence somebody pointed at, with [before] as the text of [piece] in front of it. */
    fun at(piece: Any, before: String): Int? = at(piece, SpokenText.spokenLength(before))

    /** The same for [spans] on the screen, up to the character [shown] of them. */
    fun at(spans: List<MarkdownSpan>, shown: Int): Int? = at(spans as Any, SpokenText.spokenLength(spans, shown))

    private fun at(piece: Any, length: Int): Int? {
        val range = found[piece] ?: return null
        // The gap in front of a word belongs to the word somebody pointed at.
        val gap = if (spoken.getOrNull(range.first + length) == ' ') 1 else 0
        val place = (range.first + length + gap).coerceAtMost(range.last)
        return maxOf(range.first, SpokenText.sentenceStart(spoken, place))
    }
}

/** Turns a message's Markdown into plain sentences the phone's speech engine can read. Pure. */
object SpokenText {
    private val inlineImage = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val htmlComment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
// A tag ends after its quotes. The limits keep many opened tags without an end from taking long.
    private val htmlTag = Regex("</?[A-Za-z](?:\"[^\"]{0,4000}+\"|'[^']{0,4000}+'|[^'\">]{1,4000}+){0,200}+>")
    private val markChars = Regex("[*#`]")
    private val spaces = Regex("\\s+")
    private val spaceBeforePunctuation = Regex("\\s+([.,!?;:])")
    private val address = Regex("^(https?://|www\\.)", RegexOption.IGNORE_CASE)
    private val sentenceMarks = ".!?…"
    private val pauseMarks = ".!?…:;,"
    private val sentenceEnd = Regex("[.!?…]+[\"')\\]}»”]*\\s+")
    private val closers = "\"')]}»“”"

    /** The text to read for [message], or null when the message is not read aloud. */
    fun of(message: ChatMessage, codeLabel: String): String? {
        if (!message.isAssistant) return null
        if (message.approval != null) return null
        if (QuickReplyLogic.looksLikeCode(message.shownText)) return null
        val text = plain(message.shownText, codeLabel)
        // Once more without the marks around it and the full stop from here: a code can be bold.
        if (text.isBlank() || QuickReplyLogic.looksLikeCode(text.removeSuffix("."))) return null
        return text
    }

    /** Plain sentences for [markdown]; [codeLabel] stands in for a code block. */
    fun plain(markdown: String, codeLabel: String): String {
        if (markdown.isBlank()) return ""
        val document = parseMarkdown(inlineImage.replace(markdown, " "))
        val out = mutableListOf<String>()
        for (block in document.blocks) {
            when (block) {
                is MarkdownBlock.Paragraph -> add(out, spans(block.spans))
                is MarkdownBlock.Heading -> add(out, spans(block.spans))
                is MarkdownBlock.BulletList -> for (item in block.items) add(out, spans(item.spans))
                is MarkdownBlock.NumberedList -> for (item in block.items) add(out, spans(item.spans))
                is MarkdownBlock.Quote -> add(out, spans(block.spans))
                is MarkdownBlock.CodeBlock -> add(out, codeLabel)
                is MarkdownBlock.PlainText -> add(out, block.text)
                is MarkdownBlock.Table -> {
                    for (row in listOf(block.header) + block.rows) {
                        val cells = row.map { spans(it) }.filter { it.isNotBlank() }
                        if (cells.isNotEmpty()) add(out, cells.joinToString(", "))
                    }
                }
                is MarkdownBlock.Image -> Unit
                MarkdownBlock.Rule -> Unit
            }
        }
        return out.joinToString(" ").replace(spaces, " ").trim()
    }

    /**
     * Splits [text] into parts that each stay below [maxLength], at sentence ends where possible,
     * and never between the two halves of a surrogate pair.
     */
    fun parts(text: String, maxLength: Int): List<String> {
        val limit = maxLength - 1
        if (text.isBlank() || limit < 1) return emptyList()
        if (text.length <= limit) return listOf(text.trim())
        val result = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            val piece = current.toString().trim()
            if (piece.isNotEmpty()) result += piece
            current.setLength(0)
        }
        for (sentence in sentences(text)) {
            val piece = sentence.trim()
            if (piece.isEmpty()) continue
            if (piece.length > limit) {
                flush()
                splitLong(piece, limit, result)
            } else if (current.isEmpty()) {
                current.append(piece)
            } else if (current.length + 1 + piece.length <= limit) {
                current.append(' ').append(piece)
            } else {
                flush()
                current.append(piece)
            }
        }
        flush()
        return result
    }

    /** Like [parts], with a first part of at most [first] characters, so it is ready to be heard soon. */
    fun partsShortFirst(text: String, first: Int, maxLength: Int): List<String> {
        val small = parts(text, minOf(first, maxLength))
        if (small.size < 2) return small
        return listOf(small.first()) + parts(small.drop(1).joinToString(" "), maxLength)
    }

    /** Each part with the place in [text] where it begins. The parts must come from [text], in its order. */
    fun placed(text: String, parts: List<String>, from: Int = 0): List<PlacedPart> {
        var next = from
        return parts.map { part ->
            val start = text.indexOf(part, next).takeIf { it >= 0 } ?: next.coerceAtMost(text.length)
            next = (start + part.length).coerceAtMost(text.length)
            PlacedPart(start, part)
        }
    }

    /** Where the sentence that holds [place] begins. */
    fun sentenceStart(text: String, place: Int): Int {
        if (text.isEmpty()) return 0
        val at = place.coerceIn(0, text.length - 1)
        return sentenceEnd.findAll(text).map { it.range.last + 1 }.takeWhile { it <= at }.lastOrNull() ?: 0
    }

    /** Where the word that holds [place] begins. */
    fun wordStart(text: String, place: Int): Int {
        if (text.isEmpty()) return 0
        val at = place.coerceIn(0, text.length - 1)
        return text.lastIndexOf(' ', at) + 1
    }

    /**
     * Which stretch of [spoken] belongs to which piece of the [document] on the screen: a block, the spans
     * of a list item or of a table cell. A piece that is read differently from how it stands there is missing.
     */
    fun places(document: MarkdownDocument, codeLabel: String, spoken: String): SpokenPlaces {
        val found = IdentityHashMap<Any, IntRange>()
        var next = 0
        var misses = 0
        fun find(key: Any, text: String, from: Int = next): Int? {
            // Each miss looks through all of the text, and a strange answer may have thousands.
            if (text.isBlank() || misses >= MOST_MISSES) return null
            val start = spoken.indexOf(text, from)
            if (start < 0) {
                misses++
                return null
            }
            found[key] = start until start + text.length
            return start + text.length
        }
        fun take(key: Any, text: String) {
            next = find(key, clean(text)) ?: next
        }
        for (block in document.blocks) {
            when (block) {
                is MarkdownBlock.Paragraph -> take(block.spans, spans(block.spans))
                is MarkdownBlock.Heading -> take(block.spans, spans(block.spans))
                is MarkdownBlock.BulletList -> for (item in block.items) take(item.spans, spans(item.spans))
                is MarkdownBlock.NumberedList -> for (item in block.items) take(item.spans, spans(item.spans))
                is MarkdownBlock.Quote -> take(block.spans, spans(block.spans))
                is MarkdownBlock.CodeBlock -> take(block, codeLabel)
                is MarkdownBlock.PlainText -> take(block, block.text)
                is MarkdownBlock.Table -> for (row in listOf(block.header) + block.rows) for (cell in row) take(cell, spans(cell))
                is MarkdownBlock.Image -> Unit
                MarkdownBlock.Rule -> Unit
            }
        }
        return SpokenPlaces(spoken, found)
    }

    /** How long [shown], the beginning of a text on the screen, is when it is read. */
    internal fun spokenLength(shown: String): Int = clean(shown).length

    /** A link may be read shorter than it stands there, and hidden characters stand there longer than they are. */
    internal fun spokenLength(spans: List<MarkdownSpan>, shown: Int): Int {
        var left = shown
        val before = mutableListOf<MarkdownSpan>()
        for (span in spans) {
            val length = ClipboardText.mark(span.text, keepEmoji = true).length
            if (left < length) {
                if (span.linkTarget == null) before += span.copy(text = span.text.take(rawLength(span.text, length, left)))
                break
            }
            before += span
            left -= length
        }
        return spans(before).length
    }

    /** What stands before the letter [shown] on the screen, where hidden characters take more room. */
    internal fun unmarked(text: String, shown: Int): String =
        text.take(rawLength(text, ClipboardText.mark(text, keepEmoji = true).length, shown))

    private fun rawLength(text: String, shownLength: Int, shown: Int): Int {
        if (shownLength == text.length) return shown
        var low = 0
        var high = text.length
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (ClipboardText.mark(text.take(middle), keepEmoji = true).length <= shown) low = middle else high = middle - 1
        }
        return low
    }

    private const val MOST_MISSES = 50

    /** Every block ends with a pause, or the engine runs one into the next. */
    private fun add(out: MutableList<String>, text: String) {
        val piece = clean(text)
        if (piece.isEmpty()) return
        val end = piece.trimEnd { it in closers }.lastOrNull()
        out += if (end != null && end in pauseMarks) piece else "$piece."
    }

    private fun spans(spans: List<MarkdownSpan>): String =
        clean(
            spans.joinToString("") { span ->
                val target = span.linkTarget
                if (target == null) span.text else linkWord(span.text, target)
            },
        )

    private fun linkWord(label: String, target: String): String {
        val text = label.trim()
        if (text.isEmpty()) return host(target)
        if (address.containsMatchIn(text) || text == target || "://" in text) return host(text)
        return text
    }

    private fun host(raw: String): String {
        val withScheme = if (raw.startsWith("www.", ignoreCase = true)) "https://$raw" else raw
        val uri = runCatching { java.net.URI(withScheme) }.getOrNull()
        val host = uri?.host
        if (!host.isNullOrBlank()) return host
        return raw.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    }

    private fun clean(raw: String): String {
        var text = htmlComment.replace(raw, " ")
        text = htmlTag.replace(text, " ")
        text = decodeEntities(text)
        text = withoutEmoji(text)
        text = text.replace('\u00A0', ' ')
        text = markChars.replace(text, "")
        text = spaces.replace(text, " ").trim()
        return spaceBeforePunctuation.replace(text, "$1")
    }

    private fun decodeEntities(text: String): String = text
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")

    private fun withoutEmoji(text: String): String {
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val code = text.codePointAt(index)
            val width = Character.charCount(code)
            if (isEmoji(code)) out.append(' ') else out.appendCodePoint(code)
            index += width
        }
        return out.toString()
    }

    private fun isEmoji(code: Int): Boolean = when (code) {
        in 0x1F000..0x1FAFF -> true
        in 0x2600..0x27BF -> true
        in 0x2B00..0x2BFF -> true
        in 0x2300..0x23FF -> true
        in 0x25AA..0x25FE -> true
        0x200D, 0x20E3, 0xFE0E, 0xFE0F -> true
        in 0xE0020..0xE007F -> true
        0x00A9, 0x00AE, 0x203C, 0x2049, 0x2122, 0x2139 -> true
        else -> false
    }

    private fun sentences(text: String): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char == '\n' || char == '\r') {
                addSentence(out, text.substring(start, index))
                start = index + 1
                index++
                continue
            }
            if (char in sentenceMarks) {
                var end = index + 1
                while (end < text.length && text[end] in sentenceMarks) end++
                while (end < text.length && text[end] in "\"')]}»") end++
                if (end >= text.length || text[end].isWhitespace()) {
                    addSentence(out, text.substring(start, end))
                    start = end
                    index = end
                    continue
                }
            }
            index++
        }
        if (start < text.length) addSentence(out, text.substring(start))
        return out
    }

    private fun addSentence(out: MutableList<String>, raw: String) {
        val piece = raw.trim()
        if (piece.isNotEmpty()) out += piece
    }

    private fun splitLong(text: String, limit: Int, result: MutableList<String>) {
        var start = 0
        while (start < text.length) {
            if (text.length - start <= limit) {
                val piece = text.substring(start).trim()
                if (piece.isNotEmpty()) result += piece
                break
            }
            var cut = start + limit
            var space = -1
            var probe = cut - 1
            while (probe > start) {
                if (text[probe].isWhitespace()) {
                    space = probe
                    break
                }
                probe--
            }
            if (space > start && space - start > limit / 2) {
                cut = space
            } else {
                if (cut < text.length && text[cut - 1].isHighSurrogate() && text[cut].isLowSurrogate()) cut--
                if (cut <= start) cut = minOf(text.length, start + Character.charCount(text.codePointAt(start)))
            }
            val piece = text.substring(start, cut).trim()
            if (piece.isNotEmpty()) result += piece
            start = cut
            while (start < text.length && text[start].isWhitespace()) start++
        }
    }
}
