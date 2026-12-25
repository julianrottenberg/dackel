package nod.client.ui

import java.time.LocalDate
import java.time.ZoneId
import nod.client.logic.SignInStep
import nod.client.model.AgentParser
import nod.client.model.SetupParser
import nod.client.model.Usage
import nod.client.ui.Samples.filled
import org.json.JSONArray
import org.json.JSONObject

/** Made-up memory, vault, apps, channels and usage, in the form the server sends them. */
object SetupSamples {
    fun fill(setup: NodSetup) {
        setup.memory.data = SetupParser.memory(JSONObject(MEMORY.filled()))
        setup.vault.data = SetupParser.vault(JSONArray(VAULT.filled()))
        setup.vaultDetails = mapOf("v1" to SetupParser.vaultDetails(JSONObject("""{"username":"ada@example.org","hasPassword":true,"hasAuthenticator":false}""")))
        setup.apps.data = SetupParser.apps(JSONArray(APPS))
        setup.catalog.data = SetupParser.apps(JSONArray(CATALOG))
        setup.channels.data = SetupParser.channels(JSONObject(CHANNELS), JSONObject(LIVE_CHANNELS.filled()))
        setup.usage.data = usage(limit = 25.0, reached = false)
        setup.helpers.models.data = AgentParser.models(JSONObject(MODELS))
    }

    fun usage(limit: Double?, reached: Boolean): Usage {
        val first = LocalDate.now().withDayOfMonth(1)
        val days = first.lengthOfMonth()
        val gone = 20
        val daily = listOf(0.42, 1.1, 0.0, 0.31, 0.77, 2.35, 0.64, 0.12, 0.0, 0.93, 1.48, 0.55, 0.39, 0.0, 0.81, 1.92, 0.7, 0.24, 1.05, 0.46)
        val month = JSONObject()
            .put("start", first.atStartOfDay(ZoneId.systemDefault()).toInstant().toString())
            .put("timeZone", ZoneId.systemDefault().id)
            .put("days", days).put("elapsedDays", gone - 0.4)
            .put("spentUsd", daily.sum()).put("forecastUsd", daily.sum() / (gone - 0.4) * days)
            .put("planUsd", 0).put("backgroundUsd", 3.1).put("unpriced", true).put("daily", JSONArray(daily))
        val json = JSONObject(USAGE.filled()).put("month", month)
            .put("preparation", JSONObject().put("monthlyUsd", 5).put("spentUsd", 1.2).put("reached", false))
        if (limit != null) json.put("limit", JSONObject().put("monthlyUsd", limit).put("reached", reached))
        return SetupParser.usage(json)
    }

    /** The log of the morning summary. */
    fun steps(setup: NodSetup) {
        val page = SetupParser.usageSteps(JSONObject(STEPS.filled()))
        setup.stepLogs = mapOf("u2" to StepLog(page.steps, page.total, read = true))
    }

    /** A sign-in that waits for the address from the browser. */
    fun browserSignIn(setup: NodSetup) {
        setup.connect(checkNotNull(setup.catalog.data).first { it.slug == "calendar" })
        checkNotNull(setup.signIn).apply {
            url = "https://accounts.example.org/authorize?client_id=sample&state=sample"
            step = SignInStep.Browser(url)
        }
    }

    /** The form for a service Nod found by itself. */
    fun keyForm(setup: NodSetup) {
        setup.connect(checkNotNull(setup.catalog.data).first { it.slug == "weather" })
        checkNotNull(setup.signIn).apply {
            val id = "3b1c5c1e-1111-4111-8111-111111111111"
            step = SignInStep.Form(id)
            this.setup = SetupParser.appSetup(id, JSONObject(KEY_FORM))
        }
    }

    private const val MEMORY = """{"saving": true, "sensitive": false,
      "notes": [
        {"path": "about/home", "area": "about", "text": "Lives in a flat with a balcony and grows tomatoes there.", "status": "confirmed", "updated": "@12 09:00"},
        {"path": "about/work", "area": "about", "text": "Works from home on Mondays and Fridays.", "status": "tentative", "updated": "@1 09:00"},
        {"path": "preferences/mail", "area": "preferences", "text": "Wants short mails without a greeting line, and never before 8 in the morning.", "status": "confirmed",
         "updated": "@3 18:00", "sources": [{"text": "Chat", "at": "@3 18:00", "channel": "web", "quote": "Keep my mails short, and please nothing before eight."}]},
        {"path": "people/ben", "area": "people", "text": "Ben is a colleague. They plan the spring trip together.", "status": "confirmed", "updated": "@5 12:00", "learnedFrom": "email"},
        {"path": "routines/friday", "area": "routines", "text": "Takes the 08:05 train on Fridays.", "status": "confirmed", "updated": "@6 07:00", "expires": "2030-03-31"}],
      "archive": [{"path": "about/old", "area": "about", "text": "Looks for a flat with a garden.", "reason": "superseded", "archived": "@12 09:00"}],
      "skills": [{"name": "book-a-table", "description": "Books a table at a restaurant Ada likes.", "body": "1. Ask for the day\n2. Try the **window** first", "updated": "@8 10:00", "version": 2,
        "history": [{"version": 1, "description": "Books a table.", "body": "1. Ask for the day", "updated": "@20 10:00"}]}],
      "skillArchive": [{"name": "old-report", "description": "The report from last year.", "archived": "@40 10:00"}],
      "addedSkills": [{"name": "write-minutes", "description": "Turns notes into minutes.", "body": "Start with the decisions.", "added": "@20 10:00", "source": "example.org", "inUse": false, "hash": "sample"}]}"""

    private const val VAULT = """[
      {"id": "v1", "kind": "login", "origin": "https://rail.example.org", "label": "Train tickets", "username": "ada@example.org", "updatedAt": "@30 10:00"},
      {"id": "v2", "kind": "login", "origin": "https://library.example.org", "label": "library.example.org", "username": "ada", "updatedAt": "@60 10:00"},
      {"id": "v3", "kind": "login", "origin": "https://old.example.org", "label": "Old shop", "unreadable": true, "updatedAt": "@300 10:00"},
      {"id": "v4", "kind": "card", "label": "Travel card", "brand": "Visa", "last4": "4242", "expiryMonth": 4, "expiryYear": 2031, "updatedAt": "@10 10:00"}]"""

    private const val APPS = """[
      {"slug": "mail", "name": "Mail", "description": "Read and send mail", "status": "connected", "connectionId": "c1", "accountName": "Ada", "accountEmail": "ada@example.org"},
      {"slug": "mail", "name": "Mail", "description": "Read and send mail", "status": "connected", "connectionId": "c2", "accountEmail": "team@example.org", "reconnectRequired": true},
      {"slug": "notes", "name": "Notes", "description": "Notes and lists", "status": "connected", "connectionId": "c3", "accountName": "Ada", "disconnectPending": true}]"""

    private const val CATALOG = """[
      {"slug": "calendar", "name": "Calendar", "description": "Events, invitations and free times", "status": "not_configured"},
      {"slug": "weather", "name": "Weather", "description": "Forecasts for any place", "status": "not_configured"},
      {"slug": "tickets", "name": "Tickets", "description": "Reads and updates the tickets of a team, with their comments, their files and everything that hangs on them", "status": "not_configured"}]"""

    private const val KEY_FORM = """{"name": "Weather", "setupText": "Make a key in your account and paste it here.", "setupUrl": "https://weather.example.org/keys",
      "catalogApp": false, "hints": {"token": "It begins with wx_"}, "paths": [{"kind": "api", "endpoint": "https://api.weather.example.org", "auth": "token", "scope": "forecasts"}]}"""

    private const val CHANNELS = """{"ready": true, "channels": [
      {"provider": "telegram", "enabled": true, "mode": "polling", "accountName": "Nod", "accountHandle": "@example_nod_bot", "connectionState": "connected", "allowedUserId": "1"},
      {"provider": "whatsapp", "enabled": false}]}"""

    private const val LIVE_CHANNELS = """{"channels": [{"provider": "telegram", "available": true, "lastMessageAt": "@0 08:12"}]}"""

    private const val STEPS = """{"total": 6, "steps": [
      {"at": "@0 07:00", "kind": "model", "title": "Answer · small-1-5", "detail": "4.1k in · 310 out"},
      {"at": "@0 07:00", "kind": "tool", "title": "Workspace command", "failed": true, "command": {"id": "c1", "command": "python3 summary.py --day today", "state": "failed", "exitCode": 1}},
      {"at": "@0 07:01", "kind": "action", "title": "Sent mail", "detail": "ada@example.org", "because": {"kind": "schedule", "text": "Every morning at 7"}},
      {"at": "@0 07:01", "kind": "reply", "title": "Replied", "detail": "Three meetings today, the first one at 9."}]}"""

    private const val USAGE = """{"week": {"things": 23, "actions": 41}, "entries": [
      {"id": "u1", "at": "@0 10:42", "title": "Which train should I take on Friday?", "source": "chat", "costUsd": 0.18, "actions": [
        {"label": "Read calendar", "read": true, "because": {"kind": "message", "whole": true, "text": ""}}]},
      {"id": "u2", "at": "@0 07:00", "title": "Morning summary", "source": "schedule", "costUsd": 0.06, "actions": [
        {"label": "Sent mail", "target": "ada@example.org", "because": {"kind": "schedule", "text": "Every morning at 7"}},
        {"label": "Added event", "target": "Review with Ben", "because": {"kind": "approved"}}]},
      {"id": "u3", "at": "@1 16:00", "title": "Compare three desk lamps", "source": "task", "costUsd": null, "pricing": "unpriced", "error": "The shop's page did not load.", "actions": []}],
      "next": {"at": "@2 10:00", "id": "u4"}}"""
}

internal const val SAMPLE_KEYS = "00000000-0000-4000-8000-00000000c001"
internal const val SAMPLE_ROUTER = "00000000-0000-4000-8000-00000000c002"
private const val SAMPLE_BROKEN = "00000000-0000-4000-8000-00000000c003"

internal const val MODELS = """
{
  "connections": [
    {"id": "$SAMPLE_KEYS", "provider": "anthropic", "method": "api_key", "label": "", "status": "connected", "managed": false,
     "keyEnding": "x7Qa", "models": [
       {"id": "claude-sonnet-5-5", "name": "Claude Sonnet 5.5", "efforts": ["low", "medium", "high", "max"], "images": true,
        "contextWindow": 1000000, "pricing": {"input": 3, "output": 15}},
       {"id": "claude-haiku-5-5", "name": "Claude Haiku 5.5", "efforts": ["off", "low", "medium", "high"], "images": true,
        "contextWindow": 200000, "pricing": {"input": 1, "output": 5}}
     ]},
    {"id": "$SAMPLE_ROUTER", "provider": "openrouter", "method": "api_key", "label": "", "status": "connected", "managed": false,
     "keyEnding": "9fK2", "models": [
       {"id": "deepseek/deepseek-v4", "name": "DeepSeek V4", "efforts": [], "images": false, "contextWindow": 128000,
        "pricing": {"input": 0.3, "output": 1.2}},
       {"id": "qwen/qwen-4-coder", "name": "Qwen 4 Coder", "efforts": ["low", "medium", "high"], "images": false,
        "contextWindow": 262144, "pricing": "variable", "ownerPricing": "free"}
     ]},
    {"id": "$SAMPLE_BROKEN", "provider": "mistral", "method": "api_key", "label": "", "status": "reconnect", "managed": false,
     "keyEnding": "a1B2", "issue": {"reason": "Mistral refused the key. Add a new one."}, "models": []}
  ],
  "selection": {"connectionId": "$SAMPLE_KEYS", "modelId": "claude-sonnet-5-5", "effort": "medium"},
  "routes": {"schedule": "light"},
  "backups": [{"connectionId": "$SAMPLE_ROUTER", "modelId": "deepseek/deepseek-v4", "effort": "medium"}],
  "light": {"connectionId": "$SAMPLE_KEYS", "modelId": "claude-haiku-5-5", "effort": "low"}
}
"""
