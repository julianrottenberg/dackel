package nod.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import nod.client.logic.HelperLogic
import nod.client.logic.HelperProblem
import nod.client.model.ModelWorkspace
import nod.client.model.Bot
import nod.client.model.ModelConnection
import nod.client.model.ModelSelection
import nod.client.model.ScheduleModel
import nod.client.net.addHelper
import nod.client.net.ApiException
import nod.client.net.addModelKey
import nod.client.net.changeHelper
import nod.client.net.chooseBackups
import nod.client.net.chooseModel
import nod.client.net.chooseScheduleModel
import nod.client.net.deleteHelper
import nod.client.net.models
import nod.client.net.refreshModels
import nod.client.net.removeConnection
import org.json.JSONObject

/** A helper the owner makes or changes. Nothing of it is sent before Save. */
class HelperForm(bot: Bot?, avatar: String, name: String, model: ModelSelection?) {
    /** The helper this form changes. A new one gets it as soon as Nod has made it. */
    var bot by mutableStateOf(bot)
    var name by mutableStateOf(name)
    var job by mutableStateOf(bot?.job.orEmpty())
    var instructions by mutableStateOf(bot?.instructions.orEmpty())
    var avatar by mutableStateOf(avatar)
    var model by mutableStateOf(model)
    var problem by mutableStateOf<HelperProblem?>(null)
    var error by mutableStateOf<String?>(null)
    var saving by mutableStateOf(false)
}

/** A key for a model provider. It is gone as soon as the page closes. */
class ModelKeyForm {
    var provider by mutableStateOf<String?>(null)
    var key by mutableStateOf("")
    var error by mutableStateOf<String?>(null)

    /** The workspaces Nod found for this key, when it needs to know which one to use. */
    var workspaces by mutableStateOf<List<ModelWorkspace>>(emptyList())
    var workspace by mutableStateOf("")

    /** Nod could not list them, so the owner can give the id. */
    var asksWorkspaceId by mutableStateOf(false)

    val ready: Boolean
        get() = provider != null && HelperLogic.keyFits(key) && (workspaces.isEmpty() || workspace.isNotBlank())

    /** Another key or provider has other workspaces. */
    fun forgetWorkspace() {
        workspaces = emptyList()
        workspace = ""
        asksWorkspaceId = false
    }

    fun wipe() {
        key = ""
        forgetWorkspace()
    }
}

/** Helpers and the models Nod and they think with. */
class HelperSetup internal constructor(private val nod: NodController) {
    val models = Desk(nod) { it.models() }

    var form by mutableStateOf<HelperForm?>(null)
        private set
    var keyForm by mutableStateOf<ModelKeyForm?>(null)
        private set

    /** Ids of helpers on their way out. */
    var leaving by mutableStateOf<Set<String>>(emptySet())
        private set

    internal fun clear() {
        models.clear()
        form = null
        keyForm?.wipe()
        keyForm = null
        leaving = emptySet()
    }

    internal fun left(stack: List<Route>) {
        if (Route.Setup(SetupPage.AGENT) !in stack) form = null
        if (Route.Setup(SetupPage.MODEL_KEY) !in stack) {
            keyForm?.wipe()
            keyForm = null
        }
    }

    private fun close(page: SetupPage) {
        if (nod.route == Route.Setup(page)) nod.back()
    }

    private val helpers: List<Bot> get() = nod.appState?.bots.orEmpty()

    // Helpers

    fun openHelper(bot: Bot?) {
        val taken = helpers.map { it.avatar }
        form = HelperForm(
            bot = bot,
            avatar = bot?.avatar ?: HelperLogic.suggestAvatar(taken, helpers.size),
            name = bot?.name ?: HelperLogic.suggestName(helpers.map { it.name }),
            model = if (bot != null) bot.model else models.data?.let(HelperLogic::startModel),
        )
        nod.open(Route.Setup(SetupPage.AGENT))
        if (models.data == null) models.refresh()
    }

    fun saveHelper() {
        val form = form ?: return
        if (form.saving) return
        val bot = form.bot
        form.error = null
        // A new helper thinks with Nod's own model unless the owner chose another.
        if (form.model == null && bot == null) form.model = models.data?.let(HelperLogic::startModel)
        form.problem = HelperLogic.problem(form.name, form.job, form.instructions, form.model, helpers, bot?.id)
        if (form.problem != null) return
        val name = HelperLogic.cleanName(form.name)
        val job = form.job.trim()
        val instructions = form.instructions.trim()
        val model = form.model
        if (nod.sampleMode) {
            keepInSample(form, name, job, instructions, model)
            close(SetupPage.AGENT)
            return
        }
        form.saving = true
        nod.viewModelScope.launch {
            var made = ""
            val outcome = nod.guarded {
                val api = nod.runningApi()
                if (bot == null) {
                    val id = api.addHelper(name, form.avatar, model)
                    made = id
                    // A new helper only has a job and instructions after a second step.
                    if (id.isNotBlank() && (job.isNotEmpty() || instructions.isNotEmpty())) {
                        api.changeHelper(id, JSONObject().put("job", job).put("instructions", instructions))
                    }
                } else {
                    val change = JSONObject()
                    if (name != bot.name) change.put("name", name)
                    if (job != bot.job) change.put("job", job)
                    if (instructions != bot.instructions) change.put("instructions", instructions)
                    if (form.avatar != bot.avatar) change.put("avatar", form.avatar)
                    if (model != null && model != bot.model) change.put("model", model.toJson())
                    if (change.length() > 0) api.changeHelper(bot.id, change)
                }
            }
            form.saving = false
            // Nod made the helper even if its job did not arrive. Save again only sends the job.
            if (bot == null && made.isNotBlank()) {
                form.bot = Bot(
                    id = made, name = name, job = "", status = "idle", question = "", lastMessageText = "",
                    lastMessageAt = "", avatar = form.avatar, model = model,
                )
            }
            nod.refreshNow()
            outcome.fold(
                onSuccess = { if (this@HelperSetup.form === form) close(SetupPage.AGENT) },
                onFailure = { form.error = nod.friendly(it) },
            )
        }
    }

    /** Sample chats keep what the owner did on the phone, so the pages can be tried out. */
    private fun keepInSample(form: HelperForm, name: String, job: String, instructions: String, model: ModelSelection?) {
        val state = nod.appState ?: return
        val bot = form.bot
        val bots = if (bot == null) {
            listOf(
                Bot(
                    id = "bot-" + name.lowercase(), name = name, job = job, status = "idle", question = "",
                    lastMessageText = "", lastMessageAt = "", avatar = form.avatar, instructions = instructions, model = model,
                ),
            ) + state.bots
        } else {
            state.bots.map {
                if (it.id == bot.id) it.copy(name = name, job = job, instructions = instructions, avatar = form.avatar, model = model) else it
            }
        }
        nod.appState = state.copy(bots = bots)
    }

    fun deleteHelper(bot: Bot) {
        if (bot.id in leaving) return
        if (nod.sampleMode) {
            nod.appState = nod.appState?.let { state -> state.copy(bots = state.bots.filterNot { it.id == bot.id }) }
            close(SetupPage.AGENT)
            return
        }
        leaving = leaving + bot.id
        nod.viewModelScope.launch {
            val outcome = nod.guarded { nod.runningApi().deleteHelper(bot.id) }
            nod.refreshNow()
            leaving = leaving - bot.id
            outcome.fold(
                onSuccess = { if (form?.bot?.id == bot.id) close(SetupPage.AGENT) },
                onFailure = { nod.notice = nod.friendly(it) },
            )
        }
    }

    // Models

    fun chooseModel(selection: ModelSelection) {
        models.data = models.data?.copy(selection = selection, selectionIssue = "")
        models.change("selection") { it.chooseModel(selection) }
    }

    fun chooseSchedule(model: ScheduleModel) {
        models.data = models.data?.copy(schedule = model)
        models.change("schedule") { it.chooseScheduleModel(model) }
    }

    fun addBackup(selection: ModelSelection) {
        val now = models.data?.backups.orEmpty()
        if (now.size >= MAX_BACKUPS || now.any { it.connectionId == selection.connectionId && it.modelId == selection.modelId }) return
        setBackups(now + selection)
    }

    fun removeBackup(selection: ModelSelection) = setBackups(models.data?.backups.orEmpty() - selection)

    private fun setBackups(backups: List<ModelSelection>) {
        models.data = models.data?.copy(backups = backups)
        models.change("backups") { it.chooseBackups(backups) }
    }

    fun refresh(connection: ModelConnection) = models.change(connection.id) { it.refreshModels(connection.id) }

    fun remove(connection: ModelConnection) = models.change(connection.id) { it.removeConnection(connection.id) }

    fun openKey() {
        keyForm = ModelKeyForm()
        nod.open(Route.Setup(SetupPage.MODEL_KEY))
    }

    fun saveKey() {
        val form = keyForm ?: return
        val provider = form.provider ?: return
        if (!form.ready) return
        form.error = null
        val key = form.key.trim()
        val workspace = form.workspace.trim()
        var found = emptyList<ModelWorkspace>()
        var idWanted = false
        models.change(
            key = "key",
            // Checking a key with the provider can take a while.
            timeoutMs = KEY_TIMEOUT_MS,
            onDone = {
                form.wipe()
                close(SetupPage.MODEL_KEY)
            },
            onFailed = {
                if (found.isNotEmpty()) {
                    form.workspaces = found
                    form.workspace = ""
                } else {
                    form.error = it
                    if (idWanted && form.workspaces.isEmpty()) form.asksWorkspaceId = true
                }
            },
        ) { api ->
            try {
                api.addModelKey(provider, key, workspace)
            } catch (error: ApiException) {
                found = error.workspaces
                // Nod has no code for this, only its words.
                idWanted = provider == ANTHROPIC && error.fromNod && "workspace id" in error.message.orEmpty().lowercase()
                throw error
            }
        }
    }

    companion object {
        const val MAX_BACKUPS = 3
        private const val ANTHROPIC = "anthropic"
        private const val KEY_TIMEOUT_MS = 90_000L
    }
}
