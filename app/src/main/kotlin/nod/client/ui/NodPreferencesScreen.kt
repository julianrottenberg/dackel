package nod.client.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ConnectionState
import nod.client.model.NodPreferences
import nod.client.model.SpeechInfo
import nod.client.ui.components.Panel
import nod.client.ui.components.SectionLabel
import org.json.JSONObject

private val speechWays = listOf(
    "auto" to R.string.nod_speech_auto,
    "voice" to R.string.nod_speech_voice,
    "always" to R.string.nod_speech_always,
    "never" to R.string.nod_speech_never,
)

/** How Nod itself behaves: when it stays quiet, whether it works unasked and when it speaks. */
@Composable
internal fun NodPreferencesScreen(controller: NodController) {
    val behaviour = controller.setup.behaviour
    val connected = controller.connectionState is ConnectionState.Connected
    LaunchedEffect(connected) {
        behaviour.desk.load()
        if (connected) behaviour.loadSpeech()
    }
    SetupFrame(controller, stringResource(R.string.nod_behaviour_title)) { padding ->
        DeskBody(behaviour.desk, Modifier.padding(padding)) { preferences ->
            SetupColumn(PaddingValues()) { Behaviour(behaviour, preferences) }
        }
    }
}

@Composable
private fun Behaviour(behaviour: NodBehaviour, preferences: NodPreferences) {
    fun set(field: String, value: Any) = behaviour.change(JSONObject().put(field, value))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(
            R.drawable.ic_clock,
            stringResource(R.string.nod_proactive),
            stringResource(R.string.nod_proactive_text),
            !preferences.proactivePaused,
        ) { on -> set("proactivePaused", !on) }
    }
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(
            R.drawable.ic_bell,
            stringResource(R.string.nod_quiet),
            stringResource(R.string.nod_quiet_text),
            preferences.quietHoursEnabled,
        ) { on -> set("quietHoursEnabled", on) }
    }
    if (preferences.quietHoursEnabled) {
        QuietTime(preferences.quietStart, R.string.nod_quiet_from) { set("quietStart", it) }
        QuietTime(preferences.quietEnd, R.string.nod_quiet_until) { set("quietEnd", it) }
    }
    ZoneRow(
        value = preferences.timeZone ?: stringResource(R.string.nod_zone_unset),
        enabled = true,
        onClear = { set("timeZone", JSONObject.NULL) },
    ) { set("timeZone", it) }
    SectionLabel(stringResource(R.string.nod_speech))
    Text(
        text = stringResource(R.string.nod_speech_text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
        for ((wire, label) in speechWays) {
            ChoiceRow(stringResource(label), "", preferences.speechReply == wire) { set("speechReply", wire) }
        }
    }
    behaviour.speech?.let { NodsVoice(it, preferences.speechVoice) { id -> set("speechVoice", id ?: JSONObject.NULL) } }
}

/** The voice of the voice messages Nod sends by itself. It comes from the services set up on the server. */
@Composable
private fun NodsVoice(speech: SpeechInfo, chosen: String?, onChoose: (String?) -> Unit) {
    if (speech.voices.isEmpty()) {
        Text(
            text = stringResource(R.string.nod_voice_none),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    var open by remember { mutableStateOf(false) }
    val automatic = stringResource(R.string.aloud_automatic)
    val now = speech.voices.firstOrNull { it.id == chosen }
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SettingRow(R.drawable.ic_mic, stringResource(R.string.nod_voice), now?.let { "${it.name}, ${it.service}" } ?: automatic) { open = true }
    }
    if (open) {
        val usual = speech.voices.firstOrNull { it.id == speech.defaultVoice }?.let { "${it.name}, ${it.service}" }.orEmpty()
        ChoiceDialog(
            title = stringResource(R.string.nod_voice),
            choices = listOf(Choice("", automatic, usual)) +
                speech.voices.map { Choice(it.id, "${it.name}, ${it.service}", it.description) },
            chosen = now?.id.orEmpty(),
            onChoose = { onChoose(it.ifEmpty { null }) },
            onClose = { open = false },
        )
    }
}

/** [value] is "22:00", as Nod keeps it. */
@Composable
private fun QuietTime(value: String, label: Int, onPick: (String) -> Unit) {
    val (hour, minute) = value.split(':').map { it.toInt() }
    TimeRow(hour, minute, enabled = true, label = stringResource(label)) { h, m -> onPick("%02d:%02d".format(java.util.Locale.ROOT, h, m)) }
}
