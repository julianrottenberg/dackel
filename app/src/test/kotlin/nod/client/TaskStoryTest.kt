package nod.client

import nod.client.logic.TaskStory
import nod.client.model.TaskDetailParser
import nod.client.model.WorkParser
import nod.client.ui.stopReason
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The shape of GET /api/tasks/:id, as src/server/tasks.ts builds it. */
@RunWith(RobolectricTestRunner::class)
class TaskStoryTest {
    private fun event(id: String, type: String, summary: String, site: String? = null, parent: String? = null) =
        """{"id":"$id","type":"$type","summary":"$summary","site":${site?.let { "\"$it\"" } ?: "null"},"runId":null,""" +
            """"parentRunId":${parent?.let { "\"$it\"" } ?: "null"},"createdAt":"2026-12-20T10:00:00.000Z"}"""

    private fun detail(vararg events: String) = TaskDetailParser.parse(
        JSONObject(
            """{"task":{"id":"t1","title":"Find a train","doneWhen":"A ticket is chosen","now":"Looking","result":"",""" +
                """"status":"working","question":null,"waitingFor":[],"nextCheck":null,"createdAt":"2026-12-20T09:00:00.000Z",""" +
                """"updatedAt":"2026-12-20T10:00:00.000Z","closedAt":null,"work":"schedule","steps":["Search","Compare"],"stepIndex":1},""" +
                """"events":[${events.joinToString(",")}]}""",
        ),
    )!!

    @Test
    fun theTaskAndWhatHappenedAreRead() {
        val found = detail(event("e1", "step", "Searching"), event("e2", "tool_failed", "Opened a page", "rail.example.org", "r1"))
        assertEquals("Find a train", found.task.title)
        assertEquals("A ticket is chosen", found.doneWhen)
        assertEquals(true, found.fromSchedule)
        assertEquals(listOf("step", "tool_failed"), found.events.map { it.type })
        assertEquals("rail.example.org", found.events[1].site)
        assertEquals(true, found.events[1].helper)
        assertEquals("", found.events[0].site)
    }

    @Test
    fun anAnswerWithoutATaskIsNothing() {
        assertNull(TaskDetailParser.parse(JSONObject("""{"error":"x"}""")))
    }

    /** As the web does it: the same tool call in a row is one line with a count; words stay. */
    @Test
    fun repeatsOfAToolAreCountedAndWordsAreNot() {
        val rows = TaskStory.rows(
            detail(
                event("1", "tool_complete", "Read a page", "a.example.org"),
                event("2", "tool_complete", "Read a page", "a.example.org"),
                event("3", "tool_complete", "Read a page", "b.example.org"),
                event("4", "step", "Same"),
                event("5", "step", "Same"),
                event("6", "message", "Same"),
                event("7", "tool_failed", "Read a page", "b.example.org"),
                event("8", "tool_failed", "Read a page", "b.example.org", "r1"),
            ).events,
        )
        assertEquals(listOf("1" to 2, "3" to 1, "4" to 1, "5" to 1, "6" to 1, "7" to 1, "8" to 1), rows.map { it.event.id to it.count })
    }

    @Test
    fun aStoppedTaskSaysWhyAndNamesItsModel() {
        val task = WorkParser.parseTask(
            JSONObject("""{"id":"t1","title":"x","status":"cancelled","cancelReason":"chat_cleared","model":{"connectionId":"c1","modelId":"big","effort":"low"}}"""),
        )!!
        assertEquals(R.string.task_stopped_cleared, stopReason(task))
        assertEquals("big", task.model?.modelId)
        assertNull("a reason of a later Nod is left out", stopReason(task.copy(cancelReason = "something_new")))
        assertNull(stopReason(task.copy(cancelReason = "")))
    }

    @Test
    fun commandsAreReadWithTheirEnd() {
        val commands = TaskDetailParser.commands(
            JSONObject(
                """{"commands":[{"id":"1","command":"ls","state":"finished","exitCode":0,"output":"a","helper":false,"startedAt":"2026-12-20T10:00:00.000Z","finishedAt":null},""" +
                    """{"id":"2","command":"make","state":"finished","exitCode":2,"output":"","helper":true,"startedAt":"","finishedAt":null},""" +
                    """{"id":"3","command":"sleep 9","state":"running","exitCode":null,"output":"","helper":false,"startedAt":"","finishedAt":null}]}""",
            ),
        )
        assertEquals(listOf(false, true, false), commands.map { it.failed })
        assertEquals(listOf(0, 2, null), commands.map { it.exitCode })
        assertEquals(true, commands[1].helper)
        assertEquals(0, TaskDetailParser.commands(JSONObject("{}")).size)
    }
}
