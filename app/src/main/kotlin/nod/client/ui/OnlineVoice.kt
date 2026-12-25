package nod.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nod.client.R
import nod.client.logic.SpeechAccount
import nod.client.logic.SpeechApi
import nod.client.logic.SpeechException
import nod.client.logic.SpeechModel
import nod.client.logic.SpeechProblem
import nod.client.logic.SpeechProvider
import nod.client.logic.SpeechReply
import nod.client.logic.SpeechRequest
import nod.client.logic.SpeechVoice
import nod.client.logic.SpokenLanguage
import nod.client.net.SpeechCall
import nod.client.net.SpeechClient

/** The models and voices of the speech service being set up. They are asked for on a tap and kept in memory only. */
internal class OnlineVoice(private val nod: NodController) {
    /** For tests: what answers instead of the internet. */
    internal var client = SpeechClient()

    var models by mutableStateOf<List<SpeechModel>>(emptyList())
        private set
    var voices by mutableStateOf<List<SpeechVoice>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    private var loadedFor: SpeechProvider? = null
    private var job: Job? = null
    private var call: SpeechCall? = null

    private val language: SpokenLanguage
        get() = if (nod.speaksGerman) SpokenLanguage.GERMAN else SpokenLanguage.ENGLISH

    fun choose(provider: SpeechProvider) {
        nod.stopReading()
        forget()
        nod.setHome { settings ->
            val known = settings.aloudAccounts[provider] ?: SpeechAccount(
                model = when (provider) {
                    SpeechProvider.ELEVENLABS -> "eleven_multilingual_v2"
                    SpeechProvider.MINIMAX, SpeechProvider.MISTRAL -> SpeechApi.knownModels(provider).first().id
                    else -> ""
                },
                voice = if (provider == SpeechProvider.MISTRAL) {
                    SpeechApi.sorted(SpeechApi.knownModels(provider).first().voices, language).first().id
                } else {
                    ""
                },
            )
            settings.copy(aloudProvider = provider, aloudAccounts = settings.aloudAccounts + (provider to known))
        }
    }

    private fun change(edit: (SpeechAccount) -> SpeechAccount) {
        nod.stopReading()
        nod.setHome { it.copy(aloudAccounts = it.aloudAccounts + (it.aloudProvider to edit(it.aloudAccount))) }
    }

    /** False when it cannot be a key. An empty one takes the stored key away. */
    fun setKey(raw: String): Boolean {
        val key = if (raw.isBlank()) "" else SpeechApi.key(raw) ?: return false
        forget()
        change { it.copy(key = key) }
        val settings = nod.settings ?: return true
        if (key.isNotEmpty() && settings.aloudProvider.listsVoicesWithKey && settings.aloudAccount.voice.isEmpty()) {
            loadVoices { found -> found.firstOrNull()?.let { setVoice(it.id) } }
        }
        return true
    }

    /** False when it is no https address. The key stays with the server it was typed for. */
    fun setAddress(raw: String): Boolean {
        val address = SpeechApi.address(raw) ?: return false
        change { if (it.address == address) it else it.copy(address = address, key = "") }
        return true
    }

    fun setModel(model: SpeechModel) = change { account ->
        val voice = when {
            model.voices.isEmpty() && !model.freeVoice -> account.voice
            model.voices.any { it.id == account.voice } -> account.voice
            else -> SpeechApi.sorted(model.voices, language).firstOrNull()?.id.orEmpty()
        }
        account.copy(model = model.id, voice = voice, format = model.format, maxText = model.maxText)
    }

    fun typeModel(name: String) = change { it.copy(model = name.trim()) }

    fun setVoice(id: String) = change { it.copy(voice = id.trim()) }

    /** The chosen model as the service describes it, once its list was read. */
    fun chosenModel(): SpeechModel? = models.firstOrNull { it.id == nod.settings?.aloudAccount?.model }

    fun loadModels(then: () -> Unit = {}) {
        val settings = nod.settings ?: return
        val provider = settings.aloudProvider
        val known = SpeechApi.knownModels(provider)
        if (known.isNotEmpty()) {
            loadedFor = provider
            models = known
            return then()
        }
        if (loadedFor == provider && models.isNotEmpty()) return then()
        val request = SpeechApi.modelsRequest(provider, settings.aloudAccount) ?: return needKey()
        val own = language
        ask(
            provider,
            request,
            { reply -> SpeechApi.models(provider, reply).sortedByDescending { model -> model.voices.any { SpeechApi.speaks(it, own) } } },
        ) {
            models = it
            then()
        }
    }

    /** The voices of the chosen model or, where they belong to the account, of the service. */
    fun loadVoices(then: (List<SpeechVoice>) -> Unit) {
        val settings = nod.settings ?: return
        val provider = settings.aloudProvider
        if (!provider.listsVoicesWithKey) {
            return loadModels {
                voices = SpeechApi.sorted(chosenModel()?.voices.orEmpty(), language)
                then(voices)
            }
        }
        if (loadedFor == provider && voices.isNotEmpty()) return then(voices)
        val request = SpeechApi.voicesRequest(provider, settings.aloudAccount) ?: return needKey()
        val own = language
        ask(provider, request, { SpeechApi.sorted(SpeechApi.voices(provider, it), own) }) {
            voices = it
            then(voices)
        }
    }

    private fun needKey() {
        nod.notice = nod.text(R.string.online_key_first)
    }

    private fun <T> ask(provider: SpeechProvider, request: SpeechRequest, read: (SpeechReply) -> List<T>, use: (List<T>) -> Unit) {
        if (loading) return
        loading = true
        val asked = SpeechCall()
        call = asked
        job = nod.viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    runCatching { read(client.send(request, asked, LIST_BYTES)) }
                }
                if (nod.settings?.aloudProvider != provider) return@launch
                loading = false
                outcome.fold(
                    onSuccess = {
                        loadedFor = provider
                        use(it)
                    },
                    onFailure = { error ->
                        val problem = (error as? SpeechException)?.problem ?: SpeechProblem.SOUND
                        nod.notice = nod.text(if (problem == SpeechProblem.SOUND) R.string.online_list_failed else OnlineSpeech.notice(problem))
                    },
                )
            } finally {
                if (job === coroutineContext[Job]) loading = false
            }
        }
    }

    /** Another service, key or owner. */
    fun forget() {
        job?.cancel()
        job = null
        call?.let { gone ->
            gone.giveUp()
            // Closing a connection writes to it, which Android forbids on the main thread.
            if (loading) thread(name = "speech") { gone.cancel() }
        }
        call = null
        loading = false
        loadedFor = null
        models = emptyList()
        voices = emptyList()
    }

    private companion object {
        const val LIST_BYTES = 8 * 1024 * 1024
    }
}
