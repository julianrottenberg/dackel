package nod.client

import nod.client.ui.Heard
import android.os.Looper
import java.io.IOException
import java.util.Base64
import nod.client.data.AppSettings
import nod.client.data.ReadingSpeed
import nod.client.data.SettingsCodec
import nod.client.logic.SpeechAccount
import nod.client.logic.SpeechApi
import nod.client.logic.SpeechException
import nod.client.logic.SpeechProblem
import nod.client.logic.SpeechProvider
import nod.client.logic.SpeechReply
import nod.client.logic.SpeechRequest
import nod.client.logic.SpeechVoice
import nod.client.logic.SpokenLanguage
import nod.client.logic.SpokenText
import nod.client.net.SpeechCall
import nod.client.net.SpeechClient
import nod.client.ui.OnlineSpeech
import nod.client.ui.ReadAloud
import nod.client.ui.SoundOut
import nod.client.ui.SpeechChoice
import nod.client.ui.SpeechEngine
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Reading aloud through a service on the internet: what goes out, to whom, and what happens when it fails. */
@RunWith(RobolectricTestRunner::class)
class OnlineSpeechTest {
    private val sound = byteArrayOf(0x49, 0x44, 0x33, 4)

    private fun reply(status: Int, text: String) = SpeechReply(status, text.toByteArray())

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun everyServiceGetsItsOwnQuestion() {
        val own = SpeechAccount(key = "k-1", model = "m", voice = "v_1", address = "https://speech.example.org/v1")
        val router = SpeechApi.speak(SpeechProvider.OPENROUTER, own.copy(format = "wav"), "Hallo.", SpokenLanguage.GERMAN)
        assertEquals("https://openrouter.ai/api/v1/audio/speech", router.url)
        assertEquals(mapOf("Authorization" to "Bearer k-1"), router.headers)
        val asked = JSONObject(checkNotNull(router.body))
        assertEquals(listOf("m", "Hallo.", "v_1", "wav"), listOf("model", "input", "voice", "response_format").map { asked.getString(it) })

        val eleven = SpeechApi.speak(SpeechProvider.ELEVENLABS, own, "Hallo.", SpokenLanguage.GERMAN)
        assertEquals("https://api.elevenlabs.io/v1/text-to-speech/v_1?output_format=mp3_44100_128", eleven.url)
        assertEquals(mapOf("xi-api-key" to "k-1"), eleven.headers)

        val max = JSONObject(checkNotNull(SpeechApi.speak(SpeechProvider.MINIMAX, own, "Hallo.", SpokenLanguage.GERMAN).body))
        assertEquals("German", max.getString("language_boost"))
        assertEquals("v_1", max.getJSONObject("voice_setting").getString("voice_id"))
        assertFalse(max.getBoolean("stream"))

        val mistral = JSONObject(checkNotNull(SpeechApi.speak(SpeechProvider.MISTRAL, own, "Hello.", SpokenLanguage.ENGLISH).body))
        assertEquals("en", mistral.getString("language"))
        assertEquals("v_1", mistral.getString("voice_id"))

        val home = SpeechApi.speak(SpeechProvider.OWN, own.copy(key = "", voice = ""), "Hallo.", SpokenLanguage.GERMAN)
        assertEquals("https://speech.example.org/v1/audio/speech", home.url)
        assertTrue(home.headers.isEmpty())
        assertFalse(JSONObject(checkNotNull(home.body)).has("voice"))
    }

    @Test
    fun anUnfinishedSetupAsksNobody() {
        for (provider in SpeechProvider.entries) {
            val error = assertThrows(SpeechException::class.java) { SpeechApi.speak(provider, SpeechAccount(), "Hallo.", SpokenLanguage.GERMAN) }
            assertEquals(SpeechProblem.SETUP, error.problem)
        }
        // A voice becomes a part of the address there.
        assertFalse(SpeechApi.isReady(SpeechProvider.ELEVENLABS, SpeechAccount(key = "k", model = "m", voice = "../user")))
    }

    @Test
    fun onlyAPlainHttpsAddressIsTaken() {
        assertEquals("https://speech.example.org/v1", SpeechApi.address(" https://Speech.example.org/v1/ "))
        assertEquals("https://speech.example.org:8443/v1", SpeechApi.address("https://speech.example.org:8443/v1/audio/speech"))
        for (bad in listOf("", "https://", "http://speech.example.org", "https://ben:pw@example.org", "https://example.org/v1?x=1", "https://example.org/#a", "https://example.org/../x", "https://example.org:0", "https://exa mple.org", "file:///etc")) {
            assertNull(bad, SpeechApi.address(bad))
        }
        assertEquals("abc", SpeechApi.key(" abc\n"))
        for (bad in listOf("", "a b", "a\r\nX: y", "schlüssel")) assertNull(bad, SpeechApi.key(bad))
    }

    @Test
    fun theSoundIsUnpackedAndErrorsHaveAReason() {
        assertArrayEquals(sound, SpeechApi.sound(SpeechProvider.OPENROUTER, SpeechReply(200, sound)))
        assertArrayEquals(sound, SpeechApi.sound(SpeechProvider.MINIMAX, reply(200, """{"data":{"audio":"49443304"},"base_resp":{"status_code":0}}""")))
        val packed = Base64.getEncoder().encodeToString(sound)
        assertArrayEquals(sound, SpeechApi.sound(SpeechProvider.MISTRAL, reply(200, """{"audio_data":"$packed"}""")))

        fun problem(provider: SpeechProvider, status: Int, text: String = "{}") =
            assertThrows(SpeechException::class.java) { SpeechApi.sound(provider, reply(status, text)) }.problem
        assertEquals(SpeechProblem.KEY, problem(SpeechProvider.OPENROUTER, 401))
        assertEquals(SpeechProblem.CREDIT, problem(SpeechProvider.OPENROUTER, 402))
        assertEquals(SpeechProblem.CREDIT, problem(SpeechProvider.ELEVENLABS, 401, """{"detail":{"status":"quota_exceeded"}}"""))
        assertEquals(SpeechProblem.BUSY, problem(SpeechProvider.MISTRAL, 429))
        assertEquals(SpeechProblem.BUSY, problem(SpeechProvider.OWN, 503))
        assertEquals(SpeechProblem.CHOICE, problem(SpeechProvider.OWN, 404))
        assertEquals("a redirect is no answer", SpeechProblem.SOUND, problem(SpeechProvider.OWN, 302))
        assertEquals(SpeechProblem.KEY, problem(SpeechProvider.MINIMAX, 200, """{"base_resp":{"status_code":1004}}"""))
        assertEquals(SpeechProblem.CREDIT, problem(SpeechProvider.MINIMAX, 200, """{"base_resp":{"status_code":1008}}"""))
        assertEquals(SpeechProblem.SOUND, problem(SpeechProvider.MINIMAX, 200, """{"data":{"audio":"4"},"base_resp":{"status_code":0}}"""))
        assertEquals(SpeechProblem.SOUND, problem(SpeechProvider.OPENROUTER, 200, """{"error":"no"}"""))
    }

    @Test
    fun theListsAreRead() {
        val models = SpeechApi.models(SpeechProvider.OPENROUTER, reply(200, OPENROUTER_LIST))
        assertEquals("a model that only sends bare samples is left out", listOf("example/one", "example/two"), models.map { it.id })
        assertTrue(models[0].freeVoice)
        assertEquals(200, models[1].maxText)
        assertEquals("wav", models[1].format)
        assertTrue(checkNotNull(SpeechApi.modelsRequest(SpeechProvider.OPENROUTER, SpeechAccount(key = "k"))).headers.isEmpty())

        val eleven = SpeechApi.voices(
            SpeechProvider.ELEVENLABS,
            reply(200, """{"voices":[{"voice_id":"abc1","name":"Ada","labels":{"language":"de","gender":"female"}},{"voice_id":"../x","name":"Bad"}]}"""),
        )
        assertEquals(listOf(SpeechVoice("abc1", "Ada", "de, female")), eleven)
        val max = SpeechApi.voices(
            SpeechProvider.MINIMAX,
            reply(200, """{"system_voice":[{"voice_id":"German_Ben","voice_name":"Ben"}],"voice_cloning":[],"base_resp":{"status_code":0}}"""),
        )
        assertEquals("German_Ben", max.single().id)
    }

    @Test
    fun voicesOfTheOwnersLanguageComeFirst() {
        val voices = listOf("aura-kim-en", "fr-FR-Ben", "de-DE-Ada:X", "German_Ben", "Denise").map { SpeechVoice(it, it) }
        assertEquals(
            listOf("de-DE-Ada:X", "German_Ben", "aura-kim-en", "fr-FR-Ben", "Denise"),
            SpeechApi.sorted(voices, SpokenLanguage.GERMAN).map { it.id },
        )
    }

    @Test
    fun theKeyIsStoredAndNeverPrinted() {
        val settings = AppSettings(
            aloudOnline = true,
            aloudProvider = SpeechProvider.MINIMAX,
            aloudAccounts = mapOf(SpeechProvider.MINIMAX to SpeechAccount("secret-key", "m", "v", format = "wav", maxText = 300)),
            aloudSpeed = ReadingSpeed.DOUBLE,
            unreadFirst = false,
        )
        assertEquals(settings, SettingsCodec.decode(SettingsCodec.encode(settings))?.copy(hostname = settings.hostname))
        assertFalse("secret-key" in settings.toString())
        assertFalse("secret-key" in settings.aloudAccount.toString())
        val request = SpeechApi.speak(SpeechProvider.MINIMAX, settings.aloudAccount, "Private words.", SpokenLanguage.ENGLISH)
        assertFalse("secret-key" in request.toString())
        assertFalse("Private" in request.toString())
        val old = checkNotNull(SettingsCodec.decode("""{"version":2,"aloudSpeed":"fast"}"""))
        assertEquals(ReadingSpeed.FAST, old.aloudSpeed)
        assertFalse(old.aloudOnline)
        assertTrue(old.unreadFirst)
    }

    @Test
    fun theClientFollowsNothingAndNamesNoPhone() {
        val web = FakeWeb { _, _, body -> if (body == "{}") 200 to sound else 302 to ByteArray(0) }
        val good = web.client.send(SpeechRequest("https://example.org/a", mapOf("Authorization" to "Bearer k"), "{}"), SpeechCall(), 100)
        assertArrayEquals(sound, good.body)
        val used = web.opened.single()
        assertFalse(used.instanceFollowRedirects)
        assertFalse(used.useCaches)
        assertEquals("speech-client", used.headers["User-Agent"])
        assertTrue(used.closed)
        assertEquals(302, web.client.send(SpeechRequest("https://example.org/a"), SpeechCall(), 100).status)

        fun problem(client: SpeechClient, url: String = "https://example.org/a", call: SpeechCall = SpeechCall(), limit: Int = 100) =
            assertThrows(SpeechException::class.java) { client.send(SpeechRequest(url, body = "{}"), call, limit) }.problem
        assertEquals(SpeechProblem.SOUND, problem(web.client, limit = 3))
        assertEquals(SpeechProblem.SETUP, problem(web.client, url = "http://example.org/a"))
        assertEquals(SpeechProblem.NETWORK, problem(web.client, call = SpeechCall().apply { cancel() }))
        assertEquals(SpeechProblem.NETWORK, problem(SpeechClient { throw IOException("no route") }))
    }

    private class FakeOut : SoundOut {
        val played = mutableListOf<ByteArray>()
        var speed = 0f
        var begin = 0f
        var heard: Heard? = null
        var stops = 0
        var end: () -> Unit = {}
        var fail: () -> Unit = {}

        override fun heard() = heard

        override fun play(sound: ByteArray, from: Float, rate: Float, onStart: () -> Unit, onEnd: () -> Unit, onFail: () -> Unit) {
            played += sound
            begin = from
            speed = rate
            end = onEnd
            fail = onFail
            onStart()
        }

        override fun setRate(rate: Float) {
            speed = rate
        }

        override fun stop() {
            stops++
        }
    }

    /** A reader over the online engine whose fetches run when the test says so. */
    private inner class Stage(answer: (String) -> Pair<Int, ByteArray> = { 200 to it.toByteArray() }) {
        val out = FakeOut()
        var engine: OnlineSpeech? = null
        val texts = mutableListOf<String>()
        val waiting = mutableListOf<() -> Unit>()
        val notices = mutableListOf<Int>()
        var account: SpeechAccount? = SpeechAccount(key = "k", model = "m", maxText = 300)
        var speed = 1f
        val web = FakeWeb { _, _, body ->
            val text = JSONObject(checkNotNull(body)).getString("input")
            texts += text
            answer(text)
        }
        val reader = ReadAloud(
            context = RuntimeEnvironment.getApplication(),
            onNotice = { notices += it },
            appLanguage = { SpokenLanguage.ENGLISH },
            engineFactory = { listener: SpeechEngine.Listener ->
                OnlineSpeech(listener, { account?.let { SpeechProvider.OPENROUTER to it } }, web.client, out) { waiting += it }.also { engine = it }
            },
            choice = { SpeechChoice(rate = speed) },
        )

        fun fetch() {
            val now = waiting.toList()
            waiting.clear()
            now.forEach { it() }
            idle()
        }
    }

    private val long = (1..30).joinToString(" ") { "Sentence number $it is written here for Ben." }

    @Test
    fun onlyTheNextPartIsFetchedAhead() {
        val stage = Stage()
        stage.reader.start("m1", "main", "Nod", long)
        idle()
        assertTrue(stage.reader.waiting)
        stage.fetch()
        assertFalse(stage.reader.waiting)
        assertEquals("each part costs money", 2, stage.texts.size)
        assertTrue("the first words come soon", stage.texts[0].length <= 250)
        assertEquals(1, stage.out.played.size)
        stage.out.end()
        idle()
        assertEquals(2, stage.out.played.size)
        assertEquals(1, stage.waiting.size)
        while (stage.reader.reading != null) {
            stage.fetch()
            stage.out.end()
            idle()
        }
        assertEquals("every word once", long, stage.texts.joinToString(" "))
        assertEquals("m1", stage.reader.finished)
        assertTrue(stage.notices.isEmpty())
    }

    @Test
    fun anotherSpeedCostsNothing() {
        val stage = Stage()
        stage.reader.start("m1", "main", "Nod", long)
        idle()
        stage.fetch()
        stage.speed = 1.6f
        stage.reader.rateChanged()
        idle()
        assertEquals(1.6f, stage.out.speed, 0f)
        assertEquals(1, stage.out.played.size)
        assertEquals(2, stage.texts.size)
        assertNotNull(stage.reader.reading)
    }

    @Test
    fun aStoppedReadingPlaysNothingThatComesLate() {
        val stage = Stage()
        stage.reader.start("m1", "main", "Nod", long)
        idle()
        val late = stage.waiting.toList()
        stage.waiting.clear()
        stage.reader.stop()
        idle()
        late.forEach { it() }
        idle()
        assertTrue(stage.out.played.isEmpty())
        assertTrue("nobody pays for what is not heard", stage.texts.isEmpty())
        assertNull(stage.reader.reading)
        assertFalse(stage.reader.waiting)
        assertTrue(stage.notices.isEmpty())
    }

    @Test
    fun aRefusalIsNamedAndEndsTheReading() {
        val stage = Stage { 401 to "{}".toByteArray() }
        stage.reader.start("m1", "main", "Nod", long)
        idle()
        stage.fetch()
        assertEquals(listOf(R.string.online_problem_key), stage.notices)
        assertNull(stage.reader.reading)
        assertNull(stage.reader.finished)

        val empty = Stage().apply { account = SpeechAccount() }
        empty.reader.start("m1", "main", "Nod", "Hello Ben.")
        idle()
        empty.fetch()
        assertEquals(listOf(R.string.online_problem_setup), empty.notices)
        assertTrue(empty.texts.isEmpty())
    }

    @Test
    fun afterAPartThatFailedNothingMoreIsAskedFor() {
        var count = 0
        val stage = Stage { if (++count == 2) 500 to ByteArray(0) else 200 to it.toByteArray() }
        stage.reader.start("m1", "main", "Nod", long)
        idle()
        stage.fetch()
        assertEquals("the first part is still heard", 1, stage.out.played.size)
        assertTrue(stage.notices.isEmpty())
        stage.out.end()
        idle()
        stage.fetch()
        assertEquals(2, stage.texts.size)
        assertEquals(listOf(R.string.online_problem_busy), stage.notices)
        assertNull(stage.reader.reading)
    }

    @Test
    fun aServiceThatSendsAByteNowAndThenIsLeft() {
        val slow = object : java.io.InputStream() {
            @Volatile var closed = false
            override fun read(): Int = 1
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                Thread.sleep(20)
                if (closed) throw java.io.IOException("closed")
                return 1
            }
        }
        val client = SpeechClient(longest = 200) { address ->
            object : java.net.HttpURLConnection(java.net.URL(address)) {
                override fun connect() = Unit
                override fun disconnect() {
                    slow.closed = true
                }

                override fun usingProxy() = false
                override fun getResponseCode() = 200
                override fun getInputStream() = slow
            }
        }
        val began = System.nanoTime()
        val error = runCatching { client.send(SpeechRequest("https://speech.example.org/a"), SpeechCall(), 1_000_000) }.exceptionOrNull()
        assertEquals(SpeechProblem.NETWORK, (error as SpeechException).problem)
        assertTrue(System.nanoTime() - began < 10_000_000_000)
    }

    @Test
    fun aListWithTheSameModelTwiceOrFarTooManyIsCut() {
        fun entry(id: String) = """{"model_id":"$id","name":"${"n".repeat(500)}","can_do_text_to_speech":true}"""
        val list = (List(3) { entry("same") } + (1..5_000).map { entry("m$it") }).joinToString(",", "[", "]")
        val models = SpeechApi.models(SpeechProvider.ELEVENLABS, SpeechReply(200, list.toByteArray()))
        assertEquals(models.size, models.distinctBy { it.id }.size)
        assertEquals(3_000, models.size)
        assertEquals(120, models.first().name.length)
    }

    @Test
    fun aSoundThatCannotBePlayedEndsTheReading() {
        val stage = Stage()
        stage.reader.start("m1", "main", "Nod", "Hello Ben.")
        idle()
        stage.fetch()
        stage.out.fail()
        idle()
        assertEquals(listOf(R.string.online_problem_sound), stage.notices)
        assertNull(stage.reader.reading)
    }

    @Test
    fun theFirstPartIsShortAndNothingIsLost() {
        val parts = SpokenText.partsShortFirst(long, 250, 1_000)
        assertTrue(parts.first().length < 250)
        assertTrue(parts.all { it.length < 1_000 })
        assertEquals(long, parts.joinToString(" "))
        assertEquals(listOf("Hi."), SpokenText.partsShortFirst("Hi.", 250, 1_000))
    }

    @Test
    fun goingBackCostsNothingAndGoingForwardSkipsWhatIsNotHeard() {
        val stage = Stage()
        stage.reader.start("m1", "main", "Nod", long)
        idle()
        stage.fetch()
        assertEquals(2, stage.texts.size)
        val second = stage.texts[1]
        stage.reader.jump(long.indexOf(second) + second.length / 2)
        idle()
        assertEquals("the next part was here already", second, stage.out.played.last().decodeToString())
        assertEquals(0.5f, stage.out.begin, 0.01f)
        stage.reader.tick()
        assertEquals("the timeline stays there too", long.indexOf(second) + second.length / 2, stage.reader.spot)
        stage.reader.jump(0)
        idle()
        assertEquals(stage.texts[0], stage.out.played.last().decodeToString())
        assertEquals(0f, stage.out.begin, 0f)
        stage.fetch()
        val paid = stage.texts.size
        stage.reader.jump(long.indexOf("Sentence number 27 "))
        idle()
        assertTrue(stage.reader.waiting)
        stage.fetch()
        assertTrue(stage.texts[paid].startsWith("Sentence number 27 "))
        assertEquals(stage.texts[paid], stage.out.played.last().decodeToString())
        assertTrue(stage.texts.size <= paid + 2)
        while (stage.reader.reading != null) {
            stage.out.end()
            idle()
            stage.fetch()
        }
        assertEquals("m1", stage.reader.finished)
        assertTrue(stage.notices.isEmpty())
        assertEquals("nothing is paid twice", stage.texts.size, stage.texts.distinct().size)
    }

    @Test
    fun aPartOnItsWayIsNotAskedForAgain() {
        val stage = Stage()
        stage.reader.start("m1", "main", "Nod", long)
        idle()
        stage.reader.jump(5)
        idle()
        assertEquals("two parts, asked for once", 2, stage.waiting.size)
        stage.fetch()
        assertEquals(1, stage.out.played.size)
        assertTrue(stage.out.begin > 0f)
    }

    @Test
    fun thePlayerSaysHowFarItIs() {
        val stage = Stage()
        stage.reader.start("m1", "main", "Nod", long)
        idle()
        stage.fetch()
        val first = stage.texts[0]
        stage.out.heard = Heard(0.5f, first.length / 10f)
        stage.reader.tick()
        assertEquals(first.length / 2, stage.reader.spot)
        assertEquals((long.length - stage.reader.spot) * 100.0, stage.reader.millisLeft(stage.reader.spot).toDouble(), 50.0)
    }

    @Test
    fun theSoundGoesWhenTheAnswerIsOver() {
        val stage = Stage()
        repeat(2) {
            stage.reader.start("m1", "main", "Nod", "Hello Ben.")
            idle()
            stage.fetch()
            stage.out.end()
            idle()
            assertNull(stage.reader.reading)
        }
        assertEquals(2, stage.texts.size)
        assertFalse(checkNotNull(stage.engine).holds("Hello Ben."))
    }

    @Test
    fun noMoreSoundIsKeptThanAllowed() {
        val large = ByteArray(OnlineSpeech.MOST_BYTES - 10)
        val stage = Stage { 200 to large }
        stage.reader.start("m1", "main", "Nod", long)
        idle()
        stage.fetch()
        stage.reader.jump(long.indexOf("Sentence number 20 "))
        idle()
        stage.reader.jump(0)
        idle()
        stage.fetch()
        val engine = checkNotNull(stage.engine)
        assertEquals("what is heard next stays", 2, stage.texts.distinct().count(engine::holds))
        assertTrue(engine.holds(stage.texts[0]) && engine.holds(stage.texts[1]))
    }

    @Test
    fun aServiceThatNeverAnswersIsAskedOnce() {
        var asked = 0
        val client = SpeechClient(longest = 100) { address ->
            object : java.net.HttpURLConnection(java.net.URL(address)) {
                @Volatile var closed = false
                override fun connect() = Unit
                override fun disconnect() {
                    closed = true
                }

                override fun usingProxy() = false
                override fun getOutputStream() = java.io.ByteArrayOutputStream().also { asked++ }
                override fun getResponseCode(): Int {
                    while (!closed) Thread.sleep(5)
                    throw java.io.IOException("closed")
                }
            }
        }
        val notices = mutableListOf<Int>()
        val work = mutableListOf<() -> Unit>()
        val reader = ReadAloud(
            context = RuntimeEnvironment.getApplication(),
            onNotice = { notices += it },
            appLanguage = { SpokenLanguage.ENGLISH },
            engineFactory = { OnlineSpeech(it, { SpeechProvider.OPENROUTER to SpeechAccount(key = "k", model = "m") }, client, FakeOut()) { job -> work += job } },
        )
        reader.start("m1", "main", "Nod", "Hello Ben.")
        repeat(4) {
            idle()
            val now = work.toList()
            work.clear()
            now.forEach { it() }
        }
        idle()
        assertEquals(1, asked)
        assertEquals(listOf(R.string.online_problem_network), notices)
        assertNull(reader.reading)
    }

    @Test
    fun twoEqualPartsArePaidForOnce() {
        val stage = Stage()
        val line = "a".repeat(249)
        stage.reader.start("m1", "main", "Nod", "$line $line")
        idle()
        stage.fetch()
        assertEquals(1, stage.texts.size)
        stage.out.end()
        idle()
        assertEquals(2, stage.out.played.size)
        stage.out.end()
        idle()
        assertEquals("m1", stage.reader.finished)
    }
}
