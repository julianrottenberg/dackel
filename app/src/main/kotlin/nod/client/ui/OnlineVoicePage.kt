package nod.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.data.AppSettings
import nod.client.logic.SpeechApi
import nod.client.logic.SpeechProvider
import nod.client.logic.SpokenLanguage
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel

private enum class Asking { KEY, ADDRESS, MODEL, VOICE, MODEL_NAME, VOICE_NAME }

/** The service on the internet that reads: which one, the owner's key, the model and the voice. */
@Composable
internal fun OnlineVoiceSection(controller: NodController, settings: AppSettings) {
    val online = controller.onlineVoice
    val provider = settings.aloudProvider
    val account = settings.aloudAccount
    var asking by remember(provider) { mutableStateOf<Asking?>(null) }
    val own = provider == SpeechProvider.OWN
    Note(stringResource(R.string.online_note))
    SectionLabel(stringResource(R.string.online_service))
    Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
        for (choice in SpeechProvider.entries) {
            ChoiceRow(choice.label.ifEmpty { stringResource(R.string.online_own) }, stringResource(providerLine(choice)), choice == provider) {
                if (choice != provider) online.choose(choice)
            }
        }
    }
    SectionLabel(stringResource(R.string.online_setup))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        val missing = stringResource(R.string.online_missing)
        if (own) {
            SettingRow(R.drawable.ic_server, stringResource(R.string.online_address), account.address.ifEmpty { missing }) { asking = Asking.ADDRESS }
        }
        val keyLine = if (account.key.isNotEmpty()) R.string.online_key_saved else if (own) R.string.online_key_optional else R.string.online_missing
        SettingRow(R.drawable.ic_key, stringResource(R.string.online_key), stringResource(keyLine)) { asking = Asking.KEY }
        val loading = stringResource(R.string.online_loading)
        SettingRow(R.drawable.ic_model, stringResource(R.string.online_model), if (online.loading) loading else account.model.ifEmpty { missing }) {
            if (own) asking = Asking.MODEL_NAME else online.loadModels { asking = Asking.MODEL }
        }
        val voice = account.voice.let { id -> online.voices.firstOrNull { it.id == id }?.name ?: knownVoice(provider, id) }
        val noVoice = stringResource(if (own || provider == SpeechProvider.OPENROUTER) R.string.online_voice_default else R.string.online_missing)
        SettingRow(R.drawable.ic_volume_up, stringResource(R.string.online_voice), if (online.loading) loading else voice.ifEmpty { noVoice }) {
            when {
                own -> asking = Asking.VOICE_NAME
                provider == SpeechProvider.OPENROUTER && account.model.isEmpty() ->
                    controller.notice = controller.text(R.string.online_model_first)
                else -> online.loadVoices { found -> asking = if (found.isEmpty()) Asking.VOICE_NAME else Asking.VOICE }
            }
        }
    }
    val german = controller.speaksGerman
    val sample = stringResource(if (german) R.string.aloud_sample_german else R.string.aloud_sample_english)
    MainButton(
        text = stringResource(R.string.online_try),
        onClick = { controller.reader.sample(sample, if (german) SpokenLanguage.GERMAN else SpokenLanguage.ENGLISH) },
        enabled = SpeechApi.isReady(provider, account),
        busy = controller.reader.waiting,
        modifier = Modifier.fillMaxWidth(),
    )
    when (asking) {
        null -> Unit
        Asking.KEY -> WordsDialog(
            title = stringResource(R.string.online_key),
            text = stringResource(R.string.online_key_text),
            initial = "",
            secret = true,
            problem = stringResource(R.string.online_key_bad),
            onRemove = if (account.key.isEmpty()) null else ({ online.setKey("") }),
            onSave = { it.isNotBlank() && online.setKey(it) },
            onClose = { asking = null },
        )
        Asking.ADDRESS -> WordsDialog(
            title = stringResource(R.string.online_address),
            text = stringResource(R.string.online_address_text),
            initial = account.address.ifEmpty { "https://" },
            problem = stringResource(R.string.online_address_bad),
            onSave = online::setAddress,
            onClose = { asking = null },
        )
        Asking.MODEL_NAME -> WordsDialog(
            title = stringResource(R.string.online_model),
            text = stringResource(R.string.online_model_text),
            initial = account.model,
            onSave = { online.typeModel(it).let { true } },
            onClose = { asking = null },
        )
        Asking.VOICE_NAME -> WordsDialog(
            title = stringResource(R.string.online_voice),
            text = stringResource(R.string.online_voice_text),
            initial = account.voice,
            onSave = { online.setVoice(it).let { true } },
            onClose = { asking = null },
        )
        Asking.MODEL -> ChoiceDialog(
            title = stringResource(R.string.online_model),
            choices = online.models.map { Choice(it.id, it.name, it.id.takeIf { id -> id != it.name }.orEmpty()) },
            chosen = account.model,
            onChoose = { id -> online.models.firstOrNull { it.id == id }?.let(online::setModel) },
            onClose = { asking = null },
        )
        Asking.VOICE -> ChoiceDialog(
            title = stringResource(R.string.online_voice),
            choices = online.voices.map { Choice(it.id, it.name, it.line) },
            chosen = account.voice,
            onChoose = online::setVoice,
            onClose = { asking = null },
        )
    }
}

private fun knownVoice(provider: SpeechProvider, id: String): String =
    SpeechApi.knownModels(provider).flatMap { it.voices }.firstOrNull { it.id == id }?.name ?: id.substringBefore(':')

private fun providerLine(provider: SpeechProvider): Int = when (provider) {
    SpeechProvider.OPENROUTER -> R.string.online_openrouter
    SpeechProvider.ELEVENLABS -> R.string.online_elevenlabs
    SpeechProvider.MINIMAX -> R.string.online_minimax
    SpeechProvider.MISTRAL -> R.string.online_mistral
    SpeechProvider.OWN -> R.string.online_own_text
}

private val plainWords = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)

/** One line to type. What was typed as a key is gone when the dialog closes, and the stored one is never shown. */
@Composable
private fun WordsDialog(
    title: String,
    text: String,
    initial: String,
    onSave: (String) -> Boolean,
    onClose: () -> Unit,
    secret: Boolean = false,
    problem: String = "",
    onRemove: (() -> Unit)? = null,
) {
    var typed by remember { mutableStateOf(initial) }
    var refused by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                val change = { words: String ->
                    typed = words
                    refused = false
                }
                if (secret) {
                    SecretField(typed, title, hint = "", problem = problem.takeIf { refused }, onChange = change)
                } else {
                    PlainField(typed, title, problem = problem.takeIf { refused }, keyboard = plainWords, onChange = change)
                }
                if (onRemove != null) {
                    QuietButton(stringResource(R.string.online_key_remove), flush = true, onClick = {
                        onRemove()
                        onClose()
                    })
                }
            }
        },
        confirmButton = { QuietButton(stringResource(R.string.save), onClick = { if (onSave(typed)) onClose() else refused = true }) },
        dismissButton = { QuietButton(stringResource(R.string.cancel), onClick = onClose) },
    )
}
