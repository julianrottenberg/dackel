package nod.client

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import nod.client.net.SpeechClient

/** Answers a speech client without a network: address, headers without the usual ones and body in, status and bytes out. */
internal class FakeWeb(private val answer: (String, Map<String, String>, String?) -> Pair<Int, ByteArray>) {
    val opened = mutableListOf<Connection>()
    val client = SpeechClient { address -> Connection(address).also { opened += it } }

    inner class Connection(private val address: String) : HttpURLConnection(URL(address)) {
        val headers = LinkedHashMap<String, String>()
        private val sent = ByteArrayOutputStream()
        private val reply by lazy {
            answer(address, headers - setOf("User-Agent", "Content-Type"), sent.toString("UTF-8").takeIf { doOutput })
        }
        var closed = false

        override fun setRequestProperty(name: String, value: String) {
            headers[name] = value
        }

        override fun connect() = Unit
        override fun disconnect() {
            closed = true
        }

        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream = sent
        override fun getResponseCode(): Int = reply.first
        override fun getInputStream(): InputStream = ByteArrayInputStream(reply.second)
        override fun getErrorStream(): InputStream = ByteArrayInputStream(reply.second)
    }
}

internal const val OPENROUTER_LIST = """{"data":[
 {"id":"example/one","name":"Example: One","input_modalities":[{"type":"text"}],
  "output_modalities":[{"type":"speech","supported_parameters":{"voice":{"type":"unknown"},"response_format":{"type":"enum","values":["mp3","pcm"]}}}]},
 {"id":"example/two","name":"Example: Two","input_modalities":[{"type":"text","max_characters":200}],
  "output_modalities":[{"type":"speech","supported_parameters":{"voice":{"type":"enum","values":["de-DE-Ada:Two","fr-FR-Ben:Two","en-US-Kim:Two"]},
   "response_format":{"type":"enum","values":["pcm","wav"]}}}]},
 {"id":"example/bare","name":"Example: Bare","output_modalities":[{"type":"speech","supported_parameters":{"voice":{"type":"enum","values":["a"]},
   "response_format":{"type":"enum","values":["pcm"]}}}]}]}"""
