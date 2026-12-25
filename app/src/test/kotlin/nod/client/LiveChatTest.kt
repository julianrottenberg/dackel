package nod.client

import nod.client.logic.ActivityLogic
import nod.client.logic.ChatRows
import nod.client.logic.LiveAnswer
import nod.client.logic.LiveEvent
import nod.client.logic.LiveState
import nod.client.logic.LiveStream
import nod.client.logic.Outbox
import nod.client.logic.OutgoingMessage
import nod.client.logic.SeenLogic
import nod.client.logic.mergeLatestPage
import nod.client.model.Activity
import nod.client.model.ChatMessage
import nod.client.model.ModelParser
import nod.client.model.Turn
import nod.client.net.LineSplitter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LiveChatTest {
    private fun message(
        id: String,
        role: String = "assistant",
        at: String = "2026-01-02T08:00:00Z",
        stream: String? = null,
    ) = ChatMessage(
        id = id, role = role, text = "text $id", createdAt = at, turnId = null, botId = null,
        approval = null, answerChoicesPending = false, interactionOpen = false, streamId = stream,
    )

    private fun delta(text: String, stream: String = "s1", turn: String = "t1", thread: String = "main", done: Boolean = false) =
        LiveEvent.Delta(thread, turn, null, stream, text, done)

    private fun event(json: String) = LiveStream.parse(JSONObject(json))

    // What arrives on the event stream

    @Test
    fun framesBecomeEvents() {
        assertEquals(LiveEvent.Refresh, event("""{"type":"refresh"}"""))
        assertEquals(LiveEvent.Other, event("""{"type":"something-new","text":"x"}"""))
        assertEquals(
            LiveEvent.Delta("main", "t1", "b1", "s1", " Hi ", false),
            event("""{"type":"delta","threadId":"main","turnId":"t1","botId":"b1","streamId":"s1","text":" Hi "}"""),
        )
        val working = event("""{"type":"activity","items":[{"turnId":"t1","botId":null,"title":"Notes","step":"Reading"}]}""")
        assertEquals("Reading", (working as LiveEvent.Working).items.single().step)
        assertNull(working.items.single().botId)
    }

    @Test
    fun aDeltaWithNullsFallsBackToItsTurn() {
        val parsed = event("""{"type":"delta","threadId":null,"turnId":"t9","botId":null,"text":null,"done":true}""")
        assertEquals(LiveEvent.Delta("", "t9", null, "turn:t9", "", true), parsed)
    }

    @Test
    fun linesStayWholeWhenACharacterArrivesInTwoParts() {
        val lines = ArrayList<String>()
        val splitter = LineSplitter(lines::add)
        val bytes = "data: für Ada 🌻\r\n\r\ndata: rest".toByteArray()
        bytes.forEach { splitter.feed(byteArrayOf(it, 0), 1) }
        assertEquals(listOf("data: für Ada 🌻", ""), lines)
        splitter.feed("\n".toByteArray(), 1)
        assertEquals("data: rest", lines.last())
    }

    // The answer while Nod writes

    @Test
    fun deltasGrowIntoOneAnswer() {
        val state = listOf("Good ", "morning", "", " Ben").fold(LiveState()) { state, text ->
            LiveStream.apply(state, delta(text), "main")
        }
        assertEquals("Good morning Ben", state.answers.single().text)
        assertEquals(1, state.forChat(null).size)
        assertEquals(0, state.forChat("b1").size)
    }

    @Test
    fun deltasOfAnotherThreadOrAnotherTurnAreIgnored() {
        val state = LiveStream.apply(LiveState(), delta("Hi"), "main")
        assertEquals(state, LiveStream.apply(state, delta("no", thread = "old"), "main"))
        assertEquals(state, LiveStream.apply(state, delta("no", turn = "t2"), "main"))
    }

    @Test
    fun aFinishedAnswerStaysUntilItIsStoredAndNeverComesBack() {
        val finished = LiveStream.apply(LiveStream.apply(LiveState(), delta("Hi"), "main"), delta("", done = true), "main")
        assertTrue(finished.answers.single().done)
        assertEquals(finished, LiveStream.apply(finished, delta(" late"), "main"))
        val settled = LiveStream.settle(finished, listOf(message("m1", stream = "s1")), emptyList())
        assertEquals(emptyList<LiveAnswer>(), settled.answers)
        assertEquals(settled, LiveStream.apply(settled, delta("again"), "main"))
    }

    @Test
    fun settlingKeepsWhatIsStillBeingWritten() {
        val state = listOf(delta("a", "s1", "t1"), delta("b", "s2", "t2"), delta("c", "s3", "t3"))
            .fold(LiveState()) { state, delta -> LiveStream.apply(state, delta, "main") }
        val after = LiveStream.settle(state, listOf(message("m1", stream = "s1")), listOf(Turn("t2", "failed"), Turn("t3", "running")))
        assertEquals(listOf("s3"), after.answers.map { it.id })
        assertEquals(listOf("s1", "s2"), after.closed)
    }

    @Test
    fun aClearedChatLeavesNoAnswerBehind() {
        val turns = listOf(Turn("t1", "succeeded"), Turn("t2", "running"))
        val writing = listOf(delta("old", "s1", "t1"), delta("new", "s2", "t2"))
            .fold(LiveState()) { state, delta -> LiveStream.apply(state, delta, "main") }
        // The first refresh only says how things stand.
        val before = LiveStream.settle(writing, emptyList(), turns, "2026-01-01T00:00:00Z")
        assertEquals(listOf("s1", "s2"), before.answers.map { it.id })
        val same = LiveStream.settle(before, emptyList(), turns, "2026-01-01T00:00:00Z")
        assertEquals(listOf("s1", "s2"), same.answers.map { it.id })
        val after = LiveStream.settle(same, emptyList(), turns, "2026-01-02T00:00:00Z")
        assertEquals(listOf("s2"), after.answers.map { it.id })
        // Known also when nothing was being written.
        assertEquals("", LiveStream.settle(LiveState(), emptyList(), emptyList()).clearedAt)
    }

    @Test
    fun aNewStreamGoesOnWhereTheOldOneBroke() {
        val before = LiveStream.apply(LiveState(), delta("The train leaves at "), "main")
        val running = listOf(Turn("t1", "running"))
        val resumed = LiveStream.settle(LiveStream.resume(before), emptyList(), running)
        assertEquals("The train leaves at ", resumed.answers.single().text)
        val after = listOf(" platform", " two").fold(resumed) { state, text -> LiveStream.apply(state, delta(text), "main") }
        assertEquals("The train leaves at … platform two", after.answers.single().text)
        // It ended while nobody listened.
        assertEquals(emptyList<LiveAnswer>(), LiveStream.settle(resumed, emptyList(), listOf(Turn("t1", "completed"))).answers)
    }

    @Test
    fun theActivityLinePrefersTheStepAndNamesTheSite() {
        val items = listOf(
            Activity("t1", null, "Plan the trip", "", "", "", ""),
            Activity("t1", null, "Plan the trip", "Comparing trains", "rail.example.org", "", ""),
            Activity("t2", "b1", "Inbox", "Sorting", "", "", ""),
        )
        assertEquals("Comparing trains (rail.example.org)", ActivityLogic.lineFor(items, null))
        assertEquals("Sorting", ActivityLogic.lineFor(items, "b1"))
        assertEquals("Plan the trip", ActivityLogic.lineFor(items.take(1), null))
        assertNull(ActivityLogic.lineFor(items, "b2"))
    }

    // Messages on the phone and on the server

    @Test
    fun aRefreshKeepsTheOlderPages() {
        val shown = listOf("m1", "m2", "m3", "m4").map { message(it) }
        val merged = mergeLatestPage(shown, shownHasMore = false, page = listOf("m3", "m4", "m5").map { message(it) }, pageHasMore = true)
        assertEquals(listOf("m1", "m2", "m3", "m4", "m5"), merged.messages.map { it.id })
        assertFalse(merged.hasMore)
    }

    @Test
    fun aRefreshThatMissesSomethingStartsOver() {
        val merged = mergeLatestPage(listOf(message("m1")), false, listOf(message("m8"), message("m9")), true)
        assertEquals(listOf("m8", "m9"), merged.messages.map { it.id })
        assertTrue(merged.hasMore)
        assertEquals(emptyList<ChatMessage>(), mergeLatestPage(listOf(message("m1")), true, emptyList(), false).messages)
    }

    @Test
    fun aStoredMessageLeavesTheOutbox() {
        val outbox = listOf("c1" to null, "c2" to "b1", "c3" to null).map { (id, bot) -> OutgoingMessage(id, bot, "text", "") }
        val left = Outbox.settle(outbox, listOf(message("c1", role = "user")))
        assertEquals(listOf("c2", "c3"), left.map { it.clientId })
        assertEquals(listOf("c3"), Outbox.forChat(left, null).map { it.clientId })
        assertEquals(listOf("c2"), Outbox.forChat(left, "b1").map { it.clientId })
    }

    @Test
    fun runsEndWithTheOtherSideOrAPause() {
        val rows = ChatRows.of(
            listOf(
                message("a", at = "2026-01-02T08:00:00Z"),
                message("b", at = "2026-01-02T08:09:00Z"),
                message("c", at = "2026-01-02T08:30:00Z"),
                message("d", role = "user", at = "2026-01-02T08:31:00Z"),
            ),
            "Today", "Yesterday",
        )
        assertEquals(listOf(true, false, true, true), rows.map { it.first })
        assertEquals(listOf(false, true, true, true), rows.map { it.last })
    }

    @Test
    fun rowKeysAreNeverEqual() {
        val rows = ChatRows.of(
            listOf(message("a", stream = "s1"), message("a", stream = "s1"), message("a"), message(""), message("")),
            "Today", "Yesterday",
        )
        assertEquals("s1", rows.first().key)
        assertEquals(rows.size, rows.map { it.key }.toSet().size)
    }

    // What is new since the owner looked

    @Test
    fun nothingIsNewOnTheFirstStart() {
        val latest = mapOf("nod" to "2026-01-02T08:00:00Z")
        assertEquals(latest, SeenLogic.baseline(emptyMap(), latest))
        val seen = mapOf("nod" to "2026-01-01T08:00:00Z")
        assertEquals(seen, SeenLogic.baseline(seen, latest))
    }

    @Test
    fun lookingNeverMovesBackwards() {
        assertTrue(SeenLogic.isNew("2026-01-02T08:00:01Z", "2026-01-02T08:00:00Z"))
        assertFalse(SeenLogic.isNew("2026-01-02T09:00:00+01:00", "2026-01-02T08:00:00Z"))
        assertFalse(SeenLogic.isNew("", null))
        val seen = SeenLogic.look(emptyMap(), "nod", "2026-01-02T08:00:00Z")
        assertEquals(seen, SeenLogic.look(seen, "nod", "2026-01-01T08:00:00Z"))
        assertEquals(seen, SeenLogic.look(seen, "nod", null))
        assertEquals("2026-01-03T08:00:00Z", SeenLogic.look(seen, "nod", "2026-01-03T08:00:00Z")["nod"])
    }

    @Test
    fun theStateTellsTheNewestAnswerOfEveryChat() {
        val state = ModelParser.parseState(
            JSONObject().put(
                "messages",
                JSONArray()
                    .put(JSONObject("""{"id":"m1","role":"assistant","text":"a","createdAt":"2026-01-02T08:00:00Z"}"""))
                    .put(JSONObject("""{"id":"m2","role":"user","text":"b","createdAt":"2026-01-02T09:00:00Z"}""")),
            ),
        )
        assertEquals(listOf("2026-01-02T08:00:00Z"), SeenLogic.latestAnswers(state).values.toList())
    }
}
