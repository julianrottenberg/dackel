package nod.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import nod.client.logic.TaskTap
import nod.client.model.ModelSelection
import nod.client.net.renameTask
import nod.client.net.setTaskModel
import nod.client.net.taskCommands
import nod.client.net.taskDetail

/** The page of one task. What it read is gone when the page is left. */
class TaskPage internal constructor(private val nod: NodController) {
    private var id = ""
    val desk = Desk(nod) { api -> withNewDoor(nod) { api.taskDetail(id) } }

    /** The commands are read only once the owner asks for them. */
    val commands = Desk(nod) { api -> withNewDoor(nod) { api.taskCommands(id) } }
    var commandsOpen by mutableStateOf(false)
        private set

    /** Which task the owner is asked about before it stops. */
    var stopAsked by mutableStateOf<String?>(null)

    fun open(taskId: String) = nod.open(Route.Task(taskId))

    /** From the notification of a followed task. */
    fun openFromOutside(tap: TaskTap) {
        nod.goTo(listOf(Route.Chats, Route.Task(tap.id)))
        stopAsked = tap.id.takeIf { tap.stop }
        nod.requestRefresh()
    }

    internal suspend fun load(taskId: String) {
        if (taskId != id) {
            val asked = stopAsked
            clear()
            stopAsked = asked
            id = taskId
        }
        desk.load()
        if (commandsOpen) commands.load()
    }

    fun showCommands(on: Boolean) {
        commandsOpen = on
        if (on) commands.refresh()
    }

    fun rename(title: String) {
        val next = title.trim().take(MAX_TITLE)
        val task = id
        if (next.isEmpty() || next == desk.data?.task?.title) return
        desk.change("title") { api ->
            withNewDoor(nod) { api.renameTask(task, next) }
            null
        }
    }

    /** Null is the usual model. */
    fun chooseModel(model: ModelSelection?) {
        val task = id
        if (model == desk.data?.task?.model) return
        desk.change("model") { api ->
            withNewDoor(nod) { api.setTaskModel(task, model) }
            null
        }
    }

    internal fun left(stack: List<Route>) {
        if (stack.none { it is Route.Task }) clear()
    }

    internal fun clear() {
        id = ""
        desk.clear()
        commands.clear()
        commandsOpen = false
        stopAsked = null
    }

    internal companion object {
        const val MAX_TITLE = 160
    }
}
