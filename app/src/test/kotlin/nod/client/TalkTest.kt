package nod.client

import org.json.JSONObject
import nod.client.model.ModelParser
import android.Manifest
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import java.time.Duration
import java.util.Locale
import nod.client.data.AppSettings
import nod.client.data.DraftStore
import nod.client.logic.SpeechEnd
import nod.client.model.ChatMessage
import nod.client.net.HttpResponse
import nod.client.ui.ChatPage
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.SpeechEngine
import nod.client.ui.SpeechService
import nod.client.ui.TalkStep
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAudioRecord

/** Talking without touching the phone: when it sends, when it reads, and everything that ends it. */
@RunWith(RobolectricTestRunner::class)
class TalkTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() = shadowOf(RuntimeEnvironment.getApplication())
            .grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS, Manifest.permission.RECORD_AUDIO)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private class Engine : SpeechEngine {
        lateinit var listener: SpeechEngine.Listener
        val spoken = mutableListOf<Pair<String, String>>()
        override fun engines() = emptyList<SpeechService>()
        override fun voices() = setOf(Voice("en-local", Locale.UK, 300, 300, false, emptySet()), Voice("de-local", Locale.GERMANY, 300, 300, false, emptySet()))
        override fun defaultVoice(): Voice? = null
        override fun setVoice(voice: Voice) = TextToSpeech.SUCCESS
        override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
            spoken += text to utteranceId
            return TextToSpeech.SUCCESS
        }
        override fun stop() = Unit
        override fun shutdown() = Unit
    }

    private val nod = FakeNod()
    private val state = """{"threadId":"t1","configuration":{"llmReady":true},"turns":[],"bots":[],"messages":[]}"""
    private val engine = Engine()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val talk get() = controller.talk

    @Volatile
    private var loud = false

    @Before
    fun start() {
        ShadowAudioRecord.setSource(
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int {
                    Thread.sleep(5)
                    audioData.fill(if (loud) 40 else 0, offsetInBytes, offsetInBytes + sizeInBytes)
                    return sizeInBytes
                }
            },
        )
        nod.on("GET /api/state", state)
        nod.on("POST /api/messages/audio", "{}")
        compose.waitForSettings(controller)
        act {
            testApi = nod.api
            settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "")
            speechEngines = { listener ->
                engine.also {
                    it.listener = listener
                    listener.onInit(true)
                }
            }
            appState = ModelParser.parseState(JSONObject(state))
            open(Route.Chat(null))
            talk.start(null)
        }
    }

    @After
    fun stop() = act { talk.stop() }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    /** Lets the app's own clock run, a tenth of a second at a time. */
    private fun runFor(millis: Long, until: () -> Boolean = { false }) {
        repeat((millis / 100).toInt()) {
            if (until()) return
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        }
    }

    private fun say() {
        loud = true
        runFor(800)
        loud = false
    }

    private fun message(id: String, text: String, role: String = "assistant", question: Boolean = false) = ChatMessage(
        id, role, text, "2026-01-02T03:04:05Z", "turn", null, null,
        answerChoicesPending = question, interactionOpen = question,
    )

    /** What the owner said lies on its way to Nod; returns its id. */
    private fun sent(): String {
        runFor(6_000) { nod.requests.any { it.path == "/api/messages/audio" } }
        val request = nod.requests.last { it.path == "/api/messages/audio" }
        return Regex("clientMessageId\":\"([^\"]+)").find(request.bodyPrefix!!.toString(Charsets.UTF_8))!!.groupValues[1]
    }

    private fun answer(to: String, vararg answers: ChatMessage) = act {
        pages = mapOf(DraftStore.chatKey(null) to ChatPage(listOf(message(to, "", "user")) + answers, hasMore = false))
    }

    @Test
    fun aPauseSendsTheAnswerIsReadAndItListensAgain() {
        assertEquals(TalkStep.LISTENING, talk.step)
        say()
        assertEquals("a short breath does not send", TalkStep.LISTENING, talk.step)
        val id = sent()
        assertEquals(TalkStep.WAITING, talk.step)
        assertNull("the microphone is off while Nod thinks", controller.voice.recorder)
        answer(id, message("a1", "First answer."), message("a2", "Second answer."))
        runFor(3_000) { talk.step == TalkStep.READING }
        assertEquals("First answer.", engine.spoken.single().first)
        assertNull("the microphone is off while Nod speaks", controller.voice.recorder)
        engine.listener.onDone(engine.spoken.last().second)
        runFor(2_000) { engine.spoken.size == 2 }
        assertEquals("Second answer.", engine.spoken.last().first)
        engine.listener.onDone(engine.spoken.last().second)
        runFor(2_000) { talk.step == TalkStep.LISTENING }
        assertEquals(TalkStep.LISTENING, talk.step)
        assertTrue(controller.voice.recorder!!.running)
    }

    @Test
    fun silenceEndsItAndSendsNothing() {
        runFor(14_000) { talk.step == null }
        assertNull(talk.step)
        assertNull(controller.voice.recorder)
        assertEquals("Nothing was said, so hands-free ended.", controller.notice)
        assertTrue(nod.requests.none { it.method == "POST" })
    }

    @Test
    fun leavingTheChatOrTheAppThrowsAwayWhatWasNotSent() {
        say()
        act { open(Route.Chats) }
        runFor(3_000)
        assertNull(talk.step)
        assertNull(controller.voice.recorder)
        act {
            open(Route.Chat(null))
            talk.start(null)
        }
        say()
        act { left() }
        runFor(3_000)
        assertNull(talk.step)
        assertTrue(controller.outbox.isEmpty())
        assertTrue(nod.requests.none { it.method == "POST" })
    }

    @Test
    fun aQuestionIsReadAndThenBelongsOnTheScreen() {
        say()
        answer(sent(), message("q1", "Shall I book it?", question = true))
        runFor(3_000) { engine.spoken.isNotEmpty() }
        engine.listener.onDone(engine.spoken.single().second)
        runFor(1_000)
        assertNull(talk.step)
        assertNull("no microphone after a question", controller.voice.recorder)
        assertEquals("Nod needs your answer on the screen, so hands-free ended.", controller.notice)
    }

    @Test
    fun nothingSpokenAnswersACardThatWaits() {
        say()
        act { pages = mapOf(DraftStore.chatKey(null) to ChatPage(listOf(message("q1", "Shall I book it?", question = true)), hasMore = false)) }
        runFor(3_000)
        assertNull("it came while the owner was speaking", talk.step)
        act { talk.start(null) }
        runFor(500)
        assertNull("it was there before", talk.step)
        assertNull(controller.voice.recorder)
        assertEquals("Nod needs your answer on the screen, so hands-free ended.", controller.notice)
        assertTrue(controller.outbox.isEmpty())
        assertTrue(nod.requests.none { it.method == "POST" })
    }

    @Test
    fun aMicrophoneThatStopsSendsNoHalfSentence() {
        say()
        act { voice.pauseRecording() }
        runFor(1_000)
        assertNull(talk.step)
        assertNull(controller.voice.recorder)
        assertTrue(controller.outbox.isEmpty())
        assertTrue(nod.requests.none { it.method == "POST" })
    }

    @Test
    fun stoppingTheReadingEndsIt() {
        say()
        answer(sent(), message("a1", "First answer."))
        runFor(3_000) { engine.spoken.isNotEmpty() }
        act { stopReading() }
        runFor(1_000)
        assertNull(talk.step)
        assertNull(controller.voice.recorder)
    }

    @Test
    fun aMessageThatCannotBeSentEndsIt() {
        nod.on("POST /api/messages/audio") { HttpResponse(413, emptyMap(), """{"error":"no"}""") }
        say()
        sent()
        runFor(5_000) { talk.step == null }
        assertNull(talk.step)
        assertTrue(controller.outbox.single().failed)
    }

    @Test
    fun theNextConversationIsNotEndedByTheOneBefore() {
        act {
            talk.stop()
            talk.start(null)
        }
        runFor(500)
        assertEquals(TalkStep.LISTENING, talk.step)
    }

    @Test
    fun theRowSaysWhatHappensAndEndsIt() {
        // Without a token the first page would be on the screen.
        act { settings = settings!!.copy(token = "synthetic-test-token") }
        act {
            open(Route.Chat(null))
            talk.start(null)
        }
        compose.onNodeWithText("Speak now. A pause sends it.").assertIsDisplayed()
        compose.onNodeWithText("End").performClick()
        compose.waitForIdle()
        assertNull(talk.step)
        assertNull(controller.voice.recorder)
    }

    @Test
    fun speechIsWhatStandsAboveTheRoom() {
        fun run(quiet: Float, voice: Float): SpeechEnd.Verdict {
            val end = SpeechEnd()
            var at = 0L
            var last = SpeechEnd.Verdict.GO_ON
            for (loudness in List(10) { quiet } + List(10) { voice } + List(30) { quiet }) {
                last = end.heard(loudness, at)
                at += 100
                if (last != SpeechEnd.Verdict.GO_ON) break
            }
            return last
        }
        assertEquals(SpeechEnd.Verdict.FINISHED, run(0f, 0.3f))
        assertEquals("in a loud car", SpeechEnd.Verdict.FINISHED, run(0.1f, 0.5f))
        assertEquals("the fan is no voice", SpeechEnd.Verdict.GO_ON, run(0.1f, 0.12f))

        // Speaking before the room was ever heard.
        val eager = SpeechEnd()
        repeat(20) { assertEquals(SpeechEnd.Verdict.GO_ON, eager.heard(0.3f, it * 100L)) }
        assertEquals(SpeechEnd.Verdict.FINISHED, (20..50).map { eager.heard(0.01f, it * 100L) }.last())

        // The first zeros of a starting microphone do not make a car a voice.
        val car = SpeechEnd()
        repeat(3) { car.heard(0f, it * 100L) }
        assertEquals(SpeechEnd.Verdict.GO_ON, (3..100).map { car.heard(0.1f, it * 100L) }.last())

        val knock = SpeechEnd()
        assertEquals(SpeechEnd.Verdict.GO_ON, knock.heard(0.01f, 0))
        knock.heard(0.9f, 100)
        assertEquals(SpeechEnd.Verdict.GO_ON, knock.heard(0f, 5_000))
        assertEquals(SpeechEnd.Verdict.NOTHING_SAID, knock.heard(0f, 12_000))
        assertFalse(knock.heard(0f, 12_100) == SpeechEnd.Verdict.FINISHED)
    }
}
