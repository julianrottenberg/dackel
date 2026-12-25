package nod.client.ui

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import nod.client.net.SpeechClient
import org.json.JSONObject

/**
 * Stands in for an own speech server at https://speech.example.org: a real sound for the player without
 * a network. One low beep a second, a second for every 15 characters. The key "wrong" is refused, and every other address is asked for real.
 */
internal object SampleSpeech {
    private const val RATE = 16_000

    val client = SpeechClient { address ->
        if (address.startsWith("https://speech.example.org/")) Connection(address) else URL(address).openConnection() as HttpURLConnection
    }

    private class Connection(address: String) : HttpURLConnection(URL(address)) {
        private val sent = ByteArrayOutputStream()
        private var refused = false

        override fun setRequestProperty(key: String, value: String) {
            if (key == "Authorization" && value == "Bearer wrong") refused = true
        }

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream() = sent
        override fun getResponseCode() = if (refused) 401 else 200
        override fun getErrorStream() = ByteArrayInputStream("{}".toByteArray())
        override fun getInputStream(): ByteArrayInputStream {
            Thread.sleep(700)
            return ByteArrayInputStream(beeps(JSONObject(sent.toString("UTF-8")).getString("input").length / 15 + 1))
        }
    }

    /** A WAV file with one beep a second. */
    private fun beeps(seconds: Int): ByteArray {
        val size = seconds * RATE * 2
        val out = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
        repeat(seconds * RATE) { at ->
            val loud = if (at % RATE < RATE / 4) 8_000 else 0
            out.putShort((loud * sin(2 * PI * 440 * at / RATE)).toInt().toShort())
        }
        return out.array()
    }
}
