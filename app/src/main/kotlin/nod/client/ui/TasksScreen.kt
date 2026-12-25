package nod.client.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ConnectionState
import nod.client.logic.DayWords
import nod.client.logic.FaceMood
import nod.client.logic.Moments
import nod.client.logic.Rhythms
import nod.client.logic.ScheduleIdeaLogic
import nod.client.logic.TaskGroup
import nod.client.logic.TaskLogic
import nod.client.logic.Zones
import nod.client.model.NodSchedule
import nod.client.model.NodTask
import nod.client.model.ScheduleIdea
import nod.client.ui.components.BarIcon
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.Pill
import nod.client.ui.components.PillTabs
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.components.SensitiveControl
import nod.client.ui.components.sideSpace
import nod.client.ui.theme.tones
import java.time.LocalDate

private enum class WorkTab(val label: Int) { NOW(R.string.tasks_now), PLANNED(R.string.tasks_planned) }

/** What Nod works on, and what it does by itself at set times. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TasksScreen(controller: NodController, onOpenLogin: (String) -> Unit) {
    var tab by rememberSaveable { mutableStateOf(WorkTab.NOW) }
    val connected = controller.connectionState is ConnectionState.Connected
    LaunchedEffect(Unit) { if (connected) controller.work.loadSchedules() }
    LaunchedEffect(tab, connected) { if (tab == WorkTab.PLANNED && connected) controller.work.loadIdeas() }
    TabPage(controller, stringResource(R.string.tab_tasks)) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ConnectionBanner(controller)
            PillTabs(
                labels = WorkTab.entries.map { stringResource(it.label) },
                chosen = tab.ordinal,
                modifier = Modifier.padding(horizontal = sideSpace(14.dp), vertical = 4.dp),
            ) { tab = WorkTab.entries[it] }
            PullToRefreshBox(
                isRefreshing = controller.refreshing,
                onRefresh = controller::refreshByHand,
                modifier = Modifier.weight(1f),
            ) { if (tab == WorkTab.NOW) Now(controller, onOpenLogin) else Planned(controller, onOpenLogin) }
        }
    }
}

@Composable
private fun Now(controller: NodController, onOpenLogin: (String) -> Unit) {
    val state = controller.appState
    if (state == null || controller.storedChatsAt != null) {
        Waiting(controller, onOpenLogin)
        return
    }
    val groups = remember(state.tasks) { TaskLogic.grouped(state.tasks) }
    if (groups.isEmpty()) {
        EmptyPage(FaceMood.IDLE, stringResource(R.string.tasks_empty_title), stringResource(R.string.tasks_empty_text))
        return
    }
    val words = dayWords()
    val side = sideSpace(14.dp)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = side, end = side, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((group, tasks) in groups) {
            item(key = group.name) { SectionLabel(stringResource(groupTitle(group))) }
            items(tasks, key = { it.id }) { TaskCard(controller, it, group, words) }
        }
    }
}

@Composable
private fun Waiting(controller: NodController, onOpenLogin: (String) -> Unit) {
    if (controller.connectionState is ConnectionState.NeedsSignIn) return NotConnected(controller, onOpenLogin)
    val failed = controller.connectionState as? ConnectionState.Failed
    if (failed != null) {
        EmptyPage(FaceMood.ASLEEP, stringResource(R.string.unreachable_title), failed.reason) {
            MainButton(stringResource(R.string.retry), onClick = controller::refreshByHand, busy = controller.refreshing)
        }
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

private fun groupTitle(group: TaskGroup): Int = when (group) {
    TaskGroup.NEEDS_YOU -> R.string.tasks_needs_you
    TaskGroup.WORKING -> R.string.tasks_working
    TaskGroup.WAITING -> R.string.tasks_waiting
    TaskGroup.FINISHED -> R.string.tasks_finished
}

@Composable
internal fun TaskCard(controller: NodController, task: NodTask, group: TaskGroup, words: DayWords) {
    val tones = MaterialTheme.tones
    val colors = MaterialTheme.colorScheme
    val asks = group == TaskGroup.NEEDS_YOU
    val bot = controller.appState?.bots?.firstOrNull { it.id == task.botId }
    Surface(
        onClick = { controller.setup.tasks.open(task.id) },
        shape = MaterialTheme.shapes.large,
        color = if (asks) tones.ask else colors.surfaceContainerLow,
        contentColor = if (asks) tones.onAsk else colors.onSurface,
        border = if (asks) BorderStroke(1.dp, tones.askEdge) else null,
    ) {
        val soft = if (asks) tones.onAskSoft else colors.onSurfaceVariant
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val mood = when {
                asks -> FaceMood.NEEDS_YOU
                group == TaskGroup.WORKING -> FaceMood.WORKING
                task.status == "failed" -> FaceMood.FAILED
                group == TaskGroup.WAITING -> FaceMood.ASLEEP
                else -> FaceMood.IDLE
            }
            ChatFace(controller, bot, mood, 38.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(task.title, style = MaterialTheme.typography.labelLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val line = taskLine(task, group, words)
                if (line.isNotBlank()) {
                    Text(line, style = MaterialTheme.typography.bodySmall, color = soft, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                if (group == TaskGroup.WORKING && task.steps.size > 1) {
                    val done = (task.stepIndex.coerceIn(0, task.steps.lastIndex) + 1)
                    LinearProgressIndicator(
                        progress = { done.toFloat() / task.steps.size },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        drawStopIndicator = {},
                    )
                }
                if (group == TaskGroup.FINISHED) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EndPill(task)
                        Text(Moments.short(task.closedAt ?: task.updatedAt, words), style = MaterialTheme.typography.labelSmall, color = soft)
                    }
                    if (task.status == "done") {
                        val drafting = controller.scheduleEditor.drafting
                        QuietButton(
                            text = stringResource(if (drafting == task.id) R.string.schedule_from_task_busy else R.string.schedule_from_task),
                            onClick = { controller.scheduleEditor.startFrom(task) },
                            enabled = drafting == null,
                            flush = true,
                        )
                    }
                }
            }
            if (task.isOpen && !asks) {
                if (task.id in controller.work.busy) {
                    CircularProgressIndicator(Modifier.padding(12.dp), strokeWidth = 2.dp)
                } else {
                    BarIcon(
                        icon = R.drawable.ic_stop,
                        label = stringResource(R.string.task_stop, task.title),
                        onClick = { controller.work.stopTask(task) },
                        tint = colors.onSurface,
                        container = colors.surfaceContainerHigh,
                    )
                }
            }
        }
    }
}

@Composable
private fun taskLine(task: NodTask, group: TaskGroup, words: DayWords): String = when (group) {
    TaskGroup.NEEDS_YOU -> task.question.ifBlank { task.now }
    TaskGroup.WORKING -> task.now.ifBlank { task.steps.getOrNull(task.stepIndex).orEmpty() }
    TaskGroup.WAITING -> when {
        task.waitingFor.isNotBlank() -> stringResource(R.string.task_waiting_for, task.waitingFor)
        task.nextCheck.isNotBlank() -> stringResource(R.string.task_next_check, Moments.full(task.nextCheck, words))
        else -> task.now
    }
    TaskGroup.FINISHED -> task.result.ifBlank { stopReason(task)?.let { stringResource(it) }.orEmpty() }
}

@Composable
private fun EndPill(task: NodTask) {
    val colors = MaterialTheme.colorScheme
    when (task.status) {
        "failed" -> Pill(stringResource(R.string.task_failed), colors.errorContainer, colors.onErrorContainer)
        "cancelled" -> Pill(stringResource(R.string.task_cancelled), colors.surfaceContainerHigh, colors.onSurfaceVariant)
        else -> Pill(stringResource(R.string.task_done), MaterialTheme.tones.goodContainer, MaterialTheme.tones.onGoodContainer)
    }
}

@Composable
private fun Planned(controller: NodController, onOpenLogin: (String) -> Unit) {
    val schedules = controller.work.schedules
    if (schedules == null) {
        val error = controller.work.schedulesError
        if (error == null) {
            Waiting(controller, onOpenLogin)
        } else {
            EmptyPage(FaceMood.FAILED, stringResource(R.string.schedules_failed), error) {
                MainButton(stringResource(R.string.retry), onClick = controller::refreshByHand, busy = controller.refreshing)
            }
        }
        return
    }
    val models = controller.setup.helpers.models
    val named = models.data != null || schedules.none { it.model != null }
    val connected = controller.connectionState is ConnectionState.Connected
    // A schedule only knows the id of its model. The name comes from the list of models.
    LaunchedEffect(named, connected) { if (!named && connected && !models.loading) models.refresh() }
    val fixed = listOf(
        ScheduleIdea(stringResource(R.string.schedule_idea_fixed_plan_title), stringResource(R.string.schedule_idea_fixed_plan_when), null, false),
        ScheduleIdea(stringResource(R.string.schedule_idea_fixed_recap_title), stringResource(R.string.schedule_idea_fixed_recap_when), null, false),
        ScheduleIdea(stringResource(R.string.schedule_idea_fixed_news_title), stringResource(R.string.schedule_idea_fixed_news_when), null, false),
        ScheduleIdea(stringResource(R.string.schedule_idea_fixed_price_title), stringResource(R.string.schedule_idea_fixed_price_when), null, false),
        ScheduleIdea(stringResource(R.string.schedule_idea_fixed_invoices_title), stringResource(R.string.schedule_idea_fixed_invoices_when), null, false),
        ScheduleIdea(stringResource(R.string.schedule_idea_fixed_competitors_title), stringResource(R.string.schedule_idea_fixed_competitors_when), null, false),
    )
    val ideas = ScheduleIdeaLogic.withFixed(
        server = controller.work.ideas,
        scheduleTitles = schedules.map { it.title },
        fixed = fixed,
        dayOfYear = LocalDate.now().dayOfYear,
    )
    val make = { controller.scheduleEditor.start(null) }
    val words = dayWords()
    val side = sideSpace(14.dp)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = side, end = side, top = 10.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (schedules.isEmpty()) {
            item(key = "empty") {
                EmptyPage(
                    mood = FaceMood.ASLEEP,
                    title = stringResource(R.string.schedules_empty_title),
                    text = stringResource(R.string.schedules_empty_text),
                    fillsPage = false,
                ) {
                    MainButton(stringResource(R.string.schedule_new), onClick = make)
                }
            }
        } else {
            item(key = "new") { MainButton(stringResource(R.string.schedule_new), onClick = make, modifier = Modifier.fillMaxWidth()) }
            items(schedules, key = { it.id }) { ScheduleCard(controller, it, words) }
        }
        if (ideas.isNotEmpty()) item(key = "ideas") { SectionLabel(stringResource(R.string.schedule_ideas)) }
        itemsIndexed(ideas, key = { index, _ -> "idea-$index" }) { _, idea -> IdeaCard(controller, idea) }
    }
}

@Composable
private fun IdeaCard(controller: NodController, idea: ScheduleIdea) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = { controller.work.openIdea(idea) },
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerLow,
        contentColor = colors.onSurface,
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (idea.title.isNotBlank()) {
                Text(idea.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (idea.whenText.isNotBlank()) {
                Text(
                    text = idea.whenText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            idea.app?.let { slug -> ScheduleIdeaLogic.appName(slug) }?.let { app ->
                Text(
                    text = app,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (idea.sensitive) {
                Pill(stringResource(R.string.schedule_idea_private), colors.tertiaryContainer, colors.onTertiaryContainer)
            }
        }
    }
}

@Composable
internal fun ScheduleCard(controller: NodController, schedule: NodSchedule, words: DayWords) {
    val colors = MaterialTheme.colorScheme
    val busy = schedule.id in controller.work.busy
    val running = schedule.activeTurnId != null
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Surface(
        onClick = { controller.scheduleEditor.start(schedule) },
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerLow,
        contentColor = colors.onSurface,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 6.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = schedule.title,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                SensitiveControl(Modifier.padding(start = 8.dp), dim = false) { guard ->
                    Switch(
                        checked = schedule.enabled,
                        onCheckedChange = { on -> guard.tap { controller.work.setScheduleEnabled(schedule, on) } },
                        enabled = !busy && !schedule.needsInstruction,
                        modifier = Modifier.semantics { contentDescription = schedule.title },
                    )
                }
                Box {
                    BarIcon(R.drawable.ic_more_vert, stringResource(R.string.schedule_menu, schedule.title), onClick = { menu = true })
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = MaterialTheme.shapes.medium) {
                        if (running) {
                            MenuLine(R.drawable.ic_stop, stringResource(R.string.schedule_stop)) {
                                menu = false
                                controller.work.stopSchedule(schedule)
                            }
                        } else {
                            SensitiveControl { guard ->
                                MenuLine(R.drawable.ic_play, stringResource(R.string.schedule_run), guard = guard, onClick = {
                                    menu = false
                                    controller.work.runSchedule(schedule)
                                })
                            }
                        }
                        MenuLine(R.drawable.ic_edit, stringResource(R.string.schedule_change)) {
                            menu = false
                            controller.scheduleEditor.start(schedule)
                        }
                        MenuLine(R.drawable.ic_delete, stringResource(R.string.files_delete)) {
                            menu = false
                            deleting = true
                        }
                    }
                }
            }
            Text(
                text = rhythmText(schedule, words),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            schedule.model?.let { model ->
                val name = controller.setup.helpers.models.data?.find(model)?.second?.name ?: model.modelId
                if (name.isNotBlank()) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val next = zoned(schedule.timeZone, words) { day, zone -> Moments.full(schedule.nextRun, words, day, zone) }
            val line = when {
                running -> stringResource(R.string.schedule_running)
                schedule.needsInstruction -> stringResource(R.string.schedule_needs_instruction)
                !schedule.enabled -> stringResource(R.string.schedule_paused)
                next.isNotBlank() && schedule.recurring -> stringResource(R.string.schedule_next, next)
                else -> ""
            }
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            schedule.lastRun?.takeIf { it.status == "failed" }?.let { run ->
                Text(
                    text = run.error ?: stringResource(R.string.schedule_last_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (schedule.questionMessageId != null) {
                QuietButton(stringResource(R.string.schedule_answer), onClick = {
                    controller.open(Route.Chat(schedule.botId, askId = schedule.questionMessageId))
                }, flush = true)
            }
        }
    }
    if (deleting) {
        ConfirmDialog(
            title = stringResource(R.string.schedule_delete_title),
            text = stringResource(R.string.schedule_delete_text, schedule.title),
            action = stringResource(R.string.files_delete),
            danger = true,
            onConfirm = { controller.work.deleteSchedule(schedule) },
            onClose = { deleting = false },
        )
    }
}

/** The rhythm and the next run are both told by the clock of the schedule's zone. */
@Composable
private fun rhythmText(schedule: NodSchedule, words: DayWords): String {
    if (!schedule.recurring) {
        val at = zoned(schedule.timeZone, words) { day, zone ->
            Moments.full(schedule.runAt.ifBlank { schedule.nextRun }, words, day, zone)
        }
        return stringResource(R.string.rhythm_once, at)
    }
    val locale = LocalConfiguration.current.locales[0]
    val rhythm = rhythmWords(Rhythms.of(schedule.cron, locale, words.twentyFour))
    return Zones.other(schedule.timeZone)?.let { stringResource(R.string.time_in_zone, rhythm, it.id) } ?: rhythm
}
