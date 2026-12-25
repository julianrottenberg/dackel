package nod.client.logic

import java.net.URI
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** The services that turn text into speech over the internet. The owner brings a key of their own. */
enum class SpeechProvider(val wire: String, val label: String, val host: String) {
    OPENROUTER("openrouter", "OpenRouter", "openrouter.ai"),
    ELEVENLABS("elevenlabs", "ElevenLabs", "api.elevenlabs.io"),
    MINIMAX("minimax", "MiniMax", "api.minimax.io"),
    MISTRAL("mistral", "Mistral", "api.mistral.ai"),

    /** Any server that speaks OpenAI's `/audio/speech`. */
    OWN("own", "", ""),
    ;

    /** Whether the voices of this service have to be asked for with the key. */
    val listsVoicesWithKey: Boolean get() = this == ELEVENLABS || this == MINIMAX

    companion object {
        fun fromWire(value: String?): SpeechProvider? = entries.firstOrNull { it.wire == value }
    }
}

/** What the owner set up for one service. */
data class SpeechAccount(
    val key: String = "",
    val model: String = "",
    val voice: String = "",
    /** Only for a server of the owner's own. */
    val address: String = "",
    /** What the chosen model sends, and the longest text it takes. */
    val format: String = "mp3",
    val maxText: Int = SpeechApi.LONGEST_PART,
) {
    /** Never let the key reach a log or an exception message through toString. */
    override fun toString(): String = "SpeechAccount(key=<redacted>, model=$model, voice=$voice)"
}

data class SpeechVoice(val id: String, val name: String, val line: String = "")

/** [freeVoice] when the service does not say which voices there are, so a name can be typed or left out. */
data class SpeechModel(
    val id: String,
    val name: String,
    val voices: List<SpeechVoice> = emptyList(),
    val format: String = "mp3",
    val maxText: Int = SpeechApi.LONGEST_PART,
    val freeVoice: Boolean = false,
)

enum class SpeechProblem { SETUP, KEY, CREDIT, BUSY, CHOICE, NETWORK, SOUND }

class SpeechException(val problem: SpeechProblem) : Exception("Speech service: $problem")

data class SpeechRequest(val url: String, val headers: Map<String, String> = emptyMap(), val body: String? = null) {
    override fun toString(): String = "SpeechRequest(host=${runCatching { URI(url).host }.getOrNull()})"
}

class SpeechReply(val status: Int, val body: ByteArray)

/** Builds the questions to the speech services and reads their answers. Pure. */
object SpeechApi {
    /** Parts stay short, so stopping early costs little and the first words come soon. */
    const val LONGEST_PART = 1_000

    private val keyPattern = Regex("^[\\x21-\\x7E]{1,512}$")
    private val idPattern = Regex("^[A-Za-z0-9_-]{1,128}$")
    private val hostPattern = Regex("^[A-Za-z0-9.-]{1,253}$")
    private val pathPattern = Regex("^(/[A-Za-z0-9._~-]+)*$")

    /** A key as it can stand in a header, or null. */
    fun key(raw: String): String? = raw.trim().takeIf { keyPattern.matches(it) }

    /** The address of the owner's server up to `/audio/speech`, or null. Only https, without a name or a question in it. */
    fun address(raw: String): String? {
        val text = raw.trim().trimEnd('/').removeSuffix("/audio/speech")
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        val path = uri.rawPath.orEmpty()
        if (!uri.scheme.equals("https", ignoreCase = true) || !hostPattern.matches(host) || !pathPattern.matches(path)) return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        if (path.split('/').any { it == "." || it == ".." }) return null
        val port = uri.port.takeIf { it != -1 }
        if (port != null && port !in 1..65_535) return null
        return "https://${host.lowercase()}${port?.let { ":$it" }.orEmpty()}$path"
    }

    /** Whether everything is there that a request needs. */
    fun isReady(provider: SpeechProvider, account: SpeechAccount): Boolean = when (provider) {
        SpeechProvider.OPENROUTER -> account.key.isNotEmpty() && account.model.isNotEmpty()
        SpeechProvider.ELEVENLABS -> account.key.isNotEmpty() && account.model.isNotEmpty() && idPattern.matches(account.voice)
        SpeechProvider.MINIMAX, SpeechProvider.MISTRAL ->
            account.key.isNotEmpty() && account.model.isNotEmpty() && account.voice.isNotEmpty()
        // A server at home may need no key.
        SpeechProvider.OWN -> address(account.address) != null && account.model.isNotEmpty()
    }

    fun speak(provider: SpeechProvider, account: SpeechAccount, text: String, language: SpokenLanguage): SpeechRequest {
        if (!isReady(provider, account)) throw SpeechException(SpeechProblem.SETUP)
        return when (provider) {
            SpeechProvider.OPENROUTER -> SpeechRequest("https://${provider.host}/api/v1/audio/speech", bearer(account), spoken(account, text))
            SpeechProvider.OWN -> SpeechRequest("${address(account.address)}/audio/speech", bearer(account), spoken(account, text))
            SpeechProvider.ELEVENLABS -> SpeechRequest(
                "https://${provider.host}/v1/text-to-speech/${account.voice}?output_format=mp3_44100_128",
                mapOf("xi-api-key" to account.key),
                JSONObject().put("text", text).put("model_id", account.model).toString(),
            )
            SpeechProvider.MINIMAX -> SpeechRequest(
                "https://${provider.host}/v1/t2a_v2",
                bearer(account),
                JSONObject()
                    .put("model", account.model)
                    .put("text", text)
                    .put("stream", false)
                    .put("language_boost", if (language == SpokenLanguage.GERMAN) "German" else "English")
                    .put("output_format", "hex")
                    .put("voice_setting", JSONObject().put("voice_id", account.voice).put("speed", 1).put("vol", 1).put("pitch", 0))
                    .put("audio_setting", JSONObject().put("format", "mp3").put("sample_rate", 32_000).put("bitrate", 128_000).put("channel", 1))
                    .toString(),
            )
            SpeechProvider.MISTRAL -> SpeechRequest(
                "https://${provider.host}/v1/audio/speech",
                bearer(account),
                JSONObject()
                    .put("model", account.model)
                    .put("input", text)
                    .put("voice_id", account.voice)
                    .put("language", language.tag)
                    .put("response_format", "mp3")
                    .toString(),
            )
        }
    }

    private fun bearer(account: SpeechAccount): Map<String, String> =
        if (account.key.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer ${account.key}")

    private fun spoken(account: SpeechAccount, text: String): String {
        val json = JSONObject().put("model", account.model).put("input", text).put("response_format", account.format)
        if (account.voice.isNotEmpty()) json.put("voice", account.voice)
        return json.toString()
    }

    /** The sound in [reply]. Nothing the service writes about an error is shown, because it may repeat the key. */
    fun sound(provider: SpeechProvider, reply: SpeechReply): ByteArray {
        problem(provider, reply)?.let { throw SpeechException(it) }
        val sound = when (provider) {
            SpeechProvider.MINIMAX -> hex(json(reply)?.optJSONObject("data")?.optString("audio").orEmpty())
            SpeechProvider.MISTRAL -> runCatching { Base64.getDecoder().decode(json(reply)?.optString("audio_data").orEmpty()) }.getOrNull()
            else -> reply.body.takeUnless { it.firstOrNull() == '{'.code.toByte() }
        }
        if (sound == null || sound.isEmpty()) throw SpeechException(SpeechProblem.SOUND)
        return sound
    }

    fun problem(provider: SpeechProvider, reply: SpeechReply): SpeechProblem? {
        if (reply.status in 200..299) {
            if (provider != SpeechProvider.MINIMAX) return null
            return when (json(reply)?.optJSONObject("base_resp")?.optInt("status_code", -1)) {
                0 -> null
                1004, 2049 -> SpeechProblem.KEY
                1008, 2056 -> SpeechProblem.CREDIT
                1002, 1039, 1041 -> SpeechProblem.BUSY
                2013, 2054 -> SpeechProblem.CHOICE
                else -> SpeechProblem.SOUND
            }
        }
        val words = reply.body.copyOf(minOf(reply.body.size, 4_096)).toString(Charsets.UTF_8)
        // ElevenLabs answers 401 for a used-up plan too.
        if ("quota_exceeded" in words || "insufficient_quota" in words || "insufficient_credits" in words) return SpeechProblem.CREDIT
        return when (reply.status) {
            401, 403 -> SpeechProblem.KEY
            402 -> SpeechProblem.CREDIT
            429, in 500..599 -> SpeechProblem.BUSY
            400, 404, 422 -> SpeechProblem.CHOICE
            else -> SpeechProblem.SOUND
        }
    }

    private fun json(reply: SpeechReply): JSONObject? = runCatching { JSONObject(reply.body.toString(Charsets.UTF_8)) }.getOrNull()

    private fun hex(text: String): ByteArray? {
        if (text.isEmpty() || text.length % 2 != 0) return null
        val out = ByteArray(text.length / 2)
        for (index in out.indices) {
            val high = Character.digit(text[index * 2], 16)
            val low = Character.digit(text[index * 2 + 1], 16)
            if (high < 0 || low < 0) return null
            out[index] = (high * 16 + low).toByte()
        }
        return out
    }

    // Models and voices

    /** The question for the list of models, or null where the app knows them. */
    fun modelsRequest(provider: SpeechProvider, account: SpeechAccount): SpeechRequest? = when (provider) {
        // Public: the key does not go along.
        SpeechProvider.OPENROUTER -> SpeechRequest("https://${provider.host}/api/v1/audio/speech/models")
        SpeechProvider.ELEVENLABS -> account.key.ifEmpty { null }
            ?.let { SpeechRequest("https://${provider.host}/v1/models", mapOf("xi-api-key" to it)) }
        else -> null
    }

    fun knownModels(provider: SpeechProvider): List<SpeechModel> = when (provider) {
        SpeechProvider.MINIMAX -> listOf("speech-2.8-turbo", "speech-2.8-hd", "speech-2.6-turbo", "speech-2.6-hd").map { SpeechModel(it, it) }
        SpeechProvider.MISTRAL -> listOf(SpeechModel("voxtral-mini-tts-3-0", "Voxtral TTS 3", mistralVoices))
        else -> emptyList()
    }

    fun models(provider: SpeechProvider, reply: SpeechReply): List<SpeechModel> {
        problem(provider, reply)?.let { throw SpeechException(it) }
        val found = runCatching {
            if (provider == SpeechProvider.OPENROUTER) openRouterModels(reply) else elevenModels(reply)
        }.getOrNull()
        if (found.isNullOrEmpty()) throw SpeechException(SpeechProblem.SOUND)
        return found.distinctBy { it.id }.take(MOST_ENTRIES)
    }

    private fun openRouterModels(reply: SpeechReply): List<SpeechModel> =
        objects(json(reply)?.optJSONArray("data")).mapNotNull { model ->
            val id = model.optString("id").takeIf { it.length in 1..ID_LENGTH } ?: return@mapNotNull null
            val speech = objects(model.optJSONArray("output_modalities")).firstOrNull { it.optString("type") == "speech" }
            val can = speech?.optJSONObject("supported_parameters") ?: return@mapNotNull null
            val formats = strings(can.optJSONObject("response_format")?.optJSONArray("values"))
            // Bare samples without a header do not say how fast they have to be played.
            val format = listOf("mp3", "wav").firstOrNull { it in formats } ?: return@mapNotNull null
            val voice = can.optJSONObject("voice")
            val limit = objects(model.optJSONArray("input_modalities")).firstOrNull { it.optString("type") == "text" }?.optInt("max_characters", 0) ?: 0
            SpeechModel(
                id = id,
                name = model.optString("name").ifEmpty { id }.take(NAME_LENGTH),
                voices = strings(voice?.optJSONArray("values")).filter { it.length <= ID_LENGTH }.distinct().take(MOST_ENTRIES).map { SpeechVoice(it, it.substringBefore(':')) },
                format = format,
                maxText = if (limit > 0) minOf(limit, LONGEST_PART) else LONGEST_PART,
                freeVoice = voice?.optString("type") != "enum",
            )
        }

    private fun elevenModels(reply: SpeechReply): List<SpeechModel> {
        val list = runCatching { JSONArray(reply.body.toString(Charsets.UTF_8)) }.getOrNull()
        return objects(list).filter { it.optBoolean("can_do_text_to_speech") }.mapNotNull { model ->
            val id = model.optString("model_id").takeIf { it.length in 1..ID_LENGTH } ?: return@mapNotNull null
            SpeechModel(id, model.optString("name").ifEmpty { id }.take(NAME_LENGTH))
        }
    }

    /** The question for the voices, or null where they come with the models. */
    fun voicesRequest(provider: SpeechProvider, account: SpeechAccount): SpeechRequest? = when {
        account.key.isEmpty() -> null
        provider == SpeechProvider.ELEVENLABS ->
            SpeechRequest("https://${provider.host}/v2/voices?page_size=100&include_total_count=false", mapOf("xi-api-key" to account.key))
        provider == SpeechProvider.MINIMAX ->
            SpeechRequest("https://${provider.host}/v1/get_voice", bearer(account), JSONObject().put("voice_type", "all").toString())
        else -> null
    }

    fun voices(provider: SpeechProvider, reply: SpeechReply): List<SpeechVoice> {
        problem(provider, reply)?.let { throw SpeechException(it) }
        val json = json(reply) ?: throw SpeechException(SpeechProblem.SOUND)
        if (provider == SpeechProvider.ELEVENLABS) {
            return objects(json.optJSONArray("voices")).mapNotNull { voice ->
                val id = voice.optString("voice_id").takeIf { idPattern.matches(it) } ?: return@mapNotNull null
                val labels = voice.optJSONObject("labels")
                val line = listOf("language", "accent", "gender").mapNotNull { labels?.optString(it)?.ifEmpty { null } }.joinToString(", ")
                SpeechVoice(id, voice.optString("name").ifEmpty { id }.take(NAME_LENGTH), line.take(NAME_LENGTH))
            }
        }
        return listOf("voice_cloning", "voice_generation", "system_voice").flatMap { objects(json.optJSONArray(it)) }.mapNotNull { voice ->
            val id = voice.optString("voice_id").takeIf { it.length in 1..ID_LENGTH } ?: return@mapNotNull null
            SpeechVoice(id, voice.optString("voice_name").ifEmpty { id }.take(NAME_LENGTH), id)
        }
    }

    /** The voices of the owner's language first, then English ones, each group in the service's own order. */
    fun sorted(voices: List<SpeechVoice>, language: SpokenLanguage): List<SpeechVoice> {
        val second = if (language == SpokenLanguage.GERMAN) SpokenLanguage.ENGLISH else SpokenLanguage.GERMAN
        val groups = voices.distinctBy { it.id }.take(MOST_ENTRIES)
            .groupBy { if (speaks(it, language)) 0 else if (speaks(it, second)) 1 else 2 }
        return (0..2).flatMap { groups[it].orEmpty() }
    }

    fun speaks(voice: SpeechVoice, language: SpokenLanguage): Boolean =
        (if (language == SpokenLanguage.GERMAN) german else english) in "${voice.id} ${voice.name} ${voice.line}".lowercase()

    private val german = Regex("(^|[^a-z])(de|deu|ger|german|deutsch)([^a-z]|$)")
    private val english = Regex("(^|[^a-z])(en|eng|english)([^a-z]|$)")

    /** More than any service has. What a broken or hostile one sends beyond it is left out. */
    private const val MOST_ENTRIES = 3_000
    private const val ID_LENGTH = 200
    private const val NAME_LENGTH = 120

    private fun objects(array: JSONArray?): List<JSONObject> = List(array?.length() ?: 0) { array?.optJSONObject(it) }.filterNotNull()

    private fun strings(array: JSONArray?): List<String> = List(array?.length() ?: 0) { array?.optString(it).orEmpty() }.filter { it.isNotEmpty() }

    /** From Mistral's documentation of 2026-12-25. Every voice speaks every language of the model. */
    private val mistralVoices = listOf(
        SpeechVoice("voice_481", "Heidi", "German"),
        SpeechVoice("voice_3158", "Jonas", "German"),
        SpeechVoice("voice_478", "Sheila", "English (US)"),
        SpeechVoice("voice_447", "Margaret", "English (US)"),
        SpeechVoice("voice_485", "Rob", "English (US)"),
        SpeechVoice("voice_3150", "James", "English (US)"),
        SpeechVoice("voice_1787", "Mary", "English (UK)"),
        SpeechVoice("voice_1786", "Sky", "English (UK)"),
        SpeechVoice("voice_590", "Harriet", "English (UK)"),
        SpeechVoice("voice_1788", "David", "English (UK)"),
        SpeechVoice("voice_591", "Fred", "English (UK)"),
        SpeechVoice("voice_3149", "Hugo", "English (UK)"),
        SpeechVoice("voice_3147", "Howard", "English (UK)"),
    )
}
