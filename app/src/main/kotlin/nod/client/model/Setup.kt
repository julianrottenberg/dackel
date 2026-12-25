package nod.client.model

import org.json.JSONArray
import org.json.JSONObject

// What Nod's own setup pages show: memory, vault, apps, channels and usage.

enum class MemoryArea(val wire: String) {
    ABOUT("about"),
    PREFERENCES("preferences"),
    PEOPLE("people"),
    ROUTINES("routines"),
    LESSONS("lessons"),
}

/** Where Nod learned something. */
data class MemorySource(val text: String, val at: String, val channel: String, val quote: String)

data class MemoryNote(
    /** "area/slug", the name Nod knows it by. */
    val path: String,
    val area: MemoryArea,
    val text: String,
    /** Nod worked this out by itself and the owner has not confirmed it. */
    val unsure: Boolean,
    val updated: String,
    /** A day such as 2027-01-31, or blank. */
    val expires: String,
    val fromMail: Boolean,
    val sources: List<MemorySource>,
)

data class ArchivedNote(val path: String, val area: MemoryArea?, val text: String, val reason: String, val archived: String)

/** Something Nod learned to do, or that was added from outside. */
data class MemorySkill(
    val name: String,
    val description: String,
    val body: String,
    val updated: String,
    /** Set for a skill that was installed and not learned. */
    val source: String?,
    val inUse: Boolean = true,
    /** Names exactly this text of an added skill, so a yes to it counts for no other. */
    val hash: String = "",
    val version: Int = 1,
    /** Older versions of a learned skill, oldest first. Nod keeps five. */
    val history: List<SkillVersion> = emptyList(),
)

data class SkillVersion(val version: Int, val description: String, val body: String, val updated: String)

data class ArchivedSkill(val name: String, val description: String, val archived: String)

data class Memory(
    val saving: Boolean,
    val sensitive: Boolean,
    val notes: List<MemoryNote>,
    val archive: List<ArchivedNote>,
    val skills: List<MemorySkill>,
    val skillArchive: List<ArchivedSkill>,
    val addedSkills: List<MemorySkill>,
)

sealed interface VaultEntry {
    val id: String
    val label: String
    val updatedAt: String

    data class Login(
        override val id: String,
        override val label: String,
        override val updatedAt: String,
        val origin: String,
        val username: String,
        val identifierLabel: String,
        /** Encrypted with a key this server no longer has. */
        val unreadable: Boolean,
    ) : VaultEntry

    data class Card(
        override val id: String,
        override val label: String,
        override val updatedAt: String,
        val brand: String,
        val last4: String,
        val month: Int,
        val year: Int,
    ) : VaultEntry
}

/** What the list leaves out. Passwords and card numbers are never part of it. */
data class VaultDetails(val username: String, val hasPassword: Boolean, val hasAuthenticator: Boolean, val cardholder: String)

enum class AppStatus { NOT_CONFIGURED, DISCONNECTED, CONNECTED }

/** An app Nod can use. With a [connectionId] it is one account of it. */
data class AppConnection(
    val slug: String,
    val name: String,
    val description: String,
    val logo: String,
    val status: AppStatus,
    val connectionId: String?,
    val accountName: String,
    val accountEmail: String,
    val reconnectRequired: Boolean,
    val canReconnect: Boolean,
    val disconnectPending: Boolean,
    /** Reached without a provider in between. */
    val direct: Boolean,
    val ownPaths: Boolean,
) {
    val needsSignIn: Boolean get() = status != AppStatus.CONNECTED || reconnectRequired
}

/** The start of a sign-in: the page to open, and the code that comes back with it. */
data class SignInStart(val url: String, val attempt: String?)

data class SetupProgress(val completed: Boolean, val available: Boolean, val error: String?)

/** What one app needs before it can be used: a sign-in, a key, or first its address. */
/** A server or a command that gets the key, and what it may be used for where the service says so. */
data class AppTarget(val address: String, val scope: String = "")

data class AppSetup(
    val id: String,
    val name: String,
    val text: String,
    val helpUrl: String,
    /** One of the apps Nod ships with. Anything else was found by Nod itself and is worth a second look. */
    val known: Boolean,
    val targets: List<AppTarget>,
    val needsAddress: Boolean,
    val address: String,
    val addressHint: String,
    val keyHint: String,
    val oauth: Boolean,
    val needsClientId: Boolean,
    val callbackUrl: String,
    /** The names of the values a command needs. Empty for a single key. */
    val fields: List<String>,
    val labels: Map<String, String>,
    val authorizationUrl: String,
    val attempt: String?,
    /** How a sign-in in the browser is doing: pending, connected, failed, cancelled, expired or blank. */
    val status: String,
    val error: String?,
)

data class ChannelSetup(
    val provider: String,
    val enabled: Boolean,
    val managed: Boolean,
    val accountName: String,
    val accountHandle: String,
    val mode: String,
    val connectionState: String,
    val webhookStatus: String,
    val pairedUser: String,
    val pairingExpiresAt: String,
    val lastMessageAt: String,
    val problem: String,
    /** Nod knows whose account it is. Until then whoever comes first with the link is the owner. */
    val ownerKnown: Boolean,
    /** The server can reach it right now. */
    val available: Boolean,
) {
    val state: ChannelState
        get() = when {
            !enabled -> ChannelState.OFF
            mode == "linked" && (connectionState == "connecting" || connectionState == "disconnected") -> ChannelState.CONNECTING
            connectionState == "awaiting_scan" -> ChannelState.UNFINISHED
            !available -> ChannelState.FAILED
            webhookStatus == "registration_pending" || (mode == "webhook" && webhookStatus != "registered") -> ChannelState.UNFINISHED
            provider == "telegram" && !ownerKnown && !managed -> ChannelState.UNFINISHED
            else -> ChannelState.ON
        }
}

enum class ChannelState { OFF, UNFINISHED, CONNECTING, FAILED, ON }

data class Channels(val ready: Boolean, val items: List<ChannelSetup>)

/** Something Nod did for a request. [read] means that it only looked and changed nothing. */
data class UsageAction(val text: String, val because: String, val quote: String, val read: Boolean = false)

data class UsageEntry(
    val id: String,
    val at: String,
    val title: String,
    val source: String,
    val error: String?,
    val costUsd: Double?,
    val pricing: String,
    val actions: List<UsageAction>,
)

/** One thing Nod did on the way to an answer, as its own log has it. */
data class UsageStep(
    val at: String,
    val kind: String,
    val text: String,
    val because: String,
    val quote: String,
    val failed: Boolean,
    /** What a command printed is not here. The app shows the command itself. */
    val command: String?,
)

data class UsageSteps(val steps: List<UsageStep>, val total: Int)

data class UsageCursor(val at: String, val id: String)

data class UsagePage(val entries: List<UsageEntry>, val next: UsageCursor?)

data class Usage(
    val page: UsagePage,
    val weekThings: Int,
    val weekActions: Int,
    val monthStart: String,
    val monthZone: String,
    val days: Int,
    val elapsedDays: Double,
    val spentUsd: Double,
    val forecastUsd: Double,
    val planUsd: Double,
    val backgroundUsd: Double,
    val daily: List<Double>,
    val unpriced: Boolean,
    val limitUsd: Double?,
    val limitReached: Boolean,
    val preparationUsd: Double?,
    val preparationSpentUsd: Double,
    val preparationReached: Boolean,
)

object SetupParser {
    /** The channels Nod can have, in the order its own page shows them. */
    private val CHANNELS = listOf("telegram", "whatsapp")

    fun memory(json: JSONObject): Memory = Memory(
        saving = json.optBoolean("saving", false),
        sensitive = json.optBoolean("sensitive", false),
        notes = list(json, "notes").mapNotNull(::note),
        archive = list(json, "archive").mapNotNull { item ->
            val path = text(item, "path").ifBlank { return@mapNotNull null }
            ArchivedNote(path, area(text(item, "area")), text(item, "text"), text(item, "reason"), text(item, "archived"))
        },
        skills = list(json, "skills").mapNotNull { skill(it, source = null) },
        skillArchive = list(json, "skillArchive").mapNotNull { item ->
            val name = text(item, "name").ifBlank { return@mapNotNull null }
            ArchivedSkill(name, text(item, "description"), text(item, "archived"))
        },
        addedSkills = list(json, "addedSkills").mapNotNull { skill(it, source = text(it, "source")) },
    )

    private fun area(wire: String): MemoryArea? = MemoryArea.entries.firstOrNull { it.wire == wire }

    private fun note(json: JSONObject): MemoryNote? {
        val path = text(json, "path")
        return MemoryNote(
            path = path.ifBlank { return null },
            area = area(text(json, "area")) ?: return null,
            text = text(json, "text"),
            unsure = text(json, "status") == "tentative",
            updated = text(json, "updated"),
            expires = text(json, "expires"),
            fromMail = text(json, "learnedFrom") == "email",
            sources = list(json, "sources").map {
                MemorySource(text(it, "text"), text(it, "at"), text(it, "channel"), text(it, "quote"))
            },
        )
    }

    private fun skill(json: JSONObject, source: String?): MemorySkill? {
        val name = text(json, "name").ifBlank { return null }
        return MemorySkill(
            name = name,
            description = text(json, "description"),
            body = text(json, "body"),
            updated = text(json, "updated").ifBlank { text(json, "added") },
            source = source,
            inUse = json.optBoolean("inUse", true),
            hash = text(json, "hash"),
            version = json.optInt("version", 1),
            history = list(json, "history").map {
                SkillVersion(it.optInt("version"), text(it, "description"), text(it, "body"), text(it, "updated"))
            }.filter { it.version > 0 },
        )
    }

    fun vault(array: JSONArray): List<VaultEntry> = objects(array).mapNotNull { json ->
        val id = text(json, "id").ifBlank { return@mapNotNull null }
        if (text(json, "kind") == "card") {
            VaultEntry.Card(
                id = id,
                label = text(json, "label"),
                updatedAt = text(json, "updatedAt"),
                brand = text(json, "brand"),
                last4 = text(json, "last4"),
                month = json.optInt("expiryMonth"),
                year = json.optInt("expiryYear"),
            )
        } else {
            VaultEntry.Login(
                id = id,
                label = text(json, "label"),
                updatedAt = text(json, "updatedAt"),
                origin = text(json, "origin"),
                username = text(json, "username").ifBlank { text(json, "usernameHint") },
                identifierLabel = text(json, "identifierLabel"),
                unreadable = json.optBoolean("unreadable", false),
            )
        }
    }

    fun vaultDetails(json: JSONObject) = VaultDetails(
        username = text(json, "username"),
        hasPassword = json.optBoolean("hasPassword", false),
        hasAuthenticator = json.optBoolean("hasAuthenticator", false),
        cardholder = text(json, "cardholder"),
    )

    fun apps(array: JSONArray): List<AppConnection> = objects(array).mapNotNull { json ->
        val slug = text(json, "slug").ifBlank { return@mapNotNull null }
        AppConnection(
            slug = slug,
            name = text(json, "name").ifBlank { slug },
            description = text(json, "description"),
            logo = text(json, "logoUrl"),
            status = when (text(json, "status")) {
                "connected" -> AppStatus.CONNECTED
                "disconnected" -> AppStatus.DISCONNECTED
                else -> AppStatus.NOT_CONFIGURED
            },
            connectionId = textOrNull(json, "connectionId"),
            accountName = text(json, "accountName"),
            accountEmail = text(json, "accountEmail"),
            reconnectRequired = json.optBoolean("reconnectRequired", false),
            canReconnect = json.optBoolean("canReconnect", true),
            disconnectPending = json.optBoolean("disconnectPending", false),
            direct = json.optBoolean("direct", false),
            ownPaths = (json.optJSONArray("accessPaths")?.length() ?: 0) > 0,
        )
    }

    fun signIn(json: JSONObject): SignInStart = SignInStart(text(json, "url"), textOrNull(json, "attempt"))

    fun progress(json: JSONObject, hash: String): SetupProgress {
        val completed = json.optJSONArray("completed")
        val app = list(json, "apps").firstOrNull { text(it, "hash") == hash }
        return SetupProgress(
            completed = completed != null && (0 until completed.length()).any { completed.optString(it) == hash },
            available = app != null && app.optBoolean("available", true),
            error = app?.let { textOrNull(it, "error") },
        )
    }

    fun appSetup(id: String, json: JSONObject): AppSetup {
        val paths = list(json, "paths")
        val path = paths.firstOrNull()
        val labels = json.optJSONObject("credentialLabels")
        val hints = json.optJSONObject("hints") ?: JSONObject()
        return AppSetup(
            id = id,
            name = text(json, "name").ifBlank { text(json, "service") },
            text = text(json, "setupText"),
            helpUrl = text(json, "setupUrl"),
            known = json.optBoolean("catalogApp", false),
            targets = paths.map { AppTarget(text(it, "endpoint").ifBlank { text(it, "command") }, text(it, "scope")) }.filter { it.address.isNotBlank() },
            needsAddress = json.optBoolean("needsAddress", false),
            address = text(json, "localAddress"),
            addressHint = text(hints, "address"),
            keyHint = text(hints, "token"),
            oauth = path != null && text(path, "auth") == "oauth",
            needsClientId = path?.optBoolean("clientIdRequired", false) == true,
            callbackUrl = text(json, "callbackUrl"),
            fields = paths.firstOrNull { text(it, "kind") == "cli" }?.optJSONArray("env")
                ?.let { env -> (0 until env.length()).map { env.optString(it) } }?.filter { it.isNotBlank() }.orEmpty(),
            labels = labels?.keys()?.asSequence()?.associateWith { labels.optString(it) }.orEmpty().filterValues { it.isNotBlank() },
            authorizationUrl = text(json, "authorizationUrl"),
            attempt = textOrNull(json, "attempt"),
            status = text(json, "oauthStatus"),
            error = textOrNull(json, "oauthError"),
        )
    }

    /** [settings] says how a channel is set up, [live] how it does right now. */
    fun channels(settings: JSONObject, live: JSONObject): Channels {
        val now = list(live, "channels").associateBy { text(it, "provider") }
        val known = list(settings, "channels").filter { text(it, "provider").isNotBlank() }.associateBy { text(it, "provider") }
        // Nod lists only what was set up once. The other ones are there to be connected.
        val items = (CHANNELS + known.keys).distinct().map { provider ->
            val json = known[provider] ?: JSONObject()
            val seen = now[provider]
            ChannelSetup(
                provider = provider,
                enabled = json.optBoolean("enabled", false),
                managed = json.optBoolean("managed", false),
                accountName = text(json, "accountName"),
                accountHandle = text(json, "accountHandle"),
                mode = text(json, "mode"),
                connectionState = text(json, "connectionState"),
                webhookStatus = text(json, "webhookStatus"),
                pairedUser = text(json, "pairedUser"),
                pairingExpiresAt = text(json, "pairingExpiresAt"),
                lastMessageAt = seen?.let { text(it, "lastMessageAt") }.orEmpty(),
                problem = seen?.let { text(it, "error") }.orEmpty(),
                ownerKnown = text(json, "allowedUserId").isNotBlank(),
                available = seen?.optBoolean("available", true) != false,
            )
        }
        return Channels(settings.optBoolean("ready", false), items)
    }

    fun usagePage(json: JSONObject): UsagePage = UsagePage(
        entries = list(json, "entries").mapNotNull(::usageEntry),
        next = json.optJSONObject("next")?.let { UsageCursor(text(it, "at"), text(it, "id")) }
            ?.takeIf { it.at.isNotBlank() && it.id.isNotBlank() },
    )

    private fun usageEntry(json: JSONObject): UsageEntry? {
        val id = text(json, "id").ifBlank { return null }
        return UsageEntry(
            id = id,
            at = text(json, "at"),
            title = text(json, "title"),
            source = text(json, "source"),
            error = textOrNull(json, "error"),
            costUsd = number(json, "costUsd"),
            pricing = text(json, "pricing"),
            actions = list(json, "actions").map { action ->
                val because = action.optJSONObject("because")
                UsageAction(
                    text = listOf(text(action, "label"), text(action, "target")).filter { it.isNotBlank() }.joinToString(": "),
                    because = because?.let { if (it.optBoolean("whole", false)) "asked" else text(it, "kind") }.orEmpty(),
                    quote = because?.let { text(it, "text") }.orEmpty(),
                    read = action.optBoolean("read", false),
                )
            },
        )
    }

    fun usageSteps(json: JSONObject): UsageSteps {
        val steps = list(json, "steps").map { step ->
            val because = step.optJSONObject("because")
            UsageStep(
                at = text(step, "at"),
                kind = text(step, "kind"),
                text = listOf(text(step, "title"), text(step, "detail")).filter { it.isNotBlank() }.joinToString(": "),
                because = because?.let { if (it.optBoolean("whole", false)) "asked" else text(it, "kind") }.orEmpty(),
                quote = because?.let { text(it, "text") }.orEmpty(),
                failed = step.optBoolean("failed", false),
                command = step.optJSONObject("command")?.let { textOrNull(it, "command") },
            )
        }
        return UsageSteps(steps, json.optInt("total", steps.size))
    }

    fun usage(json: JSONObject): Usage {
        val week = json.optJSONObject("week") ?: JSONObject()
        val month = json.optJSONObject("month") ?: JSONObject()
        val limit = json.optJSONObject("limit")
        val preparation = json.optJSONObject("preparation")
        val daily = month.optJSONArray("daily")
        return Usage(
            page = usagePage(json),
            weekThings = week.optInt("things"),
            weekActions = week.optInt("actions"),
            monthStart = text(month, "start"),
            monthZone = text(month, "timeZone"),
            days = month.optInt("days"),
            elapsedDays = number(month, "elapsedDays") ?: 0.0,
            spentUsd = number(month, "spentUsd") ?: 0.0,
            forecastUsd = number(month, "forecastUsd") ?: 0.0,
            planUsd = number(month, "planUsd") ?: 0.0,
            backgroundUsd = number(month, "backgroundUsd") ?: 0.0,
            daily = if (daily == null) emptyList() else (0 until daily.length()).map { at ->
                daily.optDouble(at, 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0
            },
            unpriced = month.optBoolean("unpriced", false),
            limitUsd = limit?.let { number(it, "monthlyUsd") },
            limitReached = limit?.optBoolean("reached", false) == true,
            preparationUsd = preparation?.let { number(it, "monthlyUsd") },
            preparationSpentUsd = preparation?.let { number(it, "spentUsd") } ?: 0.0,
            preparationReached = preparation?.optBoolean("reached", false) == true,
        )
    }

    private fun number(json: JSONObject, key: String): Double? =
        if (json.isNull(key)) null else json.optDouble(key).takeIf { it.isFinite() && it >= 0 }

    private fun list(json: JSONObject, key: String): List<JSONObject> = objects(json.optJSONArray(key))

    private fun objects(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).mapNotNull(array::optJSONObject)
}
