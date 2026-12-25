package nod.client.ui

import nod.client.net.preparedWork

/** The page of one prepared work. What it read is gone when the page is left. */
class PreparedPage internal constructor(private val nod: NodController) {
    private var id = ""
    val desk = Desk(nod) { api -> withNewDoor(nod) { api.preparedWork(id) } }

    internal suspend fun load(wanted: String) {
        if (wanted != id) {
            desk.clear()
            id = wanted
        }
        desk.load()
    }

    internal fun left(stack: List<Route>) {
        if (stack.none { it is Route.Prepared }) clear()
    }

    internal fun clear() {
        id = ""
        desk.clear()
    }
}
