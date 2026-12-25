package nod.client.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import nod.client.R
import nod.client.data.AppSettings
import nod.client.data.ReadingSpeed
import nod.client.logic.SpokenLanguage
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel

/** Who reads answers aloud, with which voice and how fast. */
@Composable
internal fun ReadAloudPage(controller: NodController) {
    val settings = controller.settings ?: return
    Note(stringResource(R.string.aloud_page_text))
    SectionLabel(stringResource(R.string.aloud_who))
    Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
        ChoiceRow(stringResource(R.string.aloud_phone), stringResource(R.string.aloud_phone_text), !settings.aloudOnline) { controller.readOnline(false) }
        ChoiceRow(stringResource(R.string.aloud_online), stringResource(R.string.aloud_online_text), settings.aloudOnline) { controller.readOnline(true) }
    }
    if (settings.aloudOnline) OnlineVoiceSection(controller, settings) else PhoneVoiceSection(controller, settings)
    SpeedSection(controller, settings.aloudSpeed)
    SectionLabel(stringResource(R.string.aloud_nod_section))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SettingRow(R.drawable.ic_mic, stringResource(R.string.nod_voice), stringResource(R.string.aloud_nod_text)) {
            controller.open(Route.Setup(SetupPage.NOD))
        }
    }
}

@Composable
private fun SpeedSection(controller: NodController, speed: ReadingSpeed) {
    val speeds = ReadingSpeed.entries
    val shown = speedText(speed)
    val label = stringResource(R.string.aloud_speed)
    SectionLabel(label)
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Slider(
                value = speeds.indexOf(speed).toFloat(),
                onValueChange = { place -> speeds[place.roundToInt().coerceIn(speeds.indices)].let { if (it != speed) controller.setSpeed(it) } },
                valueRange = 0f..speeds.lastIndex.toFloat(),
                steps = speeds.size - 2,
                modifier = Modifier.weight(1f).semantics {
                    contentDescription = label
                    stateDescription = shown
                },
            )
            Text(shown, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 44.dp))
        }
        Text(stringResource(R.string.aloud_speed_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Which of the phone's speech services reads, and with which voices. */
@Composable
private fun PhoneVoiceSection(controller: NodController, settings: AppSettings) {
    val context = LocalContext.current
    val catalog = controller.reader.catalog
    LaunchedEffect(settings.aloudEngine) { controller.reader.look() }
    if (catalog == null) {
        Note(stringResource(R.string.aloud_looking))
        return
    }
    if (catalog.engines.isEmpty() && catalog.voices.values.all { it.isEmpty() }) {
        Panel {
            val chosen = settings.aloudEngine.isNotEmpty()
            Text(stringResource(if (chosen) R.string.aloud_service_silent else R.string.aloud_none), style = MaterialTheme.typography.bodyMedium)
            if (chosen) QuietButton(stringResource(R.string.aloud_engine_phone), onClick = { controller.chooseSpeechService("") }, flush = true)
            QuietButton(stringResource(R.string.aloud_phone_settings), onClick = { openSpeechSettings(context) }, flush = true)
        }
        return
    }
    if (catalog.engines.size > 1) {
        SectionLabel(stringResource(R.string.aloud_engine))
        Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
            ChoiceRow(stringResource(R.string.aloud_engine_phone), stringResource(R.string.aloud_engine_phone_text), settings.aloudEngine.isEmpty()) {
                controller.chooseSpeechService("")
            }
            for (engine in catalog.engines) {
                ChoiceRow(engine.label, "", settings.aloudEngine == engine.name) { controller.chooseSpeechService(engine.name) }
            }
        }
    }
    SectionLabel(stringResource(R.string.aloud_voices))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        VoiceRow(controller, SpokenLanguage.GERMAN, R.string.aloud_german, R.string.aloud_sample_german, settings.aloudGerman) { name ->
            controller.setHome { it.copy(aloudGerman = name) }
        }
        VoiceRow(controller, SpokenLanguage.ENGLISH, R.string.aloud_english, R.string.aloud_sample_english, settings.aloudEnglish) { name ->
            controller.setHome { it.copy(aloudEnglish = name) }
        }
    }
    QuietButton(stringResource(R.string.aloud_phone_settings), onClick = { openSpeechSettings(context) })
}

@Composable
private fun VoiceRow(controller: NodController, language: SpokenLanguage, title: Int, sample: Int, chosen: String, onChoose: (String) -> Unit) {
    val voices = controller.reader.catalog?.voices?.get(language).orEmpty()
    val automatic = stringResource(R.string.aloud_automatic)
    val sampleText = stringResource(sample)
    val shown = LocalConfiguration.current.locales[0]
    val names = voices.mapIndexed { index, voice ->
        voice.name to stringResource(R.string.aloud_voice_number, index + 1, voice.locale.getDisplayCountry(shown).ifBlank { voice.name })
    }
    var open by remember { mutableStateOf(false) }
    val line = if (voices.isEmpty()) {
        stringResource(R.string.aloud_no_voice)
    } else {
        names.firstOrNull { it.first == chosen }?.second ?: automatic
    }
    SettingRow(R.drawable.ic_volume_up, stringResource(title), line) { if (voices.isNotEmpty()) open = true }
    if (open) {
        ChoiceDialog(
            title = stringResource(title),
            choices = listOf(Choice("", automatic, stringResource(R.string.aloud_automatic_text))) + names.map { Choice(it.first, it.second, it.first) },
            chosen = chosen.takeIf { name -> names.any { it.first == name } }.orEmpty(),
            onChoose = { name ->
                onChoose(name)
                controller.reader.sample(sampleText, language)
            },
            onClose = {
                open = false
                controller.stopReading()
            },
        )
    }
}

/** A list longer than this can be searched. */
private const val SEARCH_FROM = 12

internal data class Choice(val id: String, val title: String, val line: String)

/** A list too long for a page. It stays open, so several voices can be heard one after the other. */
@Composable
internal fun ChoiceDialog(title: String, choices: List<Choice>, chosen: String, onChoose: (String) -> Unit, onClose: () -> Unit) {
    var filter by remember { mutableStateOf("") }
    val shown = if (filter.isBlank()) choices else choices.filter { filter.trim().lowercase() in "${it.title} ${it.line} ${it.id}".lowercase() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (choices.size > SEARCH_FROM) PlainField(filter, stringResource(R.string.search)) { filter = it }
                if (shown.isEmpty()) Text(stringResource(R.string.choice_none), style = MaterialTheme.typography.bodyMedium)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).selectableGroup()) {
                    items(shown, key = { it.id }) { choice ->
                        ChoiceRow(choice.title, choice.line, choice.id == chosen) { onChoose(choice.id) }
                    }
                }
            }
        },
        confirmButton = { QuietButton(stringResource(R.string.done), onClick = onClose) },
    )
}

@Composable
internal fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Android's own page for speech. It has no public name, so where it is missing the main settings open. */
private fun openSpeechSettings(context: Context) {
    for (action in listOf("com.android.settings.TTS_SETTINGS", android.provider.Settings.ACTION_SETTINGS)) {
        if (runCatching { context.startActivity(Intent(action)) }.isSuccess) return
    }
}
