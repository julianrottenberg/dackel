package nod.client.ui

import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import kotlin.concurrent.thread
import nod.client.R
import nod.client.logic.SpeechAccount
import nod.client.logic.SpeechApi
import nod.client.logic.SpeechException
import nod.client.logic.SpeechProblem
import nod.client.logic.SpeechProvider
import nod.client.logic.SpokenLanguage
import nod.client.net.SpeechCall
import nod.client.net.SpeechClient

/** Plays one piece of sound at a time. Behind a small door, so tests need no player. */
internal interface SoundOut {
    /** [from] is the share of the sound that is left out, 0 for all of it. */
    fun play(sound: ByteArray, from: Float, rate: Float, onStart: () -> Unit, onEnd: () -> Unit, onFail: () -> Unit)
    fun heard(): Heard? = null
    fun setRate(rate: Float)
    fun stop()
}

/** Sound that lives in memory only, for the player. */
private class HeldSound(private val sound: ByteArray) : MediaDataSource() {
    override fun getSize(): Long = sound.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= sound.size) return -1
        val count = minOf(size.toLong(), sound.size - position).toInt()
        sound.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }

    override fun close() = Unit
}

internal class PlayerOut : SoundOut {
    private var player: MediaPlayer? = null
    private var playing = false
    private var rate = 1f

    override fun heard(): Heard? {
        val current = player?.takeIf { playing } ?: return null
        return runCatching {
            val length = current.duration
            if (length <= 0) null else Heard(current.currentPosition.toFloat() / length, length / 1000f)
        }.getOrNull()
    }

    override fun play(sound: ByteArray, from: Float, rate: Float, onStart: () -> Unit, onEnd: () -> Unit, onFail: () -> Unit) {
        stop()
        this.rate = rate
        val next = MediaPlayer()
        player = next
        try {
            next.setAudioAttributes(speechAttributes())
            next.setDataSource(HeldSound(sound))
            next.setOnPreparedListener {
                if (player !== next) return@setOnPreparedListener
                if (from > 0f) next.seekTo((from * next.duration).toLong(), MediaPlayer.SEEK_CLOSEST) else begin(next, onStart)
            }
            // Only then, or the beginning would be heard for a moment.
            next.setOnSeekCompleteListener { if (player === next && !playing) begin(next, onStart) }
            next.setOnCompletionListener {
                if (player !== next) return@setOnCompletionListener
                stop()
                onEnd()
            }
            next.setOnErrorListener { _, _, _ ->
                if (player === next) {
                    stop()
                    onFail()
                }
                true
            }
            next.prepareAsync()
        } catch (_: Exception) {
            stop()
            onFail()
        }
    }

    private fun begin(next: MediaPlayer, onStart: () -> Unit) {
        next.start()
        playing = true
        apply(next)
        onStart()
    }

    override fun setRate(rate: Float) {
        this.rate = rate
        // Setting a speed starts a player that has not begun yet.
        if (playing) player?.let(::apply)
    }

    private fun apply(player: MediaPlayer) {
        runCatching { player.playbackParams = PlaybackParams().setSpeed(rate).setPitch(1f) }
    }

    override fun stop() {
        val old = player
        player = null
        playing = false
        old?.release()
    }
}

/**
 * Reads through the speech service the owner set up. Each part is a question of its own: while one is
 * heard the next is fetched, never more, because every part costs the owner money. The sound stays in memory
 * until the reading ends, so going back in the text costs nothing.
 */
internal class OnlineSpeech(
    private val listener: SpeechEngine.Listener,
    private val account: () -> Pair<SpeechProvider, SpeechAccount>?,
    private val client: SpeechClient = SpeechClient(),
    private val out: SoundOut = PlayerOut(),
    private val background: (() -> Unit) -> Unit = { work -> thread(name = "speech", block = work) },
) : SpeechEngine {
    private class Part(val id: String, val text: String, val language: SpokenLanguage)

    private val main = Handler(Looper.getMainLooper())
    private val parts = ArrayDeque<Part>()
    private var playing: Part? = null

    /** By the text they belong to: what is here, what is on its way, and what did not come. */
    private val sounds = LinkedHashMap<String, ByteArray>()
    private val calls = LinkedHashMap<String, SpeechCall>()
    /** Counts the readings, so nothing of an earlier one is kept. */
    private var reading = 0
    private val problems = HashMap<String, SpeechProblem>()

    /** Where the next part handed over begins, and where the first one waiting does. */
    private var nextLetter = 0
    private var firstLetter = 0
    private var language = SpokenLanguage.ENGLISH
    private var rate = 1f

    init {
        main.post { listener.onInit(true) }
    }

    override val online: Boolean get() = true
    override val maxText: Int get() = account()?.second?.maxText ?: SpeechApi.LONGEST_PART

    override fun setLanguage(language: SpokenLanguage) {
        this.language = language
    }

    override fun setRate(rate: Float) {
        this.rate = rate
        out.setRate(rate)
    }

    override fun voices(): Set<Voice> = emptySet()
    override fun defaultVoice(): Voice? = null
    override fun setVoice(voice: Voice): Int = TextToSpeech.ERROR

    override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
        if (queueMode == TextToSpeech.QUEUE_FLUSH) {
            clear()
            firstLetter = nextLetter
            nextLetter = 0
        }
        parts += Part(utteranceId, text, language)
        goOn()
        return TextToSpeech.SUCCESS
    }

    override fun holds(text: String): Boolean = text in sounds || text in calls

    override fun begin(letter: Int) {
        nextLetter = letter
    }

    override fun heard(): Heard? = if (playing == null) null else out.heard()

    /** Another place in the same answer. What was fetched and paid for stays. */
    private fun clear() {
        parts.clear()
        playing = null
        problems.clear()
        out.stop()
    }

    override fun stop() {
        clear()
        reading++
        nextLetter = 0
        sounds.clear()
        val gone = calls.values.toList()
        calls.clear()
        cancel(gone)
    }

    private fun cancel(gone: List<SpeechCall>) {
        // Closing a connection writes to it, which Android forbids on the main thread.
        gone.forEach { it.giveUp() }
        if (gone.isNotEmpty()) background { gone.forEach { it.cancel() } }
    }

    override fun shutdown() = stop()

    /** Plays the first part when it is there, and fetches it and the one after it. */
    private fun goOn() {
        val first = parts.firstOrNull() ?: return
        // After a part that failed nothing is read any more, so nothing more is asked for either.
        if (parts.take(2).none { it.text in problems }) parts.take(2).forEach { if (!holds(it.text)) fetch(it) }
        if (playing != null) return
        problems[first.text]?.let { problem ->
            stop()
            listener.onError(first.id, notice(problem))
            return
        }
        val sound = sounds[first.text] ?: return
        val from = firstLetter.toFloat() / first.text.length.coerceAtLeast(1)
        firstLetter = 0
        playing = first
        out.play(
            sound = sound,
            from = from,
            rate = rate,
            onStart = { if (playing === first) listener.onStart(first.id) },
            onEnd = {
                if (playing === first) {
                    playing = null
                    parts.remove(first)
                    // The end of the answer: nothing of it stays.
                    if (parts.isEmpty()) stop()
                    listener.onDone(first.id)
                    goOn()
                }
            },
            onFail = {
                if (playing === first) {
                    stop()
                    listener.onError(first.id, notice(SpeechProblem.SOUND))
                }
            },
        )
    }

    private fun fetch(part: Part) {
        // Somebody who jumps around a lot does not wait for all of it.
        val wanted = parts.take(2).map { it.text }
        calls.keys.firstOrNull { calls.size >= MOST_CALLS && it !in wanted }?.let { old -> cancel(listOfNotNull(calls.remove(old))) }
        val call = SpeechCall()
        calls[part.text] = call
        val setUp = account()
        val current = reading
        background {
            val outcome = try {
                val (provider, own) = setUp ?: throw SpeechException(SpeechProblem.SETUP)
                Result.success(SpeechApi.sound(provider, client.send(SpeechApi.speak(provider, own, part.text, part.language), call, MOST_BYTES)))
            } catch (error: SpeechException) {
                Result.failure(error)
            } catch (_: Exception) {
                Result.failure(SpeechException(SpeechProblem.SOUND))
            } catch (_: OutOfMemoryError) {
                Result.failure(SpeechException(SpeechProblem.SOUND))
            }
            main.post {
                if (reading != current) return@post
                // One that was given up for others may still have come through, and its sound is paid for.
                val awaited = calls[part.text] === call
                if (awaited) calls.remove(part.text)
                outcome.getOrNull()?.let { keep(part.text, it) }
                (outcome.exceptionOrNull() as? SpeechException)?.let { if (awaited) problems[part.text] = it.problem }
                goOn()
            }
        }
    }

    private fun keep(text: String, sound: ByteArray) {
        sounds[text] = sound
        val wanted = parts.take(2).map { it.text }
        while (sounds.values.sumOf { it.size } > MOST_KEPT) sounds.remove(sounds.keys.firstOrNull { it !in wanted } ?: return)
    }

    internal companion object {
        private const val MOST_CALLS = 6

        /** About twenty minutes. The oldest goes first. Two sounds of the largest size fit. */
        private const val MOST_KEPT = 24 * 1024 * 1024

        /** A thousand characters are about a minute and a half, as hex text of an MP3 about 3 MB. */
        const val MOST_BYTES = 12 * 1024 * 1024

        fun notice(problem: SpeechProblem): Int = when (problem) {
            SpeechProblem.SETUP -> R.string.online_problem_setup
            SpeechProblem.KEY -> R.string.online_problem_key
            SpeechProblem.CREDIT -> R.string.online_problem_credit
            SpeechProblem.BUSY -> R.string.online_problem_busy
            SpeechProblem.CHOICE -> R.string.online_problem_choice
            SpeechProblem.NETWORK -> R.string.online_problem_network
            SpeechProblem.SOUND -> R.string.online_problem_sound
        }
    }
}
