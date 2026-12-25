package nod.client

import nod.client.logic.CardLogic
import nod.client.logic.ChatLogic
import nod.client.logic.ChatRows
import nod.client.logic.ChatUiLogic
import nod.client.logic.OwnPage
import nod.client.logic.OwnPageLink
import nod.client.logic.OwnPages
import nod.client.logic.ScheduleRunLink
import nod.client.model.Approval
import nod.client.model.Artifact
import nod.client.model.ChatMessage
import nod.client.model.MessageReaction
import nod.client.model.ModelParser
import nod.client.model.PresentationBody
import nod.client.model.PresentationParser
import nod.client.model.TrustCheck
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CardsTest {
    private val picture = "0a1b2c3d-1111-4222-8333-444455556666"
    private val otherPicture = "1a1b2c3d-1111-4222-8333-444455556667"
    private val bot = "2a1b2c3d-1111-4222-8333-444455556668"

    private fun body(json: String): PresentationBody =
        PresentationParser.parse(JSONObject(json))?.body ?: error("not parsed: $json")

    /** One valid example of every type in src/shared/presentation.ts. */
    private val examples = mapOf(
        "image" to """{"version":1,"type":"image","title":"Photo","sources":[],"artifactId":"$picture","alt":"A photo"}""",
        "map" to """{"version":1,"type":"map","title":"Places","sources":[],"places":[{"id":"p1","name":"Cafe","latitude":52.5,"longitude":13.4,"description":"Good","url":"https://example.org"}]}""",
        "flights" to """{"version":1,"type":"flights","title":"Flights","sources":[],"options":[{"id":"o1","label":"Morning","status":"option","bookingReference":"ABC","price":"120 €","baggage":"1 bag","url":"https://example.org/f","recommended":true,"journeys":[{"id":"j1","label":"Out","duration":"3 h","segments":[
            {"airline":"EX","flightNumber":"12","aircraft":"A320","cabin":"Economy","duration":"1 h 30","departure":{"airport":"BER","date":"2026-02-01","time":"08:00","terminal":"1"},"arrival":{"airport":"FRA","time":"09:30"},"technicalStops":[],"connectionAfter":{"duration":"1 h","airportChange":"yes","selfTransfer":"yes","details":"Bus to terminal 2"}},
            {"airline":"EX","flightNumber":"34","departure":{"airport":"FRA","time":"10:30"},"arrival":{"airport":"FCO","date":"2026-02-02","time":"12:30","terminal":"3"},"technicalStops":[{"airport":"MUC","duration":"40 min","details":"Stay on board"}]}]}]}]}""",
        "seats" to """{"version":1,"type":"seats","title":"Seats","sources":[],"aircraft":"A320","flight":"EX 12","coverage":{"scope":"full-aircraft","description":"Whole cabin"},"sections":[{"id":"s1","name":"Main","deck":"upper","rows":[{"label":"1","groups":[[{"label":"1A","status":"available","price":"10 €"},{"label":"1B","status":"unavailable"},null]]}]}],"recommended":{"sectionId":"s1","seatLabel":"1A"}}""",
        "booking" to """{"version":1,"type":"booking","title":"Hotel","sources":[],"name":"Sea view","status":"confirmed","facts":[{"label":"Nights","value":"2"}],"url":"https://example.org/hotel","photos":[{"artifactId":"$picture","alt":"Room"}],"notes":["Late check-in"],"rating":{"value":4.6,"scale":5,"count":921,"sourceLabel":"Reviews","url":"https://example.org/reviews","summary":"Great"},"alternatives":[{"name":"Hill","status":"option","facts":[{"label":"Nights","value":"2"}],"url":"https://example.org/hill"}]}""",
        "chart" to """{"version":1,"type":"chart","title":"Costs","sources":[],"chart":"bar","xLabel":"Month","yLabel":"€","unit":"€","series":[{"id":"s","label":"2026","points":[{"label":"Jan","value":3}]}]}""",
        "apps" to """{"version":1,"type":"apps","title":"Connect","sources":[],"services":["google_calendar","gmail"]}""",
        "diagram" to """{"version":1,"type":"diagram","title":"Flow","sources":[],"nodes":[{"id":"n1","label":"Start","detail":"Here"},{"id":"n2","label":"End"}],"edges":[{"from":"n1","to":"n2","label":"then"}]}""",
        "items" to """{"version":1,"type":"items","title":"Trains","sources":[],"label":"Options","layout":"list","ranked":true,"items":[{"title":"ICE","sub":"Berlin","badge":"Top","tags":["direct"],"status":{"label":"Booked","tone":"done"},"value":"59 €","valueSub":"DB","route":{"from":{"place":"Berlin","time":"08:00"},"middle":["Fulda"],"to":{"place":"Munich","time":"12:00"},"duration":"4 h"},"warning":"Late","location":{"latitude":52.5,"longitude":13.4},"detail":"Fast","facts":[{"label":"Class","value":"2nd"}],"journeys":[{"label":"Outbound","summary":"Direct-ish","legs":[{"from":{"place":"Berlin","time":"08:00","note":"Platform 1"},"to":{"place":"Munich","time":"12:00"},"name":"ICE 1","detail":"2nd class","after":"Change in Fulda, 10 min"}]}],"url":"https://example.org/train","image":{"artifactId":"$otherPicture","alt":"Train"}}],"note":"Cheap","map":{"zoom":8,"x":1,"y":1,"columns":2,"tiles":[{"artifactId":"$picture","alt":"Tile"}]}}""",
        "schedule" to """{"version":1,"type":"schedule","title":"Day","sources":[],"items":[{"day":"Mon","start":"08:00","end":"09:00","title":"Standup","detail":"Room 1","quiet":false,"clash":false}],"note":"ok"}""",
        "facts" to """{"version":1,"type":"facts","title":"Booking","sources":[],"status":{"label":"Confirmed","tone":"done"},"reference":{"label":"Ref","value":"ABC"},"stats":[{"label":"Total","value":"€10","sub":"incl."}],"items":[{"label":"Date","value":"Fri","strong":true,"copy":true}],"action":{"label":"Open","url":"/tasks"},"note":"ok"}""",
        "compare" to """{"version":1,"type":"compare","title":"Phones","sources":[],"columns":[{"label":"A","sub":"100","url":"https://example.org/a","image":{"artifactId":"$picture","alt":"A"}},{"label":"B"}],"winner":1,"rows":[{"label":"Price","values":["100","200"],"best":0,"amounts":[100,200]}],"verdict":"B","note":"ok"}""",
        "draft" to """{"version":1,"type":"draft","title":"Mail","sources":[],"status":"draft","via":"Gmail","from":"ben@example.org","to":["ada@example.org"],"cc":["ben@example.org"],"subject":"Hi","body":"Hello","attachments":["plan.pdf"],"when":"Tomorrow","open":"https://example.org/draft"}""",
        "pass" to """{"version":1,"type":"pass","title":"Pass","sources":[],"botId":"$bot","body":"Text"}""",
        "bug-report" to """{"version":1,"type":"bug-report","title":"Bug report","sources":[],"draftId":"$picture","summary":"Something broke"}""",
        "schedule-run" to """{"version":1,"type":"schedule-run","title":"Morning","sources":[],"scheduleId":"$picture","revision":2,"outcome":"failed","dueAt":"2026-01-02T08:00:00Z","startedAt":"2026-01-02T08:15:00Z","skipped":[{"at":"2026-01-01T08:00:00Z","reason":"paused"}],"reason":"Model failed","code":"model_failed","link":"models","acted":true,"nextRunAt":"2026-01-03T08:00:00Z","timeZone":"Europe/Berlin"}""",
    )

    @Test
    fun everyTypeInTheSchemaHasARealCard() {
        assertEquals(16, examples.size)
        for ((type, json) in examples) {
            val card = PresentationParser.parse(JSONObject(json))
            assertNotNull(type, card)
            assertTrue("$type fell back to the unknown card", card!!.body != PresentationBody.Other)
        }
    }

    @Test
    fun scheduleRunCardReadsOutcomeSkippedRunsAndLink() {
        val run = body(examples.getValue("schedule-run")) as PresentationBody.ScheduleRun
        assertEquals("failed", run.outcome)
        assertEquals("2026-01-02T08:00:00Z", run.dueAt)
        assertEquals("2026-01-02T08:15:00Z", run.startedAt)
        assertEquals(listOf("paused"), run.skipped.map { it.reason })
        assertEquals("Model failed", run.reason)
        assertEquals("model_failed", run.code)
        assertEquals("models", run.link)
        assertEquals("2026-01-03T08:00:00Z", run.nextRunAt)
        assertEquals("Europe/Berlin", run.timeZone)
        assertEquals(ScheduleRunLink.MODELS, CardLogic.scheduleRunLink("models"))
        assertEquals(ScheduleRunLink.SERVER, CardLogic.scheduleRunLink("server"))
        assertEquals(ScheduleRunLink.USAGE, CardLogic.scheduleRunLink("usage"))
        assertNull(CardLogic.scheduleRunLink("elsewhere"))
    }

    @Test
    fun seatsDiagramAppsAndBugReportKeepTheirFields() {
        val seats = body(examples.getValue("seats")) as PresentationBody.Seats
        assertEquals("A320", seats.aircraft)
        assertEquals("Whole cabin", seats.coverage)
        assertEquals("s1", seats.recommendedSectionId)
        assertEquals("1A", seats.recommendedSeat)
        val seatsRow = seats.sections.single().rows.single()
        assertEquals("Main", seats.sections.single().name)
        assertEquals(listOf("1A", "1B", null), seatsRow.groups.single().map { it?.label })

        val diagram = body(examples.getValue("diagram")) as PresentationBody.Diagram
        assertEquals(listOf("Start", "End"), diagram.nodes.map { it.label })
        assertEquals("Here", diagram.nodes.first().detail)
        assertEquals(listOf("n1" to "n2"), diagram.edges.map { it.from to it.to })
        assertEquals("then", diagram.edges.single().label)

        val apps = body(examples.getValue("apps")) as PresentationBody.Apps
        assertEquals(listOf("google_calendar", "gmail"), apps.services)

        val bug = body(examples.getValue("bug-report")) as PresentationBody.BugReport
        assertEquals("Something broke", bug.summary)
        assertEquals(picture, bug.draftId)
    }

    @Test
    fun bookingKeepsAlternativesRatingAndNotes() {
        val facts = body(examples.getValue("booking")) as PresentationBody.Facts
        val booking = facts.booking!!
        val rating = booking.rating!!
        assertEquals(4.6, rating.value, 0.0)
        assertEquals(5.0, rating.scale, 0.0)
        assertEquals(921, rating.count)
        assertEquals("Reviews", rating.sourceLabel)
        assertEquals(listOf("Late check-in"), booking.notes)
        val alternative = booking.alternatives.single()
        assertEquals("Hill", alternative.name)
        assertEquals("option", alternative.status?.label)
        assertEquals("https://example.org/hill", alternative.url)
        assertEquals("Nights" to "2", alternative.facts.single().label to alternative.facts.single().value)
    }

    @Test
    fun aFlightSaysWhetherItIsBooked() {
        for ((status, booking) in listOf("booked" to "booked", "unknown" to "unknown", "option" to "", "cancelled" to "")) {
            val flights = body("""{"type":"flights","title":"F","options":[{"label":"A","status":"$status","journeys":[]}]}""") as PresentationBody.Items
            assertEquals(status, booking, flights.items.single().booking)
        }
    }

    @Test
    fun flightsKeepLayoverSelfTransferAirportChangeAndDuration() {
        val flights = body(examples.getValue("flights")) as PresentationBody.Items
        val option = flights.items.single()
        val journey = option.journeys.single()
        assertEquals("3 h", journey.duration)
        assertEquals(2, journey.legs.size)
        val first = journey.legs.first()
        assertEquals("EX 12", first.name)
        assertEquals("08:00 BER", first.from)
        assertEquals("09:30 FRA", first.to)
        assertEquals("A320, Economy", first.detail)
        assertEquals("1 h", first.connection?.duration)
        assertEquals("yes", first.connection?.airportChange)
        assertEquals("yes", first.connection?.selfTransfer)
        assertEquals("Bus to terminal 2", first.connection?.details)
        assertEquals("MUC 40 min Stay on board", journey.legs[1].stops.single())
        assertEquals("2026-02-01", journey.summary)
        assertEquals("the day already named", "", first.fromDate)
        assertEquals("another day is said", "2026-02-02", journey.legs[1].toDate)
        assertEquals("1", first.fromTerminal)
        assertEquals("3", journey.legs[1].toTerminal)
        assertEquals("ABC", option.bookingReference)
        assertEquals("a suggestion is no booking", "", option.booking)
        assertTrue(option.recommended)
        assertEquals("EX 12", option.facts.first().label)
        assertEquals("08:00 BER → 09:30 FRA", option.facts.first().value)
    }

    @Test
    fun itemJourneysCompareLinksAndDraftFromAreKept() {
        val items = body(examples.getValue("items")) as PresentationBody.Items
        val item = items.items.single()
        val journey = item.journeys.single()
        assertEquals("Outbound", journey.label)
        assertEquals("ICE 1", journey.legs.single().name)
        assertEquals("08:00 Berlin Platform 1", journey.legs.single().from)
        assertEquals("12:00 Munich", journey.legs.single().to)
        assertEquals("Change in Fulda, 10 min", journey.legs.single().after)

        val compare = body(examples.getValue("compare")) as PresentationBody.Compare
        assertNotNull(compare.columns.first().picture)
        assertEquals("https://example.org/a", compare.columns.first().url)
        assertEquals(picture, compare.columns.first().picture?.artifactId)
        assertEquals("", compare.columns.last().url)

        val draft = body(examples.getValue("draft")) as PresentationBody.Draft
        assertEquals("ben@example.org", draft.from)
        assertEquals(listOf("ada@example.org"), draft.to)
    }

    @Test
    fun cardsWithFieldsOfTheWrongKindDoNotBreakTheChat() {
        for (type in listOf(
            "items", "map", "flights", "schedule", "facts", "booking", "compare", "chart", "draft", "image", "pass",
            "schedule-run", "seats", "diagram", "apps", "bug-report",
        )) {
            val json = JSONObject(
                """{"type":"$type","title":"T","items":"no","options":5,"series":{},"columns":null,"rows":[1],"to":{},"sources":"x","status":7,"skipped":"no","sections":"no","nodes":"no","edges":5,"services":{},"summary":[],"skipped":[1]}""",
            )
            val card = PresentationParser.parse(json)
            assertEquals(type, "T", card?.title)
            assertNotNull(type, card)
            if (type in setOf("schedule-run", "seats", "diagram", "apps", "bug-report")) {
                assertFalse(type, card!!.body === PresentationBody.Other)
            }
        }
    }

    // Own pages

    @Test
    fun everyPageInNodsAppPagesListIsKnown() {
        val server = "https://nod.example.ts.net"
        val expected = mapOf(
            "/" to OwnPage.CHAT,
            "/tasks" to OwnPage.TASKS,
            "/apps" to OwnPage.APPS,
            "/channels" to OwnPage.CHANNELS,
            "/usage" to OwnPage.USAGE,
            "/vault" to OwnPage.VAULT,
            "/artifacts" to OwnPage.FILES,
            "/settings" to OwnPage.SETTINGS,
            "/settings/notifications" to OwnPage.NOD_SETTINGS,
            "/settings/models" to OwnPage.MODELS,
            "/settings/voice" to OwnPage.NOD_SETTINGS,
            "/settings/memory" to OwnPage.MEMORY,
            "/settings/computer-use" to OwnPage.COMPUTER_USE,
            "/settings/privacy" to OwnPage.PRIVACY,
        )
        for ((path, page) in expected) {
            assertEquals("path $path", OwnPageLink(page), OwnPages.of(path, server))
            assertEquals("url $path", OwnPageLink(page), OwnPages.of(server + path, server))
        }
        assertEquals(OwnPageLink(OwnPage.USAGE), OwnPages.at("/trust"))
        assertEquals(OwnPageLink(OwnPage.MEMORY), OwnPages.at("/memory"))
        assertEquals(OwnPageLink(OwnPage.HELPER, botId = bot), OwnPages.at("/bot/$bot"))
        assertEquals(OwnPageLink(OwnPage.PREPARED, preparedId = bot), OwnPages.at("/prepared/$bot"))
        assertEquals(OwnPageLink(OwnPage.VAULT, addCard = true), OwnPages.at("/vault?add=card"))
        assertNull(OwnPages.at("/vault?add=login"))
        assertNull(OwnPages.at("/prepared/not-a-uuid"))
        assertNull(OwnPages.at("/bot/not-a-uuid"))
        assertNull(OwnPages.at("/settings/technology"))
        assertNull(OwnPages.at("/settings/notifications?x=1"))
        assertNull(OwnPages.at("//example.org/tasks"))
        assertFalse(OwnPages.hasScreen(OwnPage.COMPUTER_USE))
        assertTrue(OwnPages.hasScreen(OwnPage.PREPARED))
        assertTrue(OwnPages.hasScreen(OwnPage.NOD_SETTINGS))
        assertTrue(OwnPages.hasScreen(OwnPage.HELPER))
        assertTrue(OwnPages.hasScreen(OwnPage.CHAT))
    }

    @Test
    fun markdownLinksToNodsPagesAreClickableTargets() {
        fun target(text: String) = nod.client.markdown.parseMarkdown(text).blocks
            .filterIsInstance<nod.client.markdown.MarkdownBlock.Paragraph>().single().spans.first().linkTarget
        assertEquals("/tasks", target("[Scheduled](/tasks)"))
        assertEquals("/settings/models", target("[Models](/settings/models)"))
        assertEquals("/settings/voice", target("[Voice](/settings/voice)"))
        assertEquals("/bot/$bot", target("[Ada](/bot/$bot)"))
        assertEquals("/prepared/$bot", target("[Prepared](/prepared/$bot)"))
        assertEquals("/vault?add=card", target("[Card](/vault?add=card)"))
        assertNull(target("[Unknown](/settings/unknown)"))
    }

    @Test
    fun otherHostsDoNotPassForNodsOwnPages() {
        val server = "https://nod.example.ts.net"
        for (url in listOf(
            "https://example.org/tasks",
            "http://nod.example.ts.net/tasks",
            "https://nod.example.ts.net:8443/tasks",
            "https://nod.example.ts.net@example.org/tasks",
            "$server/tasks#x",
            "/tasks#x",
            "/tasks/x",
            "tasks",
        )) {
            assertNull(url, OwnPages.of(url, server))
        }
        assertNull(OwnPages.of("https://nod.example.ts.net/tasks", ""))
    }

    // Approval text and reasons

    private fun approval(reason: String? = null, check: TrustCheck? = null) = Approval(
        id = "a1",
        state = "pending",
        title = "Cancel the booking",
        decline = null,
        app = "Mail",
        slug = "mail",
        fields = emptyList(),
        body = "Hello Ben",
        bodyCut = true,
        reason = reason,
        trustCheck = check,
    )

    @Test
    fun approvalReasonsAreMappedLikeTheWeb() {
        assertEquals(nod.client.logic.ApprovalReason.UNREQUESTED, ChatLogic.approvalReason("unrequested"))
        assertEquals(nod.client.logic.ApprovalReason.RULE, ChatLogic.approvalReason("rule"))
        assertEquals(nod.client.logic.ApprovalReason.BACKGROUND, ChatLogic.approvalReason("background"))
        assertEquals(nod.client.logic.ApprovalReason.SCHEDULE, ChatLogic.approvalReason("schedule"))
        assertEquals(nod.client.logic.ApprovalReason.CHECK_FAILED, ChatLogic.approvalReason("check_failed"))
        assertEquals(nod.client.logic.ApprovalReason.ANSWER_REJECTED, ChatLogic.approvalReason("answer_rejected"))
        assertNull(ChatLogic.approvalReason("something_new"))
        assertNull(ChatLogic.approvalReason(null))
        assertEquals("no_answer", ChatLogic.trustCheckDetail(TrustCheck(rejection = "no_answer")))
        assertEquals(
            "ModelServiceError, HTTP 503, spending_limit",
            ChatLogic.trustCheckDetail(TrustCheck(errorClass = "ModelServiceError", status = 503, code = "spending_limit")),
        )
        assertEquals("Error", ChatLogic.trustCheckDetail(TrustCheck(errorClass = "Error")))
        assertNull(ChatLogic.trustCheckDetail(null))
    }

    @Test
    fun approvalButtonsTakeLocalizedFallbacks() {
        assertEquals("Zustimmen", ChatLogic.approvalVerb(approval().copy(title = "  "), "Zustimmen"))
        assertEquals("Nein", ChatLogic.approvalRefusal(approval(), "Nein", "Abbrechen"))
        assertEquals("Abbrechen", ChatLogic.approvalRefusal(approval().copy(title = "Delete file"), "Nein", "Abbrechen"))
        assertEquals("Keep", ChatLogic.approvalRefusal(approval().copy(decline = "Keep"), "Nein", "Abbrechen"))
        assertEquals("Approve", ChatLogic.approvalVerb(approval().copy(title = "  ")))
    }

    @Test
    fun approvalFieldsReasonAndTrustCheckAreParsed() {
        val parsed = ModelParser.parseApproval(
            JSONObject(
                """{"id":"a1","state":"pending","title":"Send it","app":"Mail","slug":"mail","body":"x","bodyCut":true,
                "reason":"check_failed","trustCheck":{"errorClass":"TimeoutError","status":504,"code":"decision_http"}}""",
            ),
        )
        assertEquals("check_failed", parsed.reason)
        assertEquals("TimeoutError", parsed.trustCheck?.errorClass)
        assertEquals(504, parsed.trustCheck?.status)
        assertEquals("decision_http", parsed.trustCheck?.code)
        val rejection = ModelParser.parseApproval(
            JSONObject("""{"id":"a2","state":"pending","title":"T","reason":"answer_rejected","trustCheck":{"rejection":"no_answer"}}"""),
        )
        assertEquals("no_answer", rejection.trustCheck?.rejection)
    }

    // Reactions

    @Test
    fun tappingYourOwnReactionAgainTakesItAway() {
        assertNull(ChatLogic.nextReaction("👍", "👍"))
        assertNull(ChatLogic.nextReaction("❤️", "❤\uFE0F"))
        assertEquals("🎉", ChatLogic.nextReaction("👍", "🎉"))
        assertEquals("👍", ChatLogic.nextReaction(null, "👍"))
        assertNull(ChatLogic.nextReaction("👍", " "))
    }

    // Search snippets and offline search

    private fun message(
        id: String = "m1",
        text: String = "",
        displayText: String? = null,
        audioCaption: String? = null,
        snippet: String? = null,
        presentation: JSONObject? = null,
        attachments: List<Artifact> = emptyList(),
        role: String = "assistant",
        turnId: String? = "t1",
        createdAt: String = "2026-01-31T11:00:00Z",
        reactions: List<MessageReaction> = emptyList(),
        replyTo: String? = null,
    ) = ChatMessage(
        id = id,
        role = role,
        text = text,
        createdAt = createdAt,
        turnId = turnId,
        botId = null,
        approval = null,
        answerChoicesPending = false,
        interactionOpen = false,
        displayText = displayText,
        audioCaption = audioCaption,
        snippet = snippet,
        presentation = presentation?.let(PresentationParser::parse),
        attachments = attachments,
        reactions = reactions,
        replyToMessageId = replyTo,
    )

    @Test
    fun searchSnippetBoldsTheMatchAndKeepsItInView() {
        val long = "word ".repeat(60) + "needle in the text " + "word ".repeat(60)
        val parts = ChatUiLogic.searchSnippet(message(text = long), "needle")
        val text = parts.joinToString("") { it.text }
        assertTrue(text, text.contains("needle"))
        assertTrue("match must be near the start: $text", text.indexOf("needle") < 40)
        assertTrue(parts.any { it.match && it.text.equals("needle", ignoreCase = true) })
        assertTrue(parts.filter { it.match }.all { it.text.lowercase() == "needle" })

        val fromSnippet = ChatUiLogic.searchSnippet(
            message(text = "Body", snippet = "A short snippet with the Needle inside"),
            "needle",
        )
        assertEquals("needle", fromSnippet.single { it.match }.text.lowercase())
        assertTrue(fromSnippet.joinToString("") { it.text }.contains("short snippet"))

        val multiple = ChatUiLogic.searchSnippet(message(text = "Ada and Ben and ada"), "Ada")
        assertEquals(2, multiple.count { it.match })

        val noMatch = ChatUiLogic.searchSnippet(message(text = "Something else"), "zzz")
        assertTrue(noMatch.none { it.match })
    }

    @Test
    fun offlineSearchLooksAtWhatTheOwnerSees() {
        val shown = message(text = "raw", displayText = "Visible words")
        assertTrue(ChatUiLogic.matchesSearch(shown, "visible"))
        assertFalse(ChatUiLogic.matchesSearch(shown, "raw"))
        val spoken = message(text = "raw", audioCaption = "Spoken words")
        assertTrue(ChatUiLogic.matchesSearch(spoken, "spoken"))
        val card = message(text = "Intro", presentation = JSONObject(examples.getValue("diagram")))
        assertTrue(ChatUiLogic.matchesSearch(card, "Start"))
        assertTrue(ChatUiLogic.matchesSearch(card, "then"))
        assertTrue(ChatUiLogic.matchesSearch(message(text = "x", attachments = listOf(Artifact("a", "plan.pdf", "application/pdf", 1, ""))), "plan.pdf"))
        assertFalse(ChatUiLogic.matchesSearch(message(text = "Ada"), "  "))
    }

    // Same picture twice

    @Test
    fun picturesDrawnByACardAreNotShownAgainBelowIt() {
        val image = PresentationParser.parse(JSONObject(examples.getValue("image")))!!
        assertEquals(setOf(picture), ChatUiLogic.drawnArtifactIds(image))
        val compare = PresentationParser.parse(JSONObject(examples.getValue("compare")))!!
        assertEquals(setOf(picture), ChatUiLogic.drawnArtifactIds(compare))
        val items = PresentationParser.parse(JSONObject(examples.getValue("items")))!!
        assertEquals(setOf(otherPicture), ChatUiLogic.drawnArtifactIds(items))
        val booking = PresentationParser.parse(JSONObject(examples.getValue("booking")))!!
        assertTrue("booking photos stay attachments until the card draws them", ChatUiLogic.drawnArtifactIds(booking).isEmpty())
        assertTrue(ChatUiLogic.drawnArtifactIds(null).isEmpty())
    }

    @Test
    fun browserScreenshotsOfOneTurnFoldIntoOneGallery() {
        fun shot(id: String, name: String = "screenshot.png", text: String = "", source: String = "browser_screenshot", turn: String = "t1", mime: String = "image/png") =
            message(
                id = id,
                text = text,
                turnId = turn,
                attachments = listOf(Artifact("a-$id", name, mime, 10, "", source = source)),
            )
        val collapsed = ChatRows.collapseScreenshots(
            listOf(
                shot("m1", text = "Browser screenshot."),
                shot("m2", text = ""),
                shot("m3", name = "shot.png", text = "Browser screenshot: shot.png"),
            ),
        )
        assertEquals(1, collapsed.size)
        assertEquals("", collapsed.single().text)
        assertEquals(listOf("a-m1", "a-m2", "a-m3"), collapsed.single().attachments.map { it.id })
        assertEquals("2026-01-31T11:00:00Z", collapsed.single().createdAt)

        val anotherTurn = ChatRows.collapseScreenshots(listOf(shot("m1"), shot("m2", turn = "t2")))
        assertEquals(2, anotherTurn.size)
        val withReaction = ChatRows.collapseScreenshots(
            listOf(shot("m1"), shot("m2").copy(reactions = listOf(MessageReaction("👍", "user")))),
        )
        assertEquals(2, withReaction.size)
        val withReply = ChatRows.collapseScreenshots(listOf(shot("m1"), shot("m2").copy(replyToMessageId = "x")))
        assertEquals(2, withReply.size)
        val notPng = ChatRows.collapseScreenshots(listOf(shot("m1"), shot("m2", mime = "image/jpeg")))
        assertEquals(2, notPng.size)
        val own = ChatRows.collapseScreenshots(listOf(shot("m1"), shot("m2").copy(role = "user")))
        assertEquals(2, own.size)
        val withPresentation = ChatRows.collapseScreenshots(
            listOf(shot("m1"), shot("m2").copy(presentation = PresentationParser.parse(JSONObject(examples.getValue("image"))))),
        )
        assertEquals(2, withPresentation.size)
        // A message with text and no screenshot source is not a screenshot message.
        val plain = ChatRows.collapseScreenshots(listOf(shot("m1").copy(text = "Look at this")))
        assertEquals("Look at this", plain.single().text)
    }

    // Model recovery from /api/state

    @Test
    fun stateCarriesTheModelAlternativeAndIssue() {
        val state = ModelParser.parseState(
            JSONObject(
                """{"threadId":"t","configuration":{"llmReady":true,"conversationResetEnabled":true,
                "modelAlternative":{"connectionId":"c2","modelId":"m2","effort":"medium","label":"Other · Model 2"},
                "modelIssue":{"reason":"The current key was refused"}}}""",
            ),
        )
        assertEquals("c2", state.modelAlternative?.selection?.connectionId)
        assertEquals("m2", state.modelAlternative?.selection?.modelId)
        assertEquals("medium", state.modelAlternative?.selection?.effort)
        assertEquals("Other · Model 2", state.modelAlternative?.label)
        assertEquals("The current key was refused", state.modelIssue?.reason)

        val plain = ModelParser.parseState(JSONObject("""{"threadId":"t","configuration":{"llmReady":false}}"""))
        assertNull(plain.modelAlternative)
        assertNull(plain.modelIssue)
        val wrong = ModelParser.parseState(JSONObject("""{"configuration":{"modelAlternative":"no","modelIssue":"no"}}"""))
        assertNull(wrong.modelAlternative)
        assertNull(wrong.modelIssue)
    }
}
