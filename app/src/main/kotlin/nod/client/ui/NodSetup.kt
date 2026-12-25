package nod.client.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.logic.AppLogic
import nod.client.logic.AppSignIn
import nod.client.logic.MemoryLogic
import nod.client.logic.SignInReturn
import nod.client.logic.SignInStep
import nod.client.logic.VaultLogic
import nod.client.model.AppConnection
import nod.client.model.AppSetup
import nod.client.model.ArchivedNote
import nod.client.model.ArchivedSkill
import nod.client.model.MemoryArea
import nod.client.model.MemoryNote
import nod.client.model.MemorySkill
import nod.client.model.SignInStart
import nod.client.model.UsageCursor
import nod.client.model.UsageEntry
import nod.client.model.UsageStep
import nod.client.model.VaultDetails
import nod.client.model.VaultEntry
import nod.client.net.NodApiClient
import nod.client.net.addNote
import nod.client.net.addToVault
import nod.client.net.appCatalog
import nod.client.net.appSetup
import nod.client.net.apps
import nod.client.net.archiveNote
import nod.client.net.authorizeApp
import nod.client.net.cancelSignIn
import nod.client.net.changeInVault
import nod.client.net.channels
import nod.client.net.completeApp
import nod.client.net.confirmNote
import nod.client.net.confirmSkill
import nod.client.net.connectApp
import nod.client.net.connectTelegram
import nod.client.net.deleteFromVault
import nod.client.net.deleteSkill
import nod.client.net.disconnectApp
import nod.client.net.disconnectChannel
import nod.client.net.editNote
import nod.client.net.editSkill
import nod.client.net.finishSignIn
import nod.client.net.forgetArchivedNote
import nod.client.net.forgetArchivedSkill
import nod.client.net.forgetNote
import nod.client.net.memory
import nod.client.net.pairTelegram
import nod.client.net.reconnectChannel
import nod.client.net.restoreNote
import nod.client.net.restoreSkill
import nod.client.net.restoreSkillVersion
import nod.client.net.setAppAddress
import nod.client.net.setMemorySaving
import nod.client.net.setMemorySensitive
import nod.client.net.setMonthlyLimit
import nod.client.net.setPreparationLimit
import nod.client.net.signInProgress
import nod.client.net.usage
import nod.client.net.usageBefore
import nod.client.net.usageSteps
import nod.client.net.vault
import nod.client.net.vaultDetails
import org.json.JSONObject

/** A note the owner writes or changes. It stays in memory until it is saved. */
class NoteForm(val note: MemoryNote?) {
    var area by mutableStateOf(note?.area ?: MemoryArea.ABOUT)
    var text by mutableStateOf(note?.text.orEmpty())
    var error by mutableStateOf<String?>(null)
}

/** A learned skill the owner changes. It stays in memory until it is saved. */
class SkillForm(val skill: MemorySkill) {
    var description by mutableStateOf(skill.description)
    var body by mutableStateOf(skill.body)
    var error by mutableStateOf<String?>(null)
    val changed: Boolean get() = description.trim() != skill.description || body.trim() != skill.body.trim()
}

enum class VaultField { WEBSITE, LOGIN, HOLDER, NUMBER, EXPIRY }

/** A login or a card the owner types in. What is secret about it is gone as soon as the vault locks. */
class VaultForm(val entry: VaultEntry?, val card: Boolean) {
    var label by mutableStateOf(entry?.label.orEmpty())
    var website by mutableStateOf("")
    var username by mutableStateOf("")
    var holder by mutableStateOf("")
    var expiry by mutableStateOf((entry as? VaultEntry.Card)?.let { VaultLogic.expiryText(it.month, it.year) }.orEmpty())

    var password by mutableStateOf("")
    var authenticator by mutableStateOf("")
    var number by mutableStateOf("")

    /** The owner wants no codes from this login any more. */
    var dropAuthenticator by mutableStateOf(false)

    /** What Nod has already. An existing entry can only be saved once this is known. */
    var details by mutableStateOf<VaultDetails?>(null)
    var problem by mutableStateOf<VaultField?>(null)
    var error by mutableStateOf<String?>(null)
    var wiped by mutableStateOf(false)
        private set

    fun wipe() {
        wiped = wiped || password.isNotEmpty() || authenticator.isNotEmpty() || number.isNotEmpty()
        password = ""
        authenticator = ""
        number = ""
    }

    fun typedAgain() {
        wiped = false
    }
}

enum class SignInOutcome { CONNECTED, CANCELLED, EXPIRED, FAILED }

/** One sign-in to an app, from the first tap until Nod has the account. */
class AppSignInForm(val slug: String = "", name: String = "", val logo: String = "") {
    var name by mutableStateOf(name)
    var step by mutableStateOf<SignInStep?>(null)

    /** The address Nod gave out, and the code that has to come back with it. */
    var url by mutableStateOf("")
    var attempt: String? = null

    /** Set when Nod needs a key, an address or a client id for this app. */
    var setup by mutableStateOf<AppSetup?>(null)
    var address by mutableStateOf("")
    var clientId by mutableStateOf("")
    var account by mutableStateOf("")
    val keys = mutableStateMapOf<String, String>()

    var pasted by mutableStateOf("")
    var working by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var outcome by mutableStateOf<SignInOutcome?>(null)
    internal var startedAt = SystemClock.elapsedRealtime()

    /** The owner is expected in a browser now. */
    val away: Boolean get() = outcome == null && (step is SignInStep.Browser || step is SignInStep.Computer)

    fun wipe() {
        keys.clear()
        pasted = ""
    }
}

/** The steps of one entry, as far as they are read. */
data class StepLog(
    val steps: List<UsageStep> = emptyList(),
    val total: Int = 0,
    val read: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
) {
    val more: Boolean get() = steps.size < total
}

/**
 * Nod's own setup pages on the phone: memory, vault, apps, channels and usage. Nothing of it is
 * stored here, and what only the vault may show is gone when the vault locks.
 */
class NodSetup internal constructor(private val nod: NodController) {
    val memory = Desk(nod) { it.memory() }
    val vault = Desk(nod) { it.vault() }
    val apps = Desk(nod) { it.apps() }
    val catalog = Desk(nod) { it.appCatalog() }
    val channels = Desk(nod) { it.channels() }
    val usage = Desk(nod) { it.usage() }
    val helpers = HelperSetup(nod)
    val behaviour = NodBehaviour(nod)
    val tasks = TaskPage(nod)
    val prepared = PreparedPage(nod)
    val update = AppUpdate(nod)

    /** The server is another one now. */
    internal fun clear() {
        helpers.clear()
        behaviour.desk.clear()
        tasks.clear()
        prepared.clear()
        update.clear()
        for (desk in listOf(memory, vault, apps, catalog, channels, usage)) desk.clear()
        noteForm = null
        skillForm = null
        lockVault()
        vaultForm = null
        signIn = null
        telegramToken = ""
        telegramLink = ""
        older = emptyList()
        olderNext = null
        stepLogs = emptyMap()
        memoryQuery = ""
        appQuery = ""
    }

    /** Pages that are left behind keep nothing that was typed on them. */
    internal fun left(stack: List<Route>) {
        helpers.left(stack)
        tasks.left(stack)
        prepared.left(stack)
        fun gone(page: SetupPage) = Route.Setup(page) !in stack
        if (gone(SetupPage.MEMORY)) memoryQuery = ""
        if (gone(SetupPage.APPS)) appQuery = ""
        if (gone(SetupPage.ACTIONS) && stack.none { it is Route.Steps }) stepLogs = emptyMap()
        if (gone(SetupPage.NOTE)) noteForm = null
        if (gone(SetupPage.SKILL)) skillForm = null
        if (gone(SetupPage.VAULT)) lockVault()
        if (gone(SetupPage.VAULT_ENTRY)) vaultForm = null
        if (gone(SetupPage.APP_SIGN_IN)) signIn?.wipe()
        if (gone(SetupPage.TELEGRAM)) {
            telegramToken = ""
            telegramLink = ""
        }
    }

    private fun closePage(page: SetupPage) {
        if (nod.route == Route.Setup(page)) nod.back()
    }

    // Memory

    /** Words to look for, in memory only like everything typed. */
    var memoryQuery by mutableStateOf("")
    var appQuery by mutableStateOf("")

    var noteForm by mutableStateOf<NoteForm?>(null)
        private set

    fun openNote(note: MemoryNote?) {
        noteForm = NoteForm(note)
        nod.open(Route.Setup(SetupPage.NOTE))
    }

    fun saveNote() {
        val form = noteForm ?: return
        val text = form.text.trim()
        if (text.isEmpty() || text.length > MemoryLogic.MAX_NOTE) return
        form.error = null
        memory.change("note", onDone = { closePage(SetupPage.NOTE) }, onFailed = { form.error = it }) {
            if (form.note == null) it.addNote(form.area, text) else it.editNote(form.note.path, text)
        }
    }

    fun setSaving(on: Boolean) {
        memory.data = memory.data?.copy(saving = on)
        memory.change("saving") { it.setMemorySaving(on) }
    }

    fun setSensitive(on: Boolean) {
        memory.data = memory.data?.copy(sensitive = on)
        memory.change("sensitive") { it.setMemorySensitive(on) }
    }

    fun confirm(note: MemoryNote) = memory.change(note.path) { it.confirmNote(note.path) }

    fun archive(note: MemoryNote) = memory.change(note.path) { it.archiveNote(note.path) }

    fun forget(note: MemoryNote) = memory.change(note.path) { it.forgetNote(note.path) }

    fun restore(note: ArchivedNote) = memory.change(note.path) { it.restoreNote(note.path, note.archived) }

    fun forget(note: ArchivedNote) = memory.change(note.path) { it.forgetArchivedNote(note.path, note.archived) }

    fun forget(skill: MemorySkill) =
        memory.change("skill:" + skill.name) { it.deleteSkill(skill.name, added = skill.source != null) }

    var skillForm by mutableStateOf<SkillForm?>(null)
        private set

    fun edit(skill: MemorySkill) {
        skillForm = SkillForm(skill)
        nod.open(Route.Setup(SetupPage.SKILL))
    }

    fun saveSkill() {
        val form = skillForm ?: return
        val description = form.description.trim()
        val body = form.body.trim()
        if (!form.changed || description.isEmpty() || body.isEmpty()) return
        if (description.length > MemoryLogic.MAX_SKILL_LINE || body.length > MemoryLogic.MAX_SKILL) return
        form.error = null
        memory.change("skill:" + form.skill.name, onDone = { closePage(SetupPage.SKILL) }, onFailed = {
            form.error = it
            // The page was left meanwhile, and the words would be lost without a sound.
            if (skillForm !== form) nod.notice = it
        }) { api ->
            withNewDoor(nod) {
                api.editSkill(
                    name = form.skill.name,
                    description = description.takeIf { it != form.skill.description },
                    body = body.takeIf { it != form.skill.body.trim() },
                )
            }
        }
    }

    fun restore(skill: MemorySkill, version: Int) =
        memory.change("skill:" + skill.name) { api -> withNewDoor(nod) { api.restoreSkillVersion(skill.name, version) } }

    /** The text the owner has just read is what they say yes to, and no later one. */
    fun confirm(skill: MemorySkill) =
        memory.change("skill:" + skill.name) { api -> withNewDoor(nod) { api.confirmSkill(skill.name, skill.hash) } }

    fun restore(skill: ArchivedSkill) = memory.change("skill:" + skill.name) { it.restoreSkill(skill.name, skill.archived) }

    fun forget(skill: ArchivedSkill) =
        memory.change("skill:" + skill.name) { it.forgetArchivedSkill(skill.name, skill.archived) }

    // Vault

    /** Set after the owner has proven with a finger, a face or the screen lock that it is them. */
    var vaultOpen by mutableStateOf(false)
        private set
    var vaultForm by mutableStateOf<VaultForm?>(null)
        private set
    var vaultDetails by mutableStateOf<Map<String, VaultDetails>>(emptyMap())

    fun unlockVault() {
        vaultOpen = true
        val form = vaultForm ?: return
        if (form.entry != null && form.details == null) nod.viewModelScope.launch { readDetails(form.entry) }
    }

    /** Also when the owner goes to another app, such as the one with their passwords. */
    fun lockVault() {
        vaultOpen = false
        vaultForm?.wipe()
        if (nod.sampleMode) return
        vaultDetails = emptyMap()
        vault.clear()
    }

    suspend fun readDetails(entry: VaultEntry) {
        if (nod.sampleMode || !vaultOpen) return
        val outcome = nod.guarded { nod.runningApi().vaultDetails(entry.id) }
        if (!vaultOpen) return
        val form = vaultForm?.takeIf { it.entry?.id == entry.id }
        outcome.fold(
            onSuccess = { found ->
                vaultDetails = vaultDetails + (entry.id to found)
                if (form != null && form.details == null) fill(form, found)
            },
            onFailure = { if (form != null) form.error = nod.friendly(it) else nod.notice = nod.friendly(it) },
        )
    }

    private fun fill(form: VaultForm, found: VaultDetails) {
        form.username = found.username
        form.holder = found.cardholder
        form.details = found
    }

    fun openVaultEntry(entry: VaultEntry?, card: Boolean) {
        val form = VaultForm(entry, card)
        vaultForm = form
        nod.open(Route.Setup(SetupPage.VAULT_ENTRY))
        if (entry == null) return
        val known = vaultDetails[entry.id]
        if (known != null) fill(form, known) else nod.viewModelScope.launch { readDetails(entry) }
    }

    fun saveVaultEntry() {
        val form = vaultForm ?: return
        if (form.entry != null && form.details == null && !nod.sampleMode) return
        form.error = null
        val body = if (form.card) cardBody(form) else loginBody(form)
        if (body == null) return
        val id = form.entry?.id
        vault.change(
            key = "entry",
            onDone = {
                form.wipe()
                vaultDetails = emptyMap()
                closePage(SetupPage.VAULT_ENTRY)
            },
            onFailed = { form.error = it },
        ) {
            if (id == null) it.addToVault(body) else it.changeInVault(id, body)
            null
        }
    }

    /** The body for Nod, or null with the first field that is not right marked on the form. */
    private fun loginBody(form: VaultForm): JSONObject? {
        val body = JSONObject()
        var label = form.label.trim()
        if (form.entry == null) {
            val site = VaultLogic.website(form.website)
            form.problem = when {
                site == null -> VaultField.WEBSITE
                form.username.isBlank() && form.password.isEmpty() -> VaultField.LOGIN
                else -> null
            }
            if (site == null || form.problem != null) return null
            body.put("origin", site).put("password", form.password)
            label = label.ifEmpty { site.substringAfter("://").removePrefix("www.") }
        } else {
            form.problem = null
            label = label.ifEmpty { form.entry.label }
            if (form.password.isNotEmpty()) body.put("password", form.password)
        }
        when {
            form.authenticator.isNotBlank() -> body.put("authenticatorKey", form.authenticator.trim())
            // Nod takes an empty key as "no codes any more".
            form.dropAuthenticator && form.entry != null -> body.put("authenticatorKey", "")
        }
        return body.put("label", label.take(MAX_LABEL)).put("username", form.username.trim())
    }

    private fun cardBody(form: VaultForm): JSONObject? {
        val number = VaultLogic.cardNumber(form.number)
        val expiry = VaultLogic.expiry(form.expiry)
        form.problem = when {
            number == null && (form.entry == null || form.number.isNotBlank()) -> VaultField.NUMBER
            expiry == null -> VaultField.EXPIRY
            form.holder.isBlank() -> VaultField.HOLDER
            else -> null
        }
        if (expiry == null || form.problem != null) return null
        val label = form.label.trim().ifEmpty { form.entry?.label ?: nod.text(R.string.vault_card) }
        val body = JSONObject().put("kind", "card").put("label", label.take(MAX_LABEL)).put("cardholder", form.holder.trim())
            .put("expiryMonth", expiry.first).put("expiryYear", expiry.second)
        return if (number == null) body else body.put("cardNumber", number)
    }

    fun deleteVaultEntry(entry: VaultEntry) = vault.change(entry.id) {
        it.deleteFromVault(entry.id)
        null
    }

    // Apps

    /** The sign-in the owner began last. It stays until it is done or another one begins. */
    var signIn by mutableStateOf<AppSignInForm?>(null)
        private set

    fun connect(app: AppConnection, another: Boolean = false) {
        val before = signIn?.takeIf { it.away && it.setup == null }?.url
        val form = AppSignInForm(app.slug, app.name, app.logo)
        show(form)
        val known = app.connectionId?.takeIf { !another || app.ownPaths }
        run(form) { api ->
            // The old one would otherwise wait for an answer that no longer comes.
            if (!before.isNullOrBlank()) runCatching { api.cancelSignIn(before) }
            follow(form, api, api.connectApp(app.slug, known, newAccount = another && app.ownPaths))
        }
    }

    /** Nod's form for one app, from a link in a chat. */
    fun openSetup(id: String) {
        val form = AppSignInForm()
        show(form)
        run(form) { api -> follow(form, api, SignInStart("/apps?connect=$id", null)) }
    }

    /** For a sign-in that began in a chat: only the address it came back with is missing. */
    fun finishOther() = show(AppSignInForm())

    fun continueSignIn() = nod.open(Route.Setup(SetupPage.APP_SIGN_IN))

    private fun show(form: AppSignInForm) {
        signIn = form
        nod.open(Route.Setup(SetupPage.APP_SIGN_IN))
    }

    /** What has to change on the form, once [block] is back from the network. */
    private fun run(form: AppSignInForm, block: (NodApiClient) -> () -> Unit) {
        if (form.working || nod.sampleMode) return
        form.working = true
        form.error = null
        nod.viewModelScope.launch {
            val outcome = nod.guarded(SLOW_MS) { block(nod.runningApi(SLOW_MS.toInt())) }
            form.working = false
            outcome.fold(onSuccess = { it() }, onFailure = { form.error = nod.friendly(it) })
            if (form.outcome == SignInOutcome.CONNECTED) apps.refresh()
        }
    }

    /** Where a sign-in goes next. Nod's own form is read at once, so the page does not change twice. */
    private fun follow(form: AppSignInForm, api: NodApiClient, start: SignInStart): () -> Unit {
        if (start.url.isBlank()) return { finished(form, SignInOutcome.CONNECTED) }
        val step = AppSignIn.stepOf(start.url, nod.settings?.serverUrl.orEmpty())
        val setup = (step as? SignInStep.Form)?.let { api.appSetup(it.id) }
        return {
            form.url = start.url
            form.attempt = start.attempt
            form.step = step
            form.startedAt = SystemClock.elapsedRealtime()
            if (setup != null) {
                form.setup = setup
                form.name = setup.name.ifBlank { form.name }
                if (form.address.isBlank()) form.address = setup.address
                form.error = setup.error
            }
        }
    }

    private fun finished(form: AppSignInForm, outcome: SignInOutcome, reason: String? = null) {
        form.outcome = outcome
        form.error = reason
        form.wipe()
        if (outcome == SignInOutcome.CONNECTED) apps.refresh()
    }

    /** Sends the form Nod asked for: an address, a sign-in or a key. */
    fun submitSetup() {
        val form = signIn ?: return
        val setup = form.setup ?: return
        val id = (form.step as? SignInStep.Form)?.id ?: setup.id
        val clientId = form.clientId.trim()
        val address = form.address.trim()
        val keys = form.keys.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
        run(form) { api ->
            when {
                setup.needsAddress -> follow(form, api, api.setAppAddress(id, address, keys[ONE_KEY], clientId))
                setup.oauth -> follow(form, api, api.authorizeApp(id, clientId, setup.attempt))
                else -> {
                    api.completeApp(id, keys, form.account.trim());
                    { finished(form, SignInOutcome.CONNECTED) }
                }
            }
        }
    }

    /** Begins again after a sign-in that came to nothing. */
    fun retrySignIn() {
        val form = signIn ?: return
        val setup = form.setup
        form.outcome = null
        form.error = null
        when {
            setup != null -> form.step = SignInStep.Form(setup.id)
            form.slug.isBlank() -> form.step = null
            else -> {
                val app = (apps.data.orEmpty() + catalog.data.orEmpty()).firstOrNull { it.slug == form.slug }
                if (app != null) connect(app) else nod.back()
            }
        }
    }

    /** The owner brings the address of the page that did not open. */
    fun handOver() {
        val form = signIn ?: return
        when (val back = AppSignIn.returnOf(form.pasted, form.attempt)) {
            SignInReturn.NotIt -> form.error = nod.text(R.string.sign_in_not_it)
            SignInReturn.OtherSignIn -> form.error = nod.text(R.string.sign_in_other)
            is SignInReturn.Found -> run(form) { api ->
                val word = api.finishSignIn(back.query)
                val reason = if (word == "failed" && form.url.isNotBlank()) runCatching { look(form, api)?.second }.getOrNull() else null
                val outcome = when (word) {
                    "connected", "continued" -> SignInOutcome.CONNECTED
                    "cancelled" -> SignInOutcome.CANCELLED
                    "expired" -> SignInOutcome.EXPIRED
                    else -> SignInOutcome.FAILED
                };
                { finished(form, outcome, reason) }
            }
        }
    }

    /** Asks Nod how the sign-in is doing, for as long as its page is on the screen. */
    suspend fun watchSignIn(form: AppSignInForm) {
        if (nod.sampleMode) return
        while (form.outcome == null) {
            if (form.away && !form.working) {
                val found = nod.guarded { look(form, nod.runningApi()) }.getOrNull()
                when {
                    form.outcome != null || form.working -> Unit
                    found != null -> finished(form, found.first, found.second)
                    SystemClock.elapsedRealtime() - form.startedAt > SIGN_IN_MS -> finished(form, SignInOutcome.EXPIRED)
                }
            }
            delay(SIGN_IN_POLL_MS)
        }
    }

    /** Null while it is still open. */
    private fun look(form: AppSignInForm, api: NodApiClient): Pair<SignInOutcome, String?>? {
        val setup = form.setup
        if (setup != null) {
            val now = api.appSetup(setup.id)
            return when (now.status) {
                "connected" -> SignInOutcome.CONNECTED to null
                "cancelled" -> SignInOutcome.CANCELLED to now.error
                "expired" -> SignInOutcome.EXPIRED to now.error
                "failed" -> SignInOutcome.FAILED to now.error
                else -> null
            }
        }
        val now = api.signInProgress(form.url)
        return when {
            now.completed -> SignInOutcome.CONNECTED to null
            now.available -> null
            now.error != null -> SignInOutcome.FAILED to now.error
            else -> SignInOutcome.EXPIRED to null
        }
    }

    fun disconnect(app: AppConnection) {
        val id = app.connectionId ?: return
        apps.change(id) {
            it.disconnectApp(app.slug, id)
            null
        }
    }

    // Channels

    var telegramToken by mutableStateOf("")
    var telegramError by mutableStateOf<String?>(null)

    /** Opens the chat with the bot. Whoever opens it first is the owner for Nod, so it is shown once. */
    var telegramLink by mutableStateOf("")
        internal set

    fun openTelegram() {
        telegramError = null
        nod.open(Route.Setup(SetupPage.TELEGRAM))
    }

    fun connectTelegram() {
        // BotFather's whole answer will do as well. Only the token in it goes out.
        val token = AppLogic.botToken(telegramToken)
        if (token.isEmpty()) return
        telegramError = null
        var link = ""
        channels.change("telegram", onDone = { telegramLinked(link) }, onFailed = { telegramError = it }, timeoutMs = SLOW_MS) {
            link = it.connectTelegram(token)
            null
        }
    }

    /** A new link, for an account that is not the owner's yet. */
    fun pairTelegram() {
        telegramError = null
        var link = ""
        channels.change("telegram", onDone = { telegramLinked(link) }, onFailed = { telegramError = it }) {
            link = it.pairTelegram()
            null
        }
    }

    private fun telegramLinked(link: String) {
        telegramToken = ""
        telegramLink = link
        if (link.isBlank()) closePage(SetupPage.TELEGRAM)
    }

    fun reconnect(provider: String) = channels.change(provider) {
        it.reconnectChannel(provider)
        null
    }

    fun disconnectChannel(provider: String) = channels.change(provider) {
        it.disconnectChannel(provider)
        null
    }

    // Usage

    /** Entries from before the first page. */
    var older by mutableStateOf<List<UsageEntry>>(emptyList())
        private set
    var olderBusy by mutableStateOf(false)
        private set
    private var olderNext by mutableStateOf<UsageCursor?>(null)

    val moreUsage: Boolean get() = if (older.isEmpty()) usage.data?.page?.next != null else olderNext != null

    suspend fun loadUsage() {
        older = emptyList()
        olderNext = null
        usage.load()
    }

    fun loadOlderUsage() {
        val from = (if (older.isEmpty()) usage.data?.page?.next else olderNext) ?: return
        if (olderBusy || nod.sampleMode) return
        olderBusy = true
        nod.viewModelScope.launch {
            val first = usage.data?.page
            nod.guarded { nod.runningApi().usageBefore(from) }.fold(
                onSuccess = { page ->
                    // The first page was read again meanwhile. Its next one begins elsewhere.
                    if (usage.data?.page === first) {
                        val known = (first?.entries.orEmpty() + older).mapTo(HashSet()) { it.id }
                        older = older + page.entries.filter { it.id !in known }
                        olderNext = page.next
                    }
                },
                onFailure = { nod.notice = nod.friendly(it) },
            )
            olderBusy = false
        }
    }

    /** The logs opened on the page of recent actions, by entry. Gone when the page is left. */
    var stepLogs by mutableStateOf<Map<String, StepLog>>(emptyMap())

    /** The steps behind one answer. Nod keeps them under the id of the answer's turn; a turn may still go on, so they are read anew. */
    fun showSteps(turnId: String) {
        stepLogs = stepLogs - turnId
        nod.open(Route.Steps(turnId))
        loadSteps(turnId)
    }

    /** Reads an entry's steps, or the ones after those already here. */
    fun loadSteps(entryId: String) {
        val now = stepLogs[entryId] ?: StepLog()
        if (now.busy || nod.sampleMode) return
        val waiting = now.copy(busy = true, error = null)
        stepLogs = stepLogs + (entryId to waiting)
        nod.viewModelScope.launch {
            val outcome = nod.guarded { nod.runningApi().usageSteps(entryId, now.steps.size) }
            // The page was left meanwhile, or the server changed.
            if (stepLogs[entryId] !== waiting) return@launch
            val next = outcome.fold(
                onSuccess = { page ->
                    val all = now.steps + page.steps
                    // An empty page ends it, whatever the total says.
                    StepLog(all, if (page.steps.isEmpty()) all.size else page.total, read = true)
                },
                onFailure = { now.copy(error = nod.friendly(it)) },
            )
            stepLogs = stepLogs + (entryId to next)
        }
    }

    /** Null takes the monthly limit away. */
    fun setLimit(usd: Double?) = limit { it.setMonthlyLimit(usd) }

    /** What Nod may spend on getting things ready by itself. */
    fun setPreparation(usd: Double) = limit { it.setPreparationLimit(usd) }

    private fun limit(set: (NodApiClient) -> Unit) = usage.change("limit") {
        set(it)
        null
    }

    companion object {
        /** The name of the key when an app wants just one. */
        const val ONE_KEY = ""
        private const val MAX_LABEL = 100
        private const val SIGN_IN_POLL_MS = 5_000L
        private const val SIGN_IN_MS = 10 * 60_000L

        /** Nod tries a new key at the service before it keeps it. */
        private const val SLOW_MS = 90_000L
    }
}
