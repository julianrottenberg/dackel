package nod.client.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ClipboardText
import nod.client.logic.DayWords
import nod.client.logic.FormProblem
import nod.client.logic.Moments
import nod.client.logic.Rhythms
import nod.client.logic.ScheduleForm
import nod.client.logic.ScheduleForms
import nod.client.logic.Timing
import nod.client.logic.Zones
import nod.client.logic.timeFormat
import nod.client.model.ScheduleRun
import nod.client.ui.components.BarIcon
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.Pill
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.theme.tones
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

/** Making a schedule or changing one, with the runs it had. Nothing is sent before Save. */
@Composable
internal fun ScheduleScreen(controller: NodController) {
    val editor = controller.scheduleEditor
    val schedule = editor.schedule
    val form = editor.form
    val problems = editor.problems
    val words = dayWords()
    val models = controller.setup.helpers.models
    var pickingModel by remember { mutableStateOf(false) }
    LaunchedEffect(models.loading, models.data, models.error) {
        if (!models.loading && models.data == null && models.error != null) pickingModel = false
    }
    val title = schedule?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.schedule_new)
    SetupFrame(controller, title) { padding ->
        SetupColumn(padding) {
            editor.draft?.let { draft ->
                NotePanel(stringResource(R.string.schedule_draft_text))
                if (draft.omittedSensitive) NotePanel(stringResource(R.string.schedule_draft_secrets))
                if (draft.hasAttachments) NotePanel(stringResource(R.string.schedule_draft_files))
            }
            PlainField(
                value = form.title,
                label = stringResource(R.string.schedule_field_title),
                problem = if (FormProblem.TITLE in problems) stringResource(R.string.schedule_problem_title) else null,
                keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                enabled = !editor.saving,
                onChange = { text -> editor.change { it.copy(title = text) } },
            )
            OutlinedTextField(
                value = form.prompt,
                onValueChange = { text -> editor.change { it.copy(prompt = text) } },
                label = { Text(stringResource(R.string.schedule_field_prompt)) },
                supportingText = {
                    Text(
                        if (FormProblem.PROMPT in problems) {
                            stringResource(R.string.schedule_problem_prompt)
                        } else {
                            stringResource(R.string.schedule_field_prompt_hint)
                        },
                    )
                },
                isError = FormProblem.PROMPT in problems,
                enabled = !editor.saving,
                minLines = 3,
                maxLines = 10,
                shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().semantics { contentDataType = ContentDataType.None },
            )
            if (schedule == null) Who(controller, form, enabled = !editor.saving)
            SectionLabel(stringResource(R.string.schedule_when))
            Timings(form.timing, enabled = !editor.saving) { timing -> editor.change { it.copy(timing = timing) } }
            TimingDetails(editor, form, problems)
            Summary(editor, form, words)
            ZoneRow(
                value = form.timeZone,
                enabled = !editor.saving,
                problem = if (FormProblem.ZONE in problems) stringResource(R.string.schedule_problem_zone) else null,
            ) { zone -> editor.change { it.copy(timeZone = zone) } }
            SectionLabel(stringResource(R.string.schedule_model))
            Panel(padding = PaddingValues(vertical = 6.dp)) {
                ModelRow(
                    view = models.data,
                    selection = form.model,
                    enabled = !editor.saving,
                    failed = models.error,
                    unsetText = stringResource(R.string.schedule_model_as_usual),
                    loading = models.loading,
                    openWithoutView = true,
                    onOpen = {
                        if (models.data == null) models.refresh()
                        pickingModel = true
                    },
                )
                ModelEfforts(models.data, form.model, enabled = !editor.saving) { chosen ->
                    editor.change { it.copy(model = chosen) }
                }
                if (models.data == null && models.error != null) {
                    QuietButton(
                        text = stringResource(R.string.retry),
                        onClick = {
                            pickingModel = true
                            models.refresh()
                        },
                        enabled = !models.loading,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            editor.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            MainButton(
                text = stringResource(if (schedule == null) R.string.schedule_create else R.string.save),
                onClick = editor::save,
                busy = editor.saving,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
            if (schedule != null) Runs(editor, words)
        }
    }
    val modelsView = models.data
    if (pickingModel && modelsView != null) {
        ModelPicker(
            view = modelsView,
            chosen = form.model,
            onClose = { pickingModel = false },
            asUsual = stringResource(R.string.schedule_model_as_usual),
            onAsUsual = { editor.change { it.copy(model = null) } },
        ) { chosen -> editor.change { it.copy(model = chosen) } }
    }
}

/** A new schedule may belong to a helper; it stays in that helper's chat. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Who(controller: NodController, form: ScheduleForm, enabled: Boolean) {
    val bots = controller.appState?.bots.orEmpty()
    if (bots.isEmpty()) return
    SectionLabel(stringResource(R.string.schedule_who))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Choice(stringResource(R.string.chat_title_nod), form.botId == null, enabled) {
            controller.scheduleEditor.change { it.copy(botId = null) }
        }
        for (bot in bots) {
            val name = ClipboardText.mark(bot.name.ifBlank { stringResource(R.string.quick_helper) })
            Choice(name, form.botId == bot.id, enabled) { controller.scheduleEditor.change { it.copy(botId = bot.id) } }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Timings(chosen: Timing, enabled: Boolean, onChoose: (Timing) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (timing in Timing.entries) Choice(stringResource(timingName(timing)), chosen == timing, enabled) { onChoose(timing) }
    }
}

private fun timingName(timing: Timing): Int = when (timing) {
    Timing.ONCE -> R.string.timing_once
    Timing.DAILY -> R.string.timing_daily
    Timing.WEEKDAYS -> R.string.timing_weekdays
    Timing.WEEKLY -> R.string.timing_weekly
    Timing.MONTHLY -> R.string.timing_monthly
    Timing.HOURLY -> R.string.timing_hourly
    Timing.CUSTOM -> R.string.timing_custom
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        shape = MaterialTheme.shapes.small,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
        modifier = Modifier.heightIn(min = 48.dp).widthIn(max = 220.dp),
    )
}

/** The parts of the timing that the chosen kind needs, and no others. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimingDetails(editor: ScheduleEditor, form: ScheduleForm, problems: Set<FormProblem>) {
    val enabled = !editor.saving
    when (form.timing) {
        Timing.CUSTOM -> PlainField(
            value = form.cron,
            label = stringResource(R.string.schedule_cron),
            hint = stringResource(R.string.schedule_cron_hint),
            problem = if (FormProblem.CRON in problems) stringResource(R.string.schedule_problem_cron) else null,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            enabled = enabled,
            onChange = { text -> editor.change { it.copy(cron = text) } },
        )
        Timing.HOURLY -> Stepper(
            label = stringResource(R.string.schedule_minute),
            value = form.minute,
            shown = "%02d".format(form.minute),
            range = 0..59,
            step = 5,
            enabled = enabled,
        ) { minute -> editor.change { it.copy(minute = minute) } }
        else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (form.timing == Timing.ONCE) {
                DateRow(form.date, enabled, FormProblem.PAST in problems) { date -> editor.change { it.copy(date = date) } }
            }
            TimeRow(form.hour, form.minute, enabled) { hour, minute -> editor.change { it.copy(hour = hour, minute = minute) } }
            if (form.timing == Timing.WEEKLY) {
                val locale = LocalConfiguration.current.locales[0]
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (day in DayOfWeek.entries) {
                        val cronDay = day.value % 7
                        Choice(day.getDisplayName(TextStyle.SHORT_STANDALONE, locale), form.weekday == cronDay, enabled) {
                            editor.change { it.copy(weekday = cronDay) }
                        }
                    }
                }
            }
            if (form.timing == Timing.MONTHLY) {
                Stepper(
                    label = stringResource(R.string.schedule_month_day),
                    value = form.monthDay,
                    shown = form.monthDay.toString(),
                    range = 1..31,
                    step = 1,
                    enabled = enabled,
                ) { day -> editor.change { it.copy(monthDay = day) } }
            }
        }
    }
}

/** A row that names a value and opens a picker for it. */
@Composable
internal fun PickRow(label: String, value: String, enabled: Boolean, problem: String? = null, onClick: () -> Unit) {
    Panel(padding = PaddingValues(start = 16.dp, end = 8.dp)) {
        Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(label, style = MaterialTheme.typography.bodyMedium)
                problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(value, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimeRow(hour: Int, minute: Int, enabled: Boolean, label: String = stringResource(R.string.schedule_time), onPick: (Int, Int) -> Unit) {
    val context = LocalContext.current
    val twentyFour = remember { DateFormat.is24HourFormat(context) }
    var open by remember { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val shown = LocalTime.of(hour, minute).format(timeFormat(locale, twentyFour))
    PickRow(label, shown, enabled) { open = true }
    if (open) {
        val state = rememberTimePickerState(initialHour = hour, initialMinute = minute, is24Hour = twentyFour)
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = { TimeInput(state) },
            confirmButton = {
                TextButton(onClick = {
                    open = false
                    onPick(state.hour, state.minute)
                }) { Text(stringResource(R.string.done)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateRow(date: LocalDate, enabled: Boolean, past: Boolean, onPick: (LocalDate) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val shown = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    val problem = if (past) stringResource(R.string.schedule_problem_past) else null
    PickRow(stringResource(R.string.schedule_date), shown, enabled, problem) { open = true }
    if (open) {
        val today = remember { LocalDate.now() }
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = remember(today) {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                        !Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate().isBefore(today)

                    override fun isSelectableYear(year: Int): Boolean = year >= today.year
                }
            },
        )
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    open = false
                    state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                }) { Text(stringResource(R.string.done)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(state) }
    }
}

/** A number with a button on each side. */
@Composable
private fun Stepper(label: String, value: Int, shown: String, range: IntRange, step: Int, enabled: Boolean, onChange: (Int) -> Unit) {
    Panel(padding = PaddingValues(start = 16.dp, end = 4.dp)) {
        Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            BarIcon(
                R.drawable.ic_remove,
                stringResource(R.string.schedule_less),
                onClick = { onChange((value - step).coerceAtLeast(range.first)) },
                enabled = enabled && value > range.first,
            )
            Text(shown, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 36.dp))
            BarIcon(
                R.drawable.ic_add,
                stringResource(R.string.schedule_more),
                onClick = { onChange((value + step).coerceAtMost(range.last)) },
                enabled = enabled && value < range.last,
            )
        }
    }
}

/** The timing in words, and when it runs next. */
@Composable
private fun Summary(editor: ScheduleEditor, form: ScheduleForm, words: DayWords) {
    val schedule = editor.schedule
    val once = form.timing == Timing.ONCE
    val locale = LocalConfiguration.current.locales[0]
    val rhythm = if (once) {
        val at = zoned(form.timeZone, words) { day, zone -> Moments.full(ScheduleForms.runAt(form), words, day, zone) }
        stringResource(R.string.rhythm_once, at)
    } else {
        val found = rhythmWords(Rhythms.of(ScheduleForms.cron(form).orEmpty(), locale, words.twentyFour))
        Zones.other(form.timeZone)?.let { stringResource(R.string.time_in_zone, found, it.id) } ?: found
    }
    val next = editor.nextRun
        ?.let { run -> zoned(form.timeZone, words) { day, zone -> Moments.full(run, words, day, zone) } }
        ?.takeIf { it.isNotBlank() }
    val line = when {
        schedule != null && !schedule.enabled -> stringResource(R.string.schedule_paused)
        next != null -> stringResource(R.string.schedule_next, next)
        once -> ""
        schedule == null || !ScheduleForms.previewable(form, schedule) -> stringResource(R.string.schedule_next_after_save)
        else -> ""
    }
    Panel(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Text(rhythm, style = MaterialTheme.typography.titleSmall)
        if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun Runs(editor: ScheduleEditor, words: DayWords) {
    SectionLabel(stringResource(R.string.schedule_runs), Modifier.padding(top = 8.dp))
    val runs = editor.runs
    val failed = editor.runsError
    when {
        failed != null -> Column {
            Text(stringResource(R.string.schedule_runs_failed), style = MaterialTheme.typography.bodyMedium)
            Text(failed, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            QuietButton(stringResource(R.string.retry), onClick = editor::loadRuns, flush = true)
        }
        runs == null -> Text(
            stringResource(R.string.quick_connecting),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        runs.isEmpty() -> Text(
            stringResource(R.string.schedule_runs_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> for (run in runs) RunCard(editor, run, words)
    }
}

@Composable
private fun RunCard(editor: ScheduleEditor, run: ScheduleRun, words: DayWords) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow, contentColor = colors.onSurface) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 12.dp, bottom = if (run.messageId != null) 2.dp else 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = Moments.full(run.scheduledFor.ifBlank { run.createdAt }, words),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                RunPill(run.status)
            }
            val text = run.preview.ifBlank { if (run.quiet) stringResource(R.string.run_quiet) else "" }
            if (text.isNotBlank()) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            run.error?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (run.messageId != null) QuietButton(stringResource(R.string.run_show), onClick = { editor.showRun(run) }, flush = true)
        }
    }
}

@Composable
private fun RunPill(status: String) {
    val colors = MaterialTheme.colorScheme
    when (status) {
        "succeeded" -> Pill(stringResource(R.string.task_done), MaterialTheme.tones.goodContainer, MaterialTheme.tones.onGoodContainer)
        "failed" -> Pill(stringResource(R.string.task_failed), colors.errorContainer, colors.onErrorContainer)
        "cancelled" -> Pill(stringResource(R.string.task_cancelled), colors.surfaceContainerHigh, colors.onSurfaceVariant)
        "waiting" -> Pill(stringResource(R.string.run_waiting), colors.tertiaryContainer, colors.onTertiaryContainer)
        "running" -> Pill(stringResource(R.string.run_running), colors.secondaryContainer, colors.onSecondaryContainer)
        else -> Pill(stringResource(R.string.run_queued), colors.surfaceContainerHigh, colors.onSurfaceVariant)
    }
}
