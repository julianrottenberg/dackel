package nod.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ClipboardText
import nod.client.logic.SpokenPlaces
import nod.client.logic.SpokenText
import nod.client.markdown.MarkdownBlock
import nod.client.markdown.MarkdownListItem
import nod.client.markdown.MarkdownSpan
import nod.client.markdown.parseMarkdown
import nod.client.ui.components.BarIcon
import nod.client.ui.theme.CodeFont
import nod.client.ui.theme.tones

/**
 * Native Compose renderer for [parseMarkdown]. No WebView. Links to files and pages in Nod open
 * in the app. All others, and every long press, show the whole address first.
 */
@Composable
internal fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    linkColor: Color = MaterialTheme.colorScheme.primary,
    codeBackground: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    controller: NodController? = null,
    reader: ReadAloud? = null,
) {
    val document = remember(text) { parseMarkdown(text) }
    val codeLabel = stringResource(R.string.aloud_code_block)
    val spoken = reader?.spoken.orEmpty()
    val places = remember(document, spoken) { if (spoken.isEmpty()) null else SpokenText.places(document, codeLabel, spoken) }
    val ask = LocalLinkAsker.current
    val look = MarkdownLook(
        color = color,
        linkColor = linkColor,
        codeBackground = codeBackground,
        style = style,
        onOpenLink = { target ->
            if (controller?.openOwnLink(target) != true) ask(target)
        },
        onShowLink = ask,
        reader = reader,
        places = places,
    )
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (block in document.blocks) BlockView(block, look, controller)
    }
}

private class MarkdownLook(
    val color: Color,
    val linkColor: Color,
    val codeBackground: Color,
    val style: TextStyle,
    val onOpenLink: (String) -> Unit,
    val onShowLink: (String) -> Unit,
    /** Set while this text is read aloud. */
    val reader: ReadAloud?,
    val places: SpokenPlaces?,
)

/** While the text is read aloud: marks the [piece] that is heard, and a tap reads on from there. */
@Composable
private fun Modifier.readable(piece: Any, look: MarkdownLook, from: (SpokenPlaces, Offset) -> Int? = { places, _ -> places.of(piece)?.first }): Modifier {
    val reader = look.reader ?: return this
    val places = look.places ?: return this
    val range = places.of(piece) ?: return this
    val heard by remember(reader, range) { derivedStateOf { (reader.aim ?: reader.spot) in range.first..range.last + 1 } }
    val mark = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    val label = stringResource(R.string.aloud_from_here)
    val target = rememberUpdatedState(from)
    return drawBehind {
        if (!heard) return@drawBehind
        val room = 6.dp.toPx()
        drawRoundRect(mark, Offset(-room, -room / 2), Size(size.width + 2 * room, size.height + room), CornerRadius(8.dp.toPx()))
    }.pointerInput(places, piece) {
        awaitEachGesture {
            val down = awaitFirstDown()
            // Nothing is taken from the press that opens the menu, or from the swipe that answers.
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
            if (up != null) target.value(places, down.position)?.let(reader::jump)
        }
    }.semantics {
        onClick(label) {
            reader.jump(range.first)
            true
        }
    }
}

@Composable
private fun BlockView(block: MarkdownBlock, look: MarkdownLook, controller: NodController?) {
    when (block) {
        is MarkdownBlock.Paragraph -> Spans(block.spans, look.style, look)
        is MarkdownBlock.Heading -> {
            val style = when (block.level) {
                1 -> MaterialTheme.typography.titleLarge
                2 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleSmall
            }
            Spans(
                spans = block.spans,
                style = style.copy(fontWeight = FontWeight.Bold),
                look = look,
                modifier = Modifier.padding(top = 4.dp).semantics { heading() },
            )
        }
        is MarkdownBlock.BulletList -> Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for (item in block.items) ListLine(item, look) { Marker(item, look) }
        }
        is MarkdownBlock.NumberedList -> Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for (item in block.items) ListLine(item, look) { Marker(item, look) }
        }
        is MarkdownBlock.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(
                Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.tones.nod, RoundedCornerShape(2.dp)),
            )
            Spans(block.spans, look.style, look, Modifier.weight(1f).padding(start = 12.dp))
        }
        is MarkdownBlock.CodeBlock -> CodeBlockView(block, look)
        is MarkdownBlock.PlainText -> PlainTextView(block, look)
        is MarkdownBlock.Table -> TableView(block, look)
        is MarkdownBlock.Image -> if (controller != null) {
            ChatPicture(controller, block.artifactId, block.alt)
        } else {
            Text(text = block.alt, style = look.style, color = look.color)
        }
        MarkdownBlock.Rule -> HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@Composable
private fun PlainTextView(block: MarkdownBlock.PlainText, look: MarkdownLook) {
    val shown = remember(block) { ClipboardText.mark(block.text, keepEmoji = true) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = shown,
        style = look.style,
        color = look.color,
        modifier = Modifier.readable(block, look) { places, at -> layout?.let { places.at(block, SpokenText.unmarked(block.text, it.getOffsetForPosition(at))) } },
        onTextLayout = { layout = it },
    )
}

@Composable
private fun ListLine(item: MarkdownListItem, look: MarkdownLook, marker: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = (item.level.coerceAtMost(4) * 18).dp)) {
        marker()
        Spans(item.spans, look.style, look, Modifier.weight(1f))
    }
}

@Composable
private fun Marker(item: MarkdownListItem, look: MarkdownLook) {
    val checked = item.checked
    if (checked == null) {
        val sign = if (item.marker.firstOrNull()?.isDigit() == true) item.marker else "•"
        Text(
            text = sign,
            style = look.style,
            color = look.color,
            modifier = Modifier.padding(end = 8.dp).widthIn(min = 12.dp),
        )
        return
    }
    val label = stringResource(if (checked) R.string.list_done else R.string.list_open)
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier = Modifier
            .padding(top = 3.dp, end = 10.dp)
            .size(18.dp)
            .then(if (checked) Modifier.background(look.linkColor, shape) else Modifier.border(2.dp, look.linkColor, shape))
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.background,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

/** Columns as wide as their longest cell, within limits. A wide table scrolls sideways. */
@Composable
private fun TableView(table: MarkdownBlock.Table, look: MarkdownLook) {
    val columns = maxOf(table.header.size, table.rows.maxOfOrNull { it.size } ?: 0)
    if (columns == 0) return
    val scale = LocalDensity.current.fontScale
    val widths = remember(table, scale) {
        List(columns) { column ->
            val longest = (listOf(table.header) + table.rows)
                .maxOf { row -> row.getOrNull(column)?.sumOf { it.text.length } ?: 0 }
            ((longest * 8.4f + 26f).coerceIn(64f, 230f) * scale).dp
        }
    }
    val line = MaterialTheme.colorScheme.outlineVariant
    val cell = MaterialTheme.typography.bodyMedium
    Column(
        Modifier
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .horizontalScroll(rememberScrollState()),
    ) {
        Row(Modifier.background(look.codeBackground)) {
            for (column in 0 until columns) {
                TableCell(table.header.getOrNull(column), cell.copy(fontWeight = FontWeight.Bold), widths[column], look)
            }
        }
        for (row in table.rows) {
            Row(
                Modifier.drawBehind {
                    drawLine(line, Offset.Zero, Offset(size.width, 0f), strokeWidth = 1.dp.toPx())
                },
            ) {
                for (column in 0 until columns) TableCell(row.getOrNull(column), cell, widths[column], look)
            }
        }
    }
}

@Composable
private fun TableCell(spans: List<MarkdownSpan>?, style: TextStyle, width: Dp, look: MarkdownLook) {
    Box(Modifier.width(width).padding(horizontal = 12.dp, vertical = 9.dp)) {
        if (!spans.isNullOrEmpty()) Spans(spans, style, look)
    }
}

@Composable
private fun CodeBlockView(block: MarkdownBlock.CodeBlock, look: MarkdownLook) {
    val context = LocalContext.current
    var copied by remember(block.code) { mutableStateOf(false) }
    val quiet = look.color.copy(alpha = 0.72f)
    Column(Modifier.fillMaxWidth().background(look.codeBackground, MaterialTheme.shapes.small).readable(block, look)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (copied) stringResource(R.string.code_copied) else block.language,
                style = MaterialTheme.typography.labelMedium,
                color = quiet,
                modifier = Modifier.weight(1f),
            )
            BarIcon(
                icon = R.drawable.ic_copy,
                label = stringResource(R.string.copy_code),
                onClick = {
                    copySensitiveText(context, "code", block.code)
                    copied = true
                },
                tint = quiet,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
        ) {
            Text(
                text = block.code,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = CodeFont),
                color = look.color,
                softWrap = false,
            )
        }
    }
}

private data class LinkRange(val start: Int, val end: Int, val url: String)

@Composable
private fun Spans(spans: List<MarkdownSpan>, style: TextStyle, look: MarkdownLook, modifier: Modifier = Modifier) {
    val openState = rememberUpdatedState(look.onOpenLink)
    val showState = rememberUpdatedState(look.onShowLink)
    val built = remember(spans, look.codeBackground, look.linkColor) {
        annotatedSpans(spans, look.codeBackground, look.linkColor) { url -> openState.value(url) }
    }
    val annotated = built.first
    val ranges = built.second
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val linkModifier = if (ranges.isEmpty()) {
        Modifier
    } else {
        Modifier.pointerInput(ranges) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val hit = layout?.let { linkAt(it, ranges, down.position) } ?: return@awaitEachGesture
                down.consume()
                var released: PointerInputChange? = null
                val finished = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    released = waitForUpOrCancellation(pass = PointerEventPass.Initial)
                    released != null
                }
                if (finished == null) {
                    showState.value(hit)
                } else if (finished && released != null) {
                    released?.consume()
                    openState.value(hit)
                }
            }
        }
    }
    Text(
        text = annotated,
        style = style,
        color = look.color,
        modifier = modifier.readable(spans, look) { places, at -> layout?.let { places.at(spans, it.getOffsetForPosition(at)) } }
            .then(linkModifier),
        onTextLayout = { layout = it },
    )
}

private fun linkAt(layout: TextLayoutResult, ranges: List<LinkRange>, position: Offset): String? {
    val offset = layout.getOffsetForPosition(position)
    return ranges.firstOrNull { offset >= it.start && offset < it.end }?.url
}

private fun annotatedSpans(
    spans: List<MarkdownSpan>,
    codeBackground: Color,
    linkColor: Color,
    onOpenLink: (String) -> Unit,
): Pair<AnnotatedString, List<LinkRange>> {
    val ranges = mutableListOf<LinkRange>()
    val annotated = buildAnnotatedString {
        for (span in spans) {
            val start = length
            // Nod repeats text of strangers. What hides or turns letters is shown as a marker (CON-2).
            append(ClipboardText.mark(span.text, keepEmoji = true))
            val end = length
            if (start == end) continue
            val hasStyle = span.bold || span.italic || span.code || span.underline || span.strike
            val target = span.linkTarget
            if (hasStyle) {
                addStyle(
                    SpanStyle(
                        fontWeight = if (span.bold) FontWeight.Bold else null,
                        fontStyle = if (span.italic) FontStyle.Italic else null,
                        fontFamily = if (span.code) CodeFont else null,
                        textDecoration = when {
                            span.strike -> TextDecoration.LineThrough
                            span.underline -> TextDecoration.Underline
                            else -> null
                        },
                        color = if (target != null) linkColor else Color.Unspecified,
                        background = if (span.code) codeBackground else Color.Unspecified,
                    ),
                    start,
                    end,
                )
            }
            if (target != null) {
                val linkStyle = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
                addLink(
                    LinkAnnotation.Url(
                        url = target,
                        styles = TextLinkStyles(style = linkStyle, focusedStyle = linkStyle, pressedStyle = linkStyle),
                        linkInteractionListener = LinkInteractionListener { onOpenLink(target) },
                    ),
                    start,
                    end,
                )
                ranges += LinkRange(start, end, target)
            }
        }
    }
    return annotated to ranges
}
