package nod.client

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import nod.client.ui.NodController
import nod.client.ui.SpeechEngine
import nod.client.ui.SpeechService

/** A speech engine that starts and never ends, so a screen can be looked at while reading. */
internal class HeldSpeech : SpeechEngine {
    private val network = Voice("en-network", Locale.ENGLISH, 300, 300, true, emptySet())
    private val voices = setOf(
        Voice("en-local", Locale.UK, 300, 300, false, emptySet()),
        Voice("de-local", Locale.GERMANY, 300, 300, false, emptySet()),
        network,
    )
    val spoken = mutableListOf<String>()

    override fun engines() = listOf(SpeechService("org.example.first", "First service"), SpeechService("org.example.second", "Second service"))
    override fun voices(): Set<Voice> = voices
    override fun defaultVoice(): Voice = network
    override fun setVoice(voice: Voice): Int = TextToSpeech.SUCCESS
    override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
        spoken += text
        return TextToSpeech.SUCCESS
    }
    override fun stop() = Unit
    override fun shutdown() = Unit

    companion object {
        fun install(controller: NodController): HeldSpeech {
            val held = HeldSpeech()
            controller.speechEngines = { listener ->
                listener.onInit(true)
                held
            }
            return held
        }
    }
}
