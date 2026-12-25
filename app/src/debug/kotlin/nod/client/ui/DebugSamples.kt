package nod.client.ui

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nod.client.data.AppSettings
import nod.client.data.DraftStore
import nod.client.logic.ConnectionState
import nod.client.logic.LiveAnswer
import nod.client.logic.LiveState
import nod.client.model.AppState
import nod.client.model.DesktopStatus
import nod.client.model.ModelParser
import nod.client.model.ServerInfo
import nod.client.model.Turn
import nod.client.model.WorkParser
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/**
 * Made-up data in the form the server sends it, so the screens can be tested without a
 * tailnet. This file belongs to the debug source set; release builds use the empty stub.
 */
object Samples {
    fun chats(controller: NodController) {
        connected(controller)
        controller.open(Route.Chats)
    }

    fun empty(controller: NodController) {
        connected(controller)
        val state = state().copy(messages = emptyList(), tasks = emptyList(), bots = emptyList())
        show(controller, state)
        controller.work.schedules = emptyList()
        controller.work.ideas = emptyList()
        controller.files = emptyList()
        controller.open(Route.Chat(null))
    }

    fun working(controller: NodController) {
        connected(controller)
        val turn = Turn(id = "turn-live", status = "running", source = "main", createdAt = at(0, 11, 20))
        show(controller, state().copy(messages = state().messages.filter { it.id.startsWith("m") }, turns = listOf(turn)))
        controller.live = LiveState(
            listOf(LiveAnswer("live", turn.id, null, "I found three trains that fit. The **08:05** is the quickest, and it has")),
        )
        controller.open(Route.Chat(null))
    }

    fun signIn(controller: NodController) {
        connected(controller)
        controller.connectionState = ConnectionState.NeedsSignIn
        controller.loginUrl = "https://login.tailscale.com/a/0123456789abcdef"
        controller.appState = null
        controller.open(Route.Chats)
    }

    /** Unlike the samples above this saves its settings, and every call goes through the real client. */
    @SuppressLint("VisibleForTests")
    fun server(controller: NodController) {
        val app = controller.getApplication<android.app.Application>()
        val token = "synthetic-sample-token-not-a-secret"
        val settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = token, hostname = "phone-0000")
        nod.client.data.SettingsStore(app).save(settings)
        controller.testArchive = nod.client.data.ChatArchive(app)
        controller.testApi = nod.client.net.NodApiClient(SampleServer(STATE, HELPER_CHAT, SCHEDULES, IDEAS), token)
        // No Tailscale here, or the app would wait for a sign-in and never ask the made-up server.
        controller.node = NodController.Companion.AlwaysRunning
        controller.settings = settings
        controller.onlineVoice.client = SampleSpeech.client
        controller.open(Route.Chats)
    }

    private fun connected(controller: NodController) {
        controller.sampleMode = true
        // The sample chats have no saved server, and sharing into them should still work.
        nod.client.ShareActivity.allowWithoutSetup = true
        controller.settings = AppSettings(
            serverUrl = "https://nod.example.ts.net",
            token = "synthetic-sample-token-not-a-secret",
            hostname = "phone-0000",
            theme = controller.settings?.theme ?: nod.client.data.ThemeChoice.SYSTEM,
        )
        controller.connectionState = ConnectionState.Connected
        controller.loginUrl = ""
        controller.canRecord = true
        controller.live = LiveState()
        show(controller, state())
        controller.work.schedules = WorkParser.parseSchedules(JSONArray(SCHEDULES.filled()))
        controller.work.ideas = WorkParser.parseIdeas(JSONObject(IDEAS.filled()))
        controller.files = ModelParser.parseArtifacts(JSONArray(FILES.filled()))
        SetupSamples.fill(controller.setup)
        controller.serverInfo = ServerInfo(
            provider = "Example",
            model = "example-large",
            llmReady = true,
            integrationsReady = true,
            conversationResetEnabled = true,
            desktop = DesktopStatus(running = 1, nextTitle = "Morning summary", channels = listOf("Telegram")),
        )
    }

    private fun show(controller: NodController, state: AppState) {
        controller.appState = state
        controller.activity = state.activity
        controller.pages = buildMap {
            put(DraftStore.chatKey(null), ChatPage(state.messages, hasMore = true))
            for (bot in state.bots) put(DraftStore.chatKey(bot.id), ChatPage(helperChat(bot.id), hasMore = false))
        }
        controller.unread.refreshed()
    }

    private fun state(): AppState = ModelParser.parseState(JSONObject(STATE.filled()))

    private fun helperChat(botId: String) = ModelParser.parseMessages(
        JSONArray(HELPER_CHAT.filled()).apply {
            for (index in 0 until length()) getJSONObject(index).put("botId", botId).let { it.put("id", it.getString("id") + botId) }
            if (botId == "bot-kim") put(JSONObject(HELPER_QUESTION.filled()))
        },
    )

    private fun at(daysAgo: Long, hour: Int, minute: Int): String =
        LocalDate.now().minusDays(daysAgo).atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toString()

    /** Turns "@1 09:12" into that time one day ago. */
    internal fun String.filled(): String = Regex("@(-?\\d+) (\\d\\d):(\\d\\d)").replace(this) {
        at(it.groupValues[1].toLong(), it.groupValues[2].toInt(), it.groupValues[3].toInt())
    }
}

@Composable
fun DebugSampleControls(controller: NodController, modifier: Modifier = Modifier) {
    if (controller.sampleMode) return
    Panel(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Debug build only")
            QuietButton("Sample chats (connected)", onClick = { Samples.chats(controller) })
            QuietButton("Sample empty chat", onClick = { Samples.empty(controller) })
            QuietButton("Sample working chat", onClick = { Samples.working(controller) })
            QuietButton("Sample sign-in state", onClick = { Samples.signIn(controller) })
            QuietButton("Made-up server (saves settings)", onClick = { Samples.server(controller) })
        }
    }
}

private const val STATE = """
{
  "threadId": "sample-thread",
  "hasEarlierMessages": true,
  "configuration": {"llmReady": true, "conversationResetEnabled": true},
  "bots": [
    {"id": "bot-ada", "name": "Ada", "job": "Plans the week", "status": "idle", "avatar": "", "question": "",
     "instructions": "Plan on Sundays. Keep Friday afternoons free.",
     "model": {"connectionId": "$SAMPLE_KEYS", "modelId": "claude-sonnet-5-5", "effort": "high"},
     "lastMessage": {"from": "bot", "text": "The notes for Ben are ready.", "at": "@0 10:20"}},
    {"id": "bot-ben", "name": "Ben", "job": "Sorts the inbox", "status": "working", "avatar": "", "question": "",
     "model": {"connectionId": "$SAMPLE_ROUTER", "modelId": "deepseek/deepseek-v4", "effort": "medium"},
     "lastMessage": {"from": "owner", "text": "Please sort the inbox.", "at": "@1 18:05"}},
    {"id": "bot-kim", "name": "Kim", "job": "Looks after the garden", "status": "idle", "avatar": "🌱", "question": "",
     "model": {"connectionId": "$SAMPLE_KEYS", "modelId": "claude-haiku-5-5", "effort": "low"},
     "lastMessage": {"from": "bot", "text": "Water the tomatoes on Thursday.", "at": "@4 08:00"}}
  ],
  "activity": [
    {"turnId": "turn-ben", "botId": "bot-ben", "title": "Sorting the inbox", "step": "Reading 14 new mails", "site": "", "doing": "", "since": "@0 11:00"}
  ],
  "tasks": [
    {"id": "t1", "title": "Book a table for Friday", "now": "", "result": "", "status": "needs_you",
     "question": "Two tables are free. Inside at 19:00 or outside at 20:30?", "questionMessageId": "ask-question", "updatedAt": "@0 11:16"},
    {"id": "t2", "title": "Sort the inbox", "now": "Reading 14 new mails", "result": "", "status": "working", "botId": "bot-ben",
     "steps": ["Read", "Group", "Draft answers", "Report"], "stepIndex": 1, "updatedAt": "@0 11:00"},
    {"id": "t3", "title": "Ask the print shop for a price", "now": "", "result": "", "status": "waiting",
     "waitingFor": [{"who": "Print shop", "via": "Mail"}], "updatedAt": "@0 09:00"},
    {"id": "t4", "title": "Compare three desk lamps", "now": "", "result": "The second one is the brightest and costs the least.",
     "status": "done", "updatedAt": "@1 16:00", "closedAt": "@1 16:00"},
    {"id": "t6", "title": "Buy plants for the balcony", "now": "", "result": "", "status": "needs_you", "botId": "bot-kim",
     "delegation": {"messageId": "m4", "resultId": null, "name": "Kim", "parentId": null},
     "question": "How much may they cost?", "questionMessageId": "h3", "updatedAt": "@0 11:18"},
    {"id": "t5", "title": "Download the bank statement", "now": "", "result": "The bank page did not load.",
     "status": "failed", "updatedAt": "@2 10:00", "closedAt": "@2 10:00"}
  ],
  "messages": [
    {"id": "m1", "role": "user", "createdAt": "@1 09:12", "text": "Hi Nod, can you check the plan for Ben and Ada?"},
    {"id": "m2", "role": "assistant", "createdAt": "@1 09:13",
     "text": "Sure. Ben has two meetings on Monday, and Ada is free from Wednesday. I'll send both an update at ben@example.org and ada@example.org.",
     "reactions": [{"reaction": "👍", "actor": "user"}]},
    {"id": "m3", "role": "user", "createdAt": "@0 10:28", "text": "Thanks!"},
    {"id": "m4", "role": "user", "createdAt": "@0 10:29", "text": "What did we spend on trains this year?"},
    {"id": "m5", "role": "assistant", "createdAt": "@0 10:30",
     "text": "Less than last year, mostly because of the **spring break**.\n\n- Tickets: 412 €\n- Seats: 36 €\n\nThe numbers come from the [shared notes](https://example.org/notes).",
     "presentation": {"type": "chart", "title": "Train costs", "chart": "bar", "unit": "€", "caption": "January to June", "series": [
       {"label": "Costs", "points": [{"label": "Jan", "value": 48}, {"label": "Feb", "value": 96}, {"label": "Mar", "value": 120},
        {"label": "Apr", "value": 22}, {"label": "May", "value": 84}, {"label": "Jun", "value": 78}]}]}},
    {"id": "m6", "role": "user", "createdAt": "@0 10:41", "text": "Which train should I take on Friday? Here's my calendar.",
     "attachments": [{"id": "a1", "name": "calendar.pdf", "mimeType": "application/pdf", "size": 182044, "url": "/api/artifacts/a1"}]},
    {"id": "m7", "role": "assistant", "turnId": "turn-m7", "createdAt": "@0 10:42", "text": "The 08:05 fits best. You arrive an hour before the first meeting.",
     "presentation": {"type": "items", "title": "Trains on Friday", "ranked": true, "items": [
       {"title": "08:05, direct", "sub": "Arrives 10:12", "value": "39 €", "status": {"label": "Best fit", "tone": "done"}},
       {"title": "08:32, one change", "sub": "Arrives 10:58", "value": "29 €"},
       {"title": "09:05, direct", "sub": "Arrives 11:12", "value": "45 €", "warning": "Nearly sold out"}]}},
    {"id": "m8", "role": "assistant", "speakerBotId": "bot-ada", "speakerName": "Ada", "createdAt": "@0 10:44",
     "text": "I kept Friday afternoon free, so the way back fits too."},
    {"id": "ask-approval", "role": "assistant", "createdAt": "@0 11:14", "text": "I wrote the weekly summary for Ben.",
     "approval": {"id": "ap1", "state": "pending", "title": "Send the weekly summary to Ben", "decline": "Don't send", "app": "Mail", "slug": "mail",
      "fields": [{"label": "To", "value": "ben@example.org"}, {"label": "Subject", "value": "Weekly summary"}],
      "body": "Hi Ben, here is the summary with the notes from Ada and the plan for next week.", "bodyCut": true}},
    {"id": "ask-done", "role": "assistant", "createdAt": "@0 11:15", "text": "",
     "approval": {"id": "ap2", "state": "done", "title": "Move 12 old notes to the archive", "app": "Notes", "slug": "notes",
      "fields": [{"label": "Folder", "value": "Archive 2025"}], "body": "", "bodyCut": false}},
    {"id": "ask-question", "role": "assistant", "createdAt": "@0 11:16", "text": "Two tables are free on Friday. Which one do you want?",
     "answerChoicesPending": true, "answerChoices": {"multiple": false, "options": [
       {"id": "in", "label": "Inside at 19:00", "description": "Next to the window"},
       {"id": "out", "label": "Outside at 20:30", "description": "Under the trees"}]}}
  ]
}
"""

private const val HELPER_CHAT = """
[
  {"id": "h1", "role": "user", "createdAt": "@1 14:00", "text": "Can you write the notes for this week?"},
  {"id": "h2", "role": "assistant", "createdAt": "@1 14:02",
   "text": "## This week\n\n1. Draft the plan\n2. Send it to ben@example.org\n\n> Copy ada@example.org before Friday.\n\n```kotlin\nval line = \"A long line of code scrolls sideways and does not wrap on the phone\"\n```\n\n| Day | Who | What |\n| --- | --- | --- |\n| Mon | Ben | Review |\n| Wed | Ada | Garden |"}
]
"""

/** What Kim asks while working on a task from Nod's chat. */
internal const val HELPER_QUESTION = """
{"id": "h3", "role": "assistant", "botId": "bot-kim", "createdAt": "@0 11:18", "text": "The balcony gets sun until noon. How much may the plants cost?",
 "answerChoicesPending": true, "answerChoices": {"multiple": false, "options": [
   {"id": "low", "label": "Up to 20 €", "description": "Herbs in pots"},
   {"id": "mid", "label": "Up to 50 €", "description": "Herbs and a small olive tree"}]}}
"""

private const val SCHEDULES = """
[
  {"id": "s1", "title": "Morning summary", "prompt": "Sum up new mail, today's calendar and the weather in five lines.",
   "kind": "recurring", "cron": "0 8 * * *", "enabled": true, "revision": 1, "nextRun": "@-1 08:00"},
  {"id": "s2", "title": "Week plan for Ben", "prompt": "Plan next week with Ben: free evenings, the train times and who cooks when.",
   "kind": "recurring", "cron": "30 17 * * 5", "enabled": true, "revision": 1, "nextRun": "@-3 17:30",
   "model": {"connectionId": "$SAMPLE_KEYS", "modelId": "claude-haiku-5-5", "effort": "low"},
   "lastRun": {"status": "failed", "createdAt": "@4 17:30", "error": "The calendar did not answer."}},
  {"id": "s3", "title": "Remind me of the dentist", "prompt": "Remind me of the dentist at 10.", "kind": "once", "runAt": "@-2 09:00",
   "enabled": true, "revision": 1, "nextRun": "@-2 09:00"},
  {"id": "s4", "title": "Tidy the downloads", "prompt": "List files in Downloads older than a month.", "kind": "recurring",
   "cron": "0 3 1 * *", "enabled": false, "revision": 1, "nextRun": "@-9 03:00"}
]
"""

private const val IDEAS = """
{"ideas": [
  {"title": "Weekly plan for Ben", "when": "Every Monday at 7:00", "app": "Mail", "sensitive": true},
  {"title": "Check train prices for Friday", "when": "Thursday afternoon", "app": "Browser"},
  {"title": "Water the garden", "when": "Every second morning"}
]}
"""

private const val FILES = """
[
  {"id": "a1", "name": "calendar.pdf", "mimeType": "application/pdf", "size": 182044, "url": "/api/artifacts/a1", "createdAt": "@0 10:41"},
  {"id": "a2", "name": "train-costs.csv", "title": "Train costs", "mimeType": "text/csv", "size": 2210, "url": "/api/artifacts/a2", "version": 3, "createdAt": "@0 10:30"},
  {"id": "a3", "name": "garden.jpg", "title": "The garden in June", "mimeType": "image/jpeg", "size": 2400310, "url": "/api/artifacts/a3", "createdAt": "@5 12:00"},
  {"id": "a4", "name": "week-plan.docx", "title": "Plan for the week with Ben and Ada, second draft", "mimeType": "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "size": 48120, "url": "/api/artifacts/a4", "version": 2, "createdAt": "@9 12:00"}
]
"""
