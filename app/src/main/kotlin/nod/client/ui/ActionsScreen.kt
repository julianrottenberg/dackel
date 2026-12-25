package nod.client.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ActionFilter
import nod.client.logic.DayWords
import nod.client.logic.Moments
import nod.client.model.Usage
import nod.client.model.UsageEntry
import nod.client.model.UsageStep
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton

@Composable
internal fun weekLine(usage: Usage): String = stringResource(
    R.string.usage_week,
    pluralStringResource(R.plurals.usage_requests, usage.weekThings, usage.weekThings),
    pluralStringResource(R.plurals.usage_actions, usage.weekActions, usage.weekActions),
)

@StringRes
private fun filterName(filter: ActionFilter): Int = when (filter) {
    ActionFilter.ALL -> R.string.actions_all
    ActionFilter.CHANGED -> R.string.actions_changed
    ActionFilter.APPROVED -> R.string.actions_approved
    ActionFilter.FAILED -> R.string.actions_failed
}

/** What Nod did, why it was allowed to, and every step of it. It only shows; nothing can be undone here. */
@Composable
internal fun ActionsScreen(controller: NodController) {
    val setup = controller.setup
    var filter by rememberSaveable { mutableStateOf(ActionFilter.ALL) }
    LaunchedEffect(Unit) { setup.loadUsage() }
    SetupFrame(controller, stringResource(R.string.actions_title)) { padding ->
        DeskBody(setup.usage, Modifier.padding(padding)) { usage ->
            val words = dayWords()
            val all = (usage.page.entries + setup.older).distinctBy { it.id }
            val entries = all.filter(filter::shows)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = listSpace(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "week") {
                    Text(
                        text = weekLine(usage),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                item(key = "filters") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (item in ActionFilter.entries) TypeChip(stringResource(filterName(item)), item == filter) { filter = item }
                    }
                }
                if (entries.isEmpty()) {
                    val words = when {
                        all.isEmpty() -> R.string.usage_empty
                        setup.moreUsage -> R.string.actions_none_yet
                        else -> R.string.actions_none
                    }
                    item(key = "none") { NotePanel(stringResource(words)) }
                }
                items(entries, key = { "entry-${it.id}" }) { EntryRow(setup, it, words) }
                if (setup.moreUsage) {
                    item(key = "older") {
                        Box(Modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
                            if (setup.olderBusy) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            } else {
                                QuietButton(stringResource(R.string.usage_earlier), onClick = setup::loadOlderUsage)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The same log for one answer, opened from the answer itself. */
@Composable
internal fun StepsScreen(controller: NodController, route: Route.Steps) {
    SetupFrame(controller, stringResource(R.string.steps_title)) { padding ->
        SetupColumn(padding) {
            NotePanel(stringResource(R.string.steps_text))
            Panel { Steps(controller.setup, route.turnId) }
        }
    }
}

/** The log of one entry. It is read only when the owner asks for it. */
@Composable
private fun Steps(setup: NodSetup, entryId: String) {
    val log = setup.stepLogs[entryId]
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        log?.steps?.forEach { StepRow(it) }
        if (log?.read == true && log.steps.isEmpty()) {
            Text(stringResource(R.string.actions_no_steps), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (log?.error != null) Text(log.error, style = MaterialTheme.typography.bodySmall, color = colors.error)
        when {
            log?.busy == true -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            log == null || !log.read -> QuietButton(stringResource(R.string.actions_steps), onClick = { setup.loadSteps(entryId) })
            log.more -> QuietButton(stringResource(R.string.actions_more_steps), onClick = { setup.loadSteps(entryId) })
        }
    }
}

@Composable
private fun StepRow(step: UsageStep) {
    val colors = MaterialTheme.colorScheme
    val color = if (step.failed) colors.error else colors.onSurface
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(Moments.clock(step.at, twentyFour = phoneUses24Hours()), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f)) {
            Text(step.text, style = MaterialTheme.typography.bodySmall, color = color)
            if (step.command != null) {
                Text(
                    text = step.command,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurfaceVariant,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (step.failed) Text(stringResource(R.string.actions_step_failed), style = MaterialTheme.typography.labelSmall, color = color)
            val reason = reasonOf(step.because, step.quote)
            if (reason.isNotBlank()) Text(reason, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

@StringRes
private fun sourceName(source: String): Int? = when (source) {
    "task" -> R.string.usage_source_task
    "started" -> R.string.usage_source_started
    "schedule" -> R.string.usage_source_schedule
    "check" -> R.string.usage_source_check
    else -> null
}

@Composable
private fun EntryRow(setup: NodSetup, entry: UsageEntry, words: DayWords) {
    var open by rememberSaveable(entry.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    EntryCard(onOpen = { open = !open }) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(entry.title, style = MaterialTheme.typography.titleSmall, maxLines = if (open) Int.MAX_VALUE else 2)
                Text(
                    text = listOfNotNull(Moments.full(entry.at, words), sourceName(entry.source)?.let { stringResource(it) })
                        .filter { it.isNotBlank() }.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (entry.error != null) Text(entry.error, style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
            Text(priceOf(entry), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (entry.actions.isEmpty() && entry.error == null) {
                    Text(stringResource(R.string.usage_no_actions), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                for (action in entry.actions) {
                    Column {
                        Text(action.text, style = MaterialTheme.typography.bodyMedium)
                        val reason = reasonOf(action.because, action.quote)
                        if (reason.isNotBlank()) Text(reason, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                Steps(setup, entry.id)
            }
        }
        val count = entry.actions.count { !it.read }
        if (!open && count > 0) {
            Text(
                text = pluralStringResource(R.plurals.usage_actions, count, count),
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun priceOf(entry: UsageEntry): String = when {
    entry.costUsd != null -> money(entry.costUsd)
    entry.pricing == "plan" -> stringResource(R.string.usage_by_plan)
    entry.pricing == "unpriced" -> stringResource(R.string.usage_no_price)
    else -> ""
}

/** Why Nod was allowed to do it. */
@Composable
private fun reasonOf(because: String, quote: String): String = when (because) {
    "asked" -> stringResource(R.string.because_asked)
    "approved" -> stringResource(R.string.because_approved)
    "scheduleApproval" -> stringResource(R.string.because_schedule_approved)
    "message" -> stringResource(R.string.because_message, quote)
    "schedule" -> stringResource(R.string.because_schedule, quote)
    "standing" -> stringResource(R.string.because_standing, quote)
    "rule" -> stringResource(R.string.because_rule, quote)
    else -> ""
}
