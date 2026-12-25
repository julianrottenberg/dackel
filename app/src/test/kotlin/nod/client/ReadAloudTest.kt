package nod.client

import android.Manifest
import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import nod.client.data.DraftStore
import nod.client.logic.SpokenLanguage
import nod.client.model.ModelParser
import nod.client.ui.ChatPage
import nod.client.ui.NodController
import nod.client.ui.ReadAloud
import nod.client.ui.Route
import nod.client.ui.SpeechChoice
import nod.client.ui.SpeechEngine
import nod.client.model.ChatMessage
import nod.client.ui.SpeechService
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAudioManager
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowTextToSpeech

@RunWith(RobolectricTestRunner::class)
class ReadAloudTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val audioManager: AudioManager get() = app.getSystemService(AudioManager::class.java)
    private val shadowAudio: ShadowAudioManager get() = shadowOf(audioManager)

    @Before
    fun setUp() {
        ShadowTextToSpeech.reset()
        shadowOf(app).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS, Manifest.permission.RECORD_AUDIO)
        shadowAudio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        ShadowAudioRecord.setSource(
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int = 0
            },
        )
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun voice(name: String, language: String, local: Boolean = true, features: Set<String> = emptySet()): Voice =
        Voice(name, Locale.forLanguageTag(language), 300, 300, !local, features)

    private class FakeEngine : SpeechEngine {
        lateinit var listener: SpeechEngine.Listener
        var voices: Set<Voice> = emptySet()
        var default: Voice? = null
        var currentVoice: Voice? = null
        var speakResult = TextToSpeech.SUCCESS
        var stopCount = 0
        var shutdownCount = 0
        val spoken = mutableListOf<Spoken>()
        var usedRate = 0f
        var services = emptyList<SpeechService>()

        data class Spoken(val text: String, val queueMode: Int, val utteranceId: String)

        override fun engines() = services
        override fun setRate(rate: Float) {
            usedRate = rate
        }
        override fun voices(): Set<Voice> = voices
        override fun defaultVoice(): Voice? = default
        override fun setVoice(voice: Voice): Int {
            currentVoice = voice
            return TextToSpeech.SUCCESS
        }

        override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
            spoken += Spoken(text, queueMode, utteranceId)
            return speakResult
        }

        override fun stop() {
            stopCount++
        }

        override fun shutdown() {
            shutdownCount++
        }

        fun init(ok: Boolean = true) = listener.onInit(ok)
        fun done(utteranceId: String) = listener.onDone(utteranceId)
        fun error(utteranceId: String) = listener.onError(utteranceId)
    }

    private fun reader(
        engine: FakeEngine,
        notices: MutableList<Int>,
        clock: LongArray = longArrayOf(0L),
        language: SpokenLanguage = SpokenLanguage.ENGLISH,
        choice: () -> SpeechChoice = { SpeechChoice() },
    ): ReadAloud = ReadAloud(
        context = app,
        onNotice = { notices += it },
        appLanguage = { language },
        engineFactory = { listener ->
            engine.listener = listener
            engine
        },
        now = { clock[0] },
        choice = choice,
    )

    private fun open(reader: ReadAloud, engine: FakeEngine, text: String = "Hello Ben.", messageId: String = "m1", speaker: String = "Nod") {
        reader.start(messageId, "nod", speaker, text)
        engine.init(true)
        idle()
    }

    @Test
    fun onlyLocalInstalledVoicesForTheLanguageAreChosen() {
        val local = voice("en-local", "en")
        val network = voice("en-network", "en", local = false)
        val missing = voice("en-missing", "en", features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
        val otherLanguage = voice("de-local", "de")
        val engine = FakeEngine().apply {
            voices = setOf(local, network, missing, otherLanguage)
            default = network
        }
        val notices = mutableListOf<Int>()
        val reader = reader(engine, notices)
        open(reader, engine)
        assertEquals(local, engine.currentVoice)
        assertEquals("Hello Ben.", engine.spoken.single().text)
        assertEquals("m1", reader.reading?.messageId)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun theChosenVoiceAndSpeedAreUsedAndAMissingVoiceIsReplaced() {
        val engine = FakeEngine().apply {
            voices = setOf(voice("en-a", "en"), voice("en-b", "en"))
            default = voices.first()
        }
        var wish = SpeechChoice(mapOf(SpokenLanguage.ENGLISH to "en-b"), rate = 1.25f)
        val reader = reader(engine, mutableListOf(), choice = { wish })
        open(reader, engine)
        assertEquals("en-b", engine.currentVoice?.name)
        assertEquals(1.25f, engine.usedRate, 0f)
        wish = SpeechChoice(mapOf(SpokenLanguage.ENGLISH to "gone"))
        open(reader, engine, messageId = "m2")
        assertEquals("en-a", engine.currentVoice?.name)
    }

    @Test
    fun aChosenVoiceThatNeedsTheNetworkIsNeverUsed() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-net", "en", local = false), voice("en-local", "en")) }
        val reader = reader(engine, mutableListOf(), choice = { SpeechChoice(mapOf(SpokenLanguage.ENGLISH to "en-net")) })
        open(reader, engine)
        assertEquals("en-local", engine.currentVoice?.name)
    }

    @Test
    fun theSettingsPageSeesOnlyVoicesThatWorkWithoutTheNetwork() {
        val engine = FakeEngine().apply {
            voices = setOf(voice("en-net", "en", local = false), voice("en-local", "en"), voice("de-local", "de"))
            services = listOf(SpeechService("org.example.speech", "Speech"))
        }
        val clock = longArrayOf(0L)
        val reader = reader(engine, mutableListOf(), clock)
        reader.look()
        assertNull(reader.catalog)
        engine.init(true)
        idle()
        assertEquals(listOf("en-local"), reader.catalog?.voices?.get(SpokenLanguage.ENGLISH)?.map { it.name })
        assertEquals(listOf("de-local"), reader.catalog?.voices?.get(SpokenLanguage.GERMAN)?.map { it.name })
        assertEquals("Speech", reader.catalog?.engines?.single()?.label)
        assertTrue(engine.spoken.isEmpty())
        clock[0] = 60_000L
        reader.releaseIfIdle()
        assertFalse("the page does not keep the service", reader.engineRunning)
    }

    @Test
    fun withoutASpeechServiceThePageSaysSo() {
        val engine = FakeEngine()
        val notices = mutableListOf<Int>()
        val reader = reader(engine, notices)
        reader.look()
        engine.init(false)
        idle()
        assertEquals(0, reader.catalog?.engines?.size)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun aLocalDefaultVoiceIsKept() {
        val localDefault = voice("en-local-a", "en")
        val otherLocal = voice("en-local-b", "en")
        val engine = FakeEngine().apply {
            voices = setOf(localDefault, otherLocal)
            default = localDefault
        }
        val reader = reader(engine, mutableListOf())
        open(reader, engine)
        assertEquals(localDefault, engine.currentVoice)
    }

    @Test
    fun aNetworkOnlyVoiceOrMissingLanguageGivesTheNotice() {
        val network = voice("en-network", "en", local = false)
        val engine = FakeEngine().apply {
            voices = setOf(network, voice("de-local", "de"))
            default = network
        }
        val notices = mutableListOf<Int>()
        val reader = reader(engine, notices)
        open(reader, engine)
        assertEquals(listOf(R.string.aloud_no_voice), notices)
        assertNull(reader.reading)
        assertTrue(engine.spoken.isEmpty())

        val second = FakeEngine().apply { voices = setOf(voice("de-local", "de")) }
        val secondNotices = mutableListOf<Int>()
        val secondReader = reader(second, secondNotices)
        open(secondReader, second)
        assertEquals(listOf(R.string.aloud_no_voice), secondNotices)
        assertNull(secondReader.reading)
    }

    @Test
    fun unclearTextUsesTheAppLanguage() {
        val english = voice("en-local", "en")
        val german = voice("de-local", "de")
        val engine = FakeEngine().apply { voices = setOf(english, german) }
        val reader = reader(engine, mutableListOf(), language = SpokenLanguage.ENGLISH)
        open(reader, engine, text = "Ada Ben Kim.")
        assertEquals(english, engine.currentVoice)

        val other = FakeEngine().apply { voices = setOf(english, german) }
        val deutsch = reader(other, mutableListOf(), language = SpokenLanguage.GERMAN)
        open(deutsch, other, text = "Ada Ben Kim.")
        assertEquals(german, other.currentVoice)
    }

    @Test
    fun callbacksFromOtherThreadsChangeStateOnTheMainThread() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val reader = reader(engine, mutableListOf())
        reader.start("m1", "nod", "Nod", "Hello Ben.")
        Thread { engine.init(true) }.apply {
            start()
            join()
        }
        assertTrue(engine.spoken.isEmpty())
        idle()
        assertNotNull(reader.reading)
        val id = engine.spoken.single().utteranceId
        Thread { engine.done(id) }.apply {
            start()
            join()
        }
        assertNotNull(reader.reading)
        idle()
        assertNull(reader.reading)
    }

    @Test
    fun noEngineAtAllGivesTheNoticeAndShutsDown() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val notices = mutableListOf<Int>()
        val reader = reader(engine, notices)
        reader.start("m1", "nod", "Nod", "Hello Ben.")
        engine.init(false)
        idle()
        assertEquals(listOf(R.string.aloud_no_engine), notices)
        assertNull(reader.reading)
        assertFalse(reader.engineRunning)
        assertEquals(1, engine.shutdownCount)
    }

    @Test
    fun longTextGoesInPartsAndEndsOnce() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val notices = mutableListOf<Int>()
        val reader = reader(engine, notices)
        val text = (1..260).joinToString(" ") { "Sentence number $it is written here for Ben." }
        assertTrue(text.length > TextToSpeech.getMaxSpeechInputLength())
        open(reader, engine, text = text, messageId = "m-long")
        assertEquals("m-long", reader.reading?.messageId)
        val said = engine.spoken.toList()
        assertTrue(said.size > 1)
        assertTrue(said.all { it.text.length < TextToSpeech.getMaxSpeechInputLength() })
        assertTrue(said.all { "Sentence" !in it.utteranceId && "Ben" !in it.utteranceId })
        assertEquals(said.size, said.map { it.utteranceId }.distinct().size)
        assertEquals(TextToSpeech.QUEUE_FLUSH, said.first().queueMode)
        assertTrue(said.drop(1).all { it.queueMode == TextToSpeech.QUEUE_ADD })
        for (part in said.dropLast(1)) {
            engine.done(part.utteranceId)
            idle()
            assertNotNull(reader.reading)
        }
        val last = said.last().utteranceId
        engine.done(last)
        idle()
        assertNull(reader.reading)
        val abandoned = shadowAudio.lastAbandonedAudioFocusRequest
        assertNotNull(abandoned)
        engine.done(last)
        engine.done(last)
        idle()
        assertNull(reader.reading)
        assertSame(abandoned, shadowAudio.lastAbandonedAudioFocusRequest)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun anotherSpeedGoesOnFromTheSameWord() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        var wish = SpeechChoice(rate = 1f)
        val reader = reader(engine, mutableListOf(), choice = { wish })
        val text = (1..40).joinToString(" ") { "Sentence number $it is written here for Ben." }
        open(reader, engine, text = text)
        val first = engine.spoken.toList()
        assertTrue(first.size > 2)
        engine.done(first[0].utteranceId)
        engine.listener.onStart(first[1].utteranceId)
        val word = first[1].text.indexOf("number", 60)
        engine.listener.onRange(first[1].utteranceId, word)
        idle()
        engine.spoken.clear()
        wish = SpeechChoice(rate = 1.6f)
        reader.rateChanged()
        assertEquals(1.6f, engine.usedRate, 0f)
        assertEquals(first[1].text.substring(word), engine.spoken.first().text)
        assertEquals(TextToSpeech.QUEUE_FLUSH, engine.spoken.first().queueMode)
        assertEquals(first.drop(2).map { it.text }, engine.spoken.drop(1).map { it.text })
        // Android reports the parts it was told to drop.
        engine.error(first[1].utteranceId)
        engine.done(first.last().utteranceId)
        idle()
        assertNotNull(reader.reading)
        engine.done(engine.spoken.last().utteranceId)
        idle()
        assertNull(reader.reading)
        assertEquals("m1", reader.finished)
    }

    @Test
    fun aSecondMessageStopsTheFirstAndOldCallbacksAreIgnored() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val notices = mutableListOf<Int>()
        val reader = reader(engine, notices)
        open(reader, engine, text = "First answer.", messageId = "m1")
        val firstId = engine.spoken.single().utteranceId
        reader.start("m2", "nod", "Nod", "Second answer.")
        assertTrue(engine.stopCount >= 1)
        assertEquals("m2", reader.reading?.messageId)
        val secondId = engine.spoken.last().utteranceId
        engine.done(firstId)
        engine.error(firstId)
        idle()
        assertEquals("m2", reader.reading?.messageId)
        assertTrue(notices.isEmpty())
        engine.done(secondId)
        idle()
        assertNull(reader.reading)
    }

    @Test
    fun lostFocusStopsReadingAndGivesFocusBack() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val reader = reader(engine, mutableListOf())
        open(reader, engine)
        val request = shadowAudio.lastAudioFocusRequest
        assertNotNull(request)
        val focus = request.audioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, focus.focusGain)
        assertEquals(android.media.AudioAttributes.USAGE_ASSISTANT, focus.audioAttributes.usage)
        assertEquals(android.media.AudioAttributes.CONTENT_TYPE_SPEECH, focus.audioAttributes.contentType)
        request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        idle()
        assertNull(reader.reading)
        assertSame(focus, shadowAudio.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun theSoundOfANotificationDoesNotEndTheReading() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val reader = reader(engine, mutableListOf())
        open(reader, engine)
        shadowAudio.lastAudioFocusRequest.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        idle()
        assertNotNull(reader.reading)
        shadowAudio.lastAudioFocusRequest.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        idle()
        assertNull(reader.reading)
    }

    @Test
    fun aVoiceOfTheOwnersCountryComesBeforeTheOthers() {
        val engine = FakeEngine().apply {
            voices = setOf(voice("a", "en-AU"), voice("b", "en-US"), voice("c", "de-AT"), voice("d", "de-DE"))
        }
        val reader = reader(engine, mutableListOf())
        open(reader, engine)
        assertEquals("en-US", engine.currentVoice?.locale?.toLanguageTag())
        open(reader, engine, text = "Der Plan ist fertig.", messageId = "m2")
        assertEquals("de-DE", engine.currentVoice?.locale?.toLanguageTag())
    }

    @Test
    fun aTapThatWasTakenBackBeforeTheEngineStartedStaysSilent() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val controller = NodController(app)
        controller.sampleMode = true
        controller.speechEngines = { listener -> engine.also { it.listener = listener } }
        controller.appState = ModelParser.parseState(JSONObject("""{"threadId":"t1"}"""))
        val message = offered("m1", "Hello Ben.")
        show(controller, message)
        controller.readAloud(message, null)
        assertNotNull(controller.reading)
        controller.open(Route.Chats)
        assertNull(controller.reading)
        engine.init(true)
        idle()
        assertTrue(engine.spoken.isEmpty())
        controller.reader.shutdown()
    }

    @Test
    fun anOldMessageFoundBySearchIsReadToItsEnd() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val controller = controller(engine)
        val old = offered("old", "Hello Ben.")
        controller.pages = mapOf(
            DraftStore.chatKey(null) to ChatPage(listOf(offered("new", "Later.")), hasMore = true),
            "at:old" to ChatPage(listOf(old), hasMore = false),
        )
        controller.open(Route.Chat(null, messageId = "old"))
        controller.readAloud(old, null)
        idle()
        controller.stopReadingIfGone()
        assertEquals("old", controller.reading?.messageId)
        controller.pages = emptyMap()
        controller.stopReadingIfGone()
        assertNull(controller.reading)
        controller.reader.shutdown()
    }

    @Test
    fun unpluggingHeadphonesStopsReading() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val reader = reader(engine, mutableListOf())
        open(reader, engine)
        assertNotNull(reader.reading)
        val noisy = Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        assertTrue(shadowOf(app).hasReceiverForIntent(noisy))
        app.sendBroadcast(noisy)
        idle()
        assertNull(reader.reading)
        assertNotNull(shadowAudio.lastAbandonedAudioFocusRequest)
        assertFalse(shadowOf(app).hasReceiverForIntent(noisy))
    }

    @Test
    fun theEngineGoesAfterAMinuteWithoutUseAndNewUseCancelsIt() {
        val clock = longArrayOf(0L)
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val reader = reader(engine, mutableListOf(), clock)
        open(reader, engine)
        val id = engine.spoken.last().utteranceId
        engine.done(id)
        idle()
        assertTrue(reader.engineRunning)
        clock[0] = 59_999L
        reader.releaseIfIdle()
        assertTrue(reader.engineRunning)
        clock[0] = 60_000L
        reader.releaseIfIdle()
        assertFalse(reader.engineRunning)
        assertEquals(1, engine.shutdownCount)

        val again = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val clock2 = longArrayOf(1_000L)
        val second = reader(again, mutableListOf(), clock2)
        open(second, again)
        again.done(again.spoken.last().utteranceId)
        idle()
        clock2[0] = 30_000L
        second.start("m2", "nod", "Nod", "Another answer.")
        assertNotNull(second.reading)
        clock2[0] = 100_000L
        second.releaseIfIdle()
        assertTrue(second.engineRunning)
        again.done(again.spoken.last().utteranceId)
        idle()
        clock2[0] = 160_000L
        second.releaseIfIdle()
        assertFalse(second.engineRunning)
    }

    @Test
    fun theRealAndroidEnginePicksALocalVoiceAndNeverAsksForNetworkSynthesis() {
        val english = Locale.ENGLISH
        ShadowTextToSpeech.addLanguageAvailability(english)
        val local = voice("en-local", "en")
        val network = voice("en-network", "en", local = false)
        ShadowTextToSpeech.addVoice(local)
        ShadowTextToSpeech.addVoice(network)
        val reader = ReadAloud(
            context = app,
            onNotice = {},
            appLanguage = { SpokenLanguage.ENGLISH },
            now = { 0L },
        )
        reader.start("m1", "nod", "Nod", "Hello Ben.")
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        assertNotNull(tts)
        val shadow = Shadow.extract<ShadowTextToSpeech>(tts)
        // Robolectric's speech shadow does not call the listener by itself.
        shadow.onInitListener.onInit(TextToSpeech.SUCCESS)
        idle()
        assertEquals(local, shadow.currentVoice)
        assertTrue(shadow.spokenTextList.contains("Hello Ben."))
        val params = ShadowTextToSpeech.getLastParams()
        assertNotNull(params)
        assertFalse(params!!.containsKey(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS))
        assertNull(shadow.lastSynthesizeToFile)
        reader.shutdown()
        assertTrue(shadow.isShutdown)
    }

    private fun controller(engine: FakeEngine): NodController {
        val controller = NodController(app)
        controller.sampleMode = true
        controller.speechEngines = { listener ->
            engine.listener = listener
            listener.onInit(true)
            engine
        }
        controller.appState = ModelParser.parseState(JSONObject("""{"threadId":"t1"}"""))
        return controller
    }

    private fun offered(id: String, text: String, extra: String = ""): ChatMessage =
        ModelParser.parseMessage(JSONObject("""{"id":"$id","role":"assistant","text":"$text"$extra}"""))

    private fun show(controller: NodController, vararg messages: ChatMessage, botId: String? = null) {
        controller.pages = mapOf(DraftStore.chatKey(botId) to ChatPage(messages.toList(), hasMore = false))
        controller.open(Route.Chat(botId))
        idle()
    }

    @Test
    fun aHelperIsNamedAsTheSpeaker() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val controller = controller(engine)
        controller.appState = ModelParser.parseState(
            JSONObject("""{"threadId":"t1","bots":[{"id":"bot-ada","name":"Ada"}]}"""),
        )
        val message = offered("m1", "Hello Ben.")
        show(controller, message, botId = "bot-ada")
        controller.readAloud(message, "bot-ada")
        idle()
        assertEquals("Ada", controller.reading?.speaker)
        assertEquals("m1", controller.reading?.messageId)
        controller.reader.shutdown()
    }

    @Test
    fun startingARecordingStopsReading() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val controller = controller(engine)
        val message = offered("m1", "Hello Ben.")
        show(controller, message)
        controller.readAloud(message, null)
        idle()
        assertNotNull(controller.reading)
        controller.voice.startRecording(null)
        assertNull(controller.reading)
        controller.voice.cancelRecording()
        controller.reader.shutdown()
    }

    /** What the phone says must not end up in the voice message. */
    @Test
    fun readingAloudPausesARecording() {
        ShadowAudioRecord.setSource(
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int {
                    Thread.sleep(20)
                    return sizeInBytes
                }
            },
        )
        val controller = controller(FakeEngine().apply { voices = setOf(voice("en-local", "en")) })
        val message = offered("m1", "Hello Ben.")
        show(controller, message)
        controller.voice.startRecording(null)
        val recorder = controller.voice.recorder!!
        assertTrue(recorder.running)
        controller.readAloud(message, null)
        val end = System.currentTimeMillis() + 5_000
        while (recorder.running && System.currentTimeMillis() < end) Thread.sleep(10)
        assertFalse(recorder.running)
        assertSame("what was said is kept", recorder, controller.voice.recorder)
        controller.voice.cancelRecording()
        controller.reader.shutdown()
    }

    @Test
    fun leavingTheChatOrTheAppStopsReading() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val controller = controller(engine)
        val message = offered("m1", "Hello Ben.")
        show(controller, message)
        controller.readAloud(message, null)
        idle()
        assertNotNull(controller.reading)
        controller.open(Route.Chats)
        assertNull(controller.reading)

        show(controller, message)
        controller.readAloud(message, null)
        assertNotNull(controller.reading)
        controller.left()
        assertNull(controller.reading)
        controller.reader.shutdown()
    }

    @Test
    fun resettingOrDismissingTheMessageStopsReading() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val controller = controller(engine)
        val question = offered("q1", "Tea or coffee?", ""","answerChoicesPending":true""")
        show(controller, question)
        controller.readAloud(question, null)
        idle()
        assertNotNull(controller.reading)
        controller.resetConversation()
        assertNull(controller.reading)

        show(controller, question)
        controller.readAloud(question, null)
        assertNotNull(controller.reading)
        controller.dismiss(question)
        assertNull(controller.reading)
        controller.reader.shutdown()
    }

    @Test
    fun clearingTheControllerShutsTheEngineDown() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val controller = controller(engine)
        val message = offered("m1", "Hello Ben.")
        show(controller, message)
        controller.readAloud(message, null)
        idle()
        assertTrue(controller.reader.engineRunning)
        val clear = NodController::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }
        clear.invoke(controller)
        assertFalse(controller.reader.engineRunning)
        assertEquals(1, engine.shutdownCount)
    }

    private val numbered = (1..40).joinToString(" ") { "Sentence number $it is written here for Ben." }

    @Test
    fun aJumpGoesOnAtThatSentenceAndCanGoBack() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val reader = reader(engine, mutableListOf())
        open(reader, engine, text = numbered)
        engine.spoken.clear()
        reader.jumpNear(numbered.indexOf("number 30") + 4)
        assertTrue(engine.spoken.first().text.startsWith("Sentence number 30 "))
        assertEquals(TextToSpeech.QUEUE_FLUSH, engine.spoken.first().queueMode)
        assertEquals("nothing is lost or said twice", numbered.substring(numbered.indexOf("Sentence number 30 ")), engine.spoken.joinToString(" ") { it.text })
        assertEquals(numbered.indexOf("Sentence number 30 "), reader.spot)
        engine.spoken.clear()
        reader.jumpNear(0)
        assertEquals(numbered, engine.spoken.joinToString(" ") { it.text.trim() })
        engine.spoken.clear()
        reader.jumpNear(3)
        assertTrue("inside the word that is heard nothing happens", engine.spoken.isEmpty())
        // To the very end: the last words are heard, then it is over as usual.
        engine.spoken.clear()
        reader.jumpNear(numbered.length)
        assertEquals("Sentence number 40 is written here for Ben.", engine.spoken.single().text)
        engine.done(engine.spoken.single().utteranceId)
        idle()
        assertNull(reader.reading)
        assertEquals("m1", reader.finished)
    }

    @Test
    fun theTimeLeftFollowsTheVoice() {
        val engine = FakeEngine().apply { voices = setOf(voice("en-local", "en")) }
        val clock = longArrayOf(1_000L)
        var wish = SpeechChoice()
        val reader = reader(engine, mutableListOf(), clock, choice = { wish })
        open(reader, engine, text = numbered)
        val first = engine.spoken.first()
        engine.listener.onStart(first.utteranceId)
        idle()
        clock[0] += 5_000
        reader.tick()
        assertEquals("without a word from the engine time tells", 70, reader.spot)
        // This voice says 100 characters in five seconds, 20 a second.
        engine.listener.onRange(first.utteranceId, 100)
        idle()
        reader.tick()
        assertEquals(100, reader.spot)
        assertEquals((numbered.length - 100) * 50L, reader.millisLeft(reader.spot).toDouble(), 60.0)
        wish = SpeechChoice(rate = 2f)
        assertEquals((numbered.length - 100) * 25L, reader.millisLeft(reader.spot).toDouble(), 60.0)
    }

    private fun assertEquals(expected: Long, actual: Double, delta: Double) = org.junit.Assert.assertEquals(expected.toDouble(), actual, delta)
}
