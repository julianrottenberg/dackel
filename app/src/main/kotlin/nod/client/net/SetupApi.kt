package nod.client.net

import nod.client.logic.AppSignIn
import nod.client.model.AppVersion
import nod.client.model.AppVersionParser
import nod.client.model.PreparedWork
import nod.client.model.PreparedWorkParser
import nod.client.model.TaskCommand
import nod.client.model.TaskDetail
import nod.client.model.TaskDetailParser
import nod.client.model.AgentParser
import nod.client.model.AppConnection
import nod.client.model.AppSetup
import nod.client.model.Channels
import nod.client.model.Memory
import nod.client.model.MemoryArea
import nod.client.model.ModelSelection
import nod.client.model.ModelsView
import nod.client.model.NodPreferences
import nod.client.model.PreferencesParser
import nod.client.model.ScheduleModel
import nod.client.model.SetupParser
import nod.client.model.SetupProgress
import nod.client.model.SignInStart
import nod.client.model.Usage
import nod.client.model.UsageCursor
import nod.client.model.UsagePage
import nod.client.model.UsageSteps
import nod.client.model.VaultDetails
import nod.client.model.VaultEntry
import org.json.JSONArray
import org.json.JSONObject

// The routes behind Nod's own setup pages. Every body is strict: a field Nod does not know is refused.

private val NOTHING = "{}".toByteArray(Charsets.UTF_8)

// Nod's own settings. A door from before 0.14.0 refuses both with 403.

fun NodApiClient.preferences(): NodPreferences = PreferencesParser.parse(requestJson("GET", "/api/preferences"))

/** Only the fields in [change] change. The door lets through no others than those of [NodPreferences]. */
fun NodApiClient.changePreferences(change: JSONObject): NodPreferences =
    PreferencesParser.parse(requestJson("PATCH", "/api/preferences", bytes(change)))

/**
 * GET /app-version of the door. Null when there is nothing to say: no version put there, or a door from
 * before 0.14.0, which refuses the route.
 */
fun NodApiClient.appVersion(): AppVersion? {
    val response = askDoor("/app-version")
    return when (response.status) {
        200 -> AppVersionParser.parse(response.body)
            ?: throw ApiException(200, "The door sent an answer this app could not read")
        403, 404 -> null
        else -> throw ApiException(response.status, "The door did not say which app is newest")
    }
}

/** GET /api/tasks/:id: a task and what happened in it. A door from before 0.14.0 refuses it with 403. */
fun NodApiClient.taskDetail(id: String): TaskDetail =
    TaskDetailParser.parse(requestJson("GET", "/api/tasks/" + idOf(id, "task")))
        ?: throw ApiException(200, "Nod sent an answer this app could not read")

/** Nod takes 1 to 160 characters. A door from before 0.15.0 refuses this and the two below with 403. */
fun NodApiClient.renameTask(id: String, title: String): JSONObject =
    requestJson("PATCH", "/api/tasks/" + idOf(id, "task"), bytes(JSONObject().put("title", title)))

/** Null gives the task back to the usual model. */
fun NodApiClient.setTaskModel(id: String, model: ModelSelection?): JSONObject =
    requestJson("PUT", "/api/tasks/" + idOf(id, "task") + "/model", bytes(JSONObject().put("model", model?.toJson() ?: JSONObject.NULL)))

fun NodApiClient.taskCommands(id: String): List<TaskCommand> =
    TaskDetailParser.commands(requestJson("GET", "/api/tasks/" + idOf(id, "task") + "/commands"))

/** GET /api/prepared/:id: what Nod got ready by itself. A door from before 0.14.0 refuses it with 403. */
fun NodApiClient.preparedWork(id: String): PreparedWork =
    PreparedWorkParser.parse(requestJson("GET", "/api/prepared/" + idOf(id, "prepared work")))
        ?: throw ApiException(200, "Nod sent an answer this app could not read")

// Memory. Every change answers with the whole memory as it is afterwards.

fun NodApiClient.memory(): Memory = SetupParser.memory(requestJson("GET", "/api/memory"))

private fun NodApiClient.changeMemory(method: String, path: String, body: JSONObject? = null): Memory =
    SetupParser.memory(requestJson(method, "/api/memory$path", body?.let(::bytes)))

fun NodApiClient.setMemorySaving(on: Boolean): Memory = changeMemory("PATCH", "", JSONObject().put("saving", on))

fun NodApiClient.setMemorySensitive(on: Boolean): Memory = changeMemory("PATCH", "", JSONObject().put("sensitive", on))

fun NodApiClient.addNote(area: MemoryArea, text: String): Memory =
    changeMemory("POST", "/notes", JSONObject().put("area", area.wire).put("text", text))

fun NodApiClient.editNote(path: String, text: String): Memory =
    changeMemory("PATCH", "/notes/" + notePath(path), JSONObject().put("text", text))

fun NodApiClient.confirmNote(path: String): Memory =
    changeMemory("PATCH", "/notes/" + notePath(path), JSONObject().put("confirm", true))

fun NodApiClient.archiveNote(path: String): Memory =
    changeMemory("POST", "/notes/" + notePath(path) + "/archive", JSONObject())

fun NodApiClient.forgetNote(path: String): Memory = changeMemory("DELETE", "/notes/" + notePath(path))

fun NodApiClient.restoreNote(path: String, archived: String): Memory =
    changeMemory("POST", "/archive/restore", JSONObject().put("path", path).put("archived", archived))

fun NodApiClient.forgetArchivedNote(path: String, archived: String): Memory =
    changeMemory("POST", "/archive/forget", JSONObject().put("path", path).put("archived", archived))

fun NodApiClient.deleteSkill(name: String, added: Boolean): Memory =
    changeMemory("DELETE", (if (added) "/added-skills/" else "/skills/") + encode(name))

fun NodApiClient.restoreSkill(name: String, archived: String): Memory =
    changeMemory("POST", "/skill-archive/restore", JSONObject().put("name", name).put("archived", archived))

fun NodApiClient.forgetArchivedSkill(name: String, archived: String): Memory =
    changeMemory("POST", "/skill-archive/forget", JSONObject().put("name", name).put("archived", archived))

/** Only what changed goes out. Nod keeps the version before it. */
fun NodApiClient.editSkill(name: String, description: String?, body: String?): Memory {
    val change = JSONObject()
    if (description != null) change.put("description", description)
    if (body != null) change.put("body", body)
    return changeMemory("PATCH", "/skills/" + encode(name), change)
}

fun NodApiClient.restoreSkillVersion(name: String, version: Int): Memory =
    changeMemory("POST", "/skills/" + encode(name) + "/restore", JSONObject().put("version", version))

/** The owner has read the added skill with exactly this [hash]. Nod refuses when the text is another one by now. */
fun NodApiClient.confirmSkill(name: String, hash: String): Memory =
    changeMemory("POST", "/added-skills/" + encode(name) + "/confirm", JSONObject().put("hash", hash))

/** "people/ben-and-ada" goes into the path as two parts. */
private fun NodApiClient.notePath(path: String): String {
    val parts = path.split('/')
    if (parts.size != 2 || parts.any { it.isBlank() || it == "." || it == ".." }) throw ApiException(400, "Invalid note")
    return parts.joinToString("/") { encode(it) }
}

// Vault. The app has no call that asks for a saved password or card number.

fun NodApiClient.vault(): List<VaultEntry> = SetupParser.vault(requestArray("/api/vault"))

fun NodApiClient.vaultDetails(id: String): VaultDetails =
    SetupParser.vaultDetails(requestJson("POST", "/api/vault/" + idOf(id, "entry") + "/details", NOTHING))

fun NodApiClient.addToVault(entry: JSONObject): JSONObject = requestJson("POST", "/api/vault", bytes(entry))

fun NodApiClient.changeInVault(id: String, entry: JSONObject): JSONObject =
    requestJson("PATCH", "/api/vault/" + idOf(id, "entry"), bytes(entry))

fun NodApiClient.deleteFromVault(id: String): JSONObject = requestJson("DELETE", "/api/vault/" + idOf(id, "entry"))

// Apps

fun NodApiClient.apps(): List<AppConnection> = SetupParser.apps(requestArray("/api/apps"))

fun NodApiClient.appCatalog(): List<AppConnection> = SetupParser.apps(requestArray("/api/apps/catalog"))

/**
 * Starts a sign-in. With a [connectionId] it renews that account. [newAccount] goes with the id
 * of a known account, for the apps that Nod reaches by an address or a command of their own.
 */
fun NodApiClient.connectApp(slug: String, connectionId: String?, newAccount: Boolean): SignInStart {
    val body = JSONObject().put("returnTo", "window")
    if (connectionId != null) body.put("connectionId", connectionId)
    if (newAccount) body.put("newAccount", true)
    return SetupParser.signIn(requestJson("POST", "/api/apps/" + idOf(slug, "app") + "/connect", bytes(body)))
}

fun NodApiClient.disconnectApp(slug: String, connectionId: String): JSONObject = requestJson(
    "POST",
    "/api/apps/" + idOf(slug, "app") + "/accounts/" + idOf(connectionId, "account") + "/disconnect",
    NOTHING,
)

/** How the sign-in that began at [url] is doing. Nod knows it by the hash of that address. */
fun NodApiClient.signInProgress(url: String): SetupProgress {
    val hash = AppSignIn.hash(url)
    val body = JSONObject().put("hashes", JSONArray().put(hash))
    if (!url.startsWith("/")) body.put("pairingUrl", url)
    return SetupParser.progress(requestJson("POST", "/api/apps/setup-status", bytes(body)), hash)
}

fun NodApiClient.cancelSignIn(url: String): JSONObject =
    requestJson("POST", "/api/apps/setup-cancel", bytes(JSONObject().put("hash", AppSignIn.hash(url))))

/** Hands Nod the address a browser could not open. Returns the word Nod has for the outcome. */
fun NodApiClient.finishSignIn(query: String): String =
    AppSignIn.outcomeOf(redirectOf("/api/apps/callback?$query"))

fun NodApiClient.appSetup(id: String): AppSetup =
    SetupParser.appSetup(id, requestJson("GET", "/api/apps/discovery/" + idOf(id, "app")))

/** Starts the sign-in anew. [running] is the code of the one it replaces. */
fun NodApiClient.authorizeApp(id: String, clientId: String?, running: String?): SignInStart {
    val body = JSONObject().put("returnTo", "window").put("restart", true).put("restartAttempt", running ?: JSONObject.NULL)
    if (!clientId.isNullOrBlank()) body.put("clientId", clientId)
    return SetupParser.signIn(requestJson("POST", "/api/apps/discovery/" + idOf(id, "app") + "/authorize", bytes(body)))
}

/** A key for an app that has no sign-in page. [values] has one entry, or one for each name Nod asked for. */
fun NodApiClient.completeApp(id: String, values: Map<String, String>, accountName: String): JSONObject {
    val token: Any = if (values.size == 1) values.values.single() else JSONObject(values)
    val body = JSONObject().put("token", token).put("accountName", accountName)
    return requestJson("POST", "/api/apps/discovery/" + idOf(id, "app") + "/complete", bytes(body))
}

/** The address of the owner's own server for an app. A blank url in the answer means it is connected. */
fun NodApiClient.setAppAddress(id: String, address: String, token: String?, clientId: String?): SignInStart {
    val body = JSONObject().put("instanceUrl", address).put("returnTo", "window")
    when {
        !token.isNullOrBlank() -> body.put("token", token)
        !clientId.isNullOrBlank() -> body.put("clientId", clientId)
    }
    return SetupParser.signIn(requestJson("POST", "/api/apps/discovery/" + idOf(id, "app") + "/instance", bytes(body)))
}

// Channels

fun NodApiClient.channels(): Channels =
    SetupParser.channels(requestJson("GET", "/api/channel-settings"), requestJson("GET", "/api/channels"))

/** Returns the address that opens the chat with the new bot, with a code that is good for 15 minutes. */
fun NodApiClient.connectTelegram(botToken: String): String =
    requestJson("PUT", "/api/channel-settings/telegram", bytes(JSONObject().put("botToken", botToken))).optString("pairingUrl", "")

fun NodApiClient.pairTelegram(): String =
    requestJson("POST", "/api/channel-settings/telegram/pairing", NOTHING).optString("pairingUrl", "")

fun NodApiClient.reconnectChannel(provider: String): JSONObject =
    requestJson("POST", "/api/channel-settings/" + idOf(provider, "channel") + "/reconnect", NOTHING)

fun NodApiClient.disconnectChannel(provider: String): JSONObject =
    requestJson("DELETE", "/api/channel-settings/" + idOf(provider, "channel"))

// Usage

fun NodApiClient.usage(): Usage = SetupParser.usage(requestJson("GET", "/api/trust"))

/** Up to 200 steps of one entry, from [offset] on. */
fun NodApiClient.usageSteps(entryId: String, offset: Int): UsageSteps =
    SetupParser.usageSteps(requestJson("GET", "/api/trust/entries/" + encode(entryId) + "/steps" + if (offset > 0) "?offset=$offset" else ""))

fun NodApiClient.usageBefore(cursor: UsageCursor): UsagePage =
    SetupParser.usagePage(requestJson("GET", "/api/trust/entries?at=" + encode(cursor.at) + "&id=" + encode(cursor.id)))

/** Null takes the limit away. */
fun NodApiClient.setMonthlyLimit(usd: Double?): JSONObject =
    requestJson("PUT", "/api/trust/limit", bytes(JSONObject().put("monthlyUsd", usd ?: JSONObject.NULL)))

fun NodApiClient.setPreparationLimit(usd: Double): JSONObject =
    requestJson("PUT", "/api/trust/limit", bytes(JSONObject().put("preparationUsd", usd)))

// Helpers and models. Every model change answers with the whole model setup afterwards.

fun NodApiClient.models(): ModelsView = AgentParser.models(requestJson("GET", "/api/models"))

fun NodApiClient.chooseModel(selection: ModelSelection): ModelsView =
    AgentParser.models(requestJson("PUT", "/api/models/selection", bytes(selection.toJson())))

fun NodApiClient.chooseScheduleModel(model: ScheduleModel): ModelsView {
    val route: Any = when (model) {
        ScheduleModel.SameAsNod -> JSONObject.NULL
        ScheduleModel.Light -> "light"
        is ScheduleModel.Chosen -> model.selection.toJson()
    }
    val body = JSONObject().put("lane", "schedule").put("route", route)
    return AgentParser.models(requestJson("PUT", "/api/models/routes", bytes(body)))
}

fun NodApiClient.chooseBackups(backups: List<ModelSelection>): ModelsView {
    val body = JSONObject().put("backups", JSONArray(backups.map { it.toJson() }))
    return AgentParser.models(requestJson("PUT", "/api/models/backups", bytes(body)))
}

fun NodApiClient.refreshModels(connectionId: String): ModelsView = AgentParser.models(
    requestJson("POST", "/api/models/connections/" + idOf(connectionId, "connection") + "/refresh", NOTHING),
)

fun NodApiClient.removeConnection(connectionId: String): ModelsView =
    AgentParser.models(requestJson("DELETE", "/api/models/connections/" + idOf(connectionId, "connection")))

fun NodApiClient.addModelKey(provider: String, key: String, workspace: String = ""): ModelsView {
    val body = JSONObject().put("provider", provider).put("key", key)
    if (workspace.isNotBlank()) body.put("workspaceId", workspace)
    return AgentParser.models(requestJson("POST", "/api/models/keys", bytes(body)))
}

/** Nod takes only a name, a look and a model when it makes a helper. The rest is a change after it. */
fun NodApiClient.addHelper(name: String, avatar: String, model: ModelSelection?): String {
    val body = JSONObject().put("name", name).put("avatar", avatar)
    if (model != null) body.put("model", model.toJson())
    return requestJson("POST", "/api/bots", bytes(body)).optString("id", "")
}

fun NodApiClient.changeHelper(id: String, change: JSONObject): JSONObject =
    requestJson("PATCH", "/api/bots/" + idOf(id, "helper"), bytes(change))

fun NodApiClient.deleteHelper(id: String): JSONObject = requestJson("DELETE", "/api/bots/" + idOf(id, "helper"))
