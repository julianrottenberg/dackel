package nod.client

import nod.client.logic.AppSignIn
import nod.client.model.AppStatus
import nod.client.model.AppTarget
import nod.client.model.ChannelState
import nod.client.model.MemoryArea
import nod.client.model.SetupParser
import nod.client.model.UsageCursor
import nod.client.model.VaultEntry
import nod.client.net.ApiException
import nod.client.model.ModelSelection
import nod.client.model.ScheduleModel
import nod.client.net.addHelper
import nod.client.net.addModelKey
import nod.client.net.addNote
import nod.client.net.archiveNote
import nod.client.net.authorizeApp
import nod.client.net.cancelSignIn
import nod.client.net.changeHelper
import nod.client.net.chooseBackups
import nod.client.net.chooseModel
import nod.client.net.chooseScheduleModel
import nod.client.net.completeApp
import nod.client.net.confirmNote
import nod.client.net.confirmSkill
import nod.client.net.connectApp
import nod.client.net.deleteHelper
import nod.client.net.deleteSkill
import nod.client.net.disconnectApp
import nod.client.net.editNote
import nod.client.net.editSkill
import nod.client.net.finishSignIn
import nod.client.net.forgetArchivedNote
import nod.client.net.forgetNote
import nod.client.net.models
import nod.client.net.refreshModels
import nod.client.net.removeConnection
import nod.client.net.renameTask
import nod.client.net.restoreSkill
import nod.client.net.restoreSkillVersion
import nod.client.net.setAppAddress
import nod.client.net.setMonthlyLimit
import nod.client.net.setPreparationLimit
import nod.client.net.setTaskModel
import nod.client.net.signInProgress
import nod.client.net.taskCommands
import nod.client.net.usageBefore
import nod.client.net.vaultDetails
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Nod refuses a body with a field it does not know, so these are compared word for word. */
@RunWith(RobolectricTestRunner::class)
class SetupApiTest {
    private val nod = FakeNod()
    private val api = nod.api
    private val appId = "3b1c5c1e-1111-4111-8111-111111111111"

    /** Runs [call] and returns what went out. What comes back does not matter here. */
    private fun request(call: () -> Any?): String {
        runCatching(call)
        return nod.last()
    }

    private fun refused(call: () -> Any?) {
        val before = nod.requests.size
        try {
            call()
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(400, error.status)
        }
        assertEquals("nothing went out", before, nod.requests.size)
    }

    @Test
    fun memoryRequests() {
        assertEquals("""POST /api/memory/notes {"area":"people","text":"Ben likes tea"}""", request { api.addNote(MemoryArea.PEOPLE, "Ben likes tea") })
        assertEquals("""PATCH /api/memory/notes/people/ben {"text":"x"}""", request { api.editNote("people/ben", "x") })
        assertEquals("""PATCH /api/memory/notes/people/ben {"confirm":true}""", request { api.confirmNote("people/ben") })
        assertEquals("""POST /api/memory/notes/people/ben/archive {}""", request { api.archiveNote("people/ben") })
        assertEquals("DELETE /api/memory/notes/people/ben", request { api.forgetNote("people/ben") })
        assertEquals(
            """POST /api/memory/archive/forget {"path":"people/ben","archived":"2026-12-01T10:00:00Z"}""",
            request { api.forgetArchivedNote("people/ben", "2026-12-01T10:00:00Z") },
        )
        assertEquals("DELETE /api/memory/skills/book-a-table", request { api.deleteSkill("book-a-table", added = false) })
        assertEquals("DELETE /api/memory/added-skills/a%2Fb", request { api.deleteSkill("a/b", added = true) })
        assertEquals("""POST /api/memory/skill-archive/restore {"name":"old","archived":"x"}""", request { api.restoreSkill("old", "x") })
        for (bad in listOf("people", "../state", "people/..", "people/ben/x", "")) refused { api.forgetNote(bad) }
    }

    @Test
    fun appRequests() {
        assertEquals("""POST /api/apps/mail/connect {"returnTo":"window"}""", request { api.connectApp("mail", null, newAccount = false) })
        assertEquals(
            """POST /api/apps/mail/connect {"returnTo":"window","connectionId":"c1","newAccount":true}""",
            request { api.connectApp("mail", "c1", newAccount = true) },
        )
        assertEquals("""POST /api/apps/mail/accounts/c1/disconnect {}""", request { api.disconnectApp("mail", "c1") })
        val url = "https://accounts.example.org/a"
        val hash = AppSignIn.hash(url)
        assertEquals(
            """POST /api/apps/setup-status {"hashes":["$hash"],"pairingUrl":"$url"}""",
            request { api.signInProgress(url) },
        )
        assertEquals("""POST /api/apps/setup-cancel {"hash":"$hash"}""", request { api.cancelSignIn(url) })
        assertEquals(
            """POST /api/apps/discovery/$appId/authorize {"returnTo":"window","restart":true,"restartAttempt":null}""",
            request { api.authorizeApp(appId, null, null) },
        )
        assertEquals(
            """POST /api/apps/discovery/$appId/complete {"token":"k","accountName":"Ada"}""",
            request { api.completeApp(appId, mapOf("" to "k"), "Ada") },
        )
        assertEquals(
            """POST /api/apps/discovery/$appId/complete {"token":{"USER":"ada","KEY":"k"},"accountName":""}""",
            request { api.completeApp(appId, linkedMapOf("USER" to "ada", "KEY" to "k"), "") },
        )
        val body = JSONObject(request { api.setAppAddress(appId, "https://tickets.example.org", "k", "id") }.substringAfter(" {").let { "{$it" })
        assertEquals("a key wins over a client id", setOf("instanceUrl", "returnTo", "token"), body.keys().asSequence().toSet())
        refused { api.connectApp("../state", null, false) }
    }

    @Test
    fun theReturnOfASignInIsHandedOverAsItIs() {
        val query = "code=4%2F0Ab&state=" + "a".repeat(43)
        nod.on("GET /api/apps/callback?$query", "", 302, mapOf("location" to "/connected.html?connection=connected"))
        assertEquals("connected", api.finishSignIn(query))
        nod.on("GET /api/apps/callback?$query", """{"error":"Too many requests"}""", 429)
        assertEquals(429, (runCatching { api.finishSignIn(query) }.exceptionOrNull() as ApiException).status)
    }

    @Test
    fun usageRequests() {
        assertEquals("""PUT /api/trust/limit {"monthlyUsd":25}""", request { api.setMonthlyLimit(25.0) })
        assertEquals("""PUT /api/trust/limit {"monthlyUsd":null}""", request { api.setMonthlyLimit(null) })
        assertEquals("""PUT /api/trust/limit {"preparationUsd":2.5}""", request { api.setPreparationLimit(2.5) })
        assertEquals(
            "GET /api/trust/entries?at=2026-12-01T10%3A00%3A00Z&id=u%2F1",
            request { api.usageBefore(UsageCursor("2026-12-01T10:00:00Z", "u/1")) },
        )
    }

    @Test
    fun theVaultIsNeverAskedForASecret() {
        nod.on("POST /api/vault/v1/details", """{"username":"ada","password":"not for the app","hasPassword":true}""")
        val details = api.vaultDetails("v1")
        assertEquals("ada", details.username)
        assertTrue(details.hasPassword)
        assertFalse("a password that comes along is not kept", details.toString().contains("not for the app"))
        refused { api.vaultDetails("v1/password") }
    }

    // What comes back

    @Test
    fun entriesWithoutANameAreLeftOut() {
        val memory = SetupParser.memory(
            JSONObject("""{"saving":true,"notes":[{"path":"about/a","area":"about","text":"x"},{"area":"about","text":"no path"},{"path":"new/a","area":"new","text":"unknown area"}]}"""),
        )
        assertEquals(listOf("about/a"), memory.notes.map { it.path })
        assertTrue(memory.saving)
        assertEquals(0, SetupParser.memory(JSONObject("{}")).notes.size)
        val vault = SetupParser.vault(JSONArray("""[{"id":"1","kind":"card","last4":"4242"},{"kind":"login"},{"id":"2","usernameHint":"a…"}]"""))
        assertEquals("4242", (vault[0] as VaultEntry.Card).last4)
        assertEquals("a…", (vault[1] as VaultEntry.Login).username)
        assertEquals(2, vault.size)
    }

    @Test
    fun anAccountThatNodCannotUseAsksForANewSignIn() {
        val apps = SetupParser.apps(
            JSONArray("""[{"slug":"mail","status":"connected","connectionId":"c1","reconnectRequired":true},{"slug":"notes","status":"connected","connectionId":null},{"slug":"new","status":"of a kind"}]"""),
        )
        assertTrue(apps[0].needsSignIn)
        assertFalse(apps[1].needsSignIn)
        assertNull("null is no id", apps[1].connectionId)
        assertEquals(AppStatus.NOT_CONFIGURED, apps[2].status)
        assertEquals("new", apps[2].name)
    }

    @Test
    fun theFormOfAnAppNamesWhoGetsTheKey() {
        val setup = SetupParser.appSetup(
            appId,
            JSONObject(
                """{"service":"Weather","paths":[{"kind":"cli","command":"weather","env":["USER","KEY"],"auth":"token"},
                {"kind":"mcp","endpoint":"https://api.example.org","scope":"Read mail"},{"kind":"mcp","endpoint":"https://send.example.org","scope":"Send mail"}],
                "credentialLabels":{"KEY":"Your key"},"oauthStatus":null}""",
            ),
        )
        assertEquals("Weather", setup.name)
        assertEquals(
            listOf(AppTarget("weather"), AppTarget("https://api.example.org", "Read mail"), AppTarget("https://send.example.org", "Send mail")),
            setup.targets,
        )
        assertEquals(listOf("USER", "KEY"), setup.fields)
        assertEquals("Your key", setup.labels["KEY"])
        assertFalse(setup.known)
        assertFalse(setup.oauth)
        assertEquals("", setup.status)
    }

    @Test
    fun progressIsReadForThisSignInOnly() {
        val mine = AppSignIn.hash("a")
        val other = AppSignIn.hash("b")
        val json = JSONObject("""{"completed":["$other"],"apps":[{"hash":"$mine","available":false,"error":"Denied"},{"hash":"$other","available":true}]}""")
        val progress = SetupParser.progress(json, mine)
        assertFalse(progress.completed)
        assertFalse(progress.available)
        assertEquals("Denied", progress.error)
        assertTrue(SetupParser.progress(json, other).completed)
        assertFalse("an unknown one is over", SetupParser.progress(json, "c").available)
    }

    private fun telegram(settings: String, live: String = """{"provider":"telegram","available":true}"""): ChannelState =
        SetupParser.channels(JSONObject("""{"ready":true,"channels":[$settings]}"""), JSONObject("""{"channels":[$live]}"""))
            .items.first { it.provider == JSONObject(settings).getString("provider") }.state

    /** Nod's list is empty until the first one is set up. */
    @Test
    fun aChannelThatWasNeverSetUpCanBeConnected() {
        val channels = SetupParser.channels(JSONObject("""{"ready":true,"channels":[]}"""), JSONObject("{}"))
        assertEquals(listOf("telegram" to ChannelState.OFF, "whatsapp" to ChannelState.OFF), channels.items.map { it.provider to it.state })
    }

    @Test
    fun aChannelIsOnOnlyWhenItWorks() {
        val on = """"provider":"telegram","enabled":true,"mode":"polling""""
        assertEquals(ChannelState.ON, telegram("""{$on,"allowedUserId":"1"}"""))
        assertEquals("nobody opened the link yet", ChannelState.UNFINISHED, telegram("""{$on}"""))
        assertEquals("set up on the server", ChannelState.ON, telegram("""{$on,"managed":true}"""))
        assertEquals(ChannelState.OFF, telegram("""{"provider":"telegram","enabled":false}"""))
        assertEquals(ChannelState.FAILED, telegram("""{$on,"allowedUserId":"1"}""", """{"provider":"telegram","available":false,"error":"x"}"""))
        assertEquals(
            ChannelState.UNFINISHED,
            telegram("""{"provider":"telegram","enabled":true,"mode":"webhook","webhookStatus":"registration_pending","allowedUserId":"1"}"""),
        )
        assertEquals(ChannelState.CONNECTING, telegram("""{"provider":"whatsapp","enabled":true,"mode":"linked","connectionState":"connecting"}"""))
    }

    @Test
    fun usageWithoutNumbersIsStillAPage() {
        val usage = SetupParser.usage(JSONObject("""{"month":{"daily":[1,null,-2,0.5]},"limit":{"monthlyUsd":null}}"""))
        assertEquals(listOf(1.0, 0.0, 0.0, 0.5), usage.daily)
        assertNull(usage.limitUsd)
        assertEquals(0.0, usage.spentUsd, 0.0)
        assertNull(SetupParser.usagePage(JSONObject("""{"entries":[],"next":{"at":"x"}}""")).next)
        val action = SetupParser.usagePage(
            JSONObject("""{"entries":[{"id":"u","actions":[{"label":"Sent mail","target":"ada@example.org","because":{"kind":"message","whole":true}}]}]}"""),
        ).entries.single().actions.single()
        assertEquals("Sent mail: ada@example.org", action.text)
        assertEquals("asked", action.because)
    }

    private val connection = "00000000-0000-4000-8000-00000000c001"
    private val helper = "6f1c5c1e-2222-4222-8222-222222222222"

    @Test
    fun modelRequests() {
        val chosen = ModelSelection(connection, "big", "high")
        val selection = """{"connectionId":"$connection","modelId":"big","effort":"high"}"""
        assertEquals("GET /api/models", request { api.models() })
        assertEquals("PUT /api/models/selection $selection", request { api.chooseModel(chosen) })
        assertEquals("""PUT /api/models/routes {"lane":"schedule","route":null}""", request { api.chooseScheduleModel(ScheduleModel.SameAsNod) })
        assertEquals("""PUT /api/models/routes {"lane":"schedule","route":"light"}""", request { api.chooseScheduleModel(ScheduleModel.Light) })
        assertEquals(
            """PUT /api/models/routes {"lane":"schedule","route":$selection}""",
            request { api.chooseScheduleModel(ScheduleModel.Chosen(chosen)) },
        )
        assertEquals("""PUT /api/models/backups {"backups":[$selection]}""", request { api.chooseBackups(listOf(chosen)) })
        assertEquals("""PUT /api/models/backups {"backups":[]}""", request { api.chooseBackups(emptyList()) })
        assertEquals("POST /api/models/connections/$connection/refresh {}", request { api.refreshModels(connection) })
        assertEquals("DELETE /api/models/connections/$connection", request { api.removeConnection(connection) })
        assertEquals("""POST /api/models/keys {"provider":"openai","key":"sk-made-up-key"}""", request { api.addModelKey("openai", "sk-made-up-key") })
        refused { api.removeConnection("../keys") }
        refused { api.refreshModels("x/y") }
    }

    @Test
    fun helperRequests() {
        nod.on("POST /api/bots", """{"id":"$helper","name":"Kim"}""")
        assertEquals("""POST /api/bots {"name":"Kim","avatar":"clay:cat:mint"}""", request { api.addHelper("Kim", "clay:cat:mint", null) })
        assertEquals(helper, api.addHelper("Kim", "clay:cat:mint", null))
        assertEquals(
            """POST /api/bots {"name":"Kim","avatar":"clay:cat:mint","model":{"connectionId":"$connection","modelId":"big","effort":"low"}}""",
            request { api.addHelper("Kim", "clay:cat:mint", ModelSelection(connection, "big", "low")) },
        )
        assertEquals(
            """PATCH /api/bots/$helper {"job":"Waters the garden"}""",
            request { api.changeHelper(helper, JSONObject().put("job", "Waters the garden")) },
        )
        assertEquals("DELETE /api/bots/$helper", request { api.deleteHelper(helper) })
        refused { api.deleteHelper("../memory") }
        refused { api.changeHelper("a b", JSONObject()) }
    }

    @Test
    fun taskRequests() {
        assertEquals("""PATCH /api/tasks/t1 {"title":"Find a bus"}""", request { api.renameTask("t1", "Find a bus") })
        assertEquals("""PUT /api/tasks/t1/model {"model":null}""", request { api.setTaskModel("t1", null) })
        val chosen = ModelSelection("c1", "big", "low")
        assertEquals("PUT /api/tasks/t1/model {\"model\":${chosen.toJson()}}", request { api.setTaskModel("t1", chosen) })
        assertEquals("GET /api/tasks/t1/commands", request { api.taskCommands("t1") })
    }

    @Test
    fun skillRequests() {
        val hash = "a".repeat(64)
        assertEquals("""PATCH /api/memory/skills/book-a-table {"body":"Call first"}""", request { api.editSkill("book-a-table", null, "Call first") })
        assertEquals(
            """PATCH /api/memory/skills/book-a-table {"description":"Tables","body":"Call"}""",
            request { api.editSkill("book-a-table", "Tables", "Call") },
        )
        assertEquals("""POST /api/memory/skills/book-a-table/restore {"version":2}""", request { api.restoreSkillVersion("book-a-table", 2) })
        assertEquals("""POST /api/memory/added-skills/a%2Fb/confirm {"hash":"$hash"}""", request { api.confirmSkill("a/b", hash) })
    }
}
