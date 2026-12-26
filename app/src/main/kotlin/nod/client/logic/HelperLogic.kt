package nod.client.logic

import nod.client.model.Bot
import nod.client.model.ModelChoice
import nod.client.model.ModelConnection
import nod.client.model.ModelSelection
import nod.client.model.ModelsView

/** Why a helper's form can't be saved yet. */
enum class HelperProblem { NAME_EMPTY, NAME_LONG, NAME_TAKEN, JOB_LONG, INSTRUCTIONS_LONG, NO_MODEL }

/** The rules Nod has for a helper, so the form can say what is wrong before anything is sent. */
object HelperLogic {
    const val NAME_LIMIT = 24
    const val JOB_LIMIT = 80
    const val INSTRUCTIONS_LIMIT = 2000

    /** One character per face the app draws, in Nod's words for them. */
    val characters = listOf("ball", "drop", "ghost", "heart", "flower", "crystal", "cat", "frog", "penguin")
    val colours = listOf("pink", "tangerine", "butter", "leaf", "mint", "sky", "iris", "ink")

    /** Names Nod itself suggests for a new helper. */
    private val names = listOf(
        "Scout", "Penny", "Atlas", "Milo", "Juno", "Pip", "Nova", "Theo", "Luna", "Kit", "Ziggy", "Bea",
        "Rocco", "Mabel", "Finn", "Olive", "Arlo", "Wren", "Tess", "Hugo", "Poppy", "Clem", "Remy", "Skye",
    )

    fun avatar(character: String, colour: String): String = "clay:$character:$colour"

    /** The character and colour of a drawn face, or null for an emoji or a picture. */
    fun drawn(avatar: String): Pair<String, String>? {
        val parts = avatar.split(':')
        if (parts.size < 3 || parts[0] != "clay") return null
        return parts[1] to parts[2]
    }

    /** Spaces as Nod keeps them: one between words, none at the ends. */
    fun cleanName(name: String): String = name.replace(Regex("\\s+"), " ").trim()

    fun suggestName(taken: List<String>): String {
        val used = taken.map { it.lowercase() }.toSet()
        return names.firstOrNull { it.lowercase() !in used } ?: names.first()
    }

    fun suggestAvatar(taken: List<String>, seed: Int): String {
        val all = characters.flatMap { character -> colours.take(6).map { avatar(character, it) } }
        val free = all.filter { it !in taken }.ifEmpty { all }
        return free[Math.floorMod(seed, free.size)]
    }

    fun problem(
        name: String,
        job: String,
        instructions: String,
        model: ModelSelection?,
        others: List<Bot>,
        self: String?,
    ): HelperProblem? {
        val clean = cleanName(name)
        return when {
            clean.isEmpty() -> HelperProblem.NAME_EMPTY
            clean.length > NAME_LIMIT -> HelperProblem.NAME_LONG
            clean.equals("nod", ignoreCase = true) ||
                others.any { it.id != self && it.name.equals(clean, ignoreCase = true) } -> HelperProblem.NAME_TAKEN
            job.trim().length > JOB_LIMIT -> HelperProblem.JOB_LONG
            instructions.trim().length > INSTRUCTIONS_LIMIT -> HelperProblem.INSTRUCTIONS_LONG
            model == null && self == null -> HelperProblem.NO_MODEL
            else -> null
        }
    }

    /** Nod takes no longer id of a workspace. */
    const val WORKSPACE_LIMIT = 100

    /** The effort to keep when the model changes: the same if the new one has it, else its middle one. */
    fun effortFor(model: ModelChoice, wanted: String?): String = when {
        model.efforts.isEmpty() -> wanted ?: "medium"
        wanted != null && wanted in model.efforts -> wanted
        "medium" in model.efforts -> "medium"
        else -> model.efforts[model.efforts.size / 2]
    }

    /** Connections with the models the owner can pick there, in the order Nod lists them. */
    fun choices(view: ModelsView, ownChat: Boolean = false): List<Pair<ModelConnection, List<ModelChoice>>> =
        view.connections.filter { it.connected }
            .map { connection -> connection to connection.models.filter { it.fits(ownChat) } }
            .filter { it.second.isNotEmpty() }

    /**
     * The [offered] models that match every word of [query], of one provider when [connectionId] names it.
     * Signs do not count, so "gpt5" finds "GPT-5". The model's id and the provider's name count as well, also under a label of the owner's own.
     */
    fun findModels(
        offered: List<Pair<ModelConnection, List<ModelChoice>>>,
        query: String,
        connectionId: String? = null,
    ): List<Pair<ModelConnection, List<ModelChoice>>> {
        val words = query.split(Regex("\\s+")).map(::plain).filter { it.isNotEmpty() }
        return offered
            .filter { (connection, _) -> connectionId == null || connection.id == connectionId }
            .map { (connection, models) ->
                val names = listOf(connection.label, providerName(connection.provider, ""), connection.provider).map(::plain)
                connection to models.filter { model ->
                    val fields = names + plain(model.name) + plain(model.id)
                    words.all { word -> fields.any { word in it } }
                }
            }
            .filter { it.second.isNotEmpty() }
    }

    /** The [keyProviders] whose name matches every word of [query]. */
    fun findProviders(query: String): List<Pair<String, String>> {
        val words = query.split(Regex("\\s+")).map(::plain).filter { it.isNotEmpty() }
        return keyProviders.toList().filter { (id, name) -> words.all { it in plain(name) || it in plain(id) } }
    }

    private fun plain(text: String): String = text.lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }

    /**
     * What a new helper starts on: Nod's own model, or the text model next to it when that one speaks itself,
     * which Nod refuses for helpers. Null when neither fits, so the owner picks one.
     */
    fun startModel(view: ModelsView): ModelSelection? {
        val own = view.selection ?: return null
        val (connection, model) = view.find(own) ?: return own
        if (model.fits(ownChat = false)) return own
        val text = connection.models.firstOrNull { it.fits(ownChat = false) && it.name == model.textModelName } ?: return null
        return ModelSelection(connection.id, text.id, effortFor(text, own.effort))
    }

    /**
     * Providers that need nothing but a key. The others ask for a region, an account, a
     * deployment or a server address, and are set up on a computer.
     */
    val keyProviders = linkedMapOf(
        "openai" to "OpenAI",
        "anthropic" to "Anthropic",
        "google" to "Google Gemini",
        "openrouter" to "OpenRouter",
        "mistral" to "Mistral",
        "deepseek" to "DeepSeek",
        "xai" to "xAI",
        "groq" to "Groq",
        "cerebras" to "Cerebras",
        "fireworks" to "Fireworks AI",
        "together" to "Together AI",
        "huggingface" to "Hugging Face",
        "nvidia" to "NVIDIA",
        "meta" to "Meta",
        "moonshotai" to "Moonshot AI",
        "moonshotai-cn" to "Moonshot AI China",
        "kimi-coding" to "Kimi Coding China",
        "minimax" to "MiniMax",
        "minimax-cn" to "MiniMax China",
        "zai" to "Z.AI",
        "zai-coding-cn" to "Z.AI Coding China",
        "qwen-token-plan" to "Qwen Token Plan",
        "qwen-token-plan-cn" to "Qwen Token Plan China",
        "qwen-token-plan-individual" to "Qwen Token Plan Individual",
        "xiaomi" to "Xiaomi MiMo",
        "xiaomi-token-plan-ams" to "Xiaomi Token Plan Amsterdam",
        "xiaomi-token-plan-cn" to "Xiaomi Token Plan China",
        "xiaomi-token-plan-sgp" to "Xiaomi Token Plan Singapore",
        "opencode" to "OpenCode Zen",
        "opencode-go" to "OpenCode Go",
        "vercel-ai-gateway" to "Vercel AI Gateway",
        "hostinger" to "Hostinger AI Router",
        "baseten" to "Baseten",
        "ant-ling" to "Ant Ling",
        "radius" to "Radius",
    )

    /** Nod's own rule for a key: 8 to 32000 characters once the spaces at the ends are gone. */
    fun keyFits(key: String): Boolean = key.trim().length in KEY_SHORTEST..KEY_LONGEST

    /** Longer than any provider's key, so most likely something else was pasted. */
    fun keyTooLong(key: String): Boolean = key.trim().length > KEY_LONGEST

    const val KEY_SHORTEST = 8
    const val KEY_LONGEST = 32000

    /** A provider's name as Nod's own pages write it. */
    fun providerName(provider: String, label: String): String =
        label.ifBlank { keyProviders[provider] ?: provider }
}
