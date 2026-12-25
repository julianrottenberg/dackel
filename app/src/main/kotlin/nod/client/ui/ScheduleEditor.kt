package nod.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nod.client.R
import nod.client.logic.FormProblem
import nod.client.logic.ScheduleForm
import nod.client.logic.ScheduleForms
import nod.client.logic.Timing
import nod.client.model.NodSchedule
import nod.client.model.NodTask
import nod.client.model.ScheduleDraft
import nod.client.model.ScheduleRun
import org.json.JSONObject
import nod.client.net.ApiException
import java.util.UUID

/**
 * Making a schedule or changing one, and the runs it had. Nothing is sent before Save; a change
 * carries the revision it was read at, so Nod refuses it when the schedule changed elsewhere.
 */
class ScheduleEditor internal constructor(private val nod: NodController) {
    /** The schedule being changed; null for a new one. */
    var schedule by mutableStateOf<NodSchedule?>(null)
        private set
    var form by mutableStateOf(ScheduleForm())
        private set

    /** Problems show only after the first Save, not while the owner is still typing. */
    var tried by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** When the timing on screen runs next, as Nod works it out. Null when it is not known. */
    var nextRun by mutableStateOf<String?>(null)
        private set
    var runs by mutableStateOf<List<ScheduleRun>?>(null)
        private set
    var runsError by mutableStateOf<String?>(null)
        private set

    /** The finished task whose request Nod is asked for, and what it answered while that form is open. */
    var drafting by mutableStateOf<String?>(null)
        private set
    var draft by mutableStateOf<ScheduleDraft?>(null)
        private set

    private var before: ScheduleForm? = null
    private var previewJob: Job? = null

    /** Bumped for every page, so a late answer never lands on another schedule's page. */
    private var page = 0

    /** Bumped when the server changes, so a save for the old one never writes to the new one. */
    private var server = 0

    /** Saves run one after the other. A slow older one must not overwrite what was saved after it. */
    private val saves = Mutex()

    val problems: Set<FormProblem> get() = if (tried) ScheduleForms.problems(form) else emptySet()

    /** A new schedule with what the owner had asked for in a finished task. Nothing is sent before Save. */
    fun startFrom(task: NodTask) {
        if (drafting != null || nod.refusedWhileStored()) return
        // A task Nod gave away was asked for in Nod's own chat, so its schedule is Nod's as well.
        val botId = task.botId.takeIf { task.delegatedTo == null }
        fun fill(draft: ScheduleDraft) {
            start(null)
            this.draft = draft
            form = form.copy(title = draft.title, prompt = draft.prompt, botId = botId)
        }
        if (nod.sampleMode) {
            fill(ScheduleDraft(task.title, task.title, omittedSensitive = false, hasAttachments = false))
            return
        }
        drafting = task.id
        val here = server
        val from = nod.route
        nod.viewModelScope.launch {
            val outcome = nod.guarded { nod.runningApi().scheduleDraft(task.id) }
            if (server != here) return@launch
            drafting = null
            // The owner went on to something else meanwhile.
            if (nod.route != from) return@launch
            outcome.fold(
                onSuccess = ::fill,
                onFailure = { failure ->
                    val missing = failure is ApiException && failure.status in NO_DRAFT
                    nod.notice = if (missing) nod.text(R.string.schedule_from_task_missing) else nod.friendly(failure)
                },
            )
        }
    }

    fun start(schedule: NodSchedule?) {
        page++
        draft = null
        previewJob?.cancel()
        this.schedule = schedule
        val start = schedule?.let(ScheduleForms::of) ?: ScheduleForm()
        form = start
        before = schedule?.let { start }
        tried = false
        saving = false
        error = null
        nextRun = schedule?.nextRun?.takeIf { it.isNotBlank() && schedule.enabled }
        runs = null
        runsError = null
        nod.open(Route.Schedule(schedule?.id))
        if (schedule != null) loadRuns()
    }

    fun change(update: (ScheduleForm) -> ScheduleForm) {
        val next = update(form)
        if (next == form) return
        val timingMoved = next.copy(title = form.title, prompt = form.prompt, botId = form.botId, model = form.model) != form
        form = next
        error = null
        if (timingMoved) preview()
    }

    /** Asks Nod when the changed timing would run. Nod's preview keeps the stored kind, so a new kind waits for Save. */
    private fun preview() {
        previewJob?.cancel()
        nextRun = null
        val schedule = schedule ?: return
        val asked = form
        if (nod.sampleMode || !ScheduleForms.previewable(asked, schedule)) return
        if (ScheduleForms.problems(asked).any { it in TIMING_PROBLEMS }) return
        val mine = page
        previewJob = nod.viewModelScope.launch {
            delay(PREVIEW_DELAY_MS)
            val answer = nod.guarded { nod.runningApi().previewSchedule(schedule.id, ScheduleForms.previewBody(asked)) }
            if (page == mine && form == asked) nextRun = answer.getOrNull()
        }
    }

    fun save() {
        if (saving) return
        tried = true
        val asked = form
        if (ScheduleForms.problems(asked).isNotEmpty()) return
        val schedule = schedule
        if (nod.sampleMode) {
            keepInSample(asked, schedule)
            close()
            return
        }
        val base = schedule?.let { before ?: ScheduleForms.of(it) }
        val patch = if (schedule != null && base != null) {
            ScheduleForms.patchBody(asked, base, schedule.revision)
        } else {
            null
        }
        val modelChanged = schedule != null && asked.model != base?.model
        if (schedule != null && patch == null && !modelChanged) {
            close()
            return
        }
        saving = true
        error = null
        val mine = page
        val here = server
        nod.viewModelScope.launch {
            saves.withLock { if (server == here) send(asked, schedule, base, patch, modelChanged, mine) }
        }
    }

    private suspend fun send(
        asked: ScheduleForm,
        schedule: NodSchedule?,
        base: ScheduleForm?,
        patch: JSONObject?,
        modelChanged: Boolean,
        mine: Int,
    ) {
        val here = server
        // Both requests of one save go to the same server.
        val api by lazy { nod.runningApi() }
        if (schedule == null) {
            val outcome = nod.guarded { api.createSchedule(ScheduleForms.createBody(asked)) }
            nod.work.loadSchedules()
            if (page == mine) {
                saving = false
                outcome.fold(
                    onSuccess = { close() },
                    onFailure = { failure -> error = nod.friendly(failure) },
                )
            }
            return
        }
        val editing: NodSchedule = schedule
        var current = editing
        var baseline = base ?: return
        var didPatch = false
        var patchFailure: Throwable? = null
        if (patch != null) {
            val outcome = nod.guarded { api.updateSchedule(editing.id, patch) }
            outcome.fold(
                onSuccess = { updated ->
                    didPatch = true
                    if (updated != null) {
                        current = updated
                        baseline = ScheduleForms.of(updated).copy(model = baseline.model)
                    } else {
                        baseline = asked.copy(model = baseline.model)
                    }
                    if (page == mine) {
                        this@ScheduleEditor.schedule = current
                        before = baseline
                    }
                },
                onFailure = { failure -> patchFailure = failure },
            )
        }
        if (server != here) return
        if (patchFailure != null) {
            nod.work.loadSchedules()
            if (page == mine) {
                saving = false
                val failure = patchFailure ?: return
                val fresh = nod.work.schedules?.firstOrNull { it.id == editing.id }
                if (failure is ApiException && failure.status == 409 && fresh != null) {
                    // What the owner typed stays. Saving again replaces the other change.
                    this@ScheduleEditor.schedule = fresh
                    before = ScheduleForms.of(fresh)
                    error = nod.text(R.string.schedule_changed_elsewhere)
                } else {
                    error = nod.friendly(failure)
                }
            }
            return
        }
        if (modelChanged) {
            val outcome = nod.guarded { api.setScheduleModel(current.id, asked.model) }
            if (server != here) return
            nod.work.loadSchedules()
            val failure = outcome.exceptionOrNull()
            if (failure == null) {
                if (page == mine) {
                    outcome.getOrNull()?.let { updated ->
                        current = updated
                        this@ScheduleEditor.schedule = updated
                        before = ScheduleForms.of(updated)
                    } ?: run { before = asked }
                    saving = false
                    close()
                }
                return
            }
            val message = when {
                failure is ApiException && failure.status == OLDER_NOD &&
                    nod.work.schedulesError == null && nod.work.schedules?.any { it.id == editing.id } == true ->
                    nod.text(if (didPatch) R.string.schedule_saved_model_old else R.string.schedule_model_old)
                didPatch -> nod.text(R.string.schedule_saved_model)
                else -> nod.friendly(failure)
            }
            if (page == mine) {
                error = message
                saving = false
            } else {
                nod.notice = message
            }
            return
        }
        nod.work.loadSchedules()
        if (page == mine) {
            saving = false
            close()
        }
    }

    fun loadRuns() {
        val schedule = schedule ?: return
        runsError = null
        if (nod.sampleMode) {
            runs = listOfNotNull(
                schedule.lastRun?.let {
                    ScheduleRun(
                        id = "sample-" + schedule.id, scheduledFor = it.at, createdAt = it.at, status = it.status,
                        error = it.error, messageId = null, preview = it.preview, quiet = false,
                    )
                },
            )
            return
        }
        val mine = page
        nod.viewModelScope.launch {
            val answer = nod.guarded { nod.runningApi().scheduleRuns(schedule.id) }
            if (page != mine) return@launch
            answer.fold(onSuccess = { runs = it }, onFailure = { runsError = nod.friendly(it) })
        }
    }

    /** The answer a run left, in its chat. */
    fun showRun(run: ScheduleRun) {
        val messageId = run.messageId ?: return
        nod.open(Route.Chat(schedule?.botId, messageId = messageId))
    }

    private fun close() {
        if (nod.route is Route.Schedule) nod.back()
    }

    internal fun left(stack: List<Route>) {
        if (stack.none { it is Route.Schedule }) {
            page++
            previewJob?.cancel()
            saving = false
        }
    }

    internal fun clear() {
        page++
        previewJob?.cancel()
        server++
        schedule = null
        drafting = null
        draft = null
        form = ScheduleForm()
        before = null
        runs = null
        runsError = null
        error = null
        saving = false
    }

    /** Sample data keeps what the owner did on the phone, so the page can be tried out. */
    private fun keepInSample(form: ScheduleForm, schedule: NodSchedule?) {
        val once = form.timing == Timing.ONCE
        val runAt = ScheduleForms.runAt(form).orEmpty()
        val cron = ScheduleForms.cron(form).orEmpty()
        val title = form.title.trim()
        val prompt = form.prompt.trim()
        val zone = form.timeZone.trim()
        val list = nod.work.schedules.orEmpty()
        nod.work.schedules = if (schedule == null) {
            listOf(
                NodSchedule(
                    id = UUID.randomUUID().toString(), title = title, prompt = prompt, recurring = !once, cron = cron,
                    runAt = runAt, timeZone = zone, enabled = true, needsInstruction = false, revision = 1,
                    nextRun = runAt, lastRun = null, activeTurnId = null, questionMessageId = null, botId = form.botId,
                    model = form.model,
                ),
            ) + list
        } else {
            list.map {
                if (it.id != schedule.id) {
                    it
                } else {
                    it.copy(
                        title = title, prompt = prompt, recurring = !once, cron = cron, runAt = runAt, timeZone = zone,
                        revision = it.revision + 1, nextRun = if (once) runAt else it.nextRun, model = form.model,
                    )
                }
            }
        }
    }

    private companion object {
        const val PREVIEW_DELAY_MS = 600L
        val TIMING_PROBLEMS = setOf(FormProblem.CRON, FormProblem.PAST, FormProblem.ZONE)
        const val OLDER_NOD = 404

        /** The task is gone, or something between the phone and Nod does not know this question yet. */
        val NO_DRAFT = setOf(403, 404)
    }
}
