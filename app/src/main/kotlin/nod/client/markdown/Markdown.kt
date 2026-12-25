package nod.client.markdown

import java.net.URI
import nod.client.logic.ContactLogic
import nod.client.logic.OwnPages

/**
 * The Markdown the chat renders.
 *
 * This is a pure Kotlin parser with no Android or third-party dependencies. It keeps only http,
 * https, mailto and tel targets, never interprets HTML and treats unclosed or malformed markers as
 * literal text. Input beyond [MAX_RENDERED_CHARS] is kept as plain text.
 */
const val MAX_RENDERED_CHARS = 20_000

/** One piece of text longer than this would hold the screen still while it is measured. */
const val MAX_PLAIN_CHARS = 100_000

private const val MAX_INLINE_DEPTH = 32

data class MarkdownSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val underline: Boolean = false,
    /** An http or https URL, a mail address or phone number as a link, or the path of a file or a page in Nod (see [artifactTarget] and [OwnPages]). */
    val linkTarget: String? = null,
    val strike: Boolean = false,
)

private val ARTIFACT_PATH = Regex(
    "^/api/artifacts/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$",
    RegexOption.IGNORE_CASE,
)

/** The id of the Nod file a link points to, or null for any other target. */
fun artifactTarget(target: String): String? = ARTIFACT_PATH.matchEntire(target)?.groupValues?.get(1)

private fun linkTargetOf(raw: String): String? =
    safeLinkTarget(raw) ?: raw.takeIf { artifactTarget(it) != null || OwnPages.at(it) != null || ContactLogic.isContact(it) }

private const val LONGEST_LINK = 2_048

/** The address of a sign-in carries what an app may do. Some are longer than any link in a text. */
const val LONGEST_SIGN_IN = 8_192

/** Returns the target unchanged only when it is an absolute http or https URL. */
fun safeLinkTarget(raw: String, longest: Int = LONGEST_LINK): String? {
    if (raw.isEmpty() || raw.length > longest) return null
    for (ch in raw) {
        if (ch.isWhitespace() || Character.isWhitespace(ch) || Character.isSpaceChar(ch)) return null
        if (Character.isISOControl(ch) || ch.code < 0x20 || ch.code == 0x7f) return null
        if (ch in "<>\"'\\") return null
    }
    val uri = try {
        URI(raw)
    } catch (_: Exception) {
        return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    if (uri.isOpaque) return null
    if (uri.host.isNullOrBlank()) return null
    if (uri.rawUserInfo != null) return null
    return raw
}

data class MarkdownListItem(
    val marker: String,
    val spans: List<MarkdownSpan>,
    /** 0 for the outer list, one more for every nesting. */
    val level: Int = 0,
    /** Set for `- [ ]` and `- [x]` items. */
    val checked: Boolean? = null,
)

sealed interface MarkdownBlock {
    data class Paragraph(val spans: List<MarkdownSpan>) : MarkdownBlock
    data class Heading(val level: Int, val spans: List<MarkdownSpan>) : MarkdownBlock
    data class BulletList(val items: List<MarkdownListItem>) : MarkdownBlock
    data class NumberedList(val items: List<MarkdownListItem>) : MarkdownBlock
    data class Quote(val spans: List<MarkdownSpan>) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class PlainText(val text: String) : MarkdownBlock
    data class Table(val header: List<List<MarkdownSpan>>, val rows: List<List<List<MarkdownSpan>>>) : MarkdownBlock
    /** A picture stored in Nod. Pictures on other servers are links, they are never loaded. */
    data class Image(val artifactId: String, val alt: String) : MarkdownBlock
    data object Rule : MarkdownBlock
}

data class MarkdownDocument(val blocks: List<MarkdownBlock>)

private data class InlineStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val underline: Boolean = false,
    val linkTarget: String? = null,
    val strike: Boolean = false,
) {
    fun toSpan(text: String) = MarkdownSpan(
        text = text,
        bold = bold,
        italic = italic,
        code = code,
        underline = underline,
        linkTarget = linkTarget,
        strike = strike,
    )
}

private data class InlineResult(val spans: List<MarkdownSpan>, val nextIndex: Int)

/**
 * How much work one text may cause. Marks without a partner make the parser look at the rest
 * again and again; once this is used up, marks are plain characters.
 */
private class InlineBudget(var left: Int)

private enum class Mark { BOLD, STRIKE, STAR, UNDERSCORE }

private class InlineParser(
    private val text: String,
    private val end: Int,
    private val budget: InlineBudget = InlineBudget(2_000 + 40 * end),
) {
    private val hasMail = '@' in text

    /** Marks that are known to have no partner, by where their text starts. */
    private val unclosed = HashSet<Pair<Int, Mark>>()

    private fun inside(start: Int, mark: Mark, style: InlineStyle, depth: Int): List<MarkdownSpan>? {
        if (start to mark in unclosed) return null
        val inner = when (mark) {
            Mark.BOLD -> parse(start, style.copy(bold = true), stopToken = "**", depth = depth + 1)
            Mark.STRIKE -> parse(start, style.copy(strike = true), stopToken = "~~", depth = depth + 1)
            Mark.STAR -> parse(start, style.copy(italic = true), stopAtSingleStar = true, depth = depth + 1)
            Mark.UNDERSCORE -> parse(start, style.copy(italic = true), stopAtSingleUnderscore = true, depth = depth + 1)
        }
        if (inner == null) unclosed += start to mark
        if (inner == null || inner.spans.isEmpty()) return null
        after = inner.nextIndex
        return inner.spans
    }

    /** Where the text goes on after the last [inside] that found something. */
    private var after = 0

    fun parse(
        start: Int,
        style: InlineStyle,
        stopToken: String? = null,
        stopAtSingleStar: Boolean = false,
        stopAtSingleUnderscore: Boolean = false,
        depth: Int = 0,
    ): InlineResult? {
        val spans = mutableListOf<MarkdownSpan>()
        val buffer = StringBuilder()

        fun flush() {
            if (buffer.isNotEmpty()) {
                spans += style.toSpan(buffer.toString())
                buffer.clear()
            }
        }

        fun append(result: List<MarkdownSpan>) {
            flush()
            for (span in result) {
                if (span.text.isEmpty()) continue
                val last = spans.lastOrNull()
                if (last != null && last.copy(text = "") == span.copy(text = "")) {
                    spans[spans.lastIndex] = last.copy(text = last.text + span.text)
                } else {
                    spans += span
                }
            }
        }

        var i = start
        while (i < end) {
            budget.left--
            if (stopToken != null && i + stopToken.length <= end && text.startsWith(stopToken, i)) {
                flush()
                return InlineResult(spans, i + stopToken.length)
            }

            if (stopAtSingleStar && text[i] == '*') {
                if (i + 1 < end && text[i + 1] == '*' && depth < MAX_INLINE_DEPTH) {
                    val nested = inside(i + 2, Mark.BOLD, style, depth)
                    if (nested != null) {
                        i = after
                        append(nested)
                        continue
                    }
                }
                flush()
                return InlineResult(spans, i + 1)
            }

            if (stopAtSingleUnderscore && text[i] == '_') {
                flush()
                return InlineResult(spans, i + 1)
            }

            if (depth >= MAX_INLINE_DEPTH || budget.left <= 0) {
                buffer.append(text[i])
                i++
                continue
            }

            // A picture from another server is a link with its description, never loaded.
            if (text[i] == '!' && i + 1 < end && text[i + 1] == '[') {
                val closeBracket = text.indexOf(']', i + 2).let { if (it in (i + 2) until end) it else -1 }
                if (closeBracket < 0) budget.left -= end - i
                if (closeBracket >= 0 && closeBracket + 1 < end && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2).let { if (it in (closeBracket + 2) until end) it else -1 }
                    if (closeParen >= 0) {
                        val target = linkTargetOf(text.substring(closeBracket + 2, closeParen))
                        val alt = text.substring(i + 2, closeBracket)
                        if (target != null && style.linkTarget == null) {
                            flush()
                            spans += style.copy(underline = true, linkTarget = target).toSpan(alt.ifBlank { target })
                        } else {
                            buffer.append(text, i, closeParen + 1)
                        }
                        i = closeParen + 1
                        continue
                    }
                }
                buffer.append('!')
                i++
                continue
            }

            // Inline code: only a matching single backtick turns it into code.
            if (text[i] == '`') {
                val close = text.indexOf('`', i + 1).let { if (it in (i + 1) until end) it else -1 }
                if (close > i + 1) {
                    flush()
                    spans += style.copy(code = true).toSpan(text.substring(i + 1, close))
                    i = close + 1
                    continue
                }
                buffer.append('`')
                i++
                continue
            }

            if (style.linkTarget == null && text[i] == '[') {
                val closeBracket = findClosing(i + 1, '[', ']')
                if (closeBracket > i + 1 && closeBracket + 1 < end && text[closeBracket + 1] == '(') {
                    val closeParen = findClosing(closeBracket + 2, '(', ')')
                    if (closeParen >= 0) {
                        flush()
                        val linkText = text.substring(i + 1, closeBracket)
                        val target = linkTargetOf(text.substring(closeBracket + 2, closeParen))
                        val linkStyle = if (target != null) {
                            style.copy(underline = true, linkTarget = target)
                        } else {
                            style.copy(underline = false, linkTarget = null)
                        }
                        append(parseStandalone(linkText, linkStyle, depth + 1))
                        i = closeParen + 1
                        continue
                    }
                }
                buffer.append('[')
                i++
                continue
            }

            if (style.linkTarget == null && (text[i] == 'h' || text[i] == 'H' || text[i] == 'w' || text[i] == 'W')) {
                val bare = matchBareUrl(text, i, end)
                if (bare != null) {
                    flush()
                    spans += style.copy(underline = true, linkTarget = bare.target).toSpan(bare.display)
                    i = bare.end
                    continue
                }
            }

            if (style.linkTarget == null && (text[i] == '+' || (hasMail && text[i].isLetterOrDigit()))) {
                val contact = ContactLogic.inText(text, i, end)
                if (contact != null) {
                    flush()
                    spans += style.copy(underline = true, linkTarget = contact.second).toSpan(text.substring(i, contact.first))
                    i = contact.first
                    continue
                }
            }

            if (text.startsWith("~~", i) && !style.strike) {
                val inner = inside(i + 2, Mark.STRIKE, style, depth)
                if (inner != null) {
                    i = after
                    append(inner)
                    continue
                }
                buffer.append("~~")
                i += 2
                continue
            }

            if (text.startsWith("**", i) && i + 2 <= end) {
                val inner = inside(i + 2, Mark.BOLD, style, depth)
                if (inner != null) {
                    i = after
                    append(inner)
                    continue
                }
                buffer.append("**")
                i += 2
                continue
            }

            if (text[i] == '*') {
                val inner = inside(i + 1, Mark.STAR, style, depth)
                if (inner != null) {
                    i = after
                    append(inner)
                    continue
                }
                buffer.append('*')
                i++
                continue
            }

            if (text[i] == '_') {
                val before = if (i > start) text[i - 1] else ' '
                val afterOpen = if (i + 1 < end) text[i + 1] else ' '
                val canOpen = !before.isLetterOrDigit() && !afterOpen.isWhitespace() && afterOpen != '_'
                if (canOpen) {
                    val inner = inside(i + 1, Mark.UNDERSCORE, style, depth)
                    if (inner != null) {
                        i = after
                        append(inner)
                        continue
                    }
                }
                buffer.append('_')
                i++
                continue
            }

            buffer.append(text[i])
            i++
        }

        flush()
        if (stopToken != null || stopAtSingleStar || stopAtSingleUnderscore) return null
        return InlineResult(spans, i)
    }

    private fun findClosing(openIndex: Int, open: Char, close: Char): Int {
        var depth = 0
        var j = openIndex
        while (j < end) {
            val c = text[j]
            budget.left--
            if (c == open) {
                depth++
            } else if (c == close) {
                if (depth == 0) return j
                depth--
            }
            j++
        }
        return -1
    }

    private fun parseStandalone(fragment: String, style: InlineStyle, depth: Int): List<MarkdownSpan> {
        if (depth >= MAX_INLINE_DEPTH) return listOf(style.toSpan(fragment))
        val sub = InlineParser(fragment, fragment.length, budget)
        return sub.parse(0, style, depth = depth)?.spans ?: listOf(style.toSpan(fragment))
    }
}

private data class BareUrlMatch(val end: Int, val display: String, val target: String)

private fun matchBareUrl(text: String, start: Int, end: Int): BareUrlMatch? {
    if (start > 0) {
        val prev = text[start - 1]
        if (prev.isLetterOrDigit() || prev in "/:@_\"'=\\") return null
    }
    val httpPrefix = when {
        text.startsWith("https://", start, ignoreCase = true) -> "https://"
        text.startsWith("http://", start, ignoreCase = true) -> "http://"
        else -> null
    }
    val www = httpPrefix == null && text.startsWith("www.", start, ignoreCase = true)
    if (httpPrefix == null && !www) return null
    var j = start
    while (j < end) {
        val c = text[j]
        if (c.isWhitespace() || Character.isISOControl(c) || c in "<>\"'`") break
        j++
    }
    var rawEnd = j
    while (rawEnd > start) {
        val last = text[rawEnd - 1]
        if (last in ".,:;!?") {
            rawEnd--
            continue
        }
        if (last == ')') {
            val slice = text.substring(start, rawEnd)
            if (slice.count { it == ')' } > slice.count { it == '(' }) {
                rawEnd--
                continue
            }
        }
        if (last == ']') {
            val slice = text.substring(start, rawEnd)
            if (slice.count { it == ']' } > slice.count { it == '[' }) {
                rawEnd--
                continue
            }
        }
        break
    }
    if (rawEnd <= start) return null
    val display = text.substring(start, rawEnd)
    if (www) {
        val host = display.substringBefore('/').substringBefore('?').substringBefore('#')
        if (host.length <= 4 || host.indexOf('.', 4) < 0) return null
    }
    val target = if (www) "https://$display" else display
    if (safeLinkTarget(target) == null) return null
    return BareUrlMatch(rawEnd, display, target)
}

private fun parseInline(text: String, style: InlineStyle = InlineStyle()): List<MarkdownSpan> {
    if (text.isEmpty()) return emptyList()
    val parser = InlineParser(text, text.length)
    return parser.parse(0, style)?.spans ?: listOf(style.toSpan(text))
}

private fun parseMarkdownUncapped(source: String): MarkdownDocument {
    val text = source.replace("\r\n", "\n").replace('\r', '\n')
    val lines = text.split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    var i = 0

    fun startsBlock(line: String): Boolean = isFence(line) != null ||
        isRule(line) ||
        headingMatch(line) != null ||
        quoteMatch(line) != null ||
        bulletMatch(line) != null ||
        numberedMatch(line) != null

    while (i < lines.size) {
        val line = lines[i]
        if (line.isBlank()) {
            i++
            continue
        }

        val fence = isFence(line)
        if (fence != null) {
            var close = i + 1
            while (close < lines.size && !isClosingFence(lines[close])) close++
            if (close < lines.size) {
                val code = lines.subList(i + 1, close).joinToString("\n")
                blocks += MarkdownBlock.CodeBlock(language = fence.second, code = code)
                i = close + 1
                continue
            }
            // An unclosed fence is literal text, not a code block.
            blocks += MarkdownBlock.PlainText(lines.subList(i, lines.size).joinToString("\n"))
            i = lines.size
            continue
        }

        if (isRule(line)) {
            blocks += MarkdownBlock.Rule
            i++
            continue
        }

        val picture = pictureMatch(line)
        if (picture != null) {
            blocks += picture
            i++
            continue
        }

        if (isTableRow(line) && i + 1 < lines.size && isTableDivider(lines[i + 1])) {
            val header = tableCells(line).map { parseInline(it) }
            val rows = mutableListOf<List<List<MarkdownSpan>>>()
            i += 2
            while (i < lines.size && isTableRow(lines[i])) {
                val cells = tableCells(lines[i]).map { parseInline(it) }
                rows += List(header.size) { index -> cells.getOrElse(index) { emptyList() } }
                i++
            }
            blocks += MarkdownBlock.Table(header, rows)
            continue
        }

        val heading = headingMatch(line)
        if (heading != null) {
            blocks += MarkdownBlock.Heading(heading.first, parseInline(heading.second))
            i++
            continue
        }

        if (quoteMatch(line) != null) {
            val quoteLines = mutableListOf<String>()
            while (i < lines.size) {
                val match = quoteMatch(lines[i]) ?: break
                quoteLines += match
                i++
            }
            blocks += MarkdownBlock.Quote(parseInline(quoteLines.joinToString("\n")))
            continue
        }

        val bullets = bulletMatch(line) != null
        if (bullets || numberedMatch(line) != null) {
            val items = mutableListOf<MarkdownListItem>()
            while (i < lines.size && !isRule(lines[i])) {
                val match = (if (bullets) bulletMatch(lines[i]) else numberedMatch(lines[i])) ?: break
                val level = nestingOf(lines[i])
                val content = StringBuilder(match.second)
                i++
                // An indented line without a marker of its own still belongs to the item.
                while (i < lines.size && lines[i].isNotBlank() && lines[i].startsWith("  ") && !startsBlock(lines[i])) {
                    content.append('\n').append(lines[i].trim())
                    i++
                }
                val (checked, body) = checkboxOf(content.toString())
                items += MarkdownListItem(match.first, parseInline(body), level, checked)
            }
            blocks += if (bullets) MarkdownBlock.BulletList(items) else MarkdownBlock.NumberedList(items)
            continue
        }

        val paragraphLines = mutableListOf<String>()
        while (i < lines.size) {
            val current = lines[i]
            if (current.isBlank()) break
            if (paragraphLines.isNotEmpty() && startsBlock(current)) break
            paragraphLines += current
            i++
        }
        blocks += MarkdownBlock.Paragraph(parseInline(paragraphLines.joinToString("\n")))
    }

    return MarkdownDocument(blocks)
}

private fun isFence(line: String): Pair<String, String>? {
    val trimmed = line.trimStart()
    val leading = line.length - trimmed.length
    if (leading > 3 || !trimmed.startsWith("```")) return null
    if (trimmed.length >= 4 && trimmed[3] == '`') return null
    val language = trimmed.removePrefix("```").trim()
    return "" to language
}

private fun isClosingFence(line: String): Boolean {
    val trimmed = line.trimStart()
    val leading = line.length - trimmed.length
    if (leading > 3 || !trimmed.startsWith("```")) return false
    if (trimmed.length >= 4 && trimmed[3] == '`') return false
    return trimmed.removePrefix("```").isBlank()
}

private fun headingMatch(line: String): Pair<Int, String>? {
    val trimmed = line.trimStart()
    val leading = line.length - trimmed.length
    if (leading > 3) return null
    var level = 0
    while (level < trimmed.length && level < 6 && trimmed[level] == '#') level++
    if (level == 0) return null
    if (level >= trimmed.length || (trimmed[level] != ' ' && trimmed[level] != '\t')) return null
    val rest = trimmed.substring(level).trimStart()
    return level to rest
}

private fun quoteMatch(line: String): String? {
    val trimmed = line.trimStart()
    val leading = line.length - trimmed.length
    if (leading > 3 || !trimmed.startsWith(">")) return null
    return trimmed.removePrefix(">").removePrefix(" ").removePrefix("\t")
}

private fun bulletMatch(line: String): Pair<String, String>? {
    val trimmed = line.trimStart()
    if (trimmed.length < 2) return null
    val marker = trimmed[0]
    if (marker != '-' && marker != '*' && marker != '+') return null
    if (trimmed[1] != ' ' && trimmed[1] != '\t') return null
    return marker.toString() to trimmed.substring(2).trimStart(' ', '\t')
}

private val RULE = Regex("^ {0,3}([-*_])[ \\t]*(?:\\1[ \\t]*){2,}$")
private val TABLE_DIVIDER = Regex("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$")
private val PICTURE = Regex("^\\s*!\\[([^\\]]*)]\\(([^)\\s]+)\\)\\s*$")

private fun isRule(line: String): Boolean = RULE.matches(line)

private fun isTableRow(line: String): Boolean = line.contains('|') && line.isNotBlank()

private fun isTableDivider(line: String): Boolean = line.contains('|') && TABLE_DIVIDER.matches(line)

private fun tableCells(line: String): List<String> {
    val cells = mutableListOf<String>()
    val cell = StringBuilder()
    val row = line.trim().removePrefix("|")
    var index = 0
    while (index < row.length) {
        val char = row[index]
        if (char == '\\' && index + 1 < row.length && row[index + 1] == '|') {
            cell.append('|')
            index += 2
            continue
        }
        if (char == '|') {
            cells += cell.toString().trim()
            cell.clear()
        } else {
            cell.append(char)
        }
        index++
    }
    if (cell.isNotBlank()) cells += cell.toString().trim()
    return cells
}

private fun pictureMatch(line: String): MarkdownBlock.Image? {
    val match = PICTURE.matchEntire(line) ?: return null
    val id = artifactTarget(match.groupValues[2]) ?: return null
    return MarkdownBlock.Image(id, match.groupValues[1])
}

private fun nestingOf(line: String): Int {
    var width = 0
    for (char in line) {
        when (char) {
            ' ' -> width++
            '\t' -> width += 4
            else -> break
        }
    }
    return (width / 2).coerceAtMost(4)
}

private fun checkboxOf(content: String): Pair<Boolean?, String> = when {
    content.startsWith("[ ] ") -> false to content.drop(4)
    content.startsWith("[x] ") || content.startsWith("[X] ") -> true to content.drop(4)
    else -> null to content
}

private fun numberedMatch(line: String): Pair<String, String>? {
    val trimmed = line.trimStart()
    var index = 0
    while (index < trimmed.length && trimmed[index].isDigit()) index++
    if (index == 0 || index >= trimmed.length || trimmed[index] != '.') return null
    if (index + 1 >= trimmed.length || (trimmed[index + 1] != ' ' && trimmed[index + 1] != '\t')) return null
    return trimmed.substring(0, index) + "." to trimmed.substring(index + 2).trimStart(' ', '\t')
}

fun parseMarkdown(source: String): MarkdownDocument {
    if (source.length <= MAX_RENDERED_CHARS) return parseMarkdownUncapped(source)
    val head = source.substring(0, MAX_RENDERED_CHARS)
    val end = MAX_RENDERED_CHARS + MAX_PLAIN_CHARS
    val tail = if (source.length > end) source.substring(MAX_RENDERED_CHARS, end) + "…" else source.substring(MAX_RENDERED_CHARS)
    val document = parseMarkdownUncapped(head)
    val blocks = if (tail.isEmpty()) document.blocks else document.blocks + MarkdownBlock.PlainText(tail)
    return MarkdownDocument(blocks)
}
