package nod.client.logic

import nod.client.model.NodSchedule
import nod.client.model.NodTask

/** What the chat list shows above the chats, when the owner asked for it. */
object HomeLogic {
    const val LIMIT = 3

    /** Work that runs or waits, newest first. What needs the owner is a card of its own already. */
    fun openTasks(tasks: List<NodTask>): List<Pair<NodTask, TaskGroup>> =
        TaskLogic.grouped(tasks)
            .filterKeys { it == TaskGroup.WORKING || it == TaskGroup.WAITING }
            .flatMap { (group, items) -> items.map { it to group } }
            .take(LIMIT)

    /** The next runs of schedules that are on, soonest first. */
    fun nextSchedules(schedules: List<NodSchedule>): List<NodSchedule> =
        schedules
            .filter { it.enabled && !it.needsInstruction }
            .mapNotNull { schedule -> Moments.parse(schedule.nextRun)?.let { schedule to it.toInstant() } }
            .sortedBy { it.second }
            .take(LIMIT)
            .map { it.first }
}
