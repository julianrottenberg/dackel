package nod.client.logic

import nod.client.markdown.MarkdownBlock
import nod.client.markdown.parseMarkdown
import nod.client.model.Approval
import nod.client.model.ChatMessage
import nod.client.model.LabelValue
import nod.client.model.MessageReaction
import nod.client.model.Presentation
import nod.client.model.PresentationBody
import java.util.Locale

enum class ApprovalStatus { PENDING, WORKING, APPROVED, DECLINED, EXPIRED, FAILED, UNCERTAIN }

data class ReactionCount(val emoji: String, val count: Int, val mine: Boolean)

/** A piece of a search snippet; [match] parts are the words the owner looked for. */
data class SnippetPart(val text: String, val match: Boolean)

object ChatUiLogic {
    private val whitespace = Regex("\\s+")
    private const val QUOTE_LIMIT = 200
    private const val PREVIEW_LIMIT = 140
    private const val SNIPPET_LIMIT = 120

    fun showEmptyChatLine(hasMessages: Boolean, isThinking: Boolean): Boolean =
        !hasMessages && !isThinking

    /** A state this app does not know is treated as uncertain: it may have run. */
    fun approvalStatus(approval: Approval): ApprovalStatus = when (approval.state.trim().lowercase(Locale.ROOT)) {
        "pending" -> ApprovalStatus.PENDING
        "working" -> ApprovalStatus.WORKING
        "done", "approved" -> if (approval.failure == null) ApprovalStatus.APPROVED else ApprovalStatus.FAILED
        "declined" -> ApprovalStatus.DECLINED
        "expired" -> ApprovalStatus.EXPIRED
        else -> ApprovalStatus.UNCERTAIN
    }

    private val destructive = Regex("^(delete|remove|trash|erase|lösch|entfern)", RegexOption.IGNORE_CASE)

    /** Actions that take something away get the red button. */
    fun isDestructive(approval: Approval): Boolean = destructive.containsMatchIn(approval.title.trim())

    fun approvalButtonsEnabled(approval: Approval, busy: Boolean): Boolean =
        !busy && ChatLogic.canAnswer(approval)

    fun approvalBody(approval: Approval): String {
        val body = approval.body.trim()
        if (body.isEmpty()) return ""
        if (!approval.bodyCut) return body
        return if (body.endsWith("…") || body.endsWith("...")) body else body.trimEnd('.', ',', ' ') + "…"
    }

    fun replyQuote(message: ChatMessage): String {
        val source = message.text.takeIf { it.isNotBlank() } ?: message.approval?.title.orEmpty()
        // This goes to Nod, so it stays as it was written.
        val plain = plain(source)
        if (plain.length <= QUOTE_LIMIT) return plain
        return plain.take(QUOTE_LIMIT).trimEnd() + "…"
    }

    fun reactionCounts(reactions: List<MessageReaction>): List<ReactionCount> {
        val order = LinkedHashMap<String, ReactionCount>()
        for (reaction in reactions) {
            val emoji = reaction.emoji.trim()
            if (emoji.isEmpty()) continue
            val existing = order[emoji]
            val mine = reaction.actor == "user"
            order[emoji] = ReactionCount(
                emoji = emoji,
                count = (existing?.count ?: 0) + 1,
                mine = (existing?.mine ?: false) || mine,
            )
        }
        return order.values.toList()
    }

    fun messagePreview(message: ChatMessage): String {
        message.approval?.let { approval ->
            return ClipboardText.mark(singleLine(approval.title).take(PREVIEW_LIMIT), keepEmoji = true)
        }
        val text = message.shownText.ifBlank {
            message.presentation?.title ?: message.attachments.firstOrNull()?.name.orEmpty()
        }
        return ClipboardText.mark(singleLine(plain(text)).take(PREVIEW_LIMIT), keepEmoji = true)
    }

    /** Everything of a message a search can find, including what its card says. */
    fun searchText(message: ChatMessage): String = buildList {
        add(message.shownText)
        addAll(message.attachments.map { it.name })
        message.presentation?.let { add(presentationText(it)) }
    }.filter { it.isNotBlank() }.joinToString(" ")

    fun matchesSearch(message: ChatMessage, query: String): Boolean {
        val wanted = query.trim()
        if (wanted.isEmpty()) return false
        return searchText(message).contains(wanted, ignoreCase = true)
    }

    /** The card's words, so searching offline finds text that only lived in a card. */
    fun presentationText(presentation: Presentation): String = buildList {
        add(presentation.title)
        add(presentation.caption)
        add(presentation.note)
        when (val body = presentation.body) {
            is PresentationBody.Items -> {
                add(body.label)
                body.items.forEach { item ->
                    add(item.title); add(item.sub); add(item.badge); add(item.detail)
                    add(item.warning); add(item.route); add(item.value); add(item.valueSub)
                    item.tags.forEach(::add)
                    item.facts.forEach { add(it.label); add(it.value); add(it.sub) }
                    item.journeys.forEach { journey ->
                        add(journey.label); add(journey.summary)
                        journey.legs.forEach { leg -> add(leg.name); add(leg.from); add(leg.to); add(leg.detail); add(leg.after) }
                    }
                }
            }
            is PresentationBody.Agenda -> body.items.forEach { add(it.day); add(it.start); add(it.title); add(it.detail) }
            is PresentationBody.Facts -> {
                body.status?.label?.let(::add)
                listOfNotNull(body.reference, body.action?.let { LabelValue(it.label, it.url) }).forEach {
                    add(it.label); add(it.value)
                }
                (body.stats + body.items).forEach { add(it.label); add(it.value); add(it.sub) }
                body.booking?.let { booking ->
                    booking.notes.forEach(::add)
                    booking.rating?.let { add(it.sourceLabel); add(it.summary) }
                    booking.alternatives.forEach { venue ->
                        add(venue.name); venue.facts.forEach { add(it.label); add(it.value) }; venue.notes.forEach(::add)
                    }
                }
            }
            is PresentationBody.Compare -> {
                body.columns.forEach { add(it.label); add(it.sub) }
                body.rows.forEach { add(it.label); it.values.forEach(::add) }
                add(body.verdict)
            }
            is PresentationBody.Chart -> body.series.forEach { series ->
                add(series.label); series.points.forEach { add(it.label) }
            }
            is PresentationBody.Draft -> {
                add(body.status); add(body.via); add(body.from); add(body.subject); add(body.body); add(body.time)
                (body.to + body.cc + body.attachments).forEach(::add)
            }
            is PresentationBody.Picture -> add(body.picture.alt)
            is PresentationBody.Pass -> add(body.body)
            is PresentationBody.ScheduleRun -> {
                add(body.outcome); add(body.reason); add(body.code)
                body.skipped.forEach { add(it.reason) }
            }
            is PresentationBody.Seats -> {
                add(body.aircraft); add(body.flight); add(body.coverage)
                body.sections.forEach { section ->
                    add(section.name); add(section.deck)
                    section.rows.forEach { row -> row.groups.flatten().filterNotNull().forEach { add(it.label); add(it.note) } }
                }
            }
            is PresentationBody.Diagram -> {
                body.nodes.forEach { add(it.label); add(it.detail) }
                body.edges.forEach { add(it.label) }
            }
            is PresentationBody.Apps -> body.services.forEach(::add)
            is PresentationBody.BugReport -> add(body.summary)
            PresentationBody.Other -> Unit
        }
    }.filter { it.isNotBlank() }.joinToString(" ")

    /** The parts of a search snippet, with the words the owner looked for in bold. */
    fun searchSnippet(message: ChatMessage, query: String, limit: Int = SNIPPET_LIMIT): List<SnippetPart> {
        val wanted = query.trim()
        val base = message.snippet?.takeIf { it.isNotBlank() }?.let(::stripMarkdown)?.ifBlank { null }
            ?: messagePreview(message)
        if (wanted.isEmpty()) return listOf(SnippetPart(base, false))
        val terms = wanted.split(whitespace).filter { it.length >= 2 }.ifEmpty { listOf(wanted) }
        val found = firstMatch(base, wanted, terms)
        val concise = if (found == null || base.length > limit || found.first > 24) {
            val full = if (found != null) base else stripMarkdown(searchText(message))
            val hit = firstMatch(full, wanted, terms) ?: return listOf(SnippetPart(base.take(limit), false))
            windowAround(full, hit, limit)
        } else {
            base
        }
        return highlight(concise, wanted, terms)
    }

    private fun firstMatch(text: String, wanted: String, terms: List<String>): IntRange? {
        if (wanted.isNotEmpty()) {
            val at = text.indexOf(wanted, ignoreCase = true)
            if (at >= 0) return at until at + wanted.length
        }
        for (term in terms.sortedByDescending { it.length }) {
            val at = text.indexOf(term, ignoreCase = true)
            if (at >= 0) return at until at + term.length
        }
        return null
    }

    private fun windowAround(text: String, hit: IntRange, limit: Int): String {
        val before = 20
        var start = (hit.first - before).coerceAtLeast(0)
        var end = (start + limit).coerceAtMost(text.length)
        if (end - start < limit && start > 0) start = (end - limit).coerceAtLeast(0)
        if (start > 0) {
            val space = text.indexOf(' ', start)
            if (space in start until hit.first) start = space + 1
        }
        if (end < text.length) {
            val space = text.lastIndexOf(' ', end)
            if (space > hit.last) end = space
        }
        return (if (start > 0) "…" else "") + text.substring(start, end) + (if (end < text.length) "…" else "")
    }

    private fun highlight(text: String, wanted: String, terms: List<String>): List<SnippetPart> {
        val needles = (listOf(wanted) + terms).filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) }
            .sortedByDescending { it.length }
        val result = ArrayList<SnippetPart>()
        var at = 0
        while (at < text.length) {
            var hit: IntRange? = null
            for (needle in needles) {
                val found = text.indexOf(needle, at, ignoreCase = true)
                if (found >= 0 && (hit == null || found < hit.first)) hit = found until found + needle.length
            }
            if (hit == null) {
                result += SnippetPart(text.substring(at), false)
                break
            }
            if (hit.first > at) result += SnippetPart(text.substring(at, hit.first), false)
            result += SnippetPart(text.substring(hit.first, hit.last + 1), true)
            at = hit.last + 1
        }
        return result
    }

    /** The pictures a card draws itself, so the same attachment is not shown a second time below it. */
    fun drawnArtifactIds(presentation: Presentation?): Set<String> {
        val body = presentation?.body ?: return emptySet()
        return when (body) {
            is PresentationBody.Picture -> setOf(body.picture.artifactId)
            is PresentationBody.Items -> body.items.mapNotNull { it.picture?.artifactId }.toSet()
            is PresentationBody.Compare -> body.columns.mapNotNull { it.picture?.artifactId }.toSet()
            else -> emptySet()
        }
    }

    /** For the screen: hidden characters are visible. */
    fun stripMarkdown(text: String): String = ClipboardText.mark(plain(text), keepEmoji = true)

    private fun plain(text: String): String {
        val blocks = parseMarkdown(text).blocks
        return blocks.joinToString(" ") { block ->
            when (block) {
                is MarkdownBlock.Paragraph -> spansText(block.spans)
                is MarkdownBlock.Heading -> spansText(block.spans)
                is MarkdownBlock.Quote -> spansText(block.spans)
                is MarkdownBlock.BulletList -> block.items.joinToString(" ") { spansText(it.spans) }
                is MarkdownBlock.NumberedList -> block.items.joinToString(" ") { spansText(it.spans) }
                is MarkdownBlock.CodeBlock -> block.code
                is MarkdownBlock.PlainText -> block.text
                is MarkdownBlock.Table -> (listOf(block.header) + block.rows)
                    .joinToString(" ") { row -> row.joinToString(" ") { spansText(it) } }
                is MarkdownBlock.Image -> block.alt
                MarkdownBlock.Rule -> ""
            }
        }.replace(whitespace, " ").trim()
    }

    private fun spansText(spans: List<nod.client.markdown.MarkdownSpan>): String =
        spans.joinToString("") { it.text }

    private fun singleLine(text: String): String = text.replace(whitespace, " ").trim()
}
