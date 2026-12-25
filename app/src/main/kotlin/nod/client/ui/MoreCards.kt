package nod.client.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nod.client.R
import nod.client.logic.CardLogic
import nod.client.logic.Moments
import nod.client.logic.ScheduleRunLink
import nod.client.model.DiagramNode
import nod.client.model.PresentationBody
import nod.client.model.SeatSection
import nod.client.model.SeatSpot
import nod.client.model.StatusLabel
import nod.client.model.StatusTone
import nod.client.ui.components.QuietButton

/** Nod's own page about a server that does not sleep. */
private const val KEEP_RUNNING = "https://nod.n8n.io/docs/deploy/self-host/"

/** Cards added with Nod 0.11: schedule runs, seats, diagrams, apps and bug reports. */
@Composable
internal fun ScheduleRunCard(controller: NodController, body: PresentationBody.ScheduleRun) {
    val words = dayWords()
    val status = if (body.outcome == "failed") {
        StatusLabel(stringResource(R.string.schedule_run_failed), StatusTone.FAILED)
    } else {
        StatusLabel(stringResource(R.string.schedule_run_ran), StatusTone.DONE)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusPill(status)
        val due = Moments.full(body.dueAt, words)
        if (due.isNotBlank()) Soft(stringResource(R.string.schedule_run_due, due))
        val started = Moments.full(body.startedAt, words)
        if (started.isNotBlank()) Soft(stringResource(R.string.schedule_run_started, started))
        if (body.skipped.isNotEmpty()) {
            Text(stringResource(R.string.schedule_run_skipped), style = MaterialTheme.typography.titleSmall)
            for (skip in body.skipped) {
                val whenText = Moments.full(skip.at, words).ifBlank { skip.at }
                val reason = when (skip.reason) {
                    "stopped" -> stringResource(R.string.schedule_run_skip_stopped)
                    "paused" -> stringResource(R.string.schedule_run_skip_paused)
                    "instruction" -> stringResource(R.string.schedule_run_skip_instruction)
                    else -> skip.reason
                }
                Soft(listOf(whenText, reason).filter { it.isNotBlank() }.joinToString(": "))
            }
        }
        if (body.reason.isNotBlank()) {
            Column {
                Text(stringResource(R.string.schedule_run_reason), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(body.reason, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (body.outcome == "failed" && body.acted) {
            Text(stringResource(R.string.schedule_run_acted), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        val next = Moments.full(body.nextRunAt, words)
        if (next.isNotBlank()) Text(stringResource(R.string.schedule_run_next, next), style = MaterialTheme.typography.bodySmall)
        val link = CardLogic.scheduleRunLink(body.link)
        if (link != null) {
            val label = stringResource(
                when (link) {
                    ScheduleRunLink.SERVER -> R.string.schedule_run_link_server
                    ScheduleRunLink.MODELS -> R.string.schedule_run_link_models
                    ScheduleRunLink.USAGE -> R.string.schedule_run_link_usage
                },
            )
            val ask = LocalLinkAsker.current
            val route = when (link) {
                ScheduleRunLink.SERVER -> null
                ScheduleRunLink.MODELS -> Route.Setup(SetupPage.MODELS)
                ScheduleRunLink.USAGE -> Route.Setup(SetupPage.USAGE)
            }
            QuietButton(label, onClick = { if (route == null) ask(KEEP_RUNNING) else controller.open(route) }, flush = true)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SeatsCard(body: PresentationBody.Seats) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val flight = listOf(body.flight, body.aircraft).filter { it.isNotBlank() }.joinToString(", ")
        if (flight.isNotBlank()) Soft(flight)
        if (body.coverage.isNotBlank()) Soft(body.coverage)
        if (body.recommendedSeat.isNotBlank()) {
            Text(stringResource(R.string.seats_recommended, body.recommendedSeat), style = MaterialTheme.typography.titleSmall)
            val seat = body.sections.firstOrNull { it.id == body.recommendedSectionId }
                ?.rows.orEmpty().flatMap { row -> row.groups.flatten().filterNotNull() }
                .firstOrNull { it.label == body.recommendedSeat }
            seat?.let { Soft(listOf(it.price, it.note).filter { text -> text.isNotBlank() }.joinToString(", ")) }
        }
        for (section in body.sections) {
            SectionSeats(section, body.recommendedSectionId, body.recommendedSeat)
        }
        if (body.sections.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (status in listOf("available", "unavailable", "unknown")) SeatKey(status)
            }
        }
    }
}

@Composable
private fun SectionSeats(section: SeatSection, recommendedSection: String, recommendedSeat: String) {
    val title = listOf(section.name, section.deck).filter { it.isNotBlank() }.joinToString(", ")
    if (title.isNotBlank()) Text(title, style = MaterialTheme.typography.titleSmall)
    // Never wrapped: the place in the row says window, middle or aisle. All rows move together.
    Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in section.rows) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = row.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = with(LocalDensity.current) { 22.sp.toDp() }),
                )
                row.groups.forEachIndexed { index, group ->
                    // The aisle
                    if (index > 0) Spacer(Modifier.width(14.dp))
                    for (seat in group) {
                        if (seat == null) {
                            Spacer(Modifier.width(seatWidth()))
                        } else {
                            val recommended = section.id == recommendedSection && seat.label == recommendedSeat
                            SeatChip(seat, recommended)
                        }
                    }
                }
            }
        }
    }
}

/** Seats and gaps are equally wide, whatever the size of the letters. */
@Composable
private fun seatWidth(): Dp = with(LocalDensity.current) { 34.sp.toDp() }

@Composable
private fun seatWord(status: String): String = stringResource(
    when (status) {
        "available" -> R.string.seats_available
        "unavailable" -> R.string.seats_unavailable
        else -> R.string.seats_unknown
    },
)

/** The color behind a seat and the one of its letters. */
@Composable
private fun seatColors(status: String): Pair<Color, Color> {
    val colors = MaterialTheme.colorScheme
    return when (status) {
        "available" -> colors.primaryContainer to colors.onPrimaryContainer
        "unavailable" -> colors.surfaceContainerHigh to colors.onSurfaceVariant
        else -> Color.Transparent to colors.onSurfaceVariant
    }
}

@Composable
private fun SeatKey(status: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = seatColors(status).first,
            border = if (status == "unknown") BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
            modifier = Modifier.size(14.dp),
        ) {}
        Soft(seatWord(status))
    }
}

@Composable
private fun SeatChip(seat: SeatSpot, recommended: Boolean) {
    val colors = MaterialTheme.colorScheme
    val (back, front) = if (recommended) colors.primary to colors.onPrimary else seatColors(seat.status)
    val status = seatWord(seat.status)
    val description = listOf(seat.label, status, if (recommended) stringResource(R.string.flight_recommended) else "", seat.price, seat.note).filter { it.isNotBlank() }.joinToString(", ")
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = back,
        contentColor = front,
        border = if (seat.status == "unknown" && !recommended) BorderStroke(1.dp, colors.outlineVariant) else null,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        Text(
            text = seat.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (recommended) FontWeight.Bold else null,
            textDecoration = if (seat.status == "unavailable") TextDecoration.LineThrough else null,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.widthIn(min = seatWidth()).padding(horizontal = 5.dp, vertical = 6.dp),
        )
    }
}

@Composable
internal fun DiagramCard(body: PresentationBody.Diagram) {
    val labels = body.nodes.associate { it.id to it.label.ifBlank { it.id } }
    val nodesWord = stringResource(R.string.diagram_nodes)
    val edgesWord = stringResource(R.string.diagram_edges)
    val nodesText = body.nodes.joinToString("; ") { node ->
        listOf(node.label, node.detail).filter { it.isNotBlank() }.joinToString(", ")
    }
    val edgesText = body.edges.joinToString("; ") { edge ->
        val from = labels[edge.from] ?: edge.from
        val to = labels[edge.to] ?: edge.to
        listOf(from, "→", to, edge.label.takeIf { it.isNotBlank() }?.let { "($it)" }.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" ")
    }
    val spoken = buildString {
        append(nodesWord).append(": ").append(nodesText)
        if (edgesText.isNotBlank()) append(". ").append(edgesWord).append(": ").append(edgesText)
    }
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (node in body.nodes) DiagramNodeBox(node)
        if (body.edges.isNotEmpty()) {
            for (edge in body.edges) {
                val from = labels[edge.from] ?: edge.from
                val to = labels[edge.to] ?: edge.to
                Text(
                    text = listOf(from, "→", to, edge.label.takeIf { it.isNotBlank() }?.let { "($it)" }.orEmpty())
                        .filter { it.isNotBlank() }.joinToString(" "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiagramNodeBox(node: DiagramNode) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(node.label, style = MaterialTheme.typography.labelLarge)
            Soft(node.detail)
        }
    }
}

@Composable
internal fun AppsCard(controller: NodController, body: PresentationBody.Apps) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.apps_connect_hint), style = MaterialTheme.typography.bodyMedium)
        for (service in body.services) {
            Text(appServiceName(service), style = MaterialTheme.typography.titleSmall)
        }
        QuietButton(stringResource(R.string.apps_open), onClick = { controller.open(Route.Setup(SetupPage.APPS)) }, flush = true)
    }
}

/** "google_calendar" becomes "Google Calendar". */
internal fun appServiceName(slug: String): String = slug.split('_').filter { it.isNotBlank() }.joinToString(" ") { word ->
    word.replaceFirstChar { it.titlecase() }
}

@Composable
internal fun BugReportCard(body: PresentationBody.BugReport) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (body.summary.isNotBlank()) Text(body.summary, style = MaterialTheme.typography.bodyMedium)
        Soft(stringResource(R.string.bug_report_hint))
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
