package nod.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import nod.client.R
import nod.client.model.NodPreferences
import nod.client.model.PreferencesParser
import nod.client.model.SpeechInfo
import nod.client.net.ApiException
import nod.client.net.changePreferences
import nod.client.net.preferences
import nod.client.notify.QuietPrefsStore
import org.json.JSONObject

/** Nod's quiet hours, its own work and its spoken replies, as Nod keeps them. */
class NodBehaviour internal constructor(private val nod: NodController) {
    val desk = Desk(nod) { api -> withNewDoor(nod) { api.preferences() } }

    /** The voices Nod can speak with. Null until they are here. */
    var speech by mutableStateOf<SpeechInfo?>(null)
        private set

    suspend fun loadSpeech() {
        if (nod.sampleMode) return
        nod.guarded { nod.runningApi().speech() }.onSuccess { speech = it }
    }

    /** The last wish for a field whose earlier change is still on its way. */
    private val waiting = HashMap<String, JSONObject>()

    /** Shows [change] at once and takes it back when Nod or the door refuses it. */
    fun change(change: JSONObject) {
        val before = desk.data ?: return
        val key = change.keys().asSequence().joinToString()
        desk.data = merged(before, change)
        if (key in desk.busy) {
            waiting[key] = change
            return
        }
        waiting.remove(key)
        val old = PreferencesParser.toJson(before)
        val undo = JSONObject().apply { change.keys().forEach { put(it, old.opt(it) ?: JSONObject.NULL) } }
        desk.change(
            key = key,
            onDone = { waiting.remove(key)?.let(::change) },
            onFailed = { reason ->
                waiting.remove(key)
                desk.data = desk.data?.let { merged(it, undo) }
                nod.notice = reason
            },
        ) { api ->
            withNewDoor(nod) { api.changePreferences(change) }
                // The background checks keep Nod's hours for a while. They ask again after a change.
                .also { QuietPrefsStore(nod.getApplication()).forget() }
        }
    }

    private fun merged(on: NodPreferences, change: JSONObject): NodPreferences {
        val json = PreferencesParser.toJson(on)
        change.keys().forEach { json.put(it, change.opt(it)) }
        return PreferencesParser.parse(json)
    }
}

/** A door from before 0.14.0 refuses the routes of this version. That is said in words that help. */
internal fun <T> withNewDoor(nod: NodController, call: () -> T): T = try {
    call()
} catch (error: ApiException) {
    if (error.status != 403) throw error
    throw ApiException(403, nod.text(R.string.server_needs_update), error.code, fromNod = true)
}
