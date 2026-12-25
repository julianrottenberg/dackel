package nod.client.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import kotlin.math.ceil
import kotlin.math.roundToInt
import nod.client.R
import nod.client.logic.CalendarLogic
import nod.client.logic.ClipboardText
import nod.client.logic.ContactLogic
import nod.client.logic.Moments
import nod.client.model.ChartSeries
import nod.client.model.BookingRating
import nod.client.model.BookingVenue
import nod.client.model.ItemEntry
import nod.client.model.LabelValue
import nod.client.model.Presentation
import nod.client.model.PresentationBody
import nod.client.model.ScheduleEntry
import nod.client.model.StatusLabel
import nod.client.model.StatusTone
import nod.client.model.TripJourney
import nod.client.ui.components.BarIcon
import nod.client.ui.components.Panel
import nod.client.ui.components.Pill
import nod.client.ui.components.QuietButton
import nod.client.ui.theme.tones

/** The cards Nod attaches to an answer: lists, plans, figures, drafts. */
@Composable
internal fun PresentationCard(controller: NodController, presentation: Presentation, modifier: Modifier = Modifier) {
    val body = presentation.body
    Panel(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text(
                    text = presentation.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Soft(presentation.caption)
            }
            when (body) {
                is PresentationBody.Items -> Items(controller, body)
                is PresentationBody.Agenda -> Agenda(controller, body.items)
                is PresentationBody.Facts -> Facts(body)
                is PresentationBody.Compare -> Compare(controller, body)
                is PresentationBody.Chart -> Chart(body, presentation.title)
                is PresentationBody.Draft -> Draft(body)
                is PresentationBody.Picture -> ChatPicture(controller, body.picture.artifactId, body.picture.alt)
                is PresentationBody.Pass -> if (body.body.isNotBlank()) {
                    MarkdownText(body.body, style = MaterialTheme.typography.bodyMedium, controller = controller)
                }
                is PresentationBody.ScheduleRun -> ScheduleRunCard(controller, body)
                is PresentationBody.Seats -> SeatsCard(body)
                is PresentationBody.Diagram -> DiagramCard(body)
                is PresentationBody.Apps -> AppsCard(controller, body)
                is PresentationBody.BugReport -> BugReportCard(body)
                PresentationBody.Other -> Soft(stringResource(R.string.card_unknown))
            }
            Soft(presentation.note)
            Sources(presentation)
        }
    }
}

@Composable
private fun Soft(text: String, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
internal fun StatusPill(status: StatusLabel) {
    val colors = MaterialTheme.colorScheme
    val tones = MaterialTheme.tones
    val (back, front) = when (status.tone) {
        StatusTone.NEW -> colors.primaryContainer to colors.onPrimaryContainer
        StatusTone.WAITING -> tones.ask to tones.onAsk
        StatusTone.DONE -> tones.goodContainer to tones.onGoodContainer
        StatusTone.FAILED -> colors.errorContainer to colors.onErrorContainer
    }
    val label = if (!status.booking) status.label else stringResource(
        when (status.label) {
            "confirmed" -> R.string.booking_confirmed
            "cancelled" -> R.string.booking_cancelled
            "option" -> R.string.booking_option
            else -> R.string.booking_pending
        },
    )
    Pill(label, back, front)
}

@Composable
private fun Items(controller: NodController, body: PresentationBody.Items) {
    var all by rememberSaveable { mutableStateOf(false) }
    val shown = if (all) body.items else body.items.take(SHORT_LIST)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        shown.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Item(controller, item, rank = if (body.ranked) index + 1 else null)
        }
        if (shown.size < body.items.size) {
            QuietButton(stringResource(R.string.show_all, body.items.size), onClick = { all = true }, flush = true)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Item(controller: NodController, item: ItemEntry, rank: Int?) {
    val context = LocalContext.current
    val missing = stringResource(R.string.no_app_for_this)
    val ask = LocalLinkAsker.current
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (rank != null) {
            Text(
                text = rank.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.widthIn(min = with(LocalDensity.current) { 12.sp.toDp() }),
            )
        }
        item.picture?.let {
            ChatPicture(controller, it.artifactId, it.alt, Modifier.width(72.dp), shape = MaterialTheme.shapes.small, maxHeight = 72.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.title, style = MaterialTheme.typography.labelLarge)
            Soft(item.sub)
            Soft(item.route)
            when {
                item.booking == "booked" -> StatusPill(StatusLabel(stringResource(R.string.flight_booked), StatusTone.DONE))
                item.booking == "unknown" -> StatusPill(StatusLabel(stringResource(R.string.flight_booking_unknown), StatusTone.WAITING))
                item.recommended -> StatusPill(StatusLabel(stringResource(R.string.flight_recommended), StatusTone.NEW))
            }
            if (item.bookingReference.isNotBlank()) Soft(stringResource(R.string.flight_reference, item.bookingReference))
            if (item.detail.isNotBlank()) Text(item.detail, style = MaterialTheme.typography.bodySmall)
            for (journey in item.journeys) JourneyView(journey)
            val inJourneys = item.journeys.flatMap { it.legs }
                .map { it.name.trim() to "${it.from} → ${it.to}".trim() }.toSet()
            for (fact in item.facts) {
                if ((fact.label.trim() to fact.value.trim()) in inJourneys) continue
                Text(
                    text = listOf(fact.label, fact.value).filter { it.isNotBlank() }.joinToString(": "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (item.warning.isNotBlank()) {
                Text(item.warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            val marks = listOf(item.badge).filter { it.isNotBlank() } + item.tags
            if (marks.isNotEmpty() || item.status != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    item.status?.let { StatusPill(it) }
                    for (mark in marks) {
                        Pill(
                            text = mark,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (item.url.isNotBlank()) QuietButton(stringResource(R.string.open), onClick = { ask(item.url) }, flush = true)
                item.place?.let { place ->
                    QuietButton(
                        text = stringResource(R.string.open_in_maps),
                        onClick = { if (!start(context, mapIntent(place))) controller.notice = missing },
                        flush = true,
                    )
                }
            }
        }
        if (item.value.isNotBlank()) {
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.width(IntrinsicSize.Max)) {
                Text(item.value, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.End)
                Soft(item.valueSub)
            }
        }
    }
}

@Composable
private fun Agenda(controller: NodController, items: List<ScheduleEntry>) {
    val context = LocalContext.current
    val missing = stringResource(R.string.no_app_for_this)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        var day = ""
        for (entry in items) {
            if (entry.day.isNotBlank() && entry.day != day) {
                day = entry.day
                Text(
                    text = day,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.width(56.dp)) {
                    Text(entry.start, style = MaterialTheme.typography.labelLarge)
                    Soft(entry.end)
                }
                Box(
                    Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .background(
                            when {
                                entry.clash -> MaterialTheme.colorScheme.error
                                entry.quiet -> MaterialTheme.colorScheme.outlineVariant
                                else -> MaterialTheme.colorScheme.primary
                            },
                            CircleShape,
                        ),
                )
                Column(Modifier.weight(1f)) {
                    Text(entry.title, style = MaterialTheme.typography.labelLarge)
                    Soft(entry.detail)
                }
                val named = day
                val time = remember(entry, named) { CalendarLogic.of(named, entry.start, entry.end) }
                if (time != null && !entry.quiet) {
                    BarIcon(R.drawable.ic_calendar, stringResource(R.string.add_to_calendar, entry.title), onClick = {
                        if (!start(context, calendarIntent(time, entry.title, entry.detail))) controller.notice = missing
                    })
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Facts(body: PresentationBody.Facts) {
    val context = LocalContext.current
    val ask = LocalLinkAsker.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        body.status?.let { StatusPill(it) }
        if (body.stats.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (stat in body.stats) {
                    Column {
                        Text(stat.value, style = MaterialTheme.typography.headlineSmall)
                        Soft(stat.label)
                        Soft(stat.sub)
                    }
                }
            }
        }
        for (fact in listOfNotNull(body.reference) + body.items) FactRow(context, fact)
        body.booking?.let { booking ->
            booking.rating?.let { RatingLine(context, it) }
            for (note in booking.notes) Text("• $note", style = MaterialTheme.typography.bodySmall)
            if (booking.alternatives.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(stringResource(R.string.booking_alternatives), style = MaterialTheme.typography.titleSmall)
                for (venue in booking.alternatives) BookingVenueView(context, venue, ask)
            }
        }
        body.action?.let { action ->
            QuietButton(
                text = action.label.ifBlank { stringResource(R.string.open) },
                onClick = { ask(action.url) },
                flush = true,
            )
        }
    }
}

@Composable
private fun RatingLine(context: Context, rating: BookingRating) {
    val number = remember { NumberFormat.getInstance() }
    val value = "${number.format(rating.value)} / ${number.format(rating.scale)}" +
        (rating.count?.let { " ($it)" } ?: "")
    FactRow(context, LabelValue(rating.sourceLabel.ifBlank { stringResource(R.string.booking_rating) }, value, rating.summary))
    if (rating.url.isNotBlank()) {
        val ask = LocalLinkAsker.current
        QuietButton(stringResource(R.string.open), onClick = { ask(rating.url) }, flush = true)
    }
}

@Composable
private fun BookingVenueView(context: Context, venue: BookingVenue, ask: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(venue.name, style = MaterialTheme.typography.labelLarge)
            venue.status?.let { StatusPill(it) }
        }
        for (fact in venue.facts) FactRow(context, fact)
        venue.rating?.let { RatingLine(context, it) }
        for (note in venue.notes) Text("• $note", style = MaterialTheme.typography.bodySmall)
        if (venue.url.isNotBlank()) QuietButton(stringResource(R.string.open), onClick = { ask(venue.url) }, flush = true)
    }
}

private fun dated(date: String, place: String): String =
    if (date.isBlank()) place else "${Moments.day(date)} $place".trim()

@Composable
private fun JourneyView(journey: TripJourney) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val head = listOf(journey.label, journey.duration).filter { it.isNotBlank() }.joinToString(", ")
        if (head.isNotBlank()) Text(head, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (journey.summary.isNotBlank()) Text(Moments.day(journey.summary), style = MaterialTheme.typography.labelLarge)
        for (leg in journey.legs) {
            val line = listOf(leg.name, listOf(dated(leg.fromDate, leg.from), dated(leg.toDate, leg.to)).filter { it.isNotBlank() }.joinToString(" → "))
                .filter { it.isNotBlank() }.joinToString(": ")
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall)
            val terminals = listOf(leg.fromTerminal, leg.toTerminal)
            if (terminals.any { it.isNotBlank() }) {
                Soft(stringResource(R.string.flight_terminals, terminals[0].ifBlank { "?" }, terminals[1].ifBlank { "?" }))
            }
            Soft(leg.detail)
            if (leg.operatedBy.isNotBlank()) Soft(stringResource(R.string.journey_operated_by, leg.operatedBy))
            for (stop in leg.stops) Soft(stringResource(R.string.journey_technical_stop) + ": " + stop)
            leg.connection?.let { connection ->
                val flags = buildList {
                    add(stringResource(R.string.journey_connection))
                    when (connection.airportChange) {
                        "yes" -> add(stringResource(R.string.journey_airport_change))
                        "unknown" -> add(stringResource(R.string.journey_airport_change_unknown))
                    }
                    when (connection.selfTransfer) {
                        "yes" -> add(stringResource(R.string.journey_self_transfer))
                        "unknown" -> add(stringResource(R.string.journey_self_transfer_unknown))
                    }
                }
                val text = (listOf(connection.duration) + flags + connection.details).filter { it.isNotBlank() }.joinToString(", ")
                if (text.isNotBlank()) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (connection.airportChange == "yes" || connection.selfTransfer == "yes") {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            if (leg.after.isNotBlank()) Soft(leg.after)
        }
    }
}

@Composable
private fun FactRow(context: Context, fact: LabelValue) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (fact.label.isNotBlank()) {
                Text(
                    text = fact.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = fact.value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (fact.strong) FontWeight.Bold else null,
            )
            Soft(fact.sub)
        }
        val contact = remember(fact) { ContactLogic.ofFact(fact.label, fact.value) }
        if (contact != null) {
            val ask = LocalLinkAsker.current
            val mail = contact.startsWith("mailto:")
            BarIcon(
                icon = if (mail) R.drawable.ic_mail else R.drawable.ic_call,
                label = stringResource(if (mail) R.string.contact_mail else R.string.contact_phone),
                onClick = { ask(contact) },
            )
        }
        if (fact.copy) {
            BarIcon(R.drawable.ic_copy, stringResource(R.string.copy_value, fact.label), onClick = {
                copySensitiveText(context, fact.label, ClipboardText.unmark(fact.value))
            })
        }
    }
}

@Composable
private fun Compare(controller: NodController, body: PresentationBody.Compare) {
    val colors = MaterialTheme.colorScheme
    val ask = LocalLinkAsker.current
    val scale = LocalDensity.current.fontScale
    val labelWidth = (104 * scale).dp
    val columnWidth = (132 * scale).dp
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(labelWidth))
            body.columns.forEachIndexed { index, column ->
                CompareCell(index == body.winner, columnWidth, top = true) {
                    column.picture?.let { picture ->
                        ChatPicture(controller, picture.artifactId, picture.alt, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, maxHeight = 72.dp)
                    }
                    Text(column.label, style = MaterialTheme.typography.labelLarge)
                    Soft(column.sub)
                    if (column.url.isNotBlank()) {
                        QuietButton(stringResource(R.string.open), onClick = { ask(column.url) }, flush = true)
                    }
                }
            }
        }
        for (row in body.rows) {
            Row(Modifier.height(IntrinsicSize.Min)) {
                Text(
                    text = row.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.width(labelWidth).padding(top = 9.dp, end = 8.dp),
                )
                body.columns.indices.forEach { index ->
                    CompareCell(index == body.winner, columnWidth) {
                        Text(
                            text = row.values.getOrNull(index).orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (index == row.best) FontWeight.Bold else null,
                        )
                    }
                }
            }
        }
    }
    if (body.verdict.isNotBlank()) Text(body.verdict, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun CompareCell(
    wins: Boolean,
    width: Dp,
    top: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = if (top) RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp) else RoundedCornerShape(0.dp)
    Column(
        Modifier
            .width(width)
            .fillMaxHeight()
            .background(if (wins) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) { content() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chart(body: PresentationBody.Chart, title: String) {
    val values = body.series.flatMap { it.points }.map { it.value }
    if (values.isEmpty()) return
    if (body.kind == "pie" || body.kind == "donut") {
        Shares(body)
        return
    }
    val top = maxOf(values.max(), 0.0)
    val bottom = minOf(values.min(), 0.0)
    val colors = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.tones.nod,
        MaterialTheme.colorScheme.error,
        MaterialTheme.colorScheme.outline,
    )
    val grid = MaterialTheme.colorScheme.outlineVariant
    val number = remember { NumberFormat.getInstance() }
    val summary = body.series.joinToString("; ") { series ->
        listOf(series.label, series.points.joinToString { "${it.label} ${number.format(it.value)}" })
            .filter { it.isNotBlank() }.joinToString(": ")
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Soft(listOf(number.format(top), body.unit).filter { it.isNotBlank() }.joinToString(" "))
        }
        Canvas(Modifier.fillMaxWidth().height(170.dp).semantics { contentDescription = "$title. $summary" }) {
            val span = (top - bottom).takeIf { it > 0 } ?: 1.0
            fun y(value: Double) = ((top - value) / span * size.height).toFloat()
            for (step in 0..2) {
                val at = size.height * step / 2f
                drawLine(grid, Offset(0f, at), Offset(size.width, at), strokeWidth = 1.dp.toPx())
            }
            if (body.kind == "line") {
                body.series.forEachIndexed { index, series -> drawSeries(series, colors[index % colors.size], ::y) }
            } else {
                val groups = body.series.maxOf { it.points.size }
                val slot = size.width / groups
                val bar = slot * 0.68f / body.series.size
                body.series.forEachIndexed { index, series ->
                    series.points.forEachIndexed { at, point ->
                        val from = y(maxOf(point.value, 0.0))
                        val to = y(minOf(point.value, 0.0))
                        drawRoundRect(
                            color = colors[index % colors.size],
                            topLeft = Offset(slot * at + slot * 0.16f + bar * index, from),
                            size = Size((bar - 2.dp.toPx()).coerceAtLeast(1f), (to - from).coerceAtLeast(1f)),
                            cornerRadius = CornerRadius(minOf(bar / 4, 5.dp.toPx())),
                        )
                    }
                }
            }
        }
        ChartLabels(body.series.maxByOrNull { it.points.size }?.points.orEmpty().map { it.label }, line = body.kind == "line")
        if (body.series.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                body.series.forEachIndexed { index, series ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(10.dp).background(colors[index % colors.size], CircleShape))
                        Soft(series.label)
                    }
                }
            }
        }
    }
}

/** Parts of a whole. Bars next to each other compare better on a phone than slices. */
@Composable
private fun Shares(body: PresentationBody.Chart) {
    val points = body.series.firstOrNull()?.points.orEmpty()
    val whole = points.sumOf { maxOf(it.value, 0.0) }.takeIf { it > 0 } ?: return
    val number = remember { NumberFormat.getInstance() }
    val percent = remember { NumberFormat.getPercentInstance() }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (point in points) {
            val share = (point.value / whole).coerceIn(0.0, 1.0)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(point.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    Soft("${number.format(point.value)} ${body.unit}".trim())
                    Text(percent.format(share), style = MaterialTheme.typography.labelLarge)
                }
                Box(
                    Modifier
                        .fillMaxWidth(share.toFloat().coerceAtLeast(0.01f))
                        .height(8.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
    }
}

private fun DrawScope.drawSeries(
    series: ChartSeries,
    color: Color,
    y: (Double) -> Float,
) {
    if (series.points.isEmpty()) return
    val step = if (series.points.size > 1) size.width / (series.points.size - 1) else 0f
    val path = Path()
    series.points.forEachIndexed { index, point ->
        val at = Offset(step * index, y(point.value))
        if (index == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
    }
    drawPath(path, color, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    if (series.points.size <= 12) {
        series.points.forEachIndexed { index, point -> drawCircle(color, 4.dp.toPx(), Offset(step * index, y(point.value))) }
    }
}

/** Every label stands under its bar or point. When they do not all fit, only every second or third is shown. */
@Composable
private fun ChartLabels(labels: List<String>, line: Boolean) {
    Layout(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
        content = {
            for (label in labels) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val placeables = measurables.map { it.measure(Constraints(maxWidth = width / 2)) }
        val slot = width.toFloat() / (if (line) labels.size - 1 else labels.size).coerceAtLeast(1)
        val widest = (placeables.maxOfOrNull { it.width } ?: 0) + 6.dp.toPx()
        val step = ceil(widest / slot).toInt().coerceAtLeast(1)
        layout(width, placeables.maxOfOrNull { it.height } ?: 0) {
            for (index in placeables.indices step step) {
                val centre = slot * if (line) index.toFloat() else index + 0.5f
                val placeable = placeables[index]
                placeable.placeRelative((centre - placeable.width / 2f).roundToInt().coerceIn(0, width - placeable.width), 0)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Draft(body: PresentationBody.Draft) {
    val context = LocalContext.current
    val ask = LocalLinkAsker.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val status = when (body.status) {
            "sent" -> StatusLabel(stringResource(R.string.draft_sent), StatusTone.DONE)
            "scheduled" -> StatusLabel(stringResource(R.string.draft_scheduled), StatusTone.WAITING)
            else -> StatusLabel(stringResource(R.string.draft_waiting), StatusTone.NEW)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(status)
            Soft(listOf(body.via, body.time).filter { it.isNotBlank() }.joinToString(", "))
        }
        if (body.from.isNotBlank()) FactRow(context, LabelValue(stringResource(R.string.draft_from), body.from))
        if (body.to.isNotEmpty()) FactRow(context, LabelValue(stringResource(R.string.draft_to), body.to.joinToString()))
        if (body.cc.isNotEmpty()) FactRow(context, LabelValue(stringResource(R.string.draft_cc), body.cc.joinToString()))
        if (body.subject.isNotBlank()) Text(body.subject, style = MaterialTheme.typography.titleSmall)
        if (body.body.isNotBlank()) Text(body.body, style = MaterialTheme.typography.bodyMedium)
        if (body.attachments.isNotEmpty()) {
            FactRow(context, LabelValue(stringResource(R.string.draft_attachments), body.attachments.joinToString()))
        }
        // What Nod sends may differ from this card, so sending stays where the whole mail can be read (ACT-13).
        if (body.isWaiting) Soft(stringResource(R.string.draft_read_only))
        if (body.open.isNotBlank()) QuietButton(stringResource(R.string.open), onClick = { ask(body.open) }, flush = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Sources(presentation: Presentation) {
    if (presentation.sources.isEmpty() && presentation.asOf.isBlank()) return
    val ask = LocalLinkAsker.current
    Column {
        Soft(presentation.asOf)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (source in presentation.sources) {
                QuietButton(
                    text = source.label.ifBlank { ClipboardText.mark(source.url.removePrefix("https://").substringBefore('/')) },
                    onClick = { ask(source.url) },
                )
            }
        }
    }
}

private const val SHORT_LIST = 5
