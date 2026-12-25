package nod.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.data.NotificationMode
import nod.client.logic.ClipboardText
import nod.client.logic.DayWords
import nod.client.logic.Moments
import nod.client.logic.TaskStory
import nod.client.logic.TaskStoryRow
import nod.client.model.NodTask
import nod.client.model.TaskCommand
import nod.client.model.TaskDetail
import nod.client.notify.LiveTask
import nod.client.ui.components.BarIcon
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.theme.CodeFont

/** One task: how it stands, what happened in it step by step, and the way on from here. */
@Composable
internal fun TaskScreen(controller: NodController, id: String) {
    val tasks = controller.setup.tasks
    // When Nod says the task moved on, its story is read again.
    val now = controller.appState?.tasks?.firstOrNull { it.id == id }
    LaunchedEffect(id, now?.status, now?.updatedAt) { tasks.load(id) }
    var renaming by rememberSaveable(id) { mutableStateOf(false) }
    val title = tasks.desk.data?.task?.takeIf { it.id == id }?.title
    if (renaming && title != null) RenameDialog(title, onClose = { renaming = false }, onRename = tasks::rename)
    SetupFrame(
        controller = controller,
        title = stringResource(R.string.task_page_title),
        actions = {
            if (title != null) BarIcon(R.drawable.ic_edit, stringResource(R.string.task_rename), onClick = { renaming = true })
        },
    ) { padding ->
        DeskBody(tasks.desk, Modifier.padding(padding), onRefresh = tasks.desk::refresh) { detail ->
            if (detail.task.id == id) SetupColumn(PaddingValues()) { Story(controller, detail) }
        }
    }
}

@Composable
private fun Story(controller: NodController, detail: TaskDetail) {
    val task = detail.task
    val words = dayWords()
    Head(detail, words)
    Ways(controller, task)
    if (detail.fromSchedule) Soft(stringResource(R.string.task_from_schedule))
    if (task.steps.isNotEmpty()) Plan(task)
    // Nod gives a model of its own only to a task with a session of its own, as its web page does.
    if (task.isOpen && detail.hasWork) OwnModel(controller, task)
    SectionLabel(stringResource(R.string.task_happened))
    // The reason stands above in the owner's language.
    val rows = TaskStory.rows(detail.events.filter { stopReason(task) == null || it.id != "${task.id}:stopped" })
    if (rows.isEmpty()) Soft(stringResource(R.string.task_nothing_yet))
    for (row in rows) Happened(controller, row, words)
    Commands(controller.setup.tasks, words)
}

@Composable
private fun RenameDialog(title: String, onClose: () -> Unit, onRename: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(title) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.task_rename)) },
        text = {
            PlainField(text, stringResource(R.string.task_name)) { text = it.replace('\n', ' ').take(TaskPage.MAX_TITLE) }
        },
        confirmButton = {
            QuietButton(stringResource(R.string.save), enabled = text.isNotBlank(), onClick = {
                onClose()
                onRename(text)
            })
        },
        dismissButton = { QuietButton(stringResource(R.string.cancel), onClick = onClose) },
    )
}

/** An open task may run on a model of its own. The list of models is read when the owner asks for it. */
@Composable
private fun OwnModel(controller: NodController, task: NodTask) {
    val models = controller.setup.helpers.models
    val tasks = controller.setup.tasks
    var picking by remember(task.id) { mutableStateOf(false) }
    val free = "model" !in tasks.desk.busy
    SectionLabel(stringResource(R.string.task_model))
    Panel(padding = PaddingValues(0.dp)) {
        ModelRow(
            view = models.data,
            selection = task.model,
            enabled = free,
            failed = models.error,
            unsetText = stringResource(R.string.task_model_usual),
            loading = models.loading,
            openWithoutView = true,
            onOpen = {
                picking = true
                if (models.data == null) models.refresh()
            },
        )
        ModelEfforts(models.data, task.model, enabled = free, onChange = tasks::chooseModel)
    }
    val view = models.data
    if (picking && view != null) {
        ModelPicker(
            view = view,
            chosen = task.model,
            onClose = { picking = false },
            asUsual = stringResource(R.string.task_model_usual),
            onAsUsual = { tasks.chooseModel(null) },
            onPick = tasks::chooseModel,
        )
    }
}

@Composable
private fun Commands(tasks: TaskPage, words: DayWords) {
    val open = tasks.commandsOpen
    QuietButton(
        text = stringResource(if (open) R.string.task_commands_hide else R.string.task_commands_show),
        onClick = { tasks.showCommands(!open) },
    )
    if (!open) return
    val desk = tasks.commands
    val commands = desk.data
    when {
        commands == null && desk.error != null -> Text(desk.error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        commands == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        commands.isEmpty() -> Soft(stringResource(R.string.task_commands_none))
        else -> for (command in commands) key(command.id) { CommandView(command, words) }
    }
}

/** What a command and its output say comes from outside, so it is plain text with hidden characters marked. */
@Composable
private fun CommandView(command: TaskCommand, words: DayWords) {
    var output by rememberSaveable { mutableStateOf(false) }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFont)
    val code = command.exitCode
    val state = when {
        command.failed && code != null -> stringResource(R.string.task_command_failed_code, code)
        command.failed -> stringResource(R.string.task_command_failed)
        command.state == "running" -> stringResource(R.string.task_command_running)
        command.state == "interrupted" -> stringResource(R.string.task_command_interrupted)
        else -> stringResource(R.string.task_command_done)
    }
    Panel(padding = PaddingValues(14.dp)) {
        Text(ClipboardText.mark(command.command), style = mono, maxLines = if (output) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
        val line = listOf(state, Moments.full(command.startedAt, words)).filter { it.isNotBlank() }.joinToString(", ")
        Text(
            text = if (command.helper) stringResource(R.string.task_by_helper, line) else line,
            style = MaterialTheme.typography.labelSmall,
            color = if (command.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        when {
            command.output.isBlank() -> Unit
            output -> Text(ClipboardText.mark(command.output.takeLast(MAX_OUTPUT)), style = mono, modifier = Modifier.padding(top = 8.dp))
            else -> QuietButton(stringResource(R.string.task_command_output), onClick = { output = true }, flush = true)
        }
    }
}

private const val MAX_OUTPUT = 20_000

@Composable
private fun Head(detail: TaskDetail, words: DayWords) {
    val task = detail.task
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(task.title, style = MaterialTheme.typography.titleMedium)
            statusName(task.status)?.let { Text(stringResource(it), style = MaterialTheme.typography.labelLarge) }
            val line = when {
                task.needsYou -> task.question.ifBlank { task.now }
                task.isOpen -> task.now
                else -> task.result
            }
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodyMedium)
            stopReason(task)?.let { Soft(stringResource(it)) }
            if (task.waitingFor.isNotBlank()) Soft(stringResource(R.string.task_waiting_for, task.waitingFor))
            if (task.nextCheck.isNotBlank()) Soft(stringResource(R.string.task_next_check, Moments.full(task.nextCheck, words)))
            if (task.isOpen && detail.doneWhen.isNotBlank()) Soft(stringResource(R.string.task_done_when, detail.doneWhen))
            val ended = task.closedAt
            when {
                ended != null -> Soft(stringResource(R.string.task_ended, Moments.full(ended, words)))
                detail.createdAt.isNotBlank() -> Soft(stringResource(R.string.task_started, Moments.full(detail.createdAt, words)))
            }
        }
    }
}

/** Nod allows to stop an open task. Skipping one step of it happens on its card in the chat. */
@Composable
private fun Ways(controller: NodController, task: NodTask) {
    val question = task.questionMessageId
    if (task.needsYou && task.browserHandoff && question != null) {
        MainButton(stringResource(R.string.browser_open), onClick = { controller.open(Route.Browser(question)) }, modifier = Modifier.fillMaxWidth())
    } else {
        val place = question ?: task.finishMessageId ?: task.messageId
        MainButton(
            text = stringResource(if (task.needsYou) R.string.task_answer_in_chat else R.string.task_go_to_chat),
            onClick = { controller.open(Route.Chat(task.botId, askId = place)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (task.status == "done") {
        val drafting = controller.scheduleEditor.drafting
        QuietButton(
            text = stringResource(if (drafting == task.id) R.string.schedule_from_task_busy else R.string.schedule_from_task),
            onClick = { controller.scheduleEditor.startFrom(task) },
            enabled = drafting == null,
        )
    }
    val helper = task.delegatedTo
    if (helper != null && task.botId != null) {
        QuietButton(stringResource(R.string.task_open_helper, helper), onClick = { controller.open(Route.Chat(task.botId)) })
    }
    if (task.isOpen) {
        Follow(controller, task)
        if (controller.setup.tasks.stopAsked == task.id) {
            ConfirmDialog(
                title = stringResource(R.string.live_stop_title),
                text = ClipboardText.mark(task.title),
                action = stringResource(R.string.task_stop_this),
                danger = true,
                onConfirm = { controller.work.stopTask(task) },
                onClose = { controller.setup.tasks.stopAsked = null },
            )
        }
        QuietButton(
            text = stringResource(R.string.task_stop_this),
            onClick = { controller.work.stopTask(task) },
            enabled = task.id !in controller.work.busy,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** The steps in a notification. Only the constant connection hears of every step, so only there it is offered. */
@Composable
private fun Follow(controller: NodController, task: NodTask) {
    val context = LocalContext.current
    if (controller.settings?.notificationMode != NotificationMode.INSTANT) return
    var followed by remember(task.id) { mutableStateOf(LiveTask.followed(context) == task.id) }
    QuietButton(
        text = stringResource(if (followed) R.string.live_unfollow else R.string.live_follow),
        onClick = {
            if (followed) {
                LiveTask.unfollow(context)
                followed = false
            } else {
                followed = LiveTask.follow(context, task, controller.settings?.notificationContent)
                if (!followed) controller.notice = controller.text(R.string.live_not_allowed)
            }
        },
    )
}

@Composable
private fun Plan(task: NodTask) {
    SectionLabel(stringResource(R.string.task_plan))
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            task.steps.forEachIndexed { index, step ->
                val mark = when {
                    task.status == "done" || index < task.stepIndex -> R.string.task_step_done
                    task.isOpen && index == task.stepIndex -> R.string.task_step_current
                    else -> null
                }
                val line = "${index + 1}. $step"
                Text(
                    text = if (mark == null) line else stringResource(R.string.time_in_zone, line, stringResource(mark)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun Happened(controller: NodController, row: TaskStoryRow, words: DayWords) {
    val event = row.event
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        if (TaskStory.isWords(event)) {
            MarkdownText(event.summary, style = MaterialTheme.typography.bodyMedium, controller = controller)
        } else {
            var line = event.summary
            if (event.site.isNotBlank()) line = "$line · ${event.site}"
            if (row.count > 1) line = "$line ×${row.count}"
            if (event.type == "tool_failed") line = stringResource(R.string.task_step_failed, line)
            if (event.helper) line = stringResource(R.string.task_by_helper, line)
            Text(line, style = MaterialTheme.typography.bodyMedium)
        }
        Soft(Moments.full(event.at, words))
    }
}

@Composable
private fun Soft(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun stopReason(task: NodTask): Int? = when (task.cancelReason) {
    "owner_stopped" -> R.string.task_stopped_by_you
    "owner_stopped_all" -> R.string.task_stopped_all
    "owner_stopped_bot" -> R.string.task_stopped_helper
    "question_dismissed" -> R.string.task_stopped_question
    "nod_stopped" -> R.string.task_stopped_by_nod
    "nod_stopped_all" -> R.string.task_stopped_all_by_nod
    "nod_closed" -> R.string.task_stopped_closed
    "chat_cleared" -> R.string.task_stopped_cleared
    "bot_removed" -> R.string.task_stopped_helper_gone
    "schedule_changed" -> R.string.task_stopped_schedule
    else -> null
}

private fun statusName(status: String): Int? = when (status) {
    "queued" -> R.string.task_status_queued
    "working" -> R.string.task_status_working
    "needs_you" -> R.string.task_status_needs_you
    "waiting" -> R.string.task_status_waiting
    "scheduled" -> R.string.task_status_scheduled
    "done" -> R.string.task_status_done
    "failed" -> R.string.task_status_failed
    "cancelled" -> R.string.task_status_cancelled
    else -> null
}
