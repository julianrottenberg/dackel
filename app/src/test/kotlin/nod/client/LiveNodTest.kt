package nod.client

import nod.client.logic.AppLogic
import nod.client.logic.AttachmentLogic
import nod.client.logic.ChatLogic
import nod.client.logic.LiveEvent
import nod.client.logic.LiveState
import nod.client.logic.LiveStream
import nod.client.logic.Outbox
import nod.client.logic.OutgoingMessage
import nod.client.logic.TaskLogic
import nod.client.logic.UsageLogic
import nod.client.logic.mergeLatestPage
import nod.client.model.ChannelState
import nod.client.model.MemoryArea
import nod.client.model.ModelParser
import nod.client.model.UsageCursor
import nod.client.model.VaultEntry
import nod.client.net.ApiException
import nod.client.net.DownloadResult
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.NodApiClient
import nod.client.net.LineSplitter
import nod.client.net.StreamResult
import nod.client.net.addNote
import nod.client.net.addToVault
import nod.client.net.appCatalog
import nod.client.net.appSetup
import nod.client.net.apps
import nod.client.net.archiveNote
import nod.client.net.cancelSignIn
import nod.client.net.changeInVault
import nod.client.net.channels
import nod.client.net.confirmNote
import nod.client.net.connectApp
import nod.client.net.connectTelegram
import nod.client.net.deleteFromVault
import nod.client.net.editNote
import nod.client.net.finishSignIn
import nod.client.net.forgetArchivedNote
import nod.client.net.forgetNote
import nod.client.net.memory
import nod.client.net.restoreNote
import nod.client.net.setMemorySaving
import nod.client.net.setMemorySensitive
import nod.client.net.setMonthlyLimit
import nod.client.net.setPreparationLimit
import nod.client.net.signInProgress
import nod.client.net.usage
import nod.client.net.usageBefore
import nod.client.net.vault
import nod.client.net.vaultDetails
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Sends every request from inside the test Nod's container, whose network has no way out. */
private class ContainerTransport(private val container: String) : HttpTransport {
    private val script = """
        const [method, path, headers] = process.argv.slice(1);
        const chunks = [];
        for await (const chunk of process.stdin) chunks.push(chunk);
        const sent = { ...JSON.parse(headers), authorization: 'Bearer ' + process.env.NOD_AUTH_TOKEN };
        const answer = await fetch('http://localhost:4310' + path, {
          method, redirect: 'manual', headers: sent, body: chunks.length ? Buffer.concat(chunks) : undefined,
        });
        process.stdout.write(JSON.stringify([answer.status, Object.fromEntries(answer.headers)]) + '\n');
        if (answer.body) for await (const chunk of answer.body) process.stdout.write(chunk);
    """.trimIndent()

    private fun <T> call(request: HttpRequest, read: (Int, Map<String, String>, InputStream) -> T): T {
        val headers = JSONObject(request.headers.filterKeys { it != "Authorization" }).toString()
        val process = ProcessBuilder(
            "podman", "exec", "-i", container, "node", "--input-type=module", "-e", script, request.method, request.path, headers,
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            process.outputStream.use { out ->
                request.body?.let(out::write)
                request.bodyPrefix?.let(out::write)
                request.bodySource?.open()?.use { it.copyTo(out) }
                request.bodySuffix?.let(out::write)
            }
            val input = process.inputStream
            val first = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next == -1 || next == '\n'.code) break
                first.write(next)
            }
            val head = org.json.JSONArray(first.toString(Charsets.UTF_8.name()))
            val names = head.getJSONObject(1)
            return read(head.getInt(0), names.keys().asSequence().associateWith(names::getString), input)
        } finally {
            process.destroyForcibly()
        }
    }

    override fun execute(request: HttpRequest): HttpResponse =
        call(request) { status, headers, input -> HttpResponse(status, headers, input.readBytes().toString(Charsets.UTF_8)) }

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult = call(request) { status, _, input ->
        if (status !in 200..299) return@call StreamResult(status, input.readBytes().toString(Charsets.UTF_8))
        val lines = LineSplitter(onLine)
        val buffer = ByteArray(4_096)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            lines.feed(buffer, count)
        }
        StreamResult(status, "")
    }

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult = call(request) { status, headers, input ->
        onHeaders(status, headers)
        if (status !in 200..299) return@call DownloadResult(status, input.readBytes().toString(Charsets.UTF_8))
        val buffer = ByteArray(4_096)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            onBytes(buffer, count)
        }
        DownloadResult(status, "")
    }
}

/**
 * The app's own API code against a throwaway Nod. Skipped unless one is named:
 *
 *   tools/test-nod/up.sh app && tools/test-nod/check.sh app
 *   NOD_TEST_STACK=app ./gradlew testDebugUnitTest --tests '*LiveNodTest*'
 *
 * It changes the chat, so each run needs a fresh set.
 */
@RunWith(RobolectricTestRunner::class)
class LiveNodTest {
    private lateinit var transport: HttpTransport
    private lateinit var api: NodApiClient
    private val id = "00000000-0000-4000-8000-000000000"

    @Before
    fun connect() {
        val stack = System.getenv("NOD_TEST_STACK")
        assumeTrue("no test Nod named", !stack.isNullOrBlank())
        transport = ContainerTransport("nod-test-$stack-nod")
        api = NodApiClient(transport, "the container knows it")
    }

    private fun waitFor(what: String, test: () -> Boolean) {
        val end = System.currentTimeMillis() + 60_000
        while (!test()) {
            if (System.currentTimeMillis() > end) fail("gave up waiting for $what")
            Thread.sleep(500)
        }
    }

    /** The app makes no schedules, so this one comes from a request of its own. */
    @Test
    fun schedulesCanBeSwitchedRunAndDeleted() {
        val wish = """{"title":"Garden","prompt":"Say hello.","kind":"recurring","cron":"0 8 * * 1","timeZone":"UTC"}"""
        val made = transport.execute(HttpRequest("POST", "/api/schedules", mapOf("Content-Type" to "application/json"), wish.toByteArray()))
        assertEquals(made.body, 200, made.status)
        fun garden() = api.schedules().firstOrNull { it.title == "Garden" }
        val first = garden()!!
        println("schedule: $first")
        assertTrue(first.enabled)
        api.setScheduleEnabled(first, false)
        assertFalse(garden()!!.enabled)
        // A second phone with the old state must not win.
        assertTrue((runCatching { api.setScheduleEnabled(first, true) }.exceptionOrNull() as ApiException).status in 400..499)
        api.setScheduleEnabled(garden()!!, true)
        assertTrue(garden()!!.enabled)
        val ran = api.runSchedule(garden()!!, java.util.UUID.randomUUID().toString())
        println("run: $ran, running: ${garden()?.activeTurnId != null}")
        garden()?.activeTurnId?.let { turn -> runCatching { api.stopScheduleRun(first.id, turn) }.onFailure { println("stop: $it") } }
        waitFor("the end of the run") { garden()?.activeTurnId == null }
        api.deleteSchedule(first.id)
        assertEquals(null, garden())
    }

    @Test
    fun theAppUnderstandsThisNod() {
        // What every screen reads
        val state = api.state()
        assertTrue(state.messages.isNotEmpty())
        assertTrue(state.threadId.isNotBlank())
        val groups = TaskLogic.grouped(api.tasks())
        println("tasks: " + groups.mapValues { (_, tasks) -> tasks.map { it.status } })
        println("schedules: " + api.schedules().size)
        println("speech: " + api.speech())
        println("server: " + ModelParser.parseConfiguration(api.configuration()))
        println("browser: " + runCatching { api.browserState().toString() })
        println("files: " + api.listArtifacts(sort = "newest").map { it.name })
        val page = api.messages()
        assertEquals(page.messages.map { it.id }, mergeLatestPage(emptyList(), false, page.messages, page.hasMore).messages.map { it.id })
        assertTrue(api.searchMessages("summary").messages.isNotEmpty())
        assertTrue(api.messagesAround(id + "002").messages.any { it.id == id + "002" })

        // The cards that wait for an answer
        val approval = state.messages.first { it.id == id + "003" }
        assertTrue(approval.approval!!.isPending)
        val question = state.messages.first { it.id == id + "004" }
        assertTrue(question.isQuestion)
        println("question: interaction=${question.interactionId} status=${question.interactionStatus} choices=${question.answerChoices}")

        // The question is answered on its own route, and the card knows it
        question.interactionId?.let { interaction ->
            val option = question.answerChoices!!.options.first()
            api.selectInteraction(interaction, listOf(option.id))
            waitFor("the answered card") { api.state().messages.firstOrNull { it.id == question.id }?.isQuestion != true }
            val answered = api.messages().messages.first { it.id == question.id }
            println("answered: ${answered.interactionStatus} ${answered.answeredChoiceIds} ${answered.answeredText}")
            assertEquals(listOf(option.id), answered.answeredChoiceIds)
        }

        waitFor("the end of that turn") { api.state().turns.none { it.isActive } }

        // The approval is turned down
        val before = api.state()
        api.sendApprovalAnswer(
            approval.approval, approved = false, messageId = approval.id, threadId = before.threadId,
            seenMessageId = before.messages.last().id,
        )
        waitFor("the decided approval") {
            api.messages().messages.firstOrNull { it.id == approval.id }?.approval?.isPending == false
        }
        println("approval: " + api.messages().messages.first { it.id == approval.id }.approval)

        waitFor("the end of that turn too") { api.state().turns.none { it.isActive } }

        // A reaction wakes Nod, and its new turn closes open questions, so this comes after them
        api.sendReaction(id + "002", "❤️")
        assertTrue(api.state().messages.first { it.id == id + "002" }.reactions.any { it.emoji == "❤️" })

        // Writing: the live text, then the stored message under the id the app chose
        val events = CopyOnWriteArrayList<LiveEvent>()
        val listening = AtomicBoolean(true)
        val reader = thread { runCatching { api.streamEvents(listening::get) { events += LiveStream.parse(it) } } }
        Thread.sleep(3_000)
        val mine = ChatLogic.newClientMessageId()
        api.sendText("Hello", threadId = state.threadId, clientMessageId = mine)
        waitFor("the stored message") { api.state().messages.any { it.id == mine } }
        val outbox = listOf(OutgoingMessage(mine, null, "Hello", ""))
        assertEquals(emptyList<OutgoingMessage>(), Outbox.settle(outbox, api.state().messages))
        waitFor("the answer") {
            val now = api.state()
            now.turns.none { it.isActive } && now.messages.last().isAssistant && now.messages.last().createdAt > now.messages.first { it.id == mine }.createdAt
        }
        val end = api.state()
        println("events: " + events.groupingBy { it::class.simpleName }.eachCount())
        val live = events.filterIsInstance<LiveEvent.Delta>().fold(LiveState()) { live, delta -> LiveStream.apply(live, delta, state.threadId) }
        println("live: ${live.answers} last: ${end.messages.last().let { listOf(it.streamId, it.text, it.retryable) }} turns: ${end.turns.map { it.status }}")
        assertTrue(events.any { it is LiveEvent.Refresh })
        if (live.answers.isNotEmpty()) {
            assertEquals(end.messages.last().text.trim(), live.answers.last().text.trim())
            assertEquals(emptyList<Any>(), LiveStream.settle(live, end.messages, end.turns).answers)
        }
        listening.set(false)
        reader.join(20_000)
        assertFalse("the stream ends when nobody reads", reader.isAlive)

        // A file goes up, into a message, and comes back
        val file = File.createTempFile("note", ".txt").apply { writeText("A note for Ben") }
        val uploaded = api.upload(file, "note.txt", "text/plain")
        assertEquals("note.txt", uploaded.name)
        assertEquals(1, api.renewUploads(listOf(uploaded.id)).size)
        val withFile = ChatLogic.newClientMessageId()
        api.sendText("Read this", threadId = state.threadId, clientMessageId = withFile, attachmentIds = listOf(uploaded.id))
        waitFor("the message with the file") { api.state().messages.any { it.id == withFile } }
        val stored = api.state().messages.first { it.id == withFile }.attachments.single()
        val bytes = ByteArrayOutputStream()
        api.downloadArtifact(stored, AttachmentLogic.MAX_UPLOAD_BYTES) { buffer, count -> bytes.write(buffer, 0, count) }
        assertEquals("A note for Ben", bytes.toString(Charsets.UTF_8.name()))
        assertNotNull(ModelParser.parseArtifactMetadata(api.artifactMetadata(stored.id)))
        waitFor("the turn's end") { api.state().turns.none { it.isActive } }

        // Refusals keep Nod's own words
        try {
            api.stopTask("not-a-task")
            fail("expected ApiException")
        } catch (error: ApiException) {
            println("refusal: ${error.status} ${error.message}")
            assertTrue(error.status in 400..499)
        }
        api.stopTurn(all = true)

        // A clear leaves the conversation its id and gives it a mark. Words from before it are refused, later ones taken.
        val uncleared = api.state()
        assertEquals("", uncleared.chatClearedAt)
        api.sendText("Not cleared yet", threadId = uncleared.threadId, clearedAt = uncleared.chatClearedAt)
        api.sendText("/clear", threadId = uncleared.threadId)
        val after = api.state()
        println("cleared: ${after.chatClearedAt}")
        assertEquals(uncleared.threadId, after.threadId)
        assertTrue(after.chatClearedAt.isNotBlank())
        val late = refusal("words from before the clear") { api.sendText("Too late", threadId = uncleared.threadId, clearedAt = uncleared.chatClearedAt) }
        assertEquals(409, late.status)
        api.sendText("Hello again", threadId = after.threadId, clearedAt = after.chatClearedAt)
        assertEquals(listOf("/clear", "Hello again"), api.state().messages.filter { !it.isAssistant }.map { it.text })
        api.stopTurn(all = true)

        // Starting over is switched off here, and the app then does not offer it
        val server = ModelParser.parseConfiguration(api.configuration())
        if (server.conversationResetEnabled) {
            api.resetConversation(api.state().threadId)
            assertTrue(api.state().threadId != state.threadId)
        }
    }

    private fun refusal(what: String, call: () -> Any?): ApiException {
        val error = runCatching(call).exceptionOrNull() as? ApiException ?: error("$what was not refused")
        println("$what: ${error.status} ${error.message}")
        return error
    }

    @Test
    fun theSetupPagesUnderstandThisNod() {
        // Memory: write, change, archive, bring back, forget
        val before = api.memory()
        println("memory: saving=${before.saving} sensitive=${before.sensitive} notes=${before.notes.size} skills=${before.skills.size} added=${before.addedSkills.size}")
        val written = api.addNote(MemoryArea.PEOPLE, "Ben likes green tea").notes.single { it.text == "Ben likes green tea" }
        println("note: $written")
        assertEquals(MemoryArea.PEOPLE, written.area)
        assertFalse(written.unsure)
        val edited = api.editNote(written.path, "Ben likes black tea")
        println("edited: ${edited.notes} ${edited.archive}")
        val changed = edited.notes.single { it.area == MemoryArea.PEOPLE }
        assertEquals("Ben likes black tea", changed.text)
        api.confirmNote(changed.path)
        val archived = api.archiveNote(changed.path)
        assertTrue(archived.notes.none { it.path == changed.path })
        println("archived: ${archived.archive}")
        // The text from before the change is there too, under the same name.
        assertEquals(setOf("Ben likes black tea", "Ben likes green tea"), archived.archive.map { it.text }.toSet())
        val old = archived.archive.single { it.path == changed.path && it.text == changed.text }
        val back = api.restoreNote(old.path, old.archived)
        assertEquals(listOf(changed.text), back.notes.map { it.text })
        println("restored: ${back.notes} ${back.archive}")
        val first = back.archive.single { it.text == written.text }
        assertTrue(api.forgetArchivedNote(first.path, first.archived).archive.none { it.archived == first.archived })
        val second = api.addNote(MemoryArea.ROUTINES, "Waters the plants on Sundays").notes.single { it.area == MemoryArea.ROUTINES }
        assertTrue(api.forgetNote(second.path).notes.none { it.path == second.path })
        assertEquals(!before.saving, api.setMemorySaving(!before.saving).saving)
        assertEquals(before.saving, api.setMemorySaving(before.saving).saving)
        assertEquals(true, api.setMemorySensitive(true).sensitive)
        assertEquals(false, api.setMemorySensitive(false).sensitive)
        refusal("an empty note") { api.addNote(MemoryArea.ABOUT, "") }

        // Vault: the same bodies the form makes
        val login = JSONObject().put("origin", "https://rail.example.org").put("label", "Rail").put("username", "ada").put("password", "correct horse")
        println("vault: " + api.addToVault(login).keys().asSequence().toList())
        val saved = api.vault().filterIsInstance<VaultEntry.Login>().single { it.label == "Rail" }
        println("login: $saved")
        assertEquals("https://rail.example.org", saved.origin)
        val details = api.vaultDetails(saved.id)
        assertEquals("ada", details.username)
        assertTrue(details.hasPassword)
        assertFalse(details.hasAuthenticator)
        api.changeInVault(saved.id, JSONObject().put("label", "Train").put("username", "ben"))
        assertEquals("ben", api.vaultDetails(saved.id).username)
        assertTrue("the password is still there", api.vaultDetails(saved.id).hasPassword)
        val card = JSONObject().put("kind", "card").put("label", "Travel").put("cardholder", "Ada Example")
            .put("expiryMonth", 4).put("expiryYear", 2031).put("cardNumber", "4242424242424242")
        api.addToVault(card)
        val stored = api.vault().filterIsInstance<VaultEntry.Card>().single()
        println("card: $stored")
        assertEquals("4242", stored.last4)
        assertEquals(4 to 2031, stored.month to stored.year)
        assertEquals("Ada Example", api.vaultDetails(stored.id).cardholder)
        val renewed = JSONObject().put("kind", "card").put("label", "Travel").put("cardholder", "Ada Example").put("expiryMonth", 5).put("expiryYear", 2032)
        api.changeInVault(stored.id, renewed)
        assertEquals(5, api.vault().filterIsInstance<VaultEntry.Card>().single().month)
        refusal("a login without a website") { api.addToVault(JSONObject().put("label", "x").put("username", "y").put("password", "")) }
        for (entry in api.vault()) api.deleteFromVault(entry.id)
        assertTrue(api.vault().isEmpty())

        // Apps: this Nod has no way out, so a sign-in gets as far as Nod's own answer
        val apps = api.apps()
        println("apps: " + apps.map { "${it.slug} ${it.status} ${it.logo}" })
        assertTrue(apps.isNotEmpty())
        println("catalog: " + runCatching { api.appCatalog().map { it.slug to it.logo } })
        apps.firstNotNullOfOrNull { AppLogic.picturePath(it.logo) }?.let { path -> println("sign: " + runCatching { api.smallPicture(path).size }) }
        for (app in apps.take(3)) {
            println("connect ${app.slug}: " + runCatching { api.connectApp(app.slug, app.connectionId, newAccount = false) })
        }
        val url = "https://accounts.example.org/authorize?state=x"
        val progress = api.signInProgress(url)
        println("progress: $progress")
        assertFalse(progress.completed || progress.available)
        println("cancel: " + runCatching { api.cancelSignIn(url) })
        assertEquals("expired", api.finishSignIn("code=1&state=" + "a".repeat(43)))
        refusal("an unknown app") { api.appSetup(id + "999") }

        // Channels
        val channels = api.channels()
        println("channels: ready=${channels.ready} " + channels.items.map { "${it.provider} ${it.state}" })
        assertTrue(channels.items.any { it.provider == "telegram" && it.state == ChannelState.OFF })
        refusal("a made-up bot") { api.connectTelegram("1234567890:AAExample_example-example0123456789") }

        // Usage
        val usage = api.usage()
        println("usage: $usage")
        assertTrue(usage.days in 28..31)
        assertNotNull(UsageLogic.firstDay(usage))
        api.setMonthlyLimit(25.0)
        assertEquals(25.0, api.usage().limitUsd!!, 0.0)
        api.setMonthlyLimit(null)
        assertEquals(null, api.usage().limitUsd)
        api.setPreparationLimit(2.5)
        assertEquals(2.5, api.usage().preparationUsd!!, 0.0)
        usage.page.next?.let { println("older: " + api.usageBefore(it)) }
        println("from the start: " + api.usageBefore(UsageCursor("2026-01-01T00:00:00.000Z", id + "001")))
    }
}
