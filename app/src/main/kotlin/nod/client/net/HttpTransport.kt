package nod.client.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket

/** A request body that is read while it is sent, so it never has to fit into memory. */
interface BodySource {
    val length: Long
    fun open(): InputStream
}

data class FileBody(val file: File) : BodySource {
    override val length: Long get() = file.length()
    override fun open(): InputStream = FileInputStream(file)
}

data class HttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: ByteArray? = null,
    val bodyPrefix: ByteArray? = null,
    val bodySource: BodySource? = null,
    val bodySuffix: ByteArray? = null,
) {
    val bodyLength: Long
        get() = when {
            body != null -> body.size.toLong()
            bodySource != null -> (bodyPrefix?.size ?: 0).toLong() + bodySource.length + (bodySuffix?.size ?: 0)
            else -> 0L
        }

    override fun toString(): String =
        "HttpRequest(method=$method, path=$path, headers=<redacted>, body=${bodyLength} bytes)"
}

data class HttpResponse(
    val status: Int,
    val headers: Map<String, String>,
    val body: String,
)

data class StreamResult(val status: Int, val errorBody: String)

data class DownloadResult(val status: Int, val errorBody: String)

interface HttpTransport {
    fun execute(request: HttpRequest): HttpResponse
    fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult
    fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult
}

/** [refused] when the phone's own proxy would not open a tunnel to this address. */
class TransportException(message: String, val refused: Boolean = false) : Exception(message)

/** Cuts a byte stream into lines. A character that arrives in two parts stays whole. */
internal class LineSplitter(private val onLine: (String) -> Unit) {
    private val line = ByteArrayOutputStream()

    fun feed(buffer: ByteArray, count: Int) {
        var start = 0
        for (index in 0 until count) {
            if (buffer[index] != '\n'.code.toByte()) continue
            line.write(buffer, start, index - start)
            start = index + 1
            val text = line.toString(Charsets.UTF_8.name()).removeSuffix("\r")
            line.reset()
            onLine(text)
        }
        line.write(buffer, start, count - start)
        if (line.size() > MAX_LINE_BYTES) throw TransportException("Response too large")
    }

    private companion object {
        const val MAX_LINE_BYTES = 8 * 1024 * 1024
    }
}

/**
 * Speaks HTTP/1.1 over TLS 1.3 to one tailnet host through the loopback CONNECT proxy
 * from :bridge (tsbridge, NET-9/NET-10/Loopback proxy). No custom TrustManager or
 * HostnameVerifier: default SSLContext and HTTPS endpoint identification only.
 */
class TlsProxyTransport internal constructor(
    private val host: String,
    private val proxyPort: Int,
    proxyCredential: String,
    private val readTimeoutMs: Int,
    private val writeTimeoutMs: Long,
    private val tunnels: Tunnels,
    private val secure: (Socket, String) -> Socket,
) : HttpTransport {
    constructor(host: String, proxyPort: Int, proxyCredential: String, readTimeoutMs: Int = 45_000) :
        this(host, proxyPort, proxyCredential, readTimeoutMs, WRITE_TIMEOUT_MS, Tunnels.shared, ::tls)

    private val key = "$host $proxyPort $proxyCredential"
    private val proxyAuthorization: String =
        "Basic " + Base64.getEncoder().encodeToString("nod:$proxyCredential".toByteArray(Charsets.UTF_8))

    /** A question may use a tunnel that is still open, and ask again when that one had just been closed. */
    override fun execute(request: HttpRequest): HttpResponse = tunnels.withRoom {
        val again = request.method == "GET" || request.path.endsWith(FRAME_ACK)
        val waiting = if (again) tunnels.take(key) else null
        if (waiting != null) exchange(waiting, request)?.let { return@withRoom it }
        exchange(connectTunnel(), request) ?: throw TransportException("Empty response")
    }

    /** Null when the other side had closed a kept tunnel before it answered. */
    private fun exchange(tunnel: Tunnel, request: HttpRequest): HttpResponse? {
        var whole = false
        val call = NetCall.current.get()
        try {
            call?.add(tunnel.socket)
            tunnel.socket.soTimeout = readTimeoutMs
            val statusLine = try {
                writeRequest(tunnel.socket, request, keepOpen = true)
                readLine(tunnel.input)
            } catch (error: SocketTimeoutException) {
                throw error
            } catch (error: IOException) {
                if (tunnel.used) return null
                throw error
            } ?: if (tunnel.used) return null else throw TransportException("Empty response")
            val status = parseStatus(statusLine)
            val headers = readHeaders(tunnel.input)
            val bare = request.method == "HEAD" || status == 204 || status == 304
            val body = if (bare) "" else unpacked(readBytes(tunnel.input, headers), headers).toString(Charsets.UTF_8)
            val framed = bare || "content-length" in headers || headers["transfer-encoding"].orEmpty().contains("chunked", true)
            whole = framed && statusLine.startsWith("HTTP/1.1") && !headers["connection"].orEmpty().contains("close", true)
            return HttpResponse(status, headers, body)
        } finally {
            call?.remove(tunnel.socket)
            if (whole) tunnels.keep(tunnel) else runCatching { tunnel.socket.close() }
        }
    }

    /** A tunnel for one long answer. It is closed afterwards. */
    private fun <T> once(request: HttpRequest, read: (BufferedInputStream) -> T): T = tunnels.withRoom {
        val tunnel = connectTunnel()
        val call = NetCall.current.get()
        try {
            call?.add(tunnel.socket)
            writeRequest(tunnel.socket, request, keepOpen = false)
            read(tunnel.input)
        } finally {
            call?.remove(tunnel.socket)
            runCatching { tunnel.socket.close() }
        }
    }

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult = once(request) { input ->
        val statusLine = readLine(input) ?: throw TransportException("Empty response")
        val status = parseStatus(statusLine)
        val headers = readHeaders(input)
        if (status !in 200..299) {
            return@once DownloadResult(status, readBody(input, headers, 64 * 1024))
        }
        onHeaders(status, headers)
        val transfer = headers["transfer-encoding"]
        if (transfer != null && transfer.contains("chunked", ignoreCase = true)) {
            readChunkedStream(input, onBytes)
        } else {
            val length = headers["content-length"]?.toLongOrNull()
            val buffer = ByteArray(64 * 1024)
            if (length != null) {
                if (length < 0) throw TransportException("Bad response")
                var remaining = length
                while (remaining > 0) {
                    val want = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = input.read(buffer, 0, want)
                    if (read == -1) throw TransportException("Response ended early")
                    onBytes(buffer, read)
                    remaining -= read
                }
            } else {
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    onBytes(buffer, read)
                }
            }
        }
        DownloadResult(status, "")
    }

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult = once(request) { input ->
        val statusLine = readLine(input) ?: throw TransportException("Empty response")
        val status = parseStatus(statusLine)
        val headers = readHeaders(input)
        if (status !in 200..299) {
            return@once StreamResult(status, readBody(input, headers))
        }
        val lines = LineSplitter(onLine)
        if (headers["transfer-encoding"].orEmpty().contains("chunked", ignoreCase = true)) {
            readChunkedStream(input, lines::feed)
        } else {
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                lines.feed(buffer, read)
            }
        }
        StreamResult(status, "")
    }

    private fun connectTunnel(): Tunnel {
        if (proxyPort <= 0) throw TransportException("Tailscale is not connected")
        val raw = Socket()
        val call = NetCall.current.get()
        try {
            call?.add(raw)
            raw.connect(InetSocketAddress("127.0.0.1", proxyPort), 10_000)
            raw.soTimeout = readTimeoutMs
            val connect = "CONNECT $host:443 HTTP/1.1\r\n" +
                "Host: $host:443\r\n" +
                "Proxy-Authorization: $proxyAuthorization\r\n" +
                "Proxy-Connection: Keep-Alive\r\n\r\n"
            raw.getOutputStream().write(connect.toByteArray(Charsets.US_ASCII))
            raw.getOutputStream().flush()
            val input = BufferedInputStream(raw.inputStream)
            val statusLine = readLine(input) ?: throw TransportException("Proxy closed the connection")
            val status = parseStatus(statusLine)
            readHeaders(input)
            if (status != 200) throw TransportException("Tailscale proxy refused the connection", refused = status == 403)
            val safe = secure(raw, host)
            safe.soTimeout = readTimeoutMs
            return Tunnel(safe, BufferedInputStream(safe.inputStream), key)
        } catch (error: Exception) {
            runCatching { raw.close() }
            if (error is TransportException) throw error
            throw TransportException("Can't reach your Nod server over Tailscale")
        } finally {
            call?.remove(raw)
        }
    }

    private fun writeRequest(socket: Socket, request: HttpRequest, keepOpen: Boolean): Unit = WriteWatch(socket, writeTimeoutMs).use { watch ->
        val out = socket.outputStream
        val builder = StringBuilder()
        builder.append(request.method).append(' ').append(request.path).append(" HTTP/1.1\r\n")
        builder.append("Host: ").append(host).append("\r\n")
        builder.append(if (keepOpen) "Connection: keep-alive\r\n" else "Connection: close\r\n")
        for ((name, value) in request.headers) {
            if (name.equals("Host", true) || name.equals("Connection", true)) continue
            builder.append(name).append(": ").append(value).append("\r\n")
        }
        // Only for answers that are read whole. Files and the event stream come as they are.
        if (keepOpen) builder.append("Accept-Encoding: gzip\r\n")
        val body = request.body
        val source = request.bodySource
        if (body != null) builder.append("Content-Length: ").append(body.size).append("\r\n")
        if (source != null) builder.append("Content-Length: ").append(request.bodyLength).append("\r\n")
        builder.append("\r\n")
        out.write(builder.toString().toByteArray(Charsets.US_ASCII))
        if (body != null) out.write(body)
        if (source != null) {
            try {
                request.bodyPrefix?.let { out.write(it) }
                source.open().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        watch.moved()
                    }
                }
                request.bodySuffix?.let { out.write(it) }
            } catch (_: IOException) {
                throw TransportException("Upload failed")
            }
        }
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) return out.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            if (out.size() > 16_384) throw TransportException("Response line too long")
            out.write(b)
        }
    }

    private fun parseStatus(line: String): Int {
        val parts = line.split(' ')
        if (parts.size < 2 || !parts[0].startsWith("HTTP/")) throw TransportException("Bad response")
        return parts[1].toIntOrNull() ?: throw TransportException("Bad response code")
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        var count = 0
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            if (++count > 128) throw TransportException("Too many headers")
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }
        return headers
    }

    private fun readChunkedStream(input: InputStream, onBytes: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val sizeLine = readLine(input) ?: throw TransportException("Truncated chunked body")
            val size = sizeLine.substringBefore(';').trim().toLongOrNull(16)
                ?: throw TransportException("Bad chunk size")
            if (size < 0) throw TransportException("Bad chunk size")
            if (size == 0L) {
                while (true) {
                    val trailer = readLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            var remaining = size
            while (remaining > 0) {
                val want = minOf(buffer.size.toLong(), remaining).toInt()
                val read = input.read(buffer, 0, want)
                if (read == -1) throw TransportException("Truncated chunked body")
                onBytes(buffer, read)
                remaining -= read
            }
            readLine(input)
        }
    }

    /** The limit holds for what comes out, so a small answer cannot fill the memory. */
    private fun unpacked(bytes: ByteArray, headers: Map<String, String>): ByteArray = when (headers["content-encoding"]?.lowercase()) {
        null, "", "identity" -> bytes
        "gzip" -> try {
            GZIPInputStream(bytes.inputStream()).use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (out.size() + read > MAX_BODY_BYTES) throw TransportException("Response too large")
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: IOException) {
            throw TransportException("Bad response")
        }
        else -> throw TransportException("Bad response")
    }

    private fun readBody(input: InputStream, headers: Map<String, String>, maxBytes: Long = MAX_BODY_BYTES): String =
        readBytes(input, headers, maxBytes).toString(Charsets.UTF_8)

    private fun readBytes(input: InputStream, headers: Map<String, String>, maxBytes: Long = MAX_BODY_BYTES): ByteArray {
        val transfer = headers["transfer-encoding"]
        if (transfer != null && transfer.contains("chunked", ignoreCase = true)) {
            return readChunked(input, maxBytes)
        }
        val length = headers["content-length"]?.toLongOrNull()
        if (length != null) {
            if (length < 0 || length > maxBytes) throw TransportException("Response too large")
            val bytes = ByteArray(length.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val read = input.read(bytes, offset, bytes.size - offset)
                if (read == -1) throw TransportException("Response ended early")
                offset += read
            }
            return bytes
        }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            if (out.size() + read > maxBytes) throw TransportException("Response too large")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun readChunked(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input) ?: throw TransportException("Truncated chunked body")
            val size = sizeLine.substringBefore(';').trim().toLongOrNull(16)
                ?: throw TransportException("Bad chunk size")
            if (size < 0 || size > maxBytes || out.size() + size > maxBytes) throw TransportException("Response too large")
            if (size == 0L) {
                while (true) {
                    val trailer = readLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            val chunk = ByteArray(size.toInt())
            var offset = 0
            while (offset < chunk.size) {
                val read = input.read(chunk, offset, chunk.size - offset)
                if (read == -1) throw TransportException("Truncated chunked body")
                offset += read
            }
            out.write(chunk)
            readLine(input)
        }
        return out.toByteArray()
    }

    private companion object {
        /** How long Nod may take no byte of an upload. */
        const val WRITE_TIMEOUT_MS = 60_000L
        /** Says that a picture of the browser arrived. Saying it twice changes nothing, so it may use an open tunnel. */
        const val FRAME_ACK = "/frame-ack"
        const val MAX_BODY_BYTES = 32L * 1024 * 1024

        fun tls(raw: Socket, host: String): Socket {
            val ssl = SSLContext.getDefault().socketFactory.createSocket(raw, host, 443, true) as SSLSocket
            ssl.soTimeout = raw.soTimeout
            ssl.enabledProtocols = arrayOf("TLSv1.3")
            ssl.sslParameters = SSLParameters().apply { endpointIdentificationAlgorithm = "HTTPS" }
            ssl.startHandshake()
            return ssl
        }
    }
}
