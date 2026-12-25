package nod.client.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Timer
import java.util.TimerTask
import nod.client.logic.SpeechException
import nod.client.logic.SpeechProblem
import nod.client.logic.SpeechReply
import nod.client.logic.SpeechRequest

/** One question to a speech service. [cancel] ends it from any thread but the main one. */
class SpeechCall {
    @Volatile
    var cancelled = false
        private set

    @Volatile
    internal var connection: HttpURLConnection? = null

    /** Marks it as over at once, on any thread. The connection still has to be closed with [cancel]. */
    fun giveUp() {
        cancelled = true
    }

    fun cancel() {
        cancelled = true
        runCatching { connection?.disconnect() }
    }
}

/**
 * The only client that leaves the tailnet (NET-15's note on 0.16.0). It asks the speech service the owner
 * set up, over the phone's normal network: https with the system's certificates, no redirect, no cookie,
 * no cache, and no word about the phone.
 */
class SpeechClient(
    private val longest: Long = LONGEST_MS,
    private val open: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection },
) {
    fun send(request: SpeechRequest, call: SpeechCall, limit: Int): SpeechReply {
        if (!request.url.startsWith("https://")) throw SpeechException(SpeechProblem.SETUP)
        // The read timeout starts anew with every byte, so a service that sends one now and then needs an end of its own.
        val end = object : TimerTask() {
            override fun run() = call.cancel()
        }
        clock.schedule(end, longest)
        try {
            val connection = open(request.url)
            call.connection = connection
            if (call.cancelled) throw IOException("cancelled")
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = CONNECT_MS
                connection.readTimeout = READ_MS
                // Otherwise Android names the phone's model and version.
                connection.setRequestProperty("User-Agent", "speech-client")
                for ((name, value) in request.headers) connection.setRequestProperty(name, value)
                val body = request.body?.toByteArray(Charsets.UTF_8)
                if (body != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    // A text that was sent is paid for, so the platform must not send it again by itself.
                    connection.setFixedLengthStreamingMode(body.size)
                    if (call.cancelled) throw IOException("cancelled")
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val most = if (status in 200..299) limit else ERROR_BYTES
                return SpeechReply(status, stream?.use { read(it, most, cut = status !in 200..299, call) } ?: ByteArray(0))
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            throw SpeechException(SpeechProblem.NETWORK)
        } catch (_: SecurityException) {
            throw SpeechException(SpeechProblem.NETWORK)
        } catch (_: OutOfMemoryError) {
            throw SpeechException(SpeechProblem.SOUND)
        } finally {
            end.cancel()
        }
    }

    private fun read(input: InputStream, most: Int, cut: Boolean, call: SpeechCall): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (call.cancelled) throw IOException("cancelled")
            if (count == -1) break
            if (out.size() + count > most) {
                if (cut) break
                throw SpeechException(SpeechProblem.SOUND)
            }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private companion object {
        const val CONNECT_MS = 10_000
        const val READ_MS = 60_000
        const val LONGEST_MS = 120_000L
        const val ERROR_BYTES = 64 * 1024
        val clock by lazy { Timer("speech-limit", true) }
    }
}
