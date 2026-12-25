package nod.client.logic

import nod.client.model.TaskEvent

/** An event and how often it came in a row. */
data class TaskStoryRow(val event: TaskEvent, val count: Int)

object TaskStory {
    /** What Nod said or decided, as opposed to a tool it used. */
    fun isWords(event: TaskEvent): Boolean = event.type == "message" || event.type == "step"

    /** As Nod's web page does it: a tool used again and again the same way is one line. */
    fun rows(events: List<TaskEvent>): List<TaskStoryRow> {
        val rows = ArrayList<TaskStoryRow>()
        for (event in events) {
            val last = rows.lastOrNull()
            if (last != null && !isWords(event) && last.event.type == event.type && last.event.summary == event.summary &&
                last.event.site == event.site && last.event.helper == event.helper
            ) {
                rows[rows.lastIndex] = last.copy(count = last.count + 1)
            } else {
                rows += TaskStoryRow(event, 1)
            }
        }
        return rows
    }
}
