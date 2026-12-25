package nod.client

import nod.client.logic.AskLogic
import nod.client.logic.DayWords
import nod.client.logic.FaceLogic
import nod.client.logic.FaceMood
import nod.client.logic.FaceShape
import nod.client.logic.FaceTone
import nod.client.logic.HelperLook
import nod.client.logic.Moments
import nod.client.logic.Rhythm
import nod.client.logic.Rhythms
import nod.client.logic.TaskGroup
import nod.client.logic.TaskLogic
import nod.client.model.ModelParser
import nod.client.model.ModelSelection
import nod.client.model.PresentationBody
import nod.client.model.PresentationParser
import nod.client.model.StatusTone
import nod.client.model.StoredPicture
import nod.client.model.WorkParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class WorkAndCardsTest {
    private val picture = "0a1b2c3d-1111-4222-8333-444455556666"

    // Tasks and schedules

    @Test
    fun tasksAreGroupedAndTheNewestComesFirst() {
        val tasks = JSONArray()
            .put(JSONObject("""{"id":"1","title":"Old","status":"done","closedAt":"2026-01-01T08:00:00Z"}"""))
            .put(JSONObject("""{"id":"2","title":"New","status":"failed","closedAt":"2026-01-02T08:00:00Z"}"""))
            .put(JSONObject("""{"id":"3","title":"Now","status":"working","steps":["a","b"],"stepIndex":1}"""))
            .put(JSONObject("""{"id":"4","title":"Ask","status":"needs_you","question":"Which one?","questionMessageId":"m1"}"""))
            .put(JSONObject("""{"id":"5","title":"Wait","status":"waiting","waitingFor":[{"who":"Ada","via":"Mail"},{"who":"Ben"},{"via":"x"}]}"""))
            .put(JSONObject("""{"title":"No id"}"""))
        repeat(30) { tasks.put(JSONObject("""{"id":"d$it","status":"done","closedAt":"2025-01-01T08:00:00Z"}""")) }
        val groups = TaskLogic.grouped(WorkParser.parseTasks(tasks))
        assertEquals(TaskGroup.entries.toList(), groups.keys.toList())
        assertEquals(listOf("2", "1"), groups.getValue(TaskGroup.FINISHED).take(2).map { it.id })
        assertEquals(20, groups.getValue(TaskGroup.FINISHED).size)
        assertEquals("Ada (Mail), Ben", groups.getValue(TaskGroup.WAITING).single().waitingFor)
        assertTrue(groups.getValue(TaskGroup.NEEDS_YOU).single().needsYou)
        assertEquals(listOf("a", "b"), groups.getValue(TaskGroup.WORKING).single().steps)
    }

    @Test
    fun schedulesKeepTheirRunsAndTheirRevision() {
        val schedule = WorkParser.parseSchedule(
            JSONObject(
                """{"id":"s1","title":"Morning","kind":"recurring","cron":"0 8 * * 1-5","enabled":true,"revision":4,
                "lastRun":{"status":"skipped","scheduledFor":"2026-01-02T08:00:00Z","error":null},
                "activeRun":{"turnId":"t1","questionMessageId":null}}""",
            ),
        )!!
        assertTrue(schedule.recurring)
        assertEquals(4, schedule.revision)
        assertEquals("2026-01-02T08:00:00Z", schedule.lastRun?.at)
        assertNull(schedule.lastRun?.error)
        assertEquals("t1", schedule.activeTurnId)
        assertNull(schedule.questionMessageId)
        assertNull(WorkParser.parseSchedule(JSONObject("{}")))
    }

    @Test
    fun schedulesMayHaveTheirOwnModelOrNone() {
        fun read(extra: String) = WorkParser.parseSchedule(
            JSONObject("""{"id":"s","title":"T","kind":"recurring","cron":"0 8 * * *"$extra}"""),
        )!!
        assertEquals(
            ModelSelection("c1", "m1", "high"),
            read(""","model":{"connectionId":"c1","modelId":"m1","effort":"high"}""").model,
        )
        assertEquals("the usual effort when missing", ModelSelection("c1", "m1", "medium"), read(""","model":{"connectionId":"c1","modelId":"m1"}""").model)
        assertNull(read("").model)
        assertNull(read(""","model":null""").model)
        for (strange in listOf(
            ""","model":"the best one"""",
            ""","model":42""",
            ""","model":["c1","m1"]""",
            ""","model":{"connectionId":{},"modelId":[]}""",
            ""","model":{"connectionId":"c1"}""",
            ""","model":{"modelId":"m1"}""",
        )) {
            val schedule = read(strange)
            assertEquals("strange is kept as no model: $strange", "s", schedule.id)
            assertNull(strange, schedule.model)
        }
        val list = WorkParser.parseSchedules(
            JSONArray()
                .put(JSONObject("""{"id":"a","title":"A","kind":"recurring","cron":"0 8 * * *","model":"weird"}"""))
                .put(JSONObject("""{"id":"b","title":"B","kind":"recurring","cron":"0 8 * * *","model":{"connectionId":"c1","modelId":"m1","effort":"low"}}""")),
        )
        assertEquals(listOf("a", "b"), list.map { it.id })
        assertEquals(ModelSelection("c1", "m1", "low"), list[1].model)
    }

    @Test
    fun scheduleIdeasArePlainShortAndPrivateWhenMarked() {
        val title = "**Plan** [Ben](https://example.org) " + "x".repeat(300)
        val ideas = JSONObject().put(
            "ideas",
            JSONArray()
                .put(JSONObject().put("title", title).put("when", "Every\n Monday\t at 7").put("app", "Mail").put("sensitive", true))
                .put(JSONObject().put("title", "Plan with Ada").put("when", "Friday").put("app", "b".repeat(80)))
                .put(JSONObject().put("title", "Only \u0000\u202E\u2028 controls").put("when", ""))
                .put(JSONObject().put("title", "Fourth").put("when", "Later")),
        )
        val parsed = WorkParser.parseIdeas(ideas)
        assertEquals("at most three", 3, parsed.size)
        assertEquals(200, parsed[0].title.length)
        assertTrue(parsed[0].title.startsWith("**Plan** [Ben](https://example.org) "))
        assertEquals("Every Monday at 7", parsed[0].whenText)
        assertEquals("Mail", parsed[0].app)
        assertTrue(parsed[0].sensitive)
        assertEquals("Plan with Ada", parsed[1].title)
        assertEquals("Friday", parsed[1].whenText)
        assertEquals(60, parsed[1].app!!.length)
        assertFalse(parsed[1].sensitive)
        assertEquals("Only controls", parsed[2].title)
        assertEquals("Later", WorkParser.parseIdeas(JSONObject().put("ideas", JSONArray().put(JSONObject().put("title", "Fourth").put("when", "Later")))).single().whenText)
        assertTrue(WorkParser.parseIdeas(JSONObject()).isEmpty())
        assertTrue(WorkParser.parseIdeas(JSONObject().put("ideas", "no")).isEmpty())
        assertTrue(WorkParser.parseIdeas(JSONObject().put("ideas", JSONArray().put(JSONObject().put("title", "\u0000\u202E").put("when", "Friday")))).isEmpty())
        assertTrue(WorkParser.parseIdeas(JSONObject().put("ideas", JSONArray().put(JSONObject().put("title", "Call Ben")))).single().whenText.isEmpty())
    }

    @Test
    fun cronLinesReadLikeSentences() {
        fun of(cron: String) = Rhythms.of(cron, Locale.GERMANY)
        assertEquals(Rhythm.Daily("08:30"), of("30 8 * * *"))
        assertEquals(Rhythm.Weekdays("08:00"), of("0 8 * * MON-FRI"))
        assertEquals(Rhythm.Weekly("Montag", "18:00"), of("0 18 * * 1"))
        assertEquals(Rhythm.Weekly("Sonntag", "18:00"), of("0 18 * * 7"))
        assertEquals(Rhythm.Monthly(1, "09:00"), of("0 9 1 * *"))
        assertEquals(Rhythm.Hourly, of("5 * * * *"))
        for (other in listOf("*/5 * * * *", "0 8 * 1 *", "0 25 * * *", "0 8 * * 1,3", "0 8 1 * 1", "", "nonsense")) {
            assertEquals(other, Rhythm.Custom, of(other))
        }
    }

    @Test
    fun momentsReadLikeAPersonWroteThem() {
        val words = DayWords("Today", "Yesterday", "Tomorrow")
        val today = LocalDate.of(2026, 1, 15)
        fun short(raw: String?) = Moments.short(raw, words, today, ZoneOffset.UTC, Locale.GERMANY)
        fun full(raw: String?) = Moments.full(raw, words, today, ZoneOffset.UTC, Locale.GERMANY)
        assertEquals("08:05", short("2026-01-15T08:05:00Z"))
        assertEquals("Yesterday", short("2026-01-14T23:59:00Z"))
        assertEquals("Mo", short("2026-01-12T08:00:00Z").removeSuffix("."))
        assertEquals("02.01.26", short("2026-01-02T08:00:00Z"))
        assertEquals("", short("soon"))
        assertEquals("", short(null))
        assertEquals("Tomorrow, 08:00", full("2026-01-16T08:00:00Z"))
        assertEquals("Montag, 08:00", full("2026-01-19T08:00:00Z"))
        assertEquals("02.02.2026, 08:00", full("2026-02-02T08:00:00Z"))
    }

    @Test
    fun everythingThatWaitsForTheOwnerIsListedOnce() {
        val state = ModelParser.parseState(
            JSONObject(
                """{"messages":[
                {"id":"m1","role":"assistant","text":"May I?","createdAt":"2026-01-02T08:00:00Z",
                 "approval":{"id":"a1","title":"Send the mail","status":"pending"}},
                {"id":"m2","role":"assistant","text":"Just so you know","createdAt":"2026-01-02T08:01:00Z"}],
                "bots":[{"id":"b1","name":"Ada","status":"needs_you","question":"Which day?"},
                        {"id":"b2","name":"Ben","status":"working"}]}""",
            ),
        )
        val asks = AskLogic.openAsks(state)
        assertEquals(listOf("Send the mail", "Which day?"), asks.map { it.text })
        assertEquals(listOf(true, false), asks.map { it.isApproval })
        assertEquals(listOf(null, "b1"), asks.map { it.botId })
    }

    // Faces

    @Test
    fun avatarsBecomeFaces() {
        assertEquals(HelperLook.Drawn(FaceShape.GHOST, FaceTone.IRIS), FaceLogic.lookOf("clay:ghost:iris", "b1"))
        assertTrue(FaceLogic.lookOf("🦊", "b1") is HelperLook.Emoji)
        val stored = FaceLogic.lookOf("/api/artifacts/$picture", "b1") as HelperLook.Picture
        assertEquals(picture, stored.artifactId)
    }

    @Test
    fun unknownAvatarsGetTheSameDrawnFaceEveryTime() {
        val plain = FaceLogic.lookOf("", "b1")
        assertTrue(plain is HelperLook.Drawn)
        for (avatar in listOf("/etc/passwd", "/api/artifacts/../state", "https://example.org/a.png", "clay", "clay:", "clay:new:new")) {
            val look = FaceLogic.lookOf(avatar, "b1")
            assertFalse(avatar, look is HelperLook.Picture)
            if (avatar != "clay") assertEquals(avatar, plain, look)
        }
    }

    @Test
    fun theMoodFollowsTheStatus() {
        assertEquals(FaceMood.WORKING, FaceLogic.moodOf("working"))
        assertEquals(FaceMood.NEEDS_YOU, FaceLogic.moodOf("needs_you"))
        assertEquals(FaceMood.IDLE, FaceLogic.moodOf("something-new"))
    }

    // Cards

    private fun body(json: String): PresentationBody = PresentationParser.parse(JSONObject(json))!!.body

    @Test
    fun cardsWithoutATitleAreNotShown() {
        assertNull(PresentationParser.parse(JSONObject("""{"type":"items"}""")))
        assertNull(PresentationParser.parse(JSONObject("""{"title":"x"}""")))
    }

    @Test
    fun aNewKindOfCardKeepsItsTitleAndItsLinks() {
        val card = PresentationParser.parse(
            JSONObject("""{"type":"hologram","title":"New","note":"n","sources":[{"label":"Site","url":"https://example.org"},{"label":"none"}]}"""),
        )!!
        assertEquals(PresentationBody.Other, card.body)
        assertEquals("New", card.title)
        assertEquals(listOf("https://example.org"), card.sources.map { it.url })
    }

    @Test
    fun itemsKeepStatusRouteAndStoredPictures() {
        val items = body(
            """{"type":"items","title":"Trains","ranked":true,"items":[{"title":"Early","value":"39 €","tags":["direct",""],
            "status":{"label":"Booked","tone":"done"},"image":{"artifactId":"$picture","alt":"Station"},
            "route":{"from":{"time":"08:00","place":"Berlin"},"middle":["Fulda"],"to":{"place":"Munich"},"duration":"4 h"}}, "broken"]}""",
        ) as PresentationBody.Items
        val item = items.items.single()
        assertTrue(items.ranked)
        assertEquals(StatusTone.DONE, item.status?.tone)
        assertEquals(StoredPicture(picture, "Station"), item.picture)
        assertEquals("08:00 Berlin → Fulda → Munich, 4 h", item.route)
        assertEquals(listOf("direct"), item.tags)
    }

    @Test
    fun comparisonsChartsAndDraftsAreRead() {
        val compare = body(
            """{"type":"compare","title":"Phones","columns":["A",{"label":"B","sub":"new"}],"winner":1,
            "rows":[{"label":"Price","values":[100,"200"],"best":0}],"verdict":"Take B"}""",
        ) as PresentationBody.Compare
        assertEquals(listOf("A", "B"), compare.columns.map { it.label })
        assertEquals(listOf("100", "200"), compare.rows.single().values)
        assertEquals(1, compare.winner)

        val chart = body(
            """{"type":"chart","title":"Steps","chart":"bar","unit":"km","series":[{"label":"Week",
            "points":[{"label":"Mon","value":3.5},{"label":"Tue"},{"label":"Wed","value":"x"}]}]}""",
        ) as PresentationBody.Chart
        assertEquals(listOf(3.5), chart.series.single().points.map { it.value })

        val draft = body("""{"type":"draft","title":"Mail","status":"draft","to":["ben@example.org"],"subject":"Hello","body":"Hi Ben"}""")
            as PresentationBody.Draft
        assertEquals(listOf("ben@example.org"), draft.to)
        assertEquals("Hi Ben", draft.body)
        assertTrue(draft.isWaiting)
        assertFalse(draft.copy(status = "sent").isWaiting)
    }

    @Test
    fun bookingsAndFlightsUseTheSameCards() {
        val booking = body("""{"type":"booking","title":"Hotel","name":"Sea view","status":"cancelled","url":"https://example.org/b"}""")
            as PresentationBody.Facts
        assertEquals(StatusTone.FAILED, booking.status?.tone)
        assertEquals("Sea view", booking.items.first().value)
        assertEquals("https://example.org/b", booking.action?.url)

        val flights = body(
            """{"type":"flights","title":"To Rome","options":[{"price":"120 €","journeys":[{"label":"Out","segments":[
            {"airline":"EX","flightNumber":"12","departure":{"time":"08:00","airport":"BER"},"arrival":{"time":"10:10","airport":"FCO"}}]}]}]}""",
        ) as PresentationBody.Items
        assertEquals("EX 12", flights.items.single().title)
        assertEquals("08:00 BER → 10:10 FCO", flights.items.single().facts.single().value)
    }

    @Test
    fun cardsWithFieldsOfTheWrongKindDoNotBreakTheChat() {
        for (type in listOf("items", "map", "flights", "schedule", "facts", "booking", "compare", "chart", "draft", "image", "pass")) {
            val json = JSONObject("""{"type":"$type","title":"T","items":"no","options":5,"series":{},"columns":null,"rows":[1],"to":{},"sources":"x","status":7}""")
            assertEquals(type, "T", PresentationParser.parse(json)?.title)
        }
    }
}
