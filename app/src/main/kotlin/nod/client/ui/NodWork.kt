package nod.client.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.model.NodSchedule
import nod.client.model.NodTask
import nod.client.model.ScheduleIdea
import nod.client.net.NodApiClient

/** Tasks and schedules: what Nod works on, and the ideas for more of it. */
class NodWork internal constructor(private val nod: NodController) {
    var schedules by mutableStateOf<List<NodSchedule>?>(null)
    var schedulesError by mutableStateOf<String?>(null)
    var busy by mutableStateOf<Set<String>>(emptySet())

    /** Nod's ideas for schedules. They live only here, like everything else the app reads. */
    var ideas by mutableStateOf<List<ScheduleIdea>>(emptyList())
    var ideasLoading by mutableStateOf(false)
        private set
    private var ideasNextTryAt: Long? = null
    private var ideasJob: Job? = null
    private var ideasRound = 0

    suspend fun loadSchedules() {
        if (nod.sampleMode) return
        nod.guarded { nod.runningApi().schedules() }.fold(
            onSuccess = {
                schedules = it
                schedulesError = null
            },
            onFailure = { schedulesError = nod.friendly(it) },
        )
    }

    /**
     * Asks Nod for ideas when the owner opens the Planned tab. Nod answers at once from what it
     * stored: with ideas it waits an hour before asking again, without any it tries again after
     * two minutes, because Nod looks for new ones afterwards.
     */
    fun loadIdeas() {
        if (nod.sampleMode || ideasJob?.isActive == true) return
        val current = nod.clock()
        val next = ideasNextTryAt
        if (next != null && current < next) return
        val mine = ideasRound
        ideasLoading = true
        ideasJob = nod.viewModelScope.launch {
            try {
                val outcome = nod.guarded { nod.runningApi().scheduleIdeas() }
                if (mine != ideasRound) return@launch
                outcome.fold(
                    onSuccess = { found ->
                        ideas = found
                        ideasNextTryAt = nod.clock() + if (found.isEmpty()) IDEAS_RETRY_MS else IDEAS_INTERVAL_MS
                    },
                    onFailure = {
                        ideas = emptyList()
                        ideasNextTryAt = nod.clock() + IDEAS_RETRY_MS
                    },
                )
            } finally {
                if (mine == ideasRound) ideasLoading = false
            }
        }
    }

    fun stopTask(task: NodTask) = work(task.id) { it.stopTask(task.id) }

    fun setScheduleEnabled(schedule: NodSchedule, enabled: Boolean) {
        if (schedule.id in busy) return
        fun turn(on: Boolean) {
            schedules = schedules?.map { if (it.id == schedule.id) it.copy(enabled = on) else it }
        }
        // The switch moves at once, and back if Nod refuses or can't be reached.
        turn(enabled)
        work(schedule.id, onFailure = { turn(!enabled) }) { it.setScheduleEnabled(schedule, enabled) }
    }

    fun runSchedule(schedule: NodSchedule) {
        val requestId = UUID.randomUUID().toString()
        work(schedule.id) { it.runSchedule(schedule, requestId) }
    }

    fun stopSchedule(schedule: NodSchedule) {
        val turnId = schedule.activeTurnId ?: return
        work(schedule.id) { it.stopScheduleRun(schedule.id, turnId) }
    }

    fun deleteSchedule(schedule: NodSchedule) = work(schedule.id) { it.deleteSchedule(schedule.id) }

    private fun work(id: String, onFailure: () -> Unit = {}, block: (NodApiClient) -> Unit) {
        if (id in busy) return
        busy = busy + id
        nod.act(onFailure = onFailure, always = { busy = busy - id }, block = block)
    }

    /** Opens Nod's main chat with a plan request for an idea in the message field. Nothing is sent. */
    fun openIdea(idea: ScheduleIdea) {
        if (idea.title.isBlank()) return
        val prompt = if (idea.whenText.isBlank()) {
            nod.getApplication<Application>().getString(R.string.schedule_idea_prompt_no_when, idea.title)
        } else {
            nod.getApplication<Application>().getString(R.string.schedule_idea_prompt, idea.title, idea.whenText)
        }
        nod.viewModelScope.launch {
            nod.readDraft(null)
            nod.addToComposer(null, prompt)
            nod.openChatFromOutside(null)
            nod.composerWanted = System.currentTimeMillis()
        }
    }

    /** The server is another one now. */
    internal fun clear() {
        schedules = null
        ideasRound++
        ideasJob?.cancel()
        ideasJob = null
        ideas = emptyList()
        ideasLoading = false
        ideasNextTryAt = null
    }

    private companion object {
        const val IDEAS_INTERVAL_MS = 3_600_000L
        const val IDEAS_RETRY_MS = 120_000L
    }
}
