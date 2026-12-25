package nod.client

import androidx.compose.ui.test.assertIsEnabled
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import nod.client.model.Artifact
import nod.client.model.SetupParser
import nod.client.model.ModelParser
import nod.client.logic.ActionFilter
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import nod.client.ui.LocalHandovers
import nod.client.ui.rememberHandovers
import nod.client.ui.theme.NodTheme
import nod.client.ui.AppSignInScreen
import nod.client.ui.FileScreen
import android.Manifest
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import nod.client.data.AppSettings
import nod.client.logic.AppSignIn
import nod.client.logic.SignInStep
import nod.client.model.MemoryArea
import nod.client.model.VaultEntry
import nod.client.net.HttpResponse
import nod.client.ui.NodController
import nod.client.ui.NodSetup
import nod.client.ui.Route
import nod.client.ui.SetupPage
import nod.client.ui.SignInOutcome
import nod.client.ui.VaultField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Memory, vault, apps, channels and usage against a made-up server. */
@RunWith(RobolectricTestRunner::class)
class SetupPagesTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val setup: NodSetup get() = controller.setup
    private val appId = "3b1c5c1e-1111-4111-8111-111111111111"
    private val code = "a".repeat(43)

    /** Without a token the app stays on its first page and opens no connection of its own. */
    @Before
    fun start() {
        compose.waitForSettings(controller)
        act {
            testApi = nod.api
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "")
        }
    }

    /** Draws one page without the rest of the app around it. */
    private fun page(content: @Composable () -> Unit) {
        compose.runOnUiThread { compose.activity.setContent {
                NodTheme { CompositionLocalProvider(LocalHandovers provides rememberHandovers(controller), content = content) }
            } }
        compose.waitForIdle()
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    /** An answer from another thread arrives only when the main one is given time for it. */
    private fun wait(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            compose.waitForIdle()
            if (compose.runOnUiThread(what)) return
            assertTrue("it never happened", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    // The vault

    private val login = """{"id":"v1","kind":"login","label":"Rail","origin":"https://rail.example.org","username":"ada"}"""

    private fun openVault() {
        nod.on("GET /api/vault", "[$login]")
        nod.on("POST /api/vault/v1/details", """{"username":"ada@example.org","hasPassword":true}""")
        act {
            open(Route.Setup(SetupPage.VAULT))
            setup.unlockVault()
            setup.vault.refresh()
        }
        wait { setup.vault.data?.size == 1 }
    }

    @Test
    fun theVaultLocksWhenTheAppLeavesTheScreen() {
        openVault()
        val entry = setup.vault.data!!.single()
        act { setup.openVaultEntry(entry, card = false) }
        wait { setup.vaultForm?.details != null }
        assertEquals("ada@example.org", setup.vaultForm!!.username)
        act {
            setup.vaultForm!!.password = "correct horse"
            setup.vaultForm!!.label = "My train"
            left()
        }
        assertFalse(setup.vaultOpen)
        assertNull(setup.vault.data)
        assertTrue(setup.vaultDetails.isEmpty())
        assertEquals("", setup.vaultForm!!.password)
        assertTrue("the owner is told", setup.vaultForm!!.wiped)
        assertEquals("what is no secret stays", "My train", setup.vaultForm!!.label)
    }

    @Test
    fun theVaultLocksWhenItsPageIsLeft() {
        openVault()
        act { back() }
        assertFalse(setup.vaultOpen)
        assertNull(setup.vault.data)
    }

    @Test
    fun anAnswerThatComesAfterTheLockIsThrownAway() {
        openVault()
        val entry = setup.vault.data!!.single()
        val asked = CountDownLatch(2)
        val locked = CountDownLatch(1)
        val late = { body: String ->
            asked.countDown()
            locked.await(10, TimeUnit.SECONDS)
            HttpResponse(200, emptyMap(), body)
        }
        nod.on("GET /api/vault") { late("[$login]") }
        nod.on("POST /api/vault/v1/details") { late("""{"username":"ada@example.org"}""") }
        act {
            setup.openVaultEntry(entry, card = false)
            setup.vault.refresh()
        }
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        act { left() }
        locked.countDown()
        Thread.sleep(300)
        compose.waitForIdle()
        assertNull(setup.vault.data)
        assertTrue(setup.vaultDetails.isEmpty())
        assertEquals("", setup.vaultForm!!.username)
    }

    @Test
    fun aNewLoginIsCheckedThenSaved() {
        openVault()
        act { setup.openVaultEntry(null, card = false) }
        val form = setup.vaultForm!!
        act { setup.saveVaultEntry() }
        assertEquals(VaultField.WEBSITE, form.problem)
        act {
            form.website = "www.library.example.org/login"
            setup.saveVaultEntry()
        }
        assertEquals(VaultField.LOGIN, form.problem)
        nod.on("POST /api/vault", """{"id":"v2"}""")
        act {
            form.username = " ada "
            form.password = " with spaces "
            setup.saveVaultEntry()
        }
        wait { controller.route == Route.Setup(SetupPage.VAULT) }
        val sent = nod.sent("POST /api/vault").single()
        assertEquals("https://www.library.example.org", sent.getString("origin"))
        assertEquals("library.example.org", sent.getString("label"))
        assertEquals("ada", sent.getString("username"))
        assertEquals("a password is sent as typed", " with spaces ", sent.getString("password"))
        assertEquals(4, sent.length())
        assertNull(setup.vaultForm)
        assertEquals("", form.password)
    }

    @Test
    fun aChangedLoginKeepsThePasswordThatWasNotTyped() {
        openVault()
        act { setup.openVaultEntry(setup.vault.data!!.single(), card = false) }
        wait { setup.vaultForm?.details != null }
        nod.on("PATCH /api/vault/v1", "{}")
        act {
            setup.vaultForm!!.label = "Train"
            setup.saveVaultEntry()
        }
        wait { controller.route == Route.Setup(SetupPage.VAULT) }
        val sent = nod.sent("PATCH /api/vault/v1").single()
        assertEquals(setOf("label", "username"), sent.keys().asSequence().toSet())
    }

    @Test
    fun aCardIsCheckedFieldByField() {
        openVault()
        act { setup.openVaultEntry(null, card = true) }
        val form = setup.vaultForm!!
        fun problem(change: () -> Unit): VaultField? {
            act {
                change()
                setup.saveVaultEntry()
            }
            return form.problem
        }
        assertEquals(VaultField.NUMBER, problem { form.number = "4242 4242 4242 4241" })
        assertEquals(VaultField.EXPIRY, problem { form.number = "4242 4242 4242 4242" })
        assertEquals(VaultField.HOLDER, problem { form.expiry = "04/31" })
        nod.on("POST /api/vault", """{"error":"The vault is full"}""", 409)
        assertNull(problem { form.holder = "Ada Example" })
        wait { form.error != null }
        assertEquals("The vault is full", form.error)
        assertEquals("the page stays", Route.Setup(SetupPage.VAULT_ENTRY), controller.route)
        assertEquals("what was typed stays too", "4242 4242 4242 4242", form.number)
        val sent = nod.sent("POST /api/vault").single()
        assertEquals("4242424242424242", sent.getString("cardNumber"))
        assertEquals(4, sent.getInt("expiryMonth"))
        assertEquals(2031, sent.getInt("expiryYear"))
    }

    // Memory

    private fun memory(vararg texts: String) = """{"saving":true,"sensitive":false,"notes":[""" +
        texts.withIndex().joinToString(",") { (at, text) -> """{"path":"about/n$at","area":"about","text":"$text"}""" } + "]}"

    @Test
    fun aChangeShowsWhatNodAnswers() {
        nod.on("GET /api/memory", memory("Likes tea"))
        act {
            open(Route.Setup(SetupPage.MEMORY))
            setup.memory.refresh()
        }
        wait { setup.memory.data != null }
        nod.on("POST /api/memory/notes", memory("Likes tea", "Has a balcony"))
        act {
            setup.openNote(null)
            setup.noteForm!!.area = MemoryArea.ABOUT
            setup.noteForm!!.text = "  Has a balcony "
            setup.saveNote()
        }
        wait { controller.route == Route.Setup(SetupPage.MEMORY) }
        assertEquals("Has a balcony", nod.sent("POST /api/memory/notes").single().getString("text"))
        assertEquals(2, setup.memory.data!!.notes.size)
        assertNull(setup.noteForm)
    }

    @Test
    fun aSwitchGoesBackWhenNodRefuses() {
        nod.on("GET /api/memory", memory("Likes tea"))
        act { setup.memory.refresh() }
        wait { setup.memory.data != null }
        nod.on("PATCH /api/memory", """{"error":"Not now"}""", 409)
        act { setup.setSaving(false) }
        wait { setup.memory.data?.saving == true && controller.notice != null }
        assertEquals("Not now", controller.notice)
        assertTrue(setup.memory.busy.isEmpty())
    }

    @Test
    fun theAnswerToTheLastQuestionStays() {
        val asked = AtomicInteger()
        val slow = CountDownLatch(1)
        val given = AtomicInteger()
        nod.on("GET /api/memory") {
            val turn = asked.incrementAndGet()
            if (turn == 1) slow.await(10, TimeUnit.SECONDS)
            given.incrementAndGet()
            HttpResponse(200, emptyMap(), memory(if (turn == 1) "Old" else "New"))
        }
        act { setup.memory.refresh() }
        wait { asked.get() == 1 }
        act { setup.memory.refresh() }
        wait { setup.memory.data?.notes?.single()?.text == "New" }
        assertFalse(setup.memory.loading)
        slow.countDown()
        wait { given.get() == 2 }
        repeat(30) {
            compose.waitForIdle()
            Thread.sleep(10)
        }
        assertEquals("New", setup.memory.data!!.notes.single().text)
    }

    @Test
    fun anotherServerShowsNothingOfTheLastOne() {
        nod.on("GET /api/memory", memory("Likes tea"))
        act { setup.memory.refresh() }
        wait { setup.memory.data != null }
        act {
            setup.memoryQuery = "tea"
            setup.telegramToken = "1:x"
            setup.clear()
        }
        assertNull(setup.memory.data)
        assertEquals("", setup.memoryQuery)
        assertEquals("", setup.telegramToken)
    }

    // Apps

    private val service = "https://accounts.example.org/authorize?state=x"

    private fun connectMail() {
        nod.on("GET /api/apps/catalog", """[{"slug":"mail","name":"Mail","status":"not_configured"}]""")
        nod.on("GET /api/apps", "[]")
        nod.on("POST /api/apps/mail/connect", """{"url":"$service","attempt":"$code"}""")
        nod.on("POST /api/apps/setup-status", """{"completed":[],"apps":[{"hash":"${AppSignIn.hash(service)}","available":true}]}""")
        act { setup.catalog.refresh() }
        wait { setup.catalog.data != null }
        act { setup.connect(setup.catalog.data!!.single()) }
        wait { setup.signIn?.step != null }
    }

    @Test
    fun aSignInEndsWithThePastedAddress() {
        connectMail()
        val form = setup.signIn!!
        assertEquals(SignInStep.Browser(service), form.step)
        assertTrue(form.away)
        fun paste(text: String) = act {
            form.pasted = text
            setup.handOver()
        }
        paste("https://example.org/")
        assertNotNull(form.error)
        paste("http://localhost:4310/api/apps/callback?code=1&state=" + "b".repeat(43))
        assertNull("nothing of another sign-in goes out", nod.requests.firstOrNull { "/callback" in it.path })
        val query = "code=1&state=$code"
        nod.on("GET /api/apps/callback?$query", "", 302, mapOf("location" to "/connected.html?connection=connected"))
        nod.on("GET /api/apps", """[{"slug":"mail","status":"connected","connectionId":"c1"}]""")
        paste("http://localhost:4310/api/apps/callback?$query")
        wait { form.outcome != null }
        assertEquals(SignInOutcome.CONNECTED, form.outcome)
        assertEquals("", form.pasted)
        wait { setup.apps.data?.size == 1 }
    }

    @Test
    fun aNewSignInEndsTheOneBefore() {
        connectMail()
        nod.on("POST /api/apps/setup-cancel", "{}")
        val first = setup.signIn
        act { setup.connect(setup.catalog.data!!.single()) }
        wait { setup.signIn !== first && setup.signIn?.step != null }
        assertEquals(AppSignIn.hash(service), nod.sent("POST /api/apps/setup-cancel").single().getString("hash"))
    }

    @Test
    fun aKeyGoesOutOnceAndIsForgotten() {
        nod.on(
            "GET /api/apps/discovery/$appId",
            """{"name":"Weather","paths":[{"kind":"api","endpoint":"https://api.weather.example.org","auth":"token"}]}""",
        )
        act { assertTrue(openOwnLink("https://nod.example.ts.net/apps?connect=$appId")) }
        wait { setup.signIn?.setup != null }
        val form = setup.signIn!!
        assertEquals("Weather", form.name)
        assertEquals(listOf("https://api.weather.example.org"), form.setup!!.targets.map { it.address })
        nod.on("POST /api/apps/discovery/$appId/complete", """{"error":"The key was refused"}""", 400)
        act {
            form.keys[NodSetup.ONE_KEY] = " wx_1 "
            setup.submitSetup()
        }
        wait { form.error != null }
        assertEquals("The key was refused", form.error)
        assertNull(form.outcome)
        nod.on("POST /api/apps/discovery/$appId/complete", "{}")
        act { setup.submitSetup() }
        wait { form.outcome == SignInOutcome.CONNECTED }
        assertEquals("wx_1", nod.sent("POST /api/apps/discovery/$appId/complete").last().getString("token"))
        assertTrue(form.keys.isEmpty())
    }

    @Test
    fun aKeyIsForgottenWhenItsPageIsLeft() {
        nod.on("GET /api/apps/discovery/$appId", """{"name":"Weather","paths":[{"kind":"api","endpoint":"x","auth":"token"}]}""")
        act { setup.openSetup(appId) }
        wait { setup.signIn?.setup != null }
        act {
            setup.signIn!!.keys[NodSetup.ONE_KEY] = "wx_1"
            back()
        }
        assertTrue(setup.signIn!!.keys.isEmpty())
    }

    @Test
    fun linksOpenTheAppsOwnPages() {
        act { assertTrue(openOwnLink("/memory")) }
        assertEquals(Route.Setup(SetupPage.MEMORY), controller.route)
        act { assertFalse(openOwnLink("https://example.org/vault")) }
        assertEquals(Route.Setup(SetupPage.MEMORY), controller.route)
    }

    // Channels

    @Test
    fun theTelegramLinkIsShownOnce() {
        nod.on("GET /api/channel-settings", """{"ready":true,"channels":[{"provider":"telegram","enabled":true,"mode":"polling"}]}""")
        nod.on("GET /api/channels", """{"channels":[]}""")
        nod.on("PUT /api/channel-settings/telegram", """{"pairingUrl":"https://t.me/example_bot?start=code"}""")
        val token = "1234567890:AAExample_example-example0123456789"
        act {
            setup.openTelegram()
            setup.telegramToken = "Use this token:\n$token\nKeep it safe"
            setup.connectTelegram()
        }
        wait { setup.telegramLink.isNotEmpty() }
        assertEquals(token, nod.sent("PUT /api/channel-settings/telegram").single().getString("botToken"))
        assertEquals("", setup.telegramToken)
        act { back() }
        assertEquals("", setup.telegramLink)
    }

    // Usage

    @Test
    fun olderEntriesFollowWithoutRepeats() {
        fun entries(vararg ids: String) = ids.joinToString(",") { """{"id":"$it","title":"$it"}""" }
        nod.on("GET /api/trust", """{"entries":[${entries("u1", "u2")}],"next":{"at":"t2","id":"u2"}}""")
        nod.on("GET /api/trust/entries?at=t2&id=u2", """{"entries":[${entries("u2", "u3")}],"next":null}""")
        act { setup.usage.refresh() }
        wait { setup.usage.data != null }
        assertTrue(setup.moreUsage)
        act { setup.loadOlderUsage() }
        wait { setup.older.isNotEmpty() && !setup.olderBusy }
        assertEquals(listOf("u3"), setup.older.map { it.id })
        assertFalse(setup.moreUsage)
    }

    @Test
    fun theStepsOfAnEntryAreReadPageByPageAndForgottenWithThePage() {
        fun steps(from: Int, count: Int) = (from until from + count).joinToString(",") { """{"at":"2026-12-22T10:00:00Z","kind":"note","title":"Step $it"}""" }
        nod.on("GET /api/trust", """{"entries":[{"id":"u1","title":"Plan"}],"next":null}""")
        nod.on("GET /api/trust/entries/u1/steps", """{"steps":[${steps(0, 2)}],"total":3}""")
        nod.on("GET /api/trust/entries/u1/steps?offset=2", """{"error":"Not now"}""", status = 503)
        act { open(Route.Setup(SetupPage.ACTIONS)) }
        act { setup.loadSteps("u1") }
        wait { setup.stepLogs["u1"]?.read == true }
        assertTrue(setup.stepLogs["u1"]!!.more)
        act { setup.loadSteps("u1") }
        wait { setup.stepLogs["u1"]?.error != null }
        assertEquals("what was there stays", 2, setup.stepLogs["u1"]!!.steps.size)
        nod.on("GET /api/trust/entries/u1/steps?offset=2", """{"steps":[${steps(2, 1)}],"total":3}""")
        act { setup.loadSteps("u1") }
        wait { setup.stepLogs["u1"]?.steps?.size == 3 }
        assertFalse(setup.stepLogs["u1"]!!.more)
        assertNull(setup.stepLogs["u1"]!!.error)
        act { back() }
        assertTrue(setup.stepLogs.isEmpty())
    }

    @Test
    fun theFiltersTellActionsApprovalsAndProblemsApart() {
        val page = SetupParser.usagePage(
            JSONObject(
                """{"entries":[
                {"id":"looked","title":"a","actions":[{"label":"Read calendar","read":true}]},
                {"id":"approved","title":"b","actions":[{"label":"Sent mail","because":{"kind":"approved"}}]},
                {"id":"failed","title":"c","error":"No page","actions":[]}]}""",
            ),
        )
        fun shown(filter: ActionFilter) = page.entries.filter(filter::shows).map { it.id }
        assertEquals(listOf("looked", "approved", "failed"), shown(ActionFilter.ALL))
        assertEquals(listOf("approved"), shown(ActionFilter.CHANGED))
        assertEquals(listOf("approved"), shown(ActionFilter.APPROVED))
        assertEquals(listOf("failed"), shown(ActionFilter.FAILED))
    }

    // Search over all chats

    private fun hit(id: String, at: String) = """{"id":"$id","role":"assistant","text":"Lunch $id","createdAt":"$at"}"""

    @Test
    fun theWideSearchAsksEveryChatAndSaysWhatIsMissing() {
        nod.on("GET /api/messages/search?q=lunch", "[${hit("m1", "2026-12-20T10:00:00Z")}]")
        nod.on("GET /api/messages/search?q=lunch&botId=ada", "[${hit("m2", "2026-12-21T10:00:00Z")}]")
        act {
            appState = ModelParser.parseState(
                JSONObject("""{"thread":{"id":"t"},"messages":[],"tasks":[],"bots":[{"id":"ada","name":"Ada"},{"id":"ben","name":"Ben"}]}"""),
            )
        }
        val found = runBlocking { controller.searchEverywhere("lunch") }.getOrThrow()
        assertEquals(listOf("ada" to "m2", null to "m1"), found.items.map { it.botId to it.message.id })
        assertEquals("Ben's chat gave no answer", 1, found.missing)
    }

    @Test
    fun aSearchNoChatAnsweredIsAnError() {
        act { appState = null }
        assertTrue(runBlocking { controller.searchEverywhere("lunch") }.isFailure)
    }

    @Test
    fun aDeletedEntryLeavesTheList() {
        openVault()
        nod.on("DELETE /api/vault/v1") {
            nod.on("GET /api/vault", "[]")
            HttpResponse(200, emptyMap(), "{}")
        }
        val entry = setup.vault.data!!.single() as VaultEntry.Login
        act { setup.deleteVaultEntry(entry) }
        wait { setup.vault.data?.isEmpty() == true }
    }

    // Skills and tasks

    private fun skills(learned: String = "", added: String = "") =
        JSONObject(memory()).put("skills", org.json.JSONArray("[$learned]")).put("addedSkills", org.json.JSONArray("[$added]")).toString()

    private val table = """{"name":"book-a-table","description":"Tables","body":"Call first","updated":"2026-12-20T10:00:00Z","version":2,""" +
        """"history":[{"version":1,"description":"Tables","body":"Write","updated":"2026-12-19T10:00:00Z"}]}"""

    @Test
    fun aSkillIsChangedAndAnOldVersionComesBack() {
        nod.on("GET /api/memory", skills(learned = table))
        nod.on("PATCH /api/memory/skills/book-a-table", skills(learned = table.replace("Call first", "Call twice")))
        nod.on("POST /api/memory/skills/book-a-table/restore", skills(learned = table.replace("Call first", "Write")))
        act { setup.memory.refresh() }
        wait { setup.memory.data?.skills?.size == 1 }
        val skill = setup.memory.data!!.skills.single()
        assertEquals(listOf(1), skill.history.map { it.version })
        act {
            open(Route.Setup(SetupPage.MEMORY))
            setup.edit(skill)
            setup.skillForm!!.body = "Call twice"
            setup.saveSkill()
        }
        wait { setup.memory.data!!.skills.single().body == "Call twice" }
        assertEquals("""PATCH /api/memory/skills/book-a-table {"body":"Call twice"}""", nod.last())
        assertNull("the page closes", setup.skillForm)
        act { setup.restore(skill, 1) }
        wait { setup.memory.data!!.skills.single().body == "Write" }
    }

    @Test
    fun aRefusedSkillKeepsWhatWasTyped() {
        nod.on("GET /api/memory", skills(learned = table))
        nod.on("PATCH /api/memory/skills/book-a-table", """{"error":"no"}""", status = 403)
        act { setup.memory.refresh() }
        wait { setup.memory.data?.skills?.size == 1 }
        act {
            setup.edit(setup.memory.data!!.skills.single())
            setup.skillForm!!.body = "Call twice"
            setup.saveSkill()
        }
        wait { setup.skillForm?.error != null }
        assertEquals(compose.activity.getString(R.string.server_needs_update), setup.skillForm!!.error)
        assertEquals("Call twice", setup.skillForm!!.body)
    }

    @Test
    fun aTaskIsRenamedAndItsCommandsAreReadOnlyWhenAsked() {
        fun task(title: String) = """{"task":{"id":"t1","title":"$title","status":"working","work":"chat"},"events":[]}"""
        nod.on("GET /api/tasks/t1", task("Find a train"))
        nod.on("GET /api/tasks/t1/commands", """{"commands":[{"id":"1","command":"ls","state":"finished","exitCode":0,"output":"a"}]}""")
        nod.on("PATCH /api/tasks/t1", """{"ok":true}""")
        act {
            setup.tasks.open("t1")
            viewModelScope.launch { setup.tasks.load("t1") }
        }
        wait { setup.tasks.desk.data?.task?.title == "Find a train" }
        assertTrue(nod.requests.none { it.path.endsWith("/commands") })
        act { setup.tasks.showCommands(true) }
        wait { setup.tasks.commands.data?.size == 1 }
        nod.on("GET /api/tasks/t1", task("Find a bus"))
        act { setup.tasks.rename("  Find a bus ") }
        wait { setup.tasks.desk.data?.task?.title == "Find a bus" }
        assertEquals("Find a bus", nod.sent("PATCH /api/tasks/t1").single().getString("title"))
        act { back() }
        assertNull("nothing stays when the page is left", setup.tasks.commands.data)
    }

    @Test
    fun anAppWithItsOwnAddressTakesAClientIdMadeByHand() {
        nod.on("GET /api/apps/discovery/$appId", """{"name":"n8n","needsAddress":true,"catalogApp":true,"paths":[],"callbackUrl":"https://nod.example.ts.net/callback"}""")
        nod.on("POST /api/apps/discovery/$appId/instance", """{"error":"Not reachable"}""", 400)
        act { setup.openSetup(appId) }
        wait { setup.signIn?.setup != null }
        page { AppSignInScreen(controller) }
        compose.onNodeWithText("Client ID (optional)").performScrollTo().assertExists()
        compose.onNodeWithText("https://nod.example.ts.net/callback").performScrollTo().assertExists()
        val form = setup.signIn!!
        act {
            form.address = "https://flows.example.org"
            form.clientId = " made-by-hand "
            setup.submitSetup()
        }
        wait { form.error != null }
        assertEquals("made-by-hand", nod.sent("POST /api/apps/discovery/$appId/instance").single().getString("clientId"))
    }

    @Test
    fun anAppThatNodSignsInToAlsoTakesAClientIdMadeByHand() {
        nod.on("GET /api/apps/discovery/$appId", """{"name":"Garden","catalogApp":true,"paths":[{"kind":"mcp","endpoint":"https://garden.example.org/mcp","auth":"oauth"}],"callbackUrl":"https://nod.example.ts.net/callback"}""")
        act { setup.openSetup(appId) }
        wait { setup.signIn?.setup != null }
        page { AppSignInScreen(controller) }
        compose.onNodeWithText("Client ID (optional)").performScrollTo().assertExists()
        compose.onNodeWithText("https://nod.example.ts.net/callback").performScrollTo().assertExists()
        compose.onNodeWithText("Continue").performScrollTo().assertIsEnabled()
    }

    @Test
    fun aFileTheOwnerSentOffersNoDeleting() {
        val id = "a1111111-1111-4111-8111-111111111111"
        val group = "b1111111-1111-4111-8111-111111111111"
        fun meta(version: String) = """{"id":"$id","name":"list.txt","mimeType":"text/plain","size":4,"url":"/api/artifacts/$id"$version}"""
        nod.on("GET /api/artifacts/$id/metadata", meta(""))
        val file = Artifact(id, "list.txt", "text/plain", 4, "/api/artifacts/$id")
        page { FileScreen(controller, file) }
        wait { nod.requests.any { it.path == "/api/artifacts/$id/metadata" } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Delete").assertDoesNotExist()
        page { }
        nod.on("GET /api/artifacts/$id/metadata", meta(""","version":{"id":"$group","version":1,"title":"List","type":"docs"}"""))
        page { FileScreen(controller, file) }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Delete").fetchSemanticsNodes().isNotEmpty() }
    }
}
