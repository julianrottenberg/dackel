package nod.client.model

import org.json.JSONObject

/** One thing that happened in a task. [type] is step, tool_complete, tool_failed or message. */
data class TaskEvent(
    val id: String,
    val type: String,
    val summary: String,
    val site: String,
    /** A helper of Nod's did it. */
    val helper: Boolean,
    val at: String,
)

/** A task with its story, from GET /api/tasks/:id. */
data class TaskDetail(
    val task: NodTask,
    val doneWhen: String,
    /** Nod says only that a schedule started it, not which. */
    val fromSchedule: Boolean,
    val createdAt: String,
    /** Whether it has a session of its own, which can run on a model of its own. */
    val hasWork: Boolean = false,
    val events: List<TaskEvent>,
)

/** One command Nod or a helper ran on its own computer for a task. [state] is running, finished, failed or interrupted. */
data class TaskCommand(
    val id: String,
    val command: String,
    val state: String,
    val exitCode: Int?,
    val output: String,
    val helper: Boolean,
    val startedAt: String,
) {
    val failed: Boolean get() = state == "failed" || (exitCode != null && exitCode != 0)
}

object TaskDetailParser {
    /** The answer of GET /api/tasks/:id/commands, oldest first. */
    fun commands(json: JSONObject): List<TaskCommand> {
        val all = json.optJSONArray("commands")
        return (0 until (all?.length() ?: 0)).mapNotNull { all?.optJSONObject(it) }.map { command ->
            TaskCommand(
                id = text(command, "id"),
                command = text(command, "command"),
                state = text(command, "state"),
                exitCode = (command.opt("exitCode") as? Number)?.toInt(),
                output = text(command, "output"),
                helper = command.optBoolean("helper", false),
                startedAt = text(command, "startedAt"),
            )
        }
    }

    fun parse(json: JSONObject): TaskDetail? {
        val raw = json.optJSONObject("task") ?: return null
        val task = WorkParser.parseTask(raw) ?: return null
        val events = json.optJSONArray("events")
        return TaskDetail(
            task = task,
            doneWhen = text(raw, "doneWhen"),
            fromSchedule = text(raw, "work") == "schedule",
            createdAt = text(raw, "createdAt"),
            hasWork = text(raw, "work").isNotBlank(),
            events = (0 until (events?.length() ?: 0)).mapNotNull { events?.optJSONObject(it) }.map { event ->
                TaskEvent(
                    id = text(event, "id"),
                    type = text(event, "type"),
                    summary = text(event, "summary"),
                    site = text(event, "site"),
                    helper = textOrNull(event, "parentRunId") != null,
                    at = text(event, "createdAt"),
                )
            },
        )
    }
}
