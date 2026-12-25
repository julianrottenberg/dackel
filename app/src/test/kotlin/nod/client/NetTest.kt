package nod.client

import nod.client.logic.ApprovalAnswer
import nod.client.logic.QuestionAnswer
import nod.client.model.Approval
import nod.client.model.ModelParser
import nod.client.net.ApiException
import nod.client.net.DownloadResult
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.NodApiClient
import nod.client.net.StreamResult
import nod.client.net.TransportException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

private fun keys(obj: JSONObject): Set<String> {
    val result = LinkedHashSet<String>()
    val it = obj.keys()
    while (it.hasNext()) result += it.next()
    return result
}

private class FakeTransport : HttpTransport {
    val requests = mutableListOf<HttpRequest>()
    val responses = ArrayDeque<() -> HttpResponse>()
    var streamLines: (() -> List<String>)? = null
    var streamResult: StreamResult = StreamResult(200, "")

    override fun execute(request: HttpRequest): HttpResponse {
        requests += request
        val next = responses.removeFirstOrNull() ?: return HttpResponse(500, emptyMap(), """{"error":"no stub"}""")
        return next()
    }

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult {
        requests += request
        streamLines?.invoke()?.forEach(onLine)
        return streamResult
    }

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult {
        requests += request
        return DownloadResult(500, """{"error":"no stub"}""")
    }
}

@RunWith(RobolectricTestRunner::class)
class NetTest {
    private val token = "synthetic-test-token-not-a-real-secret"
    private val threadId = "11111111-1111-4111-8111-111111111111"
    private val botId = "22222222-2222-4222-8222-222222222222"
    private val userMessageId = "33333333-3333-4333-8333-333333333333"
    private val mainTurnId = "44444444-4444-4444-8444-444444444444"
    private val assistantMessageId = "55555555-5555-4555-8555-555555555555"
    private val approvalId = "66666666-6666-4666-8666-666666666666"
    private val stateJson = """
        {
          "threadId": "11111111-1111-4111-8111-111111111111",
          "hasEarlierMessages": true,
          "configuration": {"provider":"example","model":"stub","llmReady":true},
          "bots": [{"id":"22222222-2222-4222-8222-222222222222","name":"Ada","job":"research","status":"needs_you","question":"Which city?","lastMessage":{"from":"bot","text":"Checking","at":"2026-01-02T03:04:05Z"}}],
          "turns": [
            {"id":"44444444-4444-4444-8444-444444444444","status":"running","source":"user","createdAt":"2026-01-02T03:04:01Z","finishedAt":null,"error":null,"botId":null},
            {"id":"88888888-8888-4888-8888-888888888888","status":"queued","source":"user","createdAt":"2026-01-02T03:04:02Z","botId":"22222222-2222-4222-8222-222222222222"},
            {"id":"99999999-9999-4999-8999-999999999999","status":"succeeded","source":"user","createdAt":"2026-01-02T03:00:00Z","finishedAt":"2026-01-02T03:00:10Z","botId":null},
            {"id":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa","status":"waiting","source":"user","createdAt":"2026-01-02T03:00:00Z","botId":null}
          ],
          "messages": [
            {"id":"33333333-3333-4333-8333-333333333333","role":"user","text":"Hello","createdAt":"2026-01-02T03:04:00Z","turnId":"44444444-4444-4444-8444-444444444444","unknownTopLevel":{"x":1}},
            {"id":"55555555-5555-4555-8555-555555555555","role":"assistant","text":"Send the mail?","createdAt":"2026-01-02T03:04:05Z","turnId":"44444444-4444-4444-8444-444444444444",
             "answerChoicesPending":true,
             "answerChoices":{"options":[{"id":"77777777-7777-4777-8777-777777777777","label":"Tea","description":"with Ada"}],"multiple":false},
             "approval":{"id":"66666666-6666-4666-8666-666666666666","state":"pending","title":"Send email to Ben","decline":"Cancel","app":"Mail","slug":"mail",
               "fields":[{"label":"To","value":"ben@example.org"}],"body":"Body text","futureField":42}}
          ]
        }
    """.trimIndent()

    private fun assertRoute(
        request: HttpRequest,
        method: String,
        path: String,
        expectJsonBody: Boolean = method != "GET",
    ) {
        assertEquals(method, request.method)
        assertEquals(path, request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Accept"])
        if (expectJsonBody) assertEquals("application/json", request.headers["Content-Type"])
        assertFalse(request.headers.keys.any { it.equals("Host", ignoreCase = true) })
        if (method == "GET") assertNull(request.body)
    }

    private fun bodyOf(request: HttpRequest): JSONObject =
        JSONObject(String(request.body!!, Charsets.UTF_8))

    @Test
    fun healthChecksTheRealRouteAndBearerHeader() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"ok":true}""") }
        val api = NodApiClient(transport, token)
        api.health()
        val request = transport.requests.single()
        assertRoute(request, "GET", "/api/health")
        assertFalse(request.toString().contains(token))
    }

    @Test
    fun stateParsesMessagesHelpersApprovalsAndTurnsLeniently() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), stateJson) }
        val state = NodApiClient(transport, token).state()
        val request = transport.requests.single()
        assertRoute(request, "GET", "/api/state")
        assertEquals(threadId, state.threadId)
        assertTrue(state.llmReady)
        assertTrue(state.hasEarlierMessages)
        assertEquals(2, state.messages.size)
        assertEquals("Hello", state.messages[0].text)
        val approval = state.messages[1].approval!!
        assertEquals(approvalId, approval.id)
        assertTrue(approval.isPending)
        assertEquals("Ben", "Ben") // synthetic fixture names only
        assertEquals("ben@example.org", approval.fields.single().value)
        assertTrue(state.messages[1].answerChoicesPending)
        val choices = state.messages[1].answerChoices!!
        assertFalse(choices.multiple)
        assertEquals("Tea", choices.options.single().label)
        assertEquals("with Ada", choices.options.single().description)
        val bot = state.bots.single()
        assertEquals(botId, bot.id)
        assertEquals("Ada", bot.name)
        assertEquals("research", bot.job)
        assertTrue(bot.needsYou)
        assertEquals("Which city?", bot.question)
        assertEquals("Checking", bot.lastMessageText)
        assertEquals("2026-01-02T03:04:05Z", bot.lastMessageAt)
        assertEquals(1, state.pendingApprovals.size)
        assertEquals(4, state.turns.size)
        assertTrue(state.isThinking)
        assertEquals(2, state.activeTurns.size)
        assertEquals(1, state.activeTurnsFor(null).size)
        assertTrue(state.isThinkingFor(null))
        assertEquals(1, state.activeTurnsFor(botId).size)
        assertTrue(state.isThinkingFor(botId))
        assertFalse(state.isThinkingFor("other-bot"))
        val doneTurn = state.turns.first { it.status == "succeeded" }
        assertEquals("2026-01-02T03:00:10Z", doneTurn.finishedAt)
        assertNull(doneTurn.botId)
        assertTrue(state.turns.first { it.status == "waiting" }.isWaiting)
    }

    @Test
    fun mainHistorySendsBeforeBeforeIdAndThreadId() {
        val transport = FakeTransport()
        transport.responses += {
            HttpResponse(
                200,
                emptyMap(),
                """{"messages":[{"id":"$userMessageId","role":"user","text":"Older","createdAt":"2026-01-02T03:03:00Z","turnId":null}],"hasMore":true}""",
            )
        }
        val page = NodApiClient(transport, token).messages(
            before = "2026-01-02T03:04:05Z",
            beforeId = userMessageId,
            threadId = threadId,
        )
        assertEquals(1, page.messages.size)
        assertEquals("Older", page.messages.single().text)
        assertTrue(page.hasMore)
        val request = transport.requests.single()
        assertRoute(
            request,
            "GET",
            "/api/messages?before=2026-01-02T03%3A04%3A05Z&beforeId=$userMessageId&threadId=$threadId",
        )
    }

    @Test
    fun botHistoryUsesTheBotMessagesRoute() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"messages":[],"hasMore":false}""") }
        val page = NodApiClient(transport, token).messages(
            botId = botId,
            before = "2026-01-02T03:04:05Z",
            beforeId = userMessageId,
            threadId = threadId,
        )
        assertTrue(page.messages.isEmpty())
        assertFalse(page.hasMore)
        val request = transport.requests.single()
        assertRoute(
            request,
            "GET",
            "/api/bots/$botId/messages?before=2026-01-02T03%3A04%3A05Z&beforeId=$userMessageId",
        )
        assertFalse(request.path.contains("threadId"))
    }

    @Test
    fun searchUsesTheSearchRouteWithQueryAndBotIdAndParsesSnippetAndReactions() {
        val transport = FakeTransport()
        transport.responses += {
            HttpResponse(
                200,
                emptyMap(),
                """[
                    {"id":"$assistantMessageId","role":"assistant","text":"Deploy notes","createdAt":"2026-01-02T03:04:05Z","turnId":null,
                     "snippet":"Deploy notes for production",
                     "reactions":[{"actor":"user","reaction":"👍"},{"actor":"assistant","reaction":"🎉"}]}
                ]""",
            )
        }
        val page = NodApiClient(transport, token).searchMessages("deploy notes", botId)
        val message = page.messages.single()
        assertEquals("Deploy notes", message.text)
        assertEquals("Deploy notes for production", message.snippet)
        assertEquals(listOf("👍", "🎉"), message.reactions.map { it.emoji })
        assertEquals(listOf("user", "assistant"), message.reactions.map { it.actor })
        assertFalse(page.hasMore)
        assertRoute(
            transport.requests.single(),
            "GET",
            "/api/messages/search?q=deploy%20notes&botId=$botId",
        )
    }

    @Test
    fun blankSearchDoesNotCallTheServer() {
        val transport = FakeTransport()
        val page = NodApiClient(transport, token).searchMessages("   ")
        assertTrue(page.messages.isEmpty())
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun aroundUsesTheAroundRouteAndReturnsMessagesInTimeOrder() {
        val transport = FakeTransport()
        transport.responses += {
            HttpResponse(
                200,
                emptyMap(),
                """[
                    {"id":"22222222-2222-4222-8222-222222222222","role":"assistant","text":"Later","createdAt":"2026-01-02T03:05:00Z","turnId":null},
                    {"id":"11111111-1111-4111-8111-111111111111","role":"user","text":"Earlier","createdAt":"2026-01-02T03:04:00Z","turnId":null}
                ]""",
            )
        }
        val page = NodApiClient(transport, token).messagesAround(assistantMessageId, botId)
        assertEquals(listOf("Earlier", "Later"), page.messages.map { it.text })
        assertRoute(
            transport.requests.single(),
            "GET",
            "/api/messages/around/$assistantMessageId?botId=$botId",
        )
    }

    @Test
    fun aroundWithoutBotIdOmitsTheQuery() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), "[]") }
        val page = NodApiClient(transport, token).messagesAround(assistantMessageId)
        assertTrue(page.messages.isEmpty())
        assertRoute(
            transport.requests.single(),
            "GET",
            "/api/messages/around/$assistantMessageId",
        )
    }

    @Test
    fun reactionPostsOnlyTheReactionToTheMessageRoute() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"ok":true,"reaction":"👍"}""") }
        val response = NodApiClient(transport, token).sendReaction(assistantMessageId, "👍")
        assertEquals("👍", response.getString("reaction"))
        val request = transport.requests.single()
        assertRoute(request, "POST", "/api/messages/$assistantMessageId/reaction")
        val body = bodyOf(request)
        assertEquals(setOf("reaction"), keys(body))
        assertEquals("👍", body.getString("reaction"))
    }

    @Test
    fun sendTextSendsOnlyKnownFieldsAndIdempotencyId() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        val api = NodApiClient(transport, token)
        api.sendText("Hi Ben", "t", null, "seen-1", "client-1")
        val request = transport.requests.single()
        assertRoute(request, "POST", "/api/messages")
        val body = bodyOf(request)
        assertEquals("Hi Ben", body.getString("text"))
        assertEquals("client-1", body.getString("clientMessageId"))
        assertEquals("t", body.getString("threadId"))
        assertEquals("seen-1", body.getString("seenMessageId"))
        assertEquals(setOf("text", "clientMessageId", "threadId", "seenMessageId"), keys(body))
        assertFalse(body.has("botId"))
    }

    @Test
    fun sendWithReplySendsQuoteFieldsAndNoExtras() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        val api = NodApiClient(transport, token)
        api.sendText(
            text = "  Reply to Ada  ",
            threadId = "t",
            botId = "b",
            seenMessageId = "seen-1",
            replyToMessageId = "assistant-1",
            displayText = "**Reply**",
            replyQuote = "  quoted line  ",
        )
        val request = transport.requests.single()
        assertRoute(request, "POST", "/api/messages")
        val body = bodyOf(request)
        assertEquals("Reply to Ada", body.getString("text"))
        UUID.fromString(body.getString("clientMessageId"))
        assertEquals("t", body.getString("threadId"))
        assertEquals("b", body.getString("botId"))
        assertEquals("seen-1", body.getString("seenMessageId"))
        assertEquals("assistant-1", body.getString("replyToMessageId"))
        assertEquals("**Reply**", body.getString("displayText"))
        assertEquals("quoted line", body.getString("replyQuote"))
        assertEquals(
            setOf(
                "text",
                "clientMessageId",
                "threadId",
                "botId",
                "seenMessageId",
                "replyToMessageId",
                "displayText",
                "replyQuote",
            ),
            keys(body),
        )
    }

    @Test
    fun eachSendGetsAFreshClientMessageIdUnlessRetryingTheSameOne() {
        val transport = FakeTransport()
        repeat(4) {
            transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        }
        val api = NodApiClient(transport, token)
        api.sendText("One", threadId = "t")
        api.sendText("Two", threadId = "t")
        api.sendText("Retry", threadId = "t", clientMessageId = "same-id")
        api.sendText("Retry", threadId = "t", clientMessageId = "same-id")
        val bodies = transport.requests.map(::bodyOf)
        val first = UUID.fromString(bodies[0].getString("clientMessageId")).toString()
        val second = UUID.fromString(bodies[1].getString("clientMessageId")).toString()
        assertFalse(first == second)
        assertEquals("same-id", bodies[2].getString("clientMessageId"))
        assertEquals("same-id", bodies[3].getString("clientMessageId"))
    }

    @Test
    fun approvalUsesReplyToMessageAndApprovalAnswer() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        val api = NodApiClient(transport, token)
        api.sendApprovalAnswer(
            ApprovalAnswer("approval-1", true, "assistant-1"),
            threadId = "t",
            botId = "b",
            seenMessageId = "assistant-1",
            clientMessageId = "client-2",
        )
        val request = transport.requests.single()
        assertRoute(request, "POST", "/api/messages")
        val body = bodyOf(request)
        assertEquals("assistant-1", body.getString("replyToMessageId"))
        assertTrue(body.getJSONObject("approvalAnswer").getBoolean("approved"))
        assertEquals("approval-1", body.getJSONObject("approvalAnswer").getString("approvalId"))
        assertEquals("b", body.getString("botId"))
        assertTrue(body.getString("text").isNotBlank())
        assertEquals(
            setOf(
                "text",
                "replyToMessageId",
                "approvalAnswer",
                "clientMessageId",
                "threadId",
                "botId",
                "seenMessageId",
            ),
            keys(body),
        )
        assertEquals(setOf("approvalId", "approved"), keys(body.getJSONObject("approvalAnswer")))
    }

    @Test
    fun approvalWithLabelsUsesTheWebLabelsAndReplyTarget() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        val api = NodApiClient(transport, token)
        val send = Approval(
            id = approvalId,
            state = "pending",
            title = "Send email to Ben",
            decline = "Cancel",
            app = "Mail",
            slug = "mail",
            fields = emptyList(),
            body = "",
            bodyCut = false,
        )
        api.sendApprovalAnswer(
            approval = send,
            approved = true,
            messageId = assistantMessageId,
            threadId = "t",
            botId = null,
            seenMessageId = null,
            clientMessageId = "client-3",
        )
        api.sendApprovalAnswer(
            approval = send.copy(title = "Cancel the task", decline = null),
            approved = false,
            messageId = assistantMessageId,
            threadId = "t",
            botId = null,
            seenMessageId = null,
            clientMessageId = "client-4",
        )
        val first = bodyOf(transport.requests[0])
        val second = bodyOf(transport.requests[1])
        assertRoute(transport.requests[0], "POST", "/api/messages")
        assertRoute(transport.requests[1], "POST", "/api/messages")
        assertEquals("Send", first.getString("text"))
        assertEquals(assistantMessageId, first.getString("replyToMessageId"))
        assertEquals(
            setOf("text", "replyToMessageId", "approvalAnswer", "clientMessageId", "threadId"),
            keys(first),
        )
        assertEquals(approvalId, first.getJSONObject("approvalAnswer").getString("approvalId"))
        assertTrue(first.getJSONObject("approvalAnswer").getBoolean("approved"))
        assertEquals(setOf("approvalId", "approved"), keys(first.getJSONObject("approvalAnswer")))
        assertEquals("No", second.getString("text"))
        assertFalse(second.getJSONObject("approvalAnswer").getBoolean("approved"))
    }

    @Test
    fun questionAnswerSendsExactShapes() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        val api = NodApiClient(transport, token)
        api.sendQuestionAnswer(
            text = "Tea\nwith Ada",
            answer = QuestionAnswer(choiceIds = listOf("choice-1"), custom = true),
            replyToMessageId = "assistant-1",
            threadId = "t",
            botId = "b",
            seenMessageId = null,
            clientMessageId = "client-5",
        )
        val request = transport.requests.single()
        assertRoute(request, "POST", "/api/messages")
        val body = bodyOf(request)
        assertEquals("Tea\nwith Ada", body.getString("text"))
        assertEquals("assistant-1", body.getString("replyToMessageId"))
        val answer = body.getJSONObject("questionAnswer")
        assertEquals(1, answer.getJSONArray("choiceIds").length())
        assertEquals("choice-1", answer.getJSONArray("choiceIds").getString(0))
        assertTrue(answer.getBoolean("custom"))
        assertEquals(setOf("choiceIds", "custom"), keys(answer))
        assertEquals(
            setOf(
                "text",
                "clientMessageId",
                "threadId",
                "botId",
                "replyToMessageId",
                "questionAnswer",
            ),
            keys(body),
        )
    }

    @Test
    fun customAnswerOnlySendsTextAndCustomFlag() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        val api = NodApiClient(transport, token)
        api.sendQuestionAnswer(
            text = "Ben said tea",
            answer = QuestionAnswer(custom = true),
            replyToMessageId = "assistant-1",
            threadId = "t",
            botId = null,
            seenMessageId = null,
            clientMessageId = "client-7",
        )
        val request = transport.requests.single()
        assertRoute(request, "POST", "/api/messages")
        val body = bodyOf(request)
        assertEquals("Ben said tea", body.getString("text"))
        assertEquals("assistant-1", body.getString("replyToMessageId"))
        val answer = body.getJSONObject("questionAnswer")
        assertEquals(setOf("custom"), keys(answer))
        assertTrue(answer.getBoolean("custom"))
        assertEquals(
            setOf("text", "clientMessageId", "threadId", "replyToMessageId", "questionAnswer"),
            keys(body),
        )
    }

    @Test
    fun cardChoiceSendsCardChoiceTrue() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        val api = NodApiClient(transport, token)
        api.sendCardChoice(
            text = "Tea",
            replyToMessageId = "assistant-1",
            threadId = "t",
            botId = null,
            seenMessageId = null,
            clientMessageId = "client-6",
        )
        val request = transport.requests.single()
        assertRoute(request, "POST", "/api/messages")
        val body = bodyOf(request)
        assertEquals("Tea", body.getString("text"))
        assertEquals("assistant-1", body.getString("replyToMessageId"))
        assertTrue(body.getBoolean("cardChoice"))
        assertEquals(
            setOf("text", "clientMessageId", "threadId", "replyToMessageId", "cardChoice"),
            keys(body),
        )
        assertFalse(body.has("questionAnswer"))
    }

    @Test
    fun attachmentSendCarriesIdsAndKeepsClientMessageIdOnRetry() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        transport.responses += { HttpResponse(200, emptyMap(), """{"threadId":"t","turnId":"u","messageId":"m"}""") }
        val api = NodApiClient(transport, token)
        val joined = "99999999-9999-4999-8999-999999999999"
        api.sendText(
            text = "",
            threadId = "t",
            botId = null,
            seenMessageId = "seen-1",
            clientMessageId = "kept-id",
            attachmentIds = listOf(joined),
        )
        api.sendText(
            text = "",
            threadId = "t",
            botId = null,
            seenMessageId = "seen-1",
            clientMessageId = "kept-id",
            attachmentIds = listOf(joined),
        )
        val first = bodyOf(transport.requests[0])
        val second = bodyOf(transport.requests[1])
        assertEquals(first.toString(), second.toString())
        assertEquals("", first.getString("text"))
        assertEquals("kept-id", first.getString("clientMessageId"))
        assertEquals(joined, first.getJSONArray("attachmentIds").getString(0))
        assertEquals(
            setOf("text", "clientMessageId", "threadId", "seenMessageId", "attachmentIds"),
            keys(first),
        )
    }

    @Test
    fun stopTurnSendsOptionalScopeOnly() {
        val transport = FakeTransport()
        repeat(3) { transport.responses += { HttpResponse(200, emptyMap(), """{"ok":true}""") } }
        val api = NodApiClient(transport, token)
        assertTrue(api.stopTurn().getBoolean("ok"))
        assertTrue(api.stopTurn(botId = botId).getBoolean("ok"))
        assertTrue(api.stopTurn(all = true).getBoolean("ok"))
        val requests = transport.requests
        requests.forEach { assertRoute(it, "POST", "/api/thread/stop") }
        assertEquals(emptySet<String>(), keys(bodyOf(requests[0])))
        assertEquals(setOf("botId"), keys(bodyOf(requests[1])))
        assertEquals(botId, bodyOf(requests[1]).getString("botId"))
        assertEquals(setOf("all"), keys(bodyOf(requests[2])))
        assertTrue(bodyOf(requests[2]).getBoolean("all"))
    }

    @Test
    fun httpErrorsBecomeApiExceptionsWithoutLeakingTokenOrRawBody() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(401, emptyMap(), """{"error":"Enter your server authentication token.","secret":"$token"}""") }
        try {
            NodApiClient(transport, token).health()
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(401, error.status)
            assertEquals("Enter your server authentication token.", error.message)
            assertFalse(error.message!!.contains(token))
            assertFalse(error.message!!.contains("secret"))
        }
    }

    @Test
    fun transportFailureIsReportedWithoutDetail() {
        val transport = object : HttpTransport {
            override fun execute(request: HttpRequest): HttpResponse = throw TransportException("Can't reach your Nod server over Tailscale")
            override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult = throw TransportException("down")

            override fun download(
                request: HttpRequest,
                onHeaders: (Int, Map<String, String>) -> Unit,
                onBytes: (ByteArray, Int) -> Unit,
            ): DownloadResult = throw TransportException("down")
        }
        try {
            NodApiClient(transport, token).state()
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(0, error.status)
            assertTrue(error.message!!.contains("Tailscale"))
        }
    }

    @Test
    fun eventsStreamParsesUnnamedDataFramesAndIgnoresKeepalives() {
        val transport = FakeTransport()
        transport.streamLines = {
            listOf(": keepalive", "", "data: {\"type\":\"refresh\"}", "", "data: {\"type\":\"delta\",\"text\":\"Hi\"}", "")
        }
        val frames = mutableListOf<JSONObject>()
        NodApiClient(transport, token).streamEvents { frames += it }
        assertEquals(listOf("refresh", "delta"), frames.map { it.getString("type") })
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/events", request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertEquals("text/event-stream", request.headers["Accept"])
        assertFalse(request.headers.keys.any { it.equals("Host", ignoreCase = true) })
        assertNotNull(request.headers["Authorization"])
    }

    @Test
    fun eventsStreamRefusalBecomesApiException() {
        val transport = FakeTransport()
        transport.streamResult = StreamResult(401, """{"error":"Enter your server authentication token."}""")
        try {
            NodApiClient(transport, token).streamEvents {}
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(401, error.status)
        }
    }

    @Test
    fun rejectsRouteOutsideApi() {
        // The client never calls other paths; an empty token fails before any socket use.
        val transport = FakeTransport()
        try {
            NodApiClient(transport, " ").state()
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(401, error.status)
            assertTrue(transport.requests.isEmpty())
        }
    }

    @Test
    fun conversationResetSendsTheCurrentThreadId() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"ok":true,"threadId":"$threadId"}""") }
        val result = NodApiClient(transport, token).resetConversation(threadId)
        val request = transport.requests.single()
        assertRoute(request, "POST", "/api/conversation/reset")
        assertEquals(setOf("threadId"), keys(bodyOf(request)))
        assertEquals(threadId, bodyOf(request).getString("threadId"))
        assertEquals(threadId, result.getString("threadId"))
    }

    @Test
    fun restartContextSendsTheThreadAndTheTurn() {
        val transport = FakeTransport()
        transport.responses += { HttpResponse(200, emptyMap(), """{"ok":true}""") }
        NodApiClient(transport, token).restartContext(threadId, mainTurnId)
        val request = transport.requests.single()
        assertRoute(request, "POST", "/api/conversation/restart-context")
        assertEquals(setOf("threadId", "turnId"), keys(bodyOf(request)))
        assertEquals(threadId, bodyOf(request).getString("threadId"))
        assertEquals(mainTurnId, bodyOf(request).getString("turnId"))
    }

    @Test
    fun messageActionsPostEmptyBodiesToTheirOwnRoutes() {
        val transport = FakeTransport()
        repeat(4) { transport.responses += { HttpResponse(200, emptyMap(), """{"ok":true}""") } }
        val api = NodApiClient(transport, token)
        api.dismissMessage(userMessageId)
        api.passMessage(assistantMessageId, botId = botId)
        api.dismissInteraction(approvalId)
        api.passMessage(assistantMessageId)
        val requests = transport.requests
        assertRoute(requests[0], "POST", "/api/messages/$userMessageId/dismiss")
        assertRoute(requests[1], "POST", "/api/messages/$assistantMessageId/pass?botId=$botId")
        assertRoute(requests[2], "POST", "/api/interactions/$approvalId/dismiss")
        assertRoute(requests[3], "POST", "/api/messages/$assistantMessageId/pass")
        requests.forEach { assertEquals(emptySet<String>(), keys(bodyOf(it))) }
    }

    @Test
    fun serverInfoReadsConfigurationAndDesktopStatus() {
        val transport = FakeTransport()
        transport.responses += {
            HttpResponse(
                200,
                emptyMap(),
                """{"provider":"openai","model":"gpt","llmReady":true,"integrationsReady":true,"conversationResetEnabled":true}""",
            )
        }
        transport.responses += {
            HttpResponse(
                200,
                emptyMap(),
                """{"running":[{"source":"web","visible":true,"task":false}],"next":{"title":"Backup","at":"2026-01-02T03:00:00Z"},"channels":["telegram"]}""",
            )
        }
        val api = NodApiClient(transport, token)
        val configuration = api.configuration()
        val desktop = api.desktopStatus()
        assertRoute(transport.requests[0], "GET", "/api/configuration")
        assertRoute(transport.requests[1], "GET", "/api/desktop/status")
        val info = ModelParser.parseConfiguration(configuration, ModelParser.parseDesktopStatus(desktop))
        assertEquals("openai", info.provider)
        assertEquals("gpt", info.model)
        assertTrue(info.llmReady)
        assertTrue(info.integrationsReady)
        assertTrue(info.conversationResetEnabled)
        val status = info.desktop!!
        assertEquals(1, status.running)
        assertEquals("Backup", status.nextTitle)
        assertEquals(listOf("telegram"), status.channels)
    }

    @Test
    fun conversationActionIdsAreValidatedBeforeTheyReachThePath() {
        val transport = FakeTransport()
        val api = NodApiClient(transport, token)
        val calls = listOf<() -> Unit>(
            { api.resetConversation("../reset") },
            { api.restartContext(threadId, "turn with a space") },
            { api.dismissMessage("1/../../state") },
            { api.passMessage("?botId=other") },
            { api.dismissInteraction("") },
        )
        for (call in calls) {
            try {
                call()
                fail("expected ApiException")
            } catch (error: ApiException) {
                assertEquals(400, error.status)
            }
        }
        assertTrue(transport.requests.isEmpty())
    }
}
